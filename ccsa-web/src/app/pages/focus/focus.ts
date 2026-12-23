import { HttpErrorResponse } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  effect,
  inject,
  input,
  linkedSignal,
  signal,
  untracked,
} from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Router, RouterLink } from '@angular/router';
import { NgbNavChangeEvent, NgbNavModule } from '@ng-bootstrap/ng-bootstrap/nav';
import { AgGridAngular } from 'ag-grid-angular';
import type {
  CellKeyDownEvent,
  ColDef,
  GridApi,
  GridReadyEvent,
  IDatasource,
  IGetRowsParams,
  RowClickedEvent,
} from 'ag-grid-community';
import { Observable, Subscription } from 'rxjs';
import { FilesService, type QueryFileMessagesRequestParams } from '../../api/api/files.service';
import { StatusCell } from '../../grid/cell-renderers';
import { counterColumn, formatCount, formatInstant } from '../../grid/col-defs';
import { restoreState, saveState } from '../../grid/column-state';
import {
  CACHE_BLOCK_SIZE,
  GridRequest,
  MAX_BLOCKS_IN_CACHE,
  Row,
  RowsPage,
  lastRowOf,
  toApiRequest,
  toServerFilterModel,
} from '../../grid/grid-model';
import '../../grid/register-modules';
import { agGridTheme } from '../../theme/ag-theme';
import { ThemeService } from '../../theme/theme.service';
import { CallRef, ContextPanel } from './context-panel';
import { FocusChart } from './focus-chart';

const STATE_KEY = 'focus-messages';
const HOT_FILES = 20;

const KIND_TABS: readonly { readonly id: string; readonly title: string }[] = [
  { id: 'scanned', title: 'Scanned' },
  { id: 'read', title: 'Read' },
  { id: 'written', title: 'Written' },
  { id: 'deleted', title: 'Deleted' },
  { id: 'all', title: 'All' },
];

const textColumn = (field: string, headerName: string, width: number): ColDef => ({
  colId: field,
  field,
  headerName,
  width,
  filter: 'agTextColumnFilter',
});

const timeColumn = (field: string, headerName: string): ColDef => ({
  colId: field,
  field,
  headerName,
  width: 180,
  valueFormatter: (p) => formatInstant(p.value),
});

const COUNTER_COLUMNS: readonly ColDef[] = [
  counterColumn('scanned', 'Scanned'),
  counterColumn('read', 'Read'),
  counterColumn('written', 'Written'),
  counterColumn('deleted', 'Deleted'),
  counterColumn('scannedFiles', 'Files scanned'),
  counterColumn('readFiles', 'Files read'),
  counterColumn('writtenFiles', 'Files written'),
  counterColumn('deletedFiles', 'Files deleted'),
  counterColumn('linesRead', 'Lines read'),
  counterColumn('linesAdded', 'Lines +'),
  counterColumn('linesRemoved', 'Lines −'),
];

/** The page's filters, which are query parameters of every file endpoint. */
type FileFilters = Omit<
  QueryFileMessagesRequestParams,
  'pathId' | 'scope' | 'kind' | 'gridRequest'
>;

/**
 * One file or directory of a project (E18): counters, activity, the calls that targeted it, its
 * children, hot files and sessions. The filters of the tree view come in through the query string.
 */
@Component({
  selector: 'app-focus',
  imports: [AgGridAngular, ContextPanel, FocusChart, NgbNavModule, RouterLink],
  templateUrl: './focus.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class FocusPage {
  /** The encoded project directory. */
  readonly id = input.required<string>();
  readonly pathId = input.required<string>();
  /** `node` leaves out what is below a directory. */
  readonly scope = input<string>();
  /** The message tab. */
  readonly kind = input<string>();
  readonly from = input<string>();
  readonly to = input<string>();
  readonly session = input<string>();
  readonly branch = input<string>();
  readonly pattern = input<string>();
  readonly source = input<string>();
  readonly includeSubagents = input<string>();

  private readonly filesApi = inject(FilesService);
  private readonly router = inject(Router);
  private readonly theme = inject(ThemeService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly tabs = KIND_TABS;
  protected readonly gridTheme = computed(() => agGridTheme(this.theme.mode()));

  /** The filters of the tree view, as query parameters of the pages and of the API. */
  protected readonly filters = computed((): Record<string, string> =>
    defined({
      from: this.from(),
      to: this.to(),
      session: this.session(),
      branch: this.branch(),
      pattern: this.pattern(),
      source: this.source(),
      includeSubagents: this.includeSubagents(),
    }),
  );
  protected readonly filterList = computed(() => Object.entries(this.filters()));
  protected readonly activeScope = computed(() => (this.scope() === 'node' ? 'node' : 'subtree'));
  protected readonly activeKind = computed(() => {
    const kind = this.kind();
    return KIND_TABS.some((t) => t.id === kind) ? kind! : 'all';
  });
  /** Filters and view settings, kept when moving to another path. */
  protected readonly pageParams = computed(() =>
    defined({ ...this.filters(), scope: this.scope(), kind: this.kind() }),
  );

  private readonly scoped = computed(() => ({
    ...(this.filters() as FileFilters),
    pathId: Number(this.pathId()),
    scope: this.activeScope(),
  }));

  protected readonly summary = rxResource({
    params: () => this.scoped(),
    stream: ({ params }) => this.filesApi.getFileSummary(params),
  });
  protected readonly info = computed(() =>
    this.summary.hasValue() ? this.summary.value()! : null,
  );
  protected readonly notFound = computed(
    () => (this.summary.error() as HttpErrorResponse | undefined)?.status === 404,
  );
  protected readonly isDir = computed(() => this.info()?.isDir === true);

  protected readonly tiles = computed(() => {
    const counters = (this.info()?.counters ?? {}) as Record<string, unknown>;
    const events = ['Scanned', 'Read', 'Written', 'Deleted'].map((title) => {
      const name = title.toLowerCase();
      const files = formatCount(counters[`${name}Files`]);
      return { title, value: formatCount(counters[name]), note: `events · ${files} files` };
    });
    return [
      ...events,
      { title: 'Sessions', value: formatCount(counters['sessions']), note: '' },
      { title: 'First access (UTC)', value: formatInstant(counters['firstAccess']), note: '' },
      { title: 'Last access (UTC)', value: formatInstant(counters['lastAccess']), note: '' },
    ];
  });

  private readonly series = rxResource({
    params: () => this.scoped(),
    stream: ({ params }) => this.filesApi.getFileSeries({ ...params, bucket: 'day' }),
  });
  protected readonly days = computed(() => (this.series.hasValue() ? this.series.value()! : null));
  protected readonly seriesFailed = computed(() => !!this.series.error());

  private readonly childRows = rxResource({
    params: () => (this.isDir() ? { parentId: this.pathId(), filters: this.filters() } : undefined),
    stream: ({ params }) =>
      this.filesApi.getFileTree({
        ...(params.filters as FileFilters),
        parentId: Number(params.parentId),
        depth: 1,
      }),
  });
  protected readonly children = computed(() =>
    this.childRows.hasValue() ? this.childRows.value()! : undefined,
  );
  protected readonly childrenFailed = computed(() => !!this.childRows.error());

  /** The counter the hot files are ranked by. */
  protected readonly hotColumn = computed(() =>
    this.activeKind() === 'all' ? 'events' : this.activeKind(),
  );
  private readonly hotPage = rxResource({
    params: () =>
      this.isDir()
        ? { under: this.pathId(), column: this.hotColumn(), filters: this.filters() }
        : undefined,
    stream: ({ params }) => {
      const request: GridRequest = {
        startRow: 0,
        endRow: HOT_FILES,
        sortModel: [{ colId: params.column, sort: 'desc' }],
        filterModel: {
          [params.column]: { filterType: 'number', type: 'greaterThan', filter: 0 },
        },
      };
      return this.filesApi.queryFiles({
        ...(params.filters as FileFilters),
        type: 'file',
        under: Number(params.under),
        gridRequest: toApiRequest(request),
      }) as unknown as Observable<RowsPage>;
    },
  });
  protected readonly hotFiles = computed(() => {
    if (!this.hotPage.hasValue()) {
      return undefined;
    }
    const dir = this.info()?.path ?? '.';
    const column = this.hotColumn();
    return this.hotPage.value()!.rows.map((row) => ({
      id: row['id'],
      path: dir === '.' ? String(row['path']) : String(row['path']).slice(dir.length + 1),
      hits: formatCount(row[column]),
    }));
  });
  protected readonly hotFailed = computed(() => !!this.hotPage.error());

  private readonly sessionList = rxResource({
    params: () => this.scoped(),
    stream: ({ params }) => this.filesApi.getFileSessions(params),
  });
  protected readonly sessions = computed(() =>
    this.sessionList.hasValue() ? this.sessionList.value()! : undefined,
  );
  protected readonly sessionsFailed = computed(() => !!this.sessionList.error());

  // ------------------------------------------------------------------ grids

  protected readonly defaultColDef: ColDef = {
    resizable: true,
    sortable: true,
    minWidth: 70,
    cellDataType: false,
  };
  protected readonly blockSize = CACHE_BLOCK_SIZE;
  protected readonly maxBlocks = MAX_BLOCKS_IN_CACHE;

  protected readonly messageColumns: ColDef[] = [
    timeColumn('ts', 'Time (UTC)'),
    {
      ...textColumn('sessionTitle', 'Session', 180),
      valueGetter: (p) => p.data?.sessionTitle || p.data?.sessionId,
      tooltipField: 'sessionId',
    },
    textColumn('agentId', 'Agent', 110),
    textColumn('tool', 'Tool', 100),
    { ...textColumn('targetPath', 'Target path', 220), tooltipField: 'targetPath' },
    { ...counterColumn('filesHit', 'Files hit'), width: 100 },
    { ...textColumn('inputSummary', 'Input', 260), tooltipField: 'inputSummary' },
    { ...textColumn('status', 'Status', 110), cellRenderer: StatusCell },
    { ...counterColumn('lines', 'Lines'), width: 90 },
  ];

  protected readonly childColumns: ColDef[] = [
    { colId: 'name', field: 'name', headerName: 'Name', pinned: 'left', width: 220 },
    ...COUNTER_COLUMNS,
    counterColumn('sessions', 'Sessions'),
    timeColumn('lastAccess', 'Last access (UTC)'),
  ];

  protected readonly sessionColumns: ColDef[] = [
    {
      colId: 'title',
      headerName: 'Session',
      pinned: 'left',
      width: 260,
      valueGetter: (p) => p.data?.title || p.data?.sessionId,
      tooltipField: 'sessionId',
    },
    { colId: 'gitBranch', field: 'gitBranch', headerName: 'Branch', width: 140 },
    timeColumn('start', 'Start (UTC)'),
    ...COUNTER_COLUMNS,
    timeColumn('lastAccess', 'Last access (UTC)'),
  ];

  private readonly messageGrid = signal<GridApi | null>(null);
  private readonly pending = new Set<Subscription>();
  protected readonly loadError = signal('');
  /** The selected message; another path, tab, scope or filter closes the panel. */
  protected readonly selected = linkedSignal<unknown, CallRef | null>({
    source: () => [this.scoped(), this.activeKind()],
    computation: () => null,
  });

  constructor() {
    // A new datasource drops the cached blocks and the requests still under way.
    effect(() => {
      const grid = this.messageGrid();
      const scoped = this.scoped();
      const kind = this.activeKind();
      if (!grid) {
        return;
      }
      untracked(() => {
        this.pending.forEach((s) => s.unsubscribe());
        this.pending.clear();
        this.loadError.set('');
        grid.setGridOption('datasource', this.datasource({ ...scoped, kind }));
      });
    });
  }

  private datasource(query: QueryFileMessagesRequestParams): IDatasource {
    return {
      getRows: (params: IGetRowsParams) => {
        const request: GridRequest = {
          startRow: params.startRow,
          endRow: params.endRow,
          sortModel: params.sortModel.map(({ colId, sort }) => ({ colId, sort })),
          filterModel: toServerFilterModel(params.filterModel),
        };
        const subscription = this.filesApi
          .queryFileMessages({ ...query, gridRequest: toApiRequest(request) })
          .pipe(takeUntilDestroyed(this.destroyRef))
          .subscribe({
            next: (found) => {
              const page = found as unknown as RowsPage;
              this.loadError.set('');
              params.successCallback(page.rows, lastRowOf(page, params.startRow, params.endRow));
            },
            error: (e: HttpErrorResponse) => {
              this.loadError.set(`The messages could not be loaded (${e.status}).`);
              params.failCallback();
            },
          });
        this.pending.add(subscription);
        subscription.add(() => this.pending.delete(subscription));
      },
    };
  }

  protected onMessagesReady(event: GridReadyEvent): void {
    restoreState(event.api, STATE_KEY);
    this.messageGrid.set(event.api);
  }

  protected onMessagesDestroyed(): void {
    this.messageGrid.set(null);
  }

  protected save(): void {
    const grid = this.messageGrid();
    if (grid && !grid.isDestroyed()) {
      saveState(grid, STATE_KEY);
    }
  }

  // ------------------------------------------------------------------ interaction

  protected openMessage(event: RowClickedEvent | CellKeyDownEvent): void {
    const row = activated(event);
    if (row) {
      this.selected.set({
        sessionId: String(row['sessionId']),
        toolUseId: String(row['toolUseId']),
      });
    }
  }

  protected openChild(event: RowClickedEvent | CellKeyDownEvent): void {
    const row = activated(event);
    if (row) {
      void this.router.navigate(['/projects', this.id(), 'files', row['id']], {
        queryParams: this.pageParams(),
      });
    }
  }

  /** Session detail on its Files tab, restricted to this path. */
  protected openSession(event: RowClickedEvent | CellKeyDownEvent): void {
    const row = activated(event);
    const path = this.info()?.path;
    if (row && path) {
      void this.router.navigate(['/sessions', row['sessionId'], 'files'], {
        queryParams: { path: path !== '.' && this.isDir() ? `${path}/` : path },
      });
    }
  }

  protected setScope(scope: 'subtree' | 'node'): void {
    this.setParam('scope', scope === 'node' ? scope : undefined);
  }

  protected selectKind(event: NgbNavChangeEvent<string>): void {
    event.preventDefault(); // the address decides which tab is active
    this.setParam('kind', event.nextId);
  }

  private setParam(name: string, value: string | undefined): void {
    void this.router.navigate(['/projects', this.id(), 'files', this.pathId()], {
      queryParams: { ...this.pageParams(), [name]: value },
    });
  }
}

/** The row of a click or of Enter on a cell. */
function activated(event: RowClickedEvent | CellKeyDownEvent): Row | null {
  const dom = event.event;
  if (!event.data || (dom instanceof KeyboardEvent && dom.key !== 'Enter')) {
    return null;
  }
  return event.data as Row;
}

/** The entries that have a value. */
function defined(all: Record<string, string | undefined>): Record<string, string> {
  return Object.fromEntries(
    Object.entries(all).filter((entry): entry is [string, string] => !!entry[1]),
  );
}
