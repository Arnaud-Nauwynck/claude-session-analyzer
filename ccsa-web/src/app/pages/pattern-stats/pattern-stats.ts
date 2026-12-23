import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { headerName } from '../../grid/col-defs';
import { ExtractGrid } from '../../grid/extract-grid';
import type { FilterModel, Row } from '../../grid/grid-model';
import { GroupByChips } from '../../grid/group-by-chips';
import {
  GroupKey,
  GroupState,
  drillFilters,
  groupQueryParams,
  keepDrill,
  parseGroupState,
} from '../../grid/group-state';
import { EntryRef, RawEntryPanel } from '../../grid/raw-entry-panel';
import { SeriesPanel } from './series-panel';
import { StatsGrid, keyText } from './stats-grid';

/** The `groupBy` values of `/stats/patterns/query`. */
const DIMENSIONS = [
  'group',
  'pattern',
  'tool',
  'project',
  'model',
  'agent',
  'day',
  'session',
  'week',
];
const DEFAULT_GROUP_BY = 'group,pattern,project';
const CALL_COLUMNS = [
  'ts',
  'tool',
  'inputDigest',
  'status',
  'latencyMs',
  'resultBytes',
  'sessionId',
  'agentId',
  'entryUuid',
];

interface Crumb {
  readonly label: string;
  readonly params: Record<string, string | null>;
}

/**
 * Statistics per pattern (E17). The chosen dimensions are the drill-down levels; below the last one
 * the tool calls (E03) of the opened groups are listed, and a call opens its raw entry. The URL
 * query holds the state.
 */
@Component({
  selector: 'app-pattern-stats',
  imports: [ExtractGrid, GroupByChips, RawEntryPanel, RouterLink, SeriesPanel, StatsGrid],
  template: `
    <h1>Pattern stats</h1>
    <app-group-by-chips
      class="d-block mb-2"
      [available]="dimensions"
      [selected]="state().groupBy"
      (selectedChange)="choose($event)"
    />
    @if (crumbs().length > 1) {
      <nav aria-label="Opened groups">
        <ol class="breadcrumb mb-2">
          @for (crumb of crumbs(); track $index) {
            @if ($last) {
              <li class="breadcrumb-item active" aria-current="page">{{ crumb.label }}</li>
            } @else {
              <li class="breadcrumb-item">
                <a [routerLink]="[]" [queryParams]="crumb.params" queryParamsHandling="merge">{{
                  crumb.label
                }}</a>
              </li>
            }
          }
        </ol>
      </nav>
    }
    @if (level(); as column) {
      <div class="row g-3">
        <div class="col-xl-8">
          <app-stats-grid
            [level]="column"
            [filters]="filters()"
            (rowSelected)="select($event)"
            (rowDrilled)="open($event)"
          />
        </div>
        <div class="col-xl-4">
          @if (selected(); as pattern) {
            <app-series-panel [patternId]="pattern.id" [name]="pattern.name" />
          } @else {
            <p class="text-body-secondary">
              Select a pattern row to see its calls and error rate over time.
            </p>
          }
        </div>
      </div>
    } @else {
      <app-extract-grid
        gridId="pattern-calls"
        endpoint="/extracts/E03/query"
        schemaUrl="/extracts/E03/schema"
        [filters]="callFilters()"
        [columnsShown]="callColumns"
        (rowOpened)="openEntry($event)"
      />
    }
    @if (entry(); as ref) {
      <app-raw-entry-panel [entry]="ref" (closed)="entry.set(null)" />
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PatternStatsPage {
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly query = toSignal(this.route.queryParamMap, { requireSync: true });

  protected readonly dimensions = DIMENSIONS;
  protected readonly callColumns = CALL_COLUMNS;
  protected readonly selected = signal<{ id: number; name: string } | null>(null);
  protected readonly entry = signal<EntryRef | null>(null);

  protected readonly state = computed((): GroupState =>
    parseGroupState(
      this.query().get('groupBy') ?? DEFAULT_GROUP_BY,
      this.query().get('drill'),
      new Set(DIMENSIONS),
    ),
  );
  /** The dimension grouped by now; undefined below the last level. */
  protected readonly level = computed(() => {
    const { groupBy, drill } = this.state();
    return groupBy[drill.length];
  });
  protected readonly filters = computed(() => drillFilters(this.state()));
  /** The opened groups as the `stats.` filters of E03. */
  protected readonly callFilters = computed((): FilterModel =>
    Object.fromEntries(
      Object.entries(this.filters()).map(([column, filter]) => [`stats.${column}`, filter]),
    ),
  );

  protected readonly crumbs = computed((): Crumb[] => {
    const state = this.state();
    const crumb = (label: string, depth: number): Crumb => ({
      label,
      params: groupQueryParams({ ...state, drill: state.drill.slice(0, depth) }),
    });
    return [
      crumb('All', 0),
      ...state.drill.map((key, i) =>
        crumb(`${headerName(state.groupBy[i])}: ${keyText(key)}`, i + 1),
      ),
    ];
  });

  protected choose(groupBy: readonly string[]): void {
    this.navigate(keepDrill(this.state(), groupBy));
  }

  /** Remembers a pattern row for the chart; rows of other dimensions have no history. */
  protected select(row: Row): void {
    const id = row['patternId'];
    if (typeof id === 'number') {
      this.selected.set({ id, name: keyText(row['pattern']) });
    }
  }

  protected open(row: Row): void {
    const column = this.level();
    if (!column) {
      return;
    }
    this.select(row);
    const { groupBy, drill } = this.state();
    this.navigate({ groupBy, drill: [...drill, (row[column] ?? null) as GroupKey] });
  }

  protected openEntry(row: Row): void {
    const { sessionId, entryUuid } = row;
    if (typeof sessionId === 'string' && typeof entryUuid === 'string') {
      this.entry.set({ sessionId, entryUuid });
    }
  }

  private navigate(state: GroupState): void {
    this.entry.set(null);
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: groupQueryParams(state),
      queryParamsHandling: 'merge',
    });
  }
}
