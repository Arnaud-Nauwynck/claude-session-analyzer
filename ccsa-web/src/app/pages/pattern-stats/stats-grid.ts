import { HttpErrorResponse } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
  input,
  linkedSignal,
  output,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { AgGridAngular } from 'ag-grid-angular';
import type {
  CellKeyDownEvent,
  ColDef,
  ColumnResizedEvent,
  GridApi,
  GridReadyEvent,
  ICellRendererParams,
  IDatasource,
  IGetRowsParams,
  RowClickedEvent,
} from 'ag-grid-community';
import { PatternStatsService } from '../../api/api/pattern-stats.service';
import { Cell } from '../../grid/cell-renderers';
import { formatCount, formatDuration, formatInstant, headerName } from '../../grid/col-defs';
import { restoreState, saveState } from '../../grid/column-state';
import {
  CACHE_BLOCK_SIZE,
  FilterModel,
  GridRequest,
  MAX_BLOCKS_IN_CACHE,
  Row,
  RowsPage,
  lastRowOf,
  toApiRequest,
} from '../../grid/grid-model';
import '../../grid/register-modules';
import { SparklineCell } from '../../grid/sparkline-cell';
import { agGridTheme } from '../../theme/ag-theme';
import { ThemeService } from '../../theme/theme.service';

export const TOKENS_METHOD =
  'Estimate: the output tokens of the assistant message that made a call, ' +
  'split evenly over the tool calls of that message.';

export function keyText(value: unknown): string {
  return value === null || value === undefined || value === '' ? '(none)' : String(value);
}

interface DrillCellParams extends ICellRendererParams {
  drill: (row: Row) => void;
}

/** The group key, as a button that opens the group. */
@Component({
  selector: 'app-drill-cell',
  template: `
    @if (params()?.data) {
      <button type="button" class="btn btn-link btn-sm p-0 drill" (click)="open()">
        {{ label() }}
      </button>
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DrillCell extends Cell<DrillCellParams> {
  protected label(): string {
    return keyText(this.params()?.value);
  }

  protected open(): void {
    const params = this.params()!;
    params.drill(params.data as Row);
  }
}

const percent = (v: unknown) => (typeof v === 'number' ? `${(v * 100).toFixed(1)} %` : '');
const rounded = (v: unknown) => (typeof v === 'number' ? formatCount(Math.round(v)) : '');

function metric(
  colId: string,
  title: string,
  format: (v: unknown) => string,
  extra: ColDef = {},
): ColDef {
  return {
    colId,
    field: colId,
    headerName: title,
    type: 'rightAligned',
    valueFormatter: (p) => format(p.value),
    width: 120,
    ...extra,
  };
}

export function statsColumns(level: string, drill: (row: Row) => void): ColDef[] {
  return [
    {
      colId: level,
      field: level,
      headerName: headerName(level),
      pinned: 'left',
      width: 200,
      cellRenderer: DrillCell,
      cellRendererParams: { drill },
    },
    metric('calls', 'Calls', formatCount, { initialSort: 'desc' }),
    metric('sessions', 'Sessions', formatCount),
    metric('errorRate', 'Error rate', percent),
    metric('interrupted', 'Interrupted', formatCount),
    metric('latencyP50', 'Latency p50', formatDuration),
    metric('latencyP95', 'Latency p95', formatDuration),
    metric('bytesAvg', 'Output bytes avg', rounded, { width: 160 }),
    metric('bytesP95', 'Output bytes p95', rounded, { width: 160 }),
    metric('attributedTokensEstimate', 'Attributed tokens (estimate)', rounded, {
      headerTooltip: TOKENS_METHOD,
      width: 240,
    }),
    metric('retries', 'Retries', formatCount),
    metric('firstSeen', 'First seen', formatInstant, { width: 180 }),
    metric('lastSeen', 'Last seen', formatInstant, { width: 180 }),
    {
      colId: 'daily',
      field: 'daily',
      headerName: 'Calls, last 30 days',
      sortable: false,
      width: 180,
      cellRenderer: SparklineCell,
    },
  ];
}

/** Statistics rows grouped by one dimension, paged from the server. */
@Component({
  selector: 'app-stats-grid',
  imports: [AgGridAngular],
  template: `
    @if (loadError()) {
      <div class="alert alert-warning py-1" role="alert">{{ loadError() }}</div>
    }
    <!-- One grid per level and filters: its datasource and columns never change. -->
    @for (view of [view()]; track view.key) {
      <ag-grid-angular
        data-testid="stats-grid"
        style="height: 70vh"
        [theme]="gridTheme()"
        [columnDefs]="view.columns"
        [defaultColDef]="defaultColDef"
        rowModelType="infinite"
        [datasource]="view.datasource"
        [cacheBlockSize]="blockSize"
        [maxBlocksInCache]="maxBlocks"
        [maintainColumnOrder]="true"
        [tooltipShowDelay]="300"
        (gridReady)="onGridReady($event)"
        (rowClicked)="onRowClicked($event)"
        (cellKeyDown)="onRowClicked($any($event))"
        (sortChanged)="save($event.api)"
        (columnMoved)="save($event.api)"
        (columnPinned)="save($event.api)"
        (columnResized)="onColumnResized($event)"
      />
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class StatsGrid {
  /** The dimension the rows are grouped by. */
  readonly level = input.required<string>();
  readonly filters = input<FilterModel>({});
  /** A row was clicked outside its key button. */
  readonly rowSelected = output<Row>();
  /** The key button of a row was pressed. */
  readonly rowDrilled = output<Row>();

  private readonly statsApi = inject(PatternStatsService);
  private readonly theme = inject(ThemeService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly gridTheme = computed(() => agGridTheme(this.theme.mode()));
  protected readonly blockSize = CACHE_BLOCK_SIZE;
  protected readonly maxBlocks = MAX_BLOCKS_IN_CACHE;
  protected readonly defaultColDef: ColDef = {
    resizable: true,
    sortable: true,
    minWidth: 80,
    cellDataType: false,
  };

  protected readonly view = computed(() => {
    const level = this.level();
    const filters = this.filters();
    return {
      key: JSON.stringify([level, filters]),
      columns: statsColumns(level, (row) => this.rowDrilled.emit(row)),
      datasource: this.datasource(level, filters),
    };
  });

  protected readonly loadError = linkedSignal({
    source: () => this.view(),
    computation: () => '',
  });

  private datasource(level: string, filters: FilterModel): IDatasource {
    return {
      getRows: (params: IGetRowsParams) => {
        const request: GridRequest = {
          startRow: params.startRow,
          endRow: params.endRow,
          sortModel: params.sortModel.map(({ colId, sort }) => ({ colId, sort })),
          filterModel: filters,
        };
        this.statsApi
          .queryPatternStats({ groupBy: [level], gridRequest: toApiRequest(request) })
          .pipe(takeUntilDestroyed(this.destroyRef))
          .subscribe({
            next: (found) => {
              const page = found as unknown as RowsPage;
              this.loadError.set('');
              params.successCallback(page.rows, lastRowOf(page, params.startRow, params.endRow));
            },
            error: (e: HttpErrorResponse) => {
              this.loadError.set(`The statistics could not be loaded (${e.status}).`);
              params.failCallback();
            },
          });
      },
    };
  }

  private get stateKey(): string {
    return `pattern-stats:${this.level()}`;
  }

  protected onGridReady(event: GridReadyEvent): void {
    restoreState(event.api, this.stateKey);
  }

  protected save(grid: GridApi): void {
    if (!grid.isDestroyed()) {
      saveState(grid, this.stateKey);
    }
  }

  protected onColumnResized(event: ColumnResizedEvent): void {
    if (event.finished) {
      this.save(event.api);
    }
  }

  protected onRowClicked(event: RowClickedEvent | CellKeyDownEvent): void {
    const dom = event.event;
    if (!event.data || (dom instanceof KeyboardEvent && dom.key !== 'Enter')) {
      return;
    }
    // The key button has its own action.
    if (dom?.target instanceof Element && dom.target.closest('button')) {
      return;
    }
    this.rowSelected.emit(event.data as Row);
  }
}
