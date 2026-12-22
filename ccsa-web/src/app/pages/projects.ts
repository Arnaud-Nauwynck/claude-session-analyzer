import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { Router, RouterLink } from '@angular/router';
import { AgGridAngular, ICellRendererAngularComp } from 'ag-grid-angular';
import type {
  CellKeyDownEvent,
  ColDef,
  GridApi,
  GridReadyEvent,
  ICellRendererParams,
  RowClickedEvent,
} from 'ag-grid-community';
import { catchError, of, throwError } from 'rxjs';
import type { ProjectItem } from '../api/model/project-item';
import { BASE_PATH } from '../api/variables';
import { compareDay, formatCount, formatInstant } from '../grid/col-defs';
import { resetState, restoreState, saveState } from '../grid/column-state';
import '../grid/register-modules';
import { agGridTheme } from '../theme/ag-theme';
import { ThemeService } from '../theme/theme.service';
import { LazyMessageViewer } from '../viewer/lazy-message-viewer';
import { PatternCalls, ProjectRow, projectRows, topPatterns } from './projects-data';

const STATE_KEY = 'projects';

interface ActionsParams extends ICellRendererParams<ProjectRow> {
  showMemory: (project: ProjectRow) => void;
}

/** The links of one project: its sessions, its file tree and its memory. */
@Component({
  selector: 'app-project-actions-cell',
  imports: [RouterLink],
  template: `
    @if (params()?.data; as project) {
      <a
        class="btn btn-link btn-sm p-0 sessions-link"
        routerLink="/sessions"
        [queryParams]="{ project: project.encodedDir }"
        >Sessions</a
      >
      <a
        class="btn btn-link btn-sm p-0 files-link"
        [routerLink]="['/projects', project.encodedDir, 'files']"
        >Files</a
      >
      <button type="button" class="btn btn-link btn-sm p-0 memory" (click)="memory()">
        Memory
      </button>
    }
  `,
  host: { class: 'd-flex align-items-center gap-3 h-100' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ProjectActionsCell implements ICellRendererAngularComp {
  protected readonly params = signal<ActionsParams | null>(null);

  agInit(params: ActionsParams): void {
    this.params.set(params);
  }

  refresh(params: ActionsParams): boolean {
    this.params.set(params);
    return true;
  }

  protected memory(): void {
    const params = this.params();
    if (params?.data) {
      params.showMemory(params.data);
    }
  }
}

/** Projects with sessions, last activity, tokens and top patterns (client-side grid). */
@Component({
  selector: 'app-projects',
  imports: [AgGridAngular, LazyMessageViewer],
  template: `
    <div class="d-flex align-items-center justify-content-between mb-2">
      <h1 class="mb-0">Projects</h1>
      <button type="button" class="btn btn-sm btn-outline-secondary reset" (click)="reset()">
        Reset columns
      </button>
    </div>

    @if (projects.error()) {
      <div class="alert alert-warning" role="alert">The projects could not be loaded.</div>
    }
    @if (patterns.error()) {
      <div class="alert alert-warning" role="alert">The top patterns could not be loaded.</div>
    }

    <ag-grid-angular
      class="d-block w-100"
      data-testid="grid-projects"
      [style.height]="'60vh'"
      [theme]="gridTheme()"
      [columnDefs]="columnDefs"
      [defaultColDef]="defaultColDef"
      [rowData]="rows()"
      [maintainColumnOrder]="true"
      (gridReady)="onGridReady($event)"
      (rowClicked)="open($event)"
      (cellKeyDown)="open($any($event))"
      (sortChanged)="save()"
      (filterChanged)="save()"
      (columnMoved)="save()"
      (columnPinned)="save()"
      (columnVisible)="save()"
      (columnResized)="save()"
    />

    @if (selected(); as project) {
      <section class="card mt-3" data-testid="project-memory">
        <div class="card-header d-flex align-items-center justify-content-between gap-2">
          <h2 class="h6 mb-0 text-break">Memory of {{ project.name }}</h2>
          <button type="button" class="btn-close" aria-label="Close" (click)="close()"></button>
        </div>
        <div class="card-body">
          @if (memory.error()) {
            <p class="mb-0" role="alert">The memory could not be loaded.</p>
          } @else if (memory.isLoading()) {
            <p class="mb-0" role="status">Loading…</p>
          } @else if (memory.value(); as text) {
            <app-lazy-message-viewer [content]="text" kind="memory" filePath="MEMORY.md" />
          } @else {
            <p class="mb-0 muted">No memory is available for this project.</p>
          }
        </div>
      </section>
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ProjectsPage {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  private readonly theme = inject(ThemeService);
  private readonly api = `${inject(BASE_PATH) as string}/api/v1`;

  protected readonly gridTheme = computed(() => agGridTheme(this.theme.mode()));

  protected readonly projects = rxResource({
    stream: () => this.http.get<ProjectItem[]>(`${this.api}/projects`),
  });
  protected readonly patterns = rxResource({
    stream: () => topPatterns(this.http, this.api),
  });
  protected readonly rows = computed(() => {
    if (this.projects.error()) {
      return [];
    }
    if (!this.projects.hasValue()) {
      return undefined;
    }
    return projectRows(
      this.projects.value()!,
      this.patterns.hasValue() ? this.patterns.value()! : new Map(),
    );
  });

  protected readonly selected = signal<ProjectRow | null>(null);
  /**
   * The project's `MEMORY.md`, or '' when the server has none. The endpoint is a secondary source
   * that may not exist yet: its 404 also means "none".
   */
  protected readonly memory = rxResource({
    params: () => this.selected()?.encodedDir,
    stream: ({ params }) =>
      this.http
        .get(`${this.api}/projects/${encodeURIComponent(params)}/memory`, { responseType: 'text' })
        .pipe(
          catchError((e: HttpErrorResponse) => (e.status === 404 ? of('') : throwError(() => e))),
        ),
  });

  private grid: GridApi | null = null;

  protected readonly defaultColDef: ColDef = {
    resizable: true,
    sortable: true,
    minWidth: 80,
    cellDataType: false,
  };

  protected readonly columnDefs: ColDef<ProjectRow>[] = [
    {
      colId: 'name',
      field: 'name',
      headerName: 'Project',
      filter: 'agTextColumnFilter',
      tooltipValueGetter: (p) => p.data?.cwd || p.data?.encodedDir,
      flex: 2,
      minWidth: 200,
    },
    number('sessionCount', 'Sessions'),
    {
      colId: 'lastActivity',
      field: 'lastActivity',
      headerName: 'Last activity (UTC)',
      filter: 'agDateColumnFilter',
      filterParams: { comparator: compareDay },
      valueFormatter: (p) => formatInstant(p.value),
      width: 190,
    },
    number('inputTokens', 'Input tokens'),
    number('outputTokens', 'Output tokens'),
    number('cacheReadTokens', 'Cache read tokens'),
    number('cacheCreationTokens', 'Cache creation tokens'),
    {
      colId: 'topPatterns',
      headerName: 'Top patterns (calls)',
      sortable: false,
      filter: 'agTextColumnFilter',
      valueGetter: (p) =>
        (p.data?.topPatterns ?? [])
          .map((t: PatternCalls) => `${t.pattern} (${formatCount(t.calls)})`)
          .join(', '),
      tooltipValueGetter: (p) => p.value as string,
      flex: 2,
      minWidth: 220,
    },
    {
      colId: 'actions',
      headerName: 'Open',
      sortable: false,
      cellRenderer: ProjectActionsCell,
      cellRendererParams: {
        showMemory: (project: ProjectRow) => this.selected.set(project),
      },
      width: 220,
    },
  ];

  protected onGridReady(event: GridReadyEvent): void {
    restoreState(event.api, STATE_KEY);
    this.grid = event.api;
  }

  protected save(): void {
    if (this.grid && !this.grid.isDestroyed()) {
      saveState(this.grid, STATE_KEY);
    }
  }

  protected reset(): void {
    if (this.grid) {
      resetState(this.grid, STATE_KEY);
    }
  }

  protected close(): void {
    this.selected.set(null);
  }

  /** A click or Enter on a row, outside its links, opens the sessions of the project. */
  protected open(event: RowClickedEvent<ProjectRow> | CellKeyDownEvent<ProjectRow>): void {
    const dom = event.event;
    if (!event.data || (dom instanceof KeyboardEvent && dom.key !== 'Enter')) {
      return;
    }
    if (dom?.target instanceof Element && dom.target.closest('button, a')) {
      return;
    }
    void this.router.navigate(['/sessions'], {
      queryParams: { project: event.data.encodedDir },
    });
  }
}

function number(field: keyof ProjectItem, headerName: string): ColDef<ProjectRow> {
  return {
    colId: field,
    field,
    headerName,
    type: 'rightAligned',
    filter: 'agNumberColumnFilter',
    valueFormatter: (p) => formatCount(p.value),
    width: 130,
  };
}
