import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  effect,
  inject,
  input,
  signal,
  untracked,
} from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Params, Router } from '@angular/router';
import { AgGridAngular } from 'ag-grid-angular';
import type {
  CellKeyDownEvent,
  ColDef,
  GetRowIdParams,
  GridApi,
  GridReadyEvent,
  IRowNode,
  PostSortRowsParams,
  RowClickedEvent,
  SuppressKeyboardEventParams,
} from 'ag-grid-community';
import { Observable, Subject, forkJoin, map, of, switchMap, takeUntil } from 'rxjs';
import { FilesService, type GetFileTreeRequestParams } from '../api/api/files.service';
import { PatternsService } from '../api/api/patterns.service';
import { ProjectsService } from '../api/api/projects.service';
import { counterColumn as counter, formatInstant } from '../grid/col-defs';
import { resetState, restoreState, saveState } from '../grid/column-state';
import type { Row } from '../grid/grid-model';
import '../grid/register-modules';
import { TreeCell, TreeState } from '../grid/tree-cell';
import { agGridTheme } from '../theme/ag-theme';
import { ThemeService } from '../theme/theme.service';
import { MixBarCell } from './files-mix-cell';

const STATE_KEY = 'files';

/**
 * A row of the tree. `path` is the key `TreeState` works on (the ids from the root, `/` separated)
 * and `depth` counts from 1; the repo-relative path of the server is kept in `relPath`.
 */
export type TreeRow = Row & {
  readonly id: number;
  readonly path: string;
  readonly relPath: string;
  readonly depth: number;
  readonly isDir: boolean;
};

const parentKey = (key: string): string => key.slice(0, Math.max(0, key.lastIndexOf('/')));

/**
 * AG Grid sorts all rows together. Regrouping them under their parents, which keeps the order among
 * siblings, turns that into a sort within each directory.
 */
function treeOrder({ nodes }: PostSortRowsParams): void {
  const children = new Map<string, IRowNode[]>();
  for (const node of nodes) {
    const parent = parentKey((node.data as TreeRow).path);
    const siblings = children.get(parent);
    if (siblings) {
      siblings.push(node);
    } else {
      children.set(parent, [node]);
    }
  }
  const ordered: IRowNode[] = [];
  const visit = (parent: string): void => {
    for (const node of children.get(parent) ?? []) {
      ordered.push(node);
      visit((node.data as TreeRow).path);
    }
  };
  visit('');
  nodes.splice(0, nodes.length, ...ordered);
}

/**
 * The files of a project (E18): a lazy tree with the counters of each directory and file. The
 * filters live in the query string; a change re-queries the expanded directories.
 */
@Component({
  selector: 'app-files',
  imports: [AgGridAngular],
  templateUrl: './files.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class FilesPage {
  /** The encoded project directory. */
  readonly id = input.required<string>();
  readonly from = input<string>();
  readonly to = input<string>();
  readonly session = input<string>();
  readonly branch = input<string>();
  readonly pattern = input<string>();
  /** `tool` leaves out the Bash heuristic. */
  readonly source = input<string>();
  readonly includeSubagents = input<string>();

  private readonly projectsApi = inject(ProjectsService);
  private readonly patternsApi = inject(PatternsService);
  private readonly filesApi = inject(FilesService);
  private readonly router = inject(Router);
  private readonly theme = inject(ThemeService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly gridTheme = computed(() => agGridTheme(this.theme.mode()));

  /** The filters as query parameters, both of this page and of the API. */
  protected readonly filters = computed((): Record<string, string> => {
    const all = {
      from: this.from(),
      to: this.to(),
      session: this.session(),
      branch: this.branch(),
      pattern: this.pattern(),
      source: this.source(),
      includeSubagents: this.includeSubagents(),
    };
    return Object.fromEntries(
      Object.entries(all).filter((entry): entry is [string, string] => !!entry[1]),
    );
  });

  protected readonly projects = rxResource({
    stream: () => this.projectsApi.listProjects(),
  });
  protected readonly patterns = rxResource({
    stream: () => this.patternsApi.listPatterns(),
  });
  protected readonly projectOptions = computed(() => {
    const projects = this.projects.hasValue() ? this.projects.value()! : [];
    const options = projects.map((p) => ({
      value: p.encodedDir ?? '',
      label: p.displayName || p.cwd || p.encodedDir || '',
    }));
    return options.some((o) => o.value === this.id())
      ? options
      : [{ value: this.id(), label: this.id() }, ...options];
  });
  protected readonly patternOptions = computed(() => {
    const patterns = this.patterns.hasValue() ? this.patterns.value()! : [];
    const names = new Set(patterns.map((p) => p.name ?? '').filter(Boolean));
    const chosen = this.pattern();
    if (chosen) {
      names.add(chosen);
    }
    return [...names].sort();
  });

  /** The rows of the last full load; directories opened afterwards are added by transaction. */
  protected readonly rows = signal<TreeRow[] | undefined>(undefined);
  protected readonly loading = signal(false);
  protected readonly failed = signal(false);

  private readonly tree = new TreeState();
  /** The ids of the open directories, kept across filter changes. */
  private readonly expanded = new Set<number>();
  /** The ids of the directories whose children are in the grid, or on their way there. */
  private readonly loaded = new Set<number>();
  private readonly cancel = new Subject<void>();
  private project: string | null = null;
  /** Whether the repo root was opened once; after that it is up to the user. */
  private rootOpened = false;
  private grid: GridApi | null = null;

  constructor() {
    effect(() => {
      const project = this.id();
      this.filters();
      untracked(() => {
        if (project !== this.project) {
          this.project = project;
          this.expanded.clear();
          this.rootOpened = false;
          this.rows.set(undefined);
        }
        this.reload();
      });
    });
  }

  protected readonly gridOptions = {
    ...this.tree.gridOptions,
    getRowId: (p: GetRowIdParams) => String((p.data as TreeRow).id),
    postSortRows: treeOrder,
  };

  protected readonly defaultColDef: ColDef = {
    resizable: true,
    sortable: true,
    minWidth: 70,
    cellDataType: false,
  };

  protected readonly columnDefs: ColDef[] = [
    {
      colId: 'name',
      field: 'name',
      headerName: 'Name',
      pinned: 'left',
      width: 300,
      cellRenderer: TreeCell,
      cellRendererParams: {
        tree: this.tree,
        toggled: (row: Row, open: boolean) => this.toggled(row as TreeRow, open),
      },
      tooltipValueGetter: (p) => (p.data as TreeRow | undefined)?.relPath,
      suppressKeyboardEvent: (p) => this.onTreeKey(p),
    },
    counter('scanned', 'Scanned'),
    counter('read', 'Read'),
    counter('written', 'Written'),
    counter('deleted', 'Deleted'),
    counter('scannedFiles', 'Files scanned'),
    counter('readFiles', 'Files read'),
    counter('writtenFiles', 'Files written'),
    counter('deletedFiles', 'Files deleted'),
    counter('linesRead', 'Lines read'),
    counter('linesAdded', 'Lines +'),
    counter('linesRemoved', 'Lines −'),
    counter('sessions', 'Sessions'),
    {
      colId: 'lastAccess',
      field: 'lastAccess',
      headerName: 'Last access (UTC)',
      valueFormatter: (p) => formatInstant(p.value),
      width: 190,
    },
    {
      colId: 'mix',
      headerName: 'Scan / read / write',
      // Sorts by the number of events the bar is made of.
      valueGetter: (p) =>
        ['scanned', 'read', 'written'].reduce((sum, f) => sum + (Number(p.data?.[f]) || 0), 0),
      cellRenderer: MixBarCell,
      width: 170,
    },
  ];

  // ------------------------------------------------------------------ loading

  private reload(): void {
    this.cancel.next();
    this.loaded.clear();
    this.loading.set(true);
    this.failed.set(false);
    this.load(null, '', 1)
      .pipe(takeUntil(this.cancel), takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (rows) => {
          this.rows.set(rows);
          this.loading.set(false);
        },
        error: () => {
          this.rows.set([]);
          this.loading.set(false);
          this.failed.set(true);
        },
      });
  }

  /** The children of a directory (null: the roots) and, below them, those of the open ones. */
  private load(parentId: number | null, key: string, depth: number): Observable<TreeRow[]> {
    const params: Params = { ...this.filters(), depth: 1 };
    if (parentId === null) {
      params['project'] = this.id();
    } else {
      params['parentId'] = parentId;
      this.loaded.add(parentId);
    }
    const tree = this.filesApi.getFileTree(params as GetFileTreeRequestParams);
    return (tree as Observable<Row[]>).pipe(
      switchMap((found) => {
        const rows = found.map((row): TreeRow => {
          const id = row['id'] as number;
          return {
            ...row,
            id,
            path: key ? `${key}/${id}` : String(id),
            relPath: String(row['path']),
            depth,
            isDir: row['isDir'] === true,
          };
        });
        const root = rows.find((r) => r.relPath === '.');
        if (root && !this.rootOpened) {
          this.rootOpened = true;
          this.expanded.add(root.id);
        }
        for (const row of rows) {
          this.tree.mark(row.path, !row.isDir || this.expanded.has(row.id));
        }
        const open = rows.filter((r) => r.isDir && this.expanded.has(r.id));
        if (!open.length) {
          return of(rows);
        }
        return forkJoin(open.map((r) => this.load(r.id, r.path, depth + 1))).pipe(
          map((children) => [...rows, ...children.flat()]),
        );
      }),
    );
  }

  private toggled(row: TreeRow, open: boolean): void {
    if (!open) {
      this.expanded.delete(row.id);
      return;
    }
    this.expanded.add(row.id);
    if (this.loading()) {
      this.reload(); // the running load may be past this directory
    } else if (!this.loaded.has(row.id)) {
      this.failed.set(false);
      this.load(row.id, row.path, row.depth + 1)
        .pipe(takeUntil(this.cancel), takeUntilDestroyed(this.destroyRef))
        .subscribe({
          next: (add) => this.grid?.applyTransaction({ add }),
          error: () => {
            // Closed again, so that opening it retries.
            this.loaded.delete(row.id);
            this.expanded.delete(row.id);
            if (this.grid) {
              this.tree.setExpanded(this.grid, row.path, false);
            }
            this.failed.set(true);
          },
        });
    }
  }

  // ------------------------------------------------------------------ interaction

  /**
   * On a name cell, → opens a directory and ← closes it, or else goes to the parent. Where there is
   * nothing to do the grid moves to the next cell as usual.
   */
  private onTreeKey({ event, node, api }: SuppressKeyboardEventParams): boolean {
    const { key, altKey, ctrlKey, metaKey, shiftKey } = event;
    if (altKey || ctrlKey || metaKey || shiftKey || !node.data) {
      return false;
    }
    const row = node.data as TreeRow;
    const open = row.isDir && this.tree.isExpanded(row.path);
    let act: () => void;
    if ((key === 'ArrowRight' && row.isDir && !open) || (key === 'ArrowLeft' && open)) {
      act = () => {
        this.tree.setExpanded(api, row.path, !open);
        this.toggled(row, !open);
      };
    } else {
      const parent =
        key === 'ArrowLeft' ? api.getRowNode(parentKey(row.path).split('/').at(-1)!) : undefined;
      const index = parent?.rowIndex;
      if (index == null) {
        return false;
      }
      act = () => {
        api.ensureIndexVisible(index);
        api.setFocusedCell(index, 'name');
      };
    }
    if (event.type === 'keydown') {
      event.preventDefault();
      act();
    }
    return true;
  }

  /** A click or Enter on a row opens its focus page; Ctrl (or ⌘) opens it in a new tab. */
  protected open(event: RowClickedEvent | CellKeyDownEvent): void {
    const dom = event.event;
    if (!event.data || (dom instanceof KeyboardEvent && dom.key !== 'Enter')) {
      return;
    }
    if (dom?.target instanceof Element && dom.target.closest('button, a')) {
      return;
    }
    const target = this.router.createUrlTree(
      ['/projects', this.id(), 'files', (event.data as TreeRow).id],
      { queryParams: this.filters() },
    );
    const mouse = dom as MouseEvent | undefined;
    if (mouse?.ctrlKey || mouse?.metaKey) {
      // Relative to <base href>, so that the app can be served under a prefix.
      const url = new URL(this.router.serializeUrl(target).slice(1), document.baseURI);
      window.open(url.href, '_blank', 'noopener');
    } else {
      void this.router.navigateByUrl(target);
    }
  }

  /** Writes one filter to the address; an empty value removes it. */
  protected setFilter(name: string, value: string): void {
    void this.router.navigate(['/projects', this.id(), 'files'], {
      queryParams: { ...this.filters(), [name]: value.trim() || undefined },
    });
  }

  protected setProject(project: string): void {
    // A session belongs to one project.
    const queryParams = { ...this.filters() };
    delete queryParams['session'];
    void this.router.navigate(['/projects', project, 'files'], { queryParams });
  }

  protected clearFilters(): void {
    void this.router.navigate(['/projects', this.id(), 'files']);
  }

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
}
