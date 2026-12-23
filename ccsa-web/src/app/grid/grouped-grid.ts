import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { headerName } from './col-defs';
import { ExtractGrid } from './extract-grid';
import type { ColumnDef, FilterModel, Row } from './grid-model';
import { GroupByChips } from './group-by-chips';
import {
  GroupKey,
  GroupState,
  drillFilters,
  groupQueryParams,
  keepDrill,
  parseGroupState,
} from './group-state';

interface Crumb {
  readonly label: string;
  readonly params: Record<string, string | null>;
}

/**
 * An extract grid with server-side grouping, in place of Enterprise row grouping: the chosen
 * columns are the levels, opening a group row drills into it, the breadcrumb leads back, and below
 * the last level the plain rows of that group are shown. The URL query holds the state.
 */
@Component({
  selector: 'app-grouped-grid',
  imports: [ExtractGrid, GroupByChips, RouterLink],
  template: `
    <app-group-by-chips
      class="d-block mb-2"
      [available]="available()"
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
    <app-extract-grid
      [gridId]="gridId()"
      [endpoint]="endpoint()"
      [schemaUrl]="schemaUrl()"
      [filters]="gridFilters()"
      [groupBy]="level()"
      [groupLevels]="state().groupBy"
      (groupLevelsChange)="choose($event)"
      [columnsShown]="columnsShown()"
      [height]="height()"
      (rowOpened)="open($event)"
      (columnsLoaded)="columns.set($event)"
    />
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class GroupedGrid {
  readonly gridId = input.required<string>();
  /** A `…/query` endpoint; grouping is done by the server. */
  readonly endpoint = input.required<string>();
  readonly schemaUrl = input.required<string>();
  /** The caller's fixed filters, applied at every level. */
  readonly filters = input<FilterModel>({});
  readonly columnsShown = input<readonly string[]>([]);
  readonly height = input('70vh');
  /** A plain (not grouped) row was opened. */
  readonly rowOpened = output<Row>();

  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly query = toSignal(this.route.queryParamMap, { requireSync: true });
  protected readonly columns = signal<readonly ColumnDef[] | null>(null);

  /** Undefined until the grid has loaded the schema. */
  private readonly groupable = computed(() =>
    this.columns()
      ?.filter((c) => c.groupable)
      .map((c) => c.name!),
  );
  protected readonly available = computed(() => this.groupable() ?? []);

  protected readonly state = computed((): GroupState => {
    const groupable = this.groupable();
    return parseGroupState(
      this.query().get('groupBy'),
      this.query().get('drill'),
      groupable && new Set(groupable),
    );
  });
  /** The column grouped by now; none below the last level. */
  protected readonly level = computed(() => {
    const { groupBy, drill } = this.state();
    return groupBy.slice(drill.length, drill.length + 1);
  });
  protected readonly gridFilters = computed(
    (): FilterModel => ({ ...this.filters(), ...drillFilters(this.state()) }),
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
        crumb(`${headerName(state.groupBy[i])}: ${keyLabel(key)}`, i + 1),
      ),
    ];
  });

  protected choose(groupBy: readonly string[]): void {
    this.navigate(keepDrill(this.state(), groupBy));
  }

  protected open(row: Row): void {
    const [column] = this.level();
    if (!column) {
      this.rowOpened.emit(row);
      return;
    }
    const { groupBy, drill } = this.state();
    this.navigate({ groupBy, drill: [...drill, (row[column] ?? null) as GroupKey] });
  }

  private navigate(state: GroupState): void {
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: groupQueryParams(state),
      queryParamsHandling: 'merge',
    });
  }
}

function keyLabel(key: GroupKey): string {
  return key === null || key === '' ? '(empty)' : String(key);
}
