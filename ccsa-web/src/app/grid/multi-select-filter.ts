import { HttpClient } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  computed,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import type { IFilterAngularComp } from 'ag-grid-angular';
import type { IDoesFilterPassParams, IFilterParams } from 'ag-grid-community';
import { Subject, catchError, debounceTime, map, merge, of, switchMap, tap } from 'rxjs';
import { BASE_PATH } from '../api/variables';

export const SEARCH_DEBOUNCE_MS = 300;
/** The most values the server returns. */
const VALUES_LIMIT = 1000;

/** ccsa's own filter type (PRD §Grid request contract); `null` stands for a blank cell. */
export interface MultiFilterModel {
  readonly filterType: 'multi';
  readonly values: (string | null)[];
}

export interface MultiSelectFilterParams {
  /** `/extracts/{id}/values/{col}`, relative to `/api/v1`. */
  readonly valuesUrl: string;
  readonly boolean?: boolean;
}

type Params = IFilterParams & MultiSelectFilterParams;

/**
 * The replacement for the Enterprise set filter: a searchable check list of the column's distinct
 * values. No checked value means no filter.
 */
@Component({
  selector: 'app-multi-select-filter',
  template: `
    <input
      #search
      type="search"
      placeholder="Search values"
      aria-label="Search values"
      [value]="query()"
      (input)="onSearch(search.value)"
    />
    <div class="actions">
      <button type="button" class="all" [disabled]="!values().length" (click)="selectAll()">
        Select all
      </button>
      <button type="button" class="none" [disabled]="!selected().size" (click)="selectNone()">
        Select none
      </button>
    </div>
    @if (selected().size) {
      <ul class="chips" aria-label="Selected values">
        @for (value of chips(); track value) {
          <li>
            <button
              type="button"
              [attr.aria-label]="'Remove ' + label(value)"
              (click)="toggle(value, false)"
            >
              {{ label(value) }} <span aria-hidden="true">×</span>
            </button>
          </li>
        }
      </ul>
    }
    @if (failed()) {
      <p role="alert">The values could not be loaded.</p>
    } @else if (loading()) {
      <p role="status">Loading…</p>
    } @else if (!values().length) {
      <p role="status">No values</p>
    }
    <ul class="values" aria-label="Values">
      @for (value of values(); track value) {
        <li>
          <label>
            <input
              type="checkbox"
              [value]="value"
              [checked]="selected().has(value)"
              (change)="toggle(value, $any($event.target).checked)"
            />
            <span>{{ label(value) }}</span>
          </label>
        </li>
      }
    </ul>
    @if (truncated()) {
      <p>Only the first 1,000 values are listed; search to narrow them.</p>
    }
  `,
  styles: `
    :host {
      display: flex;
      flex-direction: column;
      gap: 0.4rem;
      width: 16rem;
      padding: 0.5rem;
    }
    ul {
      list-style: none;
      margin: 0;
      padding: 0;
      overflow: auto;
    }
    p {
      margin: 0;
      color: var(--ccsa-muted);
    }
    .actions,
    .chips {
      display: flex;
      flex-wrap: wrap;
      gap: 0.25rem;
    }
    .chips {
      max-height: 5rem;
    }
    .chips button {
      border: 1px solid var(--ccsa-border);
      border-radius: 1rem;
      background: var(--ccsa-surface);
      color: inherit;
      overflow-wrap: anywhere;
      cursor: pointer;
    }
    .values {
      max-height: 14rem;
    }
    label {
      display: flex;
      align-items: baseline;
      gap: 0.4rem;
      overflow-wrap: anywhere;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class MultiSelectFilter implements IFilterAngularComp {
  private readonly http = inject(HttpClient);
  private readonly api = `${inject(BASE_PATH) as string}/api/v1`;
  private readonly searchBox = viewChild<ElementRef<HTMLInputElement>>('search');

  protected readonly query = signal('');
  protected readonly values = signal<string[]>([]);
  protected readonly selected = signal<ReadonlySet<string | null>>(new Set());
  protected readonly chips = computed(() => [...this.selected()]);
  protected readonly loading = signal(false);
  protected readonly failed = signal(false);
  protected readonly truncated = signal(false);

  private readonly typed = new Subject<void>();
  private readonly opened = new Subject<void>();
  private params!: Params;

  constructor() {
    merge(this.opened, this.typed.pipe(debounceTime(SEARCH_DEBOUNCE_MS)))
      .pipe(
        tap(() => {
          this.loading.set(true);
          this.failed.set(false);
        }),
        // A newer search cancels the request of the previous one.
        switchMap(() => this.fetch()),
        takeUntilDestroyed(),
      )
      .subscribe((values) => {
        this.loading.set(false);
        this.failed.set(values === null);
        this.truncated.set((values?.length ?? 0) >= VALUES_LIMIT);
        this.values.set(values ?? []);
      });
  }

  agInit(params: Params): void {
    this.params = params;
  }

  refresh(params: Params): boolean {
    this.params = params;
    return true;
  }

  /** Values are asked for each time the filter is shown, not when only a model is restored. */
  afterGuiAttached(params?: { suppressFocus?: boolean }): void {
    this.opened.next();
    if (!params?.suppressFocus) {
      this.searchBox()?.nativeElement.focus();
    }
  }

  isFilterActive(): boolean {
    return this.selected().size > 0;
  }

  getModel(): MultiFilterModel | null {
    return this.isFilterActive() ? { filterType: 'multi', values: [...this.selected()] } : null;
  }

  setModel(model: Partial<MultiFilterModel> | null): void {
    // Stored state may hold another filter type for this column: that is no selection.
    const values = model?.filterType === 'multi' ? model.values : undefined;
    this.selected.set(new Set(Array.isArray(values) ? values : []));
  }

  /** Used by the client-side row model only; the server filters the infinite one. */
  doesFilterPass({ node }: IDoesFilterPassParams): boolean {
    const value = this.params.getValue(node);
    return this.selected().has(value == null ? null : String(value));
  }

  getModelAsString(model: MultiFilterModel | null): string {
    return model ? model.values.map((v) => this.label(v)).join(', ') : '';
  }

  protected label(value: string | null): string {
    return value === null || value === '' ? '(blank)' : value;
  }

  protected onSearch(query: string): void {
    this.query.set(query);
    this.typed.next();
  }

  protected toggle(value: string | null, checked: boolean): void {
    const next = new Set(this.selected());
    if (checked) {
      next.add(value);
    } else {
      next.delete(value);
    }
    this.apply(next);
  }

  /** Adds every listed value, so after a search only the matches are added. */
  protected selectAll(): void {
    this.apply(new Set([...this.selected(), ...this.values()]));
  }

  protected selectNone(): void {
    this.apply(new Set());
  }

  private apply(selected: ReadonlySet<string | null>): void {
    this.selected.set(selected);
    this.params.filterChangedCallback();
  }

  /** The distinct values matching the search box, or null if they cannot be loaded. */
  private fetch() {
    const q = this.query();
    const params: Record<string, string> = q ? { q } : {};
    return this.http.get<string[]>(this.api + this.params.valuesUrl, { params }).pipe(
      // The database writes TRUE and FALSE; the server only reads the lower case back.
      map((values) => (this.params.boolean ? values.map((v) => v.toLowerCase()) : values)),
      catchError(() => of(null)),
    );
  }
}
