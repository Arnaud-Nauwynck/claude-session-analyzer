import { HttpClient, HttpErrorResponse, HttpParams, HttpResponse } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  InjectionToken,
  computed,
  effect,
  inject,
  input,
  linkedSignal,
  output,
  signal,
  untracked,
} from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { AgGridAngular } from 'ag-grid-angular';
import type {
  CellKeyDownEvent,
  ColDef,
  ColumnResizedEvent,
  GridApi,
  GridReadyEvent,
  IDatasource,
  IGetRowsParams,
  RowClickedEvent,
} from 'ag-grid-community';
import { Observable, of } from 'rxjs';
import { SettingsService } from '../api/api/settings.service';
import { BASE_PATH } from '../api/variables';
import { agGridTheme } from '../theme/ag-theme';
import { ThemeService } from '../theme/theme.service';
import { arrangeColumns, buildColDefs } from './col-defs';
import { applyState, resetState, restoreState, saveState } from './column-state';
import { csvSafe } from './csv-safe';
import { GridViews, SavedState } from './grid-views';
import { MultiSelectFilter } from './multi-select-filter';
import './register-modules';
import {
  CACHE_BLOCK_SIZE,
  ColumnDef,
  FilterModel,
  GridRequest,
  MAX_BLOCKS_IN_CACHE,
  Row,
  RowsPage,
  lastRowOf,
  toServerFilterModel,
} from './grid-model';
import { EntryRef, RawEntryPanel } from './raw-entry-panel';
import { TreeCell, TreeState } from './tree-cell';

/** The indented first column of a grid of tree rows (`path` and `depth`, in tree order). */
export interface TreeColumn {
  readonly headerName: string;
  readonly label: (row: Row) => string;
}

/** The filter component of `multi` columns. */
export const GRID_MULTI_FILTER = new InjectionToken<unknown>('GRID_MULTI_FILTER', {
  providedIn: 'root',
  factory: () => MultiSelectFilter,
});

export type ExportFileFormat = 'csv' | 'xlsx' | 'json';

const SESSION_ENDPOINT = /^\/sessions\/([^/]+)\/extracts\/[^/]+$/;

/**
 * The grid of every extract view: columns from `/extracts/{id}/schema`; rows either paged from a
 * `…/query` endpoint (infinite row model) or loaded whole from
 * `/sessions/{id}/extracts/{id}` (client-side row model, with a quick filter). Paths are relative
 * to `/api/v1`.
 */
@Component({
  selector: 'app-extract-grid',
  imports: [AgGridAngular, GridViews, RawEntryPanel],
  templateUrl: './extract-grid.html',
  styleUrl: './extract-grid.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ExtractGrid {
  /** Names the stored column state. */
  readonly gridId = input.required<string>();
  /** For example `/extracts/E03/query` or `/sessions/{id}/extracts/E03`. */
  readonly endpoint = input.required<string>();
  /** For example `/extracts/E03/schema`. */
  readonly schemaUrl = input.required<string>();
  readonly rowModel = input<'infinite' | 'clientSide'>('infinite');
  readonly filters = input<FilterModel>({});
  readonly groupBy = input<readonly string[]>([]);
  readonly height = input('70vh');
  /**
   * Every level of a grid that can be grouped, of which `groupBy` is the one shown; null: the grid
   * cannot be grouped.
   */
  readonly groupLevels = input<readonly string[] | null>(null);
  /** A saved view asks for other levels. */
  readonly groupLevelsChange = output<readonly string[]>();
  /** The columns shown by default, in this order; the others start hidden. Empty: the schema's. */
  readonly columnsShown = input<readonly string[]>([]);
  /** Which rows of the client-side model are shown; null: all of them. */
  readonly rowFilter = input<((row: Row) => boolean) | null>(null);
  /**
   * Shows the rows of the client-side model as an indented tree. Sorting is off, as it would break
   * the tree order.
   */
  readonly tree = input<TreeColumn | null>(null);
  /** A row was clicked, or Enter pressed on one of its cells. */
  readonly rowOpened = output<Row>();
  /** The schema, once loaded. */
  readonly columnsLoaded = output<readonly ColumnDef[]>();

  // Rows, columns and export are read from the URLs given as inputs, which the generated services
  // (one typed method per endpoint) cannot take.
  private readonly http = inject(HttpClient);
  private readonly api = `${inject(BASE_PATH) as string}/api/v1`;
  private readonly settingsApi = inject(SettingsService);
  private readonly multiFilter = inject(GRID_MULTI_FILTER);
  private readonly theme = inject(ThemeService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly clientSide = computed(() => this.rowModel() === 'clientSide');
  protected readonly gridTheme = computed(() => agGridTheme(this.theme.mode()));
  protected readonly includeSubagents = signal(true);
  protected readonly quickFilter = signal('');
  protected readonly format = signal<ExportFileFormat>('csv');
  protected readonly entry = signal<EntryRef | null>(null);
  protected readonly exportError = signal('');
  /** A failed block of the infinite model; cleared when the datasource is replaced. */
  protected readonly loadError = linkedSignal({
    source: () => this.endpoint(),
    computation: () => '',
  });

  private readonly schema = rxResource({
    params: () => this.schemaUrl(),
    stream: ({ params }) => this.http.get<ColumnDef[]>(this.api + params),
  });

  private readonly settings = rxResource({
    stream: () => this.settingsApi.getSettings(),
  });
  /** True unless the server says it masks secrets. */
  protected readonly unredacted = computed(
    () =>
      !!this.settings.error() ||
      (this.settings.hasValue() && this.settings.value()?.redaction?.enabled !== true),
  );

  private readonly sessionRows = rxResource({
    params: () =>
      this.clientSide()
        ? { endpoint: this.endpoint(), includeSubagents: this.includeSubagents() }
        : undefined,
    stream: ({ params }): Observable<{ rows: Row[]; truncated: boolean }> =>
      this.http.get<{ rows: Row[]; truncated: boolean }>(this.api + params.endpoint, {
        params: { includeSubagents: params.includeSubagents },
      }),
  });
  protected readonly rows = computed(() => {
    const rows = this.sessionRows.hasValue() ? this.sessionRows.value()!.rows : undefined;
    const keep = this.rowFilter();
    return keep ? rows?.filter(keep) : rows;
  });
  protected readonly truncated = computed(
    () => this.sessionRows.hasValue() && this.sessionRows.value()!.truncated,
  );

  protected readonly error = computed(() => {
    if (this.schema.error()) {
      return 'The columns could not be loaded.';
    }
    if (this.clientSide() && this.sessionRows.error()) {
      return 'The rows could not be loaded.';
    }
    return this.loadError() || this.exportError();
  });

  private readonly columns = computed(() => (this.schema.hasValue() ? this.schema.value()! : null));
  protected readonly hasAgent = computed(
    () => this.columns()?.some((c) => c.name === 'agentId') ?? false,
  );

  private readonly treeState = new TreeState();
  protected readonly gridOptions = computed(() => (this.tree() ? this.treeState.gridOptions : {}));

  /** Only which columns are fixed shapes the column definitions, not the filter values. */
  private readonly fixedColumns = computed(() => Object.keys(this.filters()).sort().join());

  protected readonly colDefs = computed<ColDef[] | null>(() => {
    this.fixedColumns();
    const schema = this.columns();
    if (!schema) {
      return null;
    }
    const defs = arrangeColumns(
      buildColDefs(schema, {
        groupBy: this.groupBy(),
        fixedFilters: untracked(this.filters),
        clientSide: this.clientSide(),
        multiFilter: this.multiFilter,
        valuesUrl: untracked(this.schemaUrl).replace(/\/schema$/, '/values'),
        openRawEntry: (sessionId, entryUuid) => this.entry.set({ sessionId, entryUuid }),
      }),
      // A grouped view shows its keys and aggregates, whatever the plain view shows.
      this.groupBy().length ? [] : this.columnsShown(),
    );
    const tree = this.tree();
    return tree
      ? [this.treeColDef(tree), ...defs.map((d) => ({ ...d, sortable: false, sort: null }))]
      : defs;
  });

  private treeColDef(tree: TreeColumn): ColDef {
    return {
      colId: 'tree',
      headerName: tree.headerName,
      pinned: 'left',
      width: 320,
      sortable: false,
      valueGetter: ({ data }) => (data ? tree.label(data as Row) : ''),
      cellRenderer: TreeCell,
      cellRendererParams: { tree: this.treeState },
    };
  }

  /** The grouped form of a grid has other columns, so it keeps its own state. */
  private readonly stateKey = computed(() => [this.gridId(), ...this.groupBy()].join(':'));
  /** The row model and the columns are fixed for one grid instance; a new key builds a new one. */
  protected readonly instance = computed(() =>
    [this.stateKey(), this.rowModel(), this.schemaUrl(), this.fixedColumns()].join('|'),
  );

  protected readonly defaultColDef: ColDef = {
    resizable: true,
    minWidth: 80,
    cellDataType: false,
    // CSV gets the values, not the thousands separators and rounded durations.
    useValueFormatterForExport: false,
  };
  protected readonly blockSize = CACHE_BLOCK_SIZE;
  protected readonly maxBlocks = MAX_BLOCKS_IN_CACHE;

  /** The ready grid and the instance key it was built for. */
  private readonly ready = signal<{ api: GridApi; instance: string } | null>(null);
  /** Null also while the grid of an outdated instance is still up. */
  private readonly grid = computed(() => {
    const ready = this.ready();
    return ready && ready.instance === this.instance() ? ready.api : null;
  });

  /** A saved view waiting for the grid of its grouping. */
  private readonly pendingView = linkedSignal({
    source: () => this.gridId(),
    computation: (): SavedState | null => null,
  });

  constructor() {
    // Before the datasource effect, so a new grid's first request has the view's sort and filters.
    effect(() => {
      const grid = this.grid();
      const view = this.pendingView();
      if (grid && view && this.hasLevels(view.groupBy)) {
        untracked(() => {
          this.pendingView.set(null);
          applyState(grid, view);
        });
      }
    });
    effect(() => {
      const columns = this.columns();
      if (columns) {
        untracked(() => this.columnsLoaded.emit(columns));
      }
    });
    // A new datasource drops the cached blocks: on start, and when what it queries changes.
    effect(() => {
      const grid = this.grid();
      if (!grid || this.clientSide()) {
        return;
      }
      const source = this.datasource(
        this.endpoint(),
        this.filters(),
        this.groupBy(),
        this.includeSubagents(),
      );
      untracked(() => {
        this.loadError.set('');
        grid.setGridOption('datasource', source);
      });
    });
  }

  private datasource(
    endpoint: string,
    fixed: FilterModel,
    groupBy: readonly string[],
    includeSubagents: boolean,
  ): IDatasource {
    return {
      getRows: (params: IGetRowsParams) => {
        const request: GridRequest = {
          startRow: params.startRow,
          endRow: params.endRow,
          sortModel: params.sortModel.map(({ colId, sort }) => ({ colId, sort })),
          filterModel: toServerFilterModel(params.filterModel, fixed),
          ...(groupBy.length ? { groupBy } : {}),
        };
        this.http
          .post<RowsPage>(this.api + endpoint, request, { params: { includeSubagents } })
          .pipe(takeUntilDestroyed(this.destroyRef))
          .subscribe({
            next: (page) => {
              this.loadError.set('');
              params.successCallback(page.rows, lastRowOf(page, params.startRow, params.endRow));
            },
            error: (e: HttpErrorResponse) => {
              this.loadError.set(`The rows could not be loaded (${e.status}).`);
              params.failCallback();
            },
          });
      },
    };
  }

  private hasLevels(groupBy: readonly string[]): boolean {
    const levels = this.groupLevels();
    return levels === null || levels.join() === groupBy.join();
  }

  /**
   * The state to save. The plain rows of a drilled-into group are saved as a view without grouping:
   * the opened group keys are not part of a view, and the grouped form cannot take its filters.
   */
  protected readonly captureView = (): SavedState | null => {
    const grid = this.grid();
    return grid
      ? {
          columns: grid.getColumnState(),
          filters: grid.getFilterModel(),
          groupBy: this.groupBy().length ? (this.groupLevels() ?? []) : [],
        }
      : null;
  };

  protected applyView(view: SavedState): void {
    this.pendingView.set(view);
    if (!this.hasLevels(view.groupBy)) {
      this.groupLevelsChange.emit(view.groupBy);
    }
  }

  /** The default view does not replace a grouping that the address asks for. */
  protected applyDefaultView(view: SavedState): void {
    if (!this.groupLevels()?.length || this.hasLevels(view.groupBy)) {
      this.applyView(view);
    }
  }

  protected onGridReady(event: GridReadyEvent): void {
    // Before the datasource is set, so the first request already has the stored sort and filters.
    restoreState(event.api, this.stateKey());
    this.ready.set({ api: event.api, instance: this.instance() });
  }

  protected onGridDestroyed(): void {
    this.ready.set(null);
  }

  protected save(): void {
    const grid = this.grid();
    if (grid && !grid.isDestroyed()) {
      saveState(grid, this.stateKey());
    }
  }

  protected onRowClicked(event: RowClickedEvent | CellKeyDownEvent): void {
    const dom = event.event;
    if (!event.data || (dom instanceof KeyboardEvent && dom.key !== 'Enter')) {
      return;
    }
    // Buttons and links in a cell have their own action.
    if (dom?.target instanceof Element && dom.target.closest('button, a, input')) {
      return;
    }
    this.rowOpened.emit(event.data as Row);
  }

  protected onColumnResized(event: ColumnResizedEvent): void {
    if (event.finished) {
      this.save();
    }
  }

  protected reset(): void {
    const grid = this.grid();
    if (grid) {
      resetState(grid, this.stateKey());
    }
  }

  private confirmUnredacted(): boolean {
    return (
      !this.unredacted() ||
      window.confirm(
        'Secret redaction is not active: the exported file may contain credentials. Export anyway?',
      )
    );
  }

  /** CSV of what the browser holds (the loaded blocks, or the whole session). */
  protected exportLoaded(): void {
    if (this.confirmUnredacted()) {
      this.grid()?.exportDataAsCsv({
        fileName: `${this.gridId()}.csv`,
        shouldRowBeSkipped: (p) => !p.node.data,
        processCellCallback: (p) => csvSafe(p.value),
      });
    }
  }

  /** The server's export of every row matching the current filters (never grouped). */
  protected exportAll(): void {
    const grid = this.grid();
    const columns = this.columns();
    if (!grid || !columns || !this.confirmUnredacted()) {
      return;
    }
    this.exportError.set('');
    const names = new Set(columns.map((c) => c.name));
    const session = SESSION_ENDPOINT.exec(this.endpoint());
    const fixed: FilterModel = session
      ? {
          ...this.filters(),
          sessionId: {
            filterType: 'text',
            type: 'equals',
            filter: decodeURIComponent(session[1]),
          },
        }
      : this.filters();
    const request: GridRequest = {
      sortModel: grid
        .getColumnState()
        .filter((s) => s.sort && names.has(s.colId))
        .sort((a, b) => (a.sortIndex ?? 0) - (b.sortIndex ?? 0))
        .map((s) => ({ colId: s.colId, sort: s.sort! })),
      filterModel: toServerFilterModel(grid.getFilterModel(), fixed),
    };
    const format = this.format();
    const url = this.api + this.schemaUrl().replace(/\/schema$/, '/export');
    this.http
      .post(url, request, {
        params: new HttpParams()
          .set('format', format)
          .set('includeSubagents', this.includeSubagents()),
        responseType: 'blob',
        observe: 'response',
      })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (response) => this.download(response, `${this.gridId()}.${format}`),
        error: (e: HttpErrorResponse) => this.exportError.set(`Export failed (${e.status}).`),
      });
  }

  private download(response: HttpResponse<Blob>, fallback: string): void {
    const disposition = response.headers.get('Content-Disposition') ?? '';
    const link = document.createElement('a');
    link.href = URL.createObjectURL(response.body ?? new Blob());
    link.download = /filename="([^"]+)"/.exec(disposition)?.[1] ?? fallback;
    link.click();
    // Revoking at once can cancel the download in some browsers.
    setTimeout(() => URL.revokeObjectURL(link.href), 10_000);
  }
}
