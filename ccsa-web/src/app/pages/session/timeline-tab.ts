import {
  CdkVirtualScrollViewport,
  ScrollingModule,
  VIRTUAL_SCROLL_STRATEGY,
} from '@angular/cdk/scrolling';
import { HttpClient } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  OnInit,
  forwardRef,
  inject,
  input,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import type { Timeline } from '../../api/model/timeline';
import { BASE_PATH } from '../../api/variables';
import { formatInstant } from '../../grid/col-defs';
import { RawEntryPanel } from '../../grid/raw-entry-panel';
import { LazyMessageViewer } from '../../viewer/lazy-message-viewer';
import { RowHeightStrategy } from './row-height-strategy';
import { TimelineRow, timelineRow } from './timeline-row';

/** Row heights in pixels; an expanded row scrolls inside its fixed height. */
export const ROW_PX = 40;
export const EXPANDED_PX = 400;
/** The next page is requested when this close to the last loaded row. */
const PREFETCH_ROWS = 20;

/**
 * The main chain of a session (prompts, assistant text, tool calls) as a virtual-scroll list,
 * loaded page by page through the cursor of `/timeline`.
 */
@Component({
  selector: 'app-timeline-tab',
  imports: [ScrollingModule, LazyMessageViewer, RawEntryPanel],
  providers: [
    {
      provide: VIRTUAL_SCROLL_STRATEGY,
      useFactory: (tab: TimelineTab) => tab.strategy,
      deps: [forwardRef(() => TimelineTab)],
    },
  ],
  templateUrl: './timeline-tab.html',
  styleUrl: './timeline-tab.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TimelineTab implements OnInit {
  readonly sessionId = input.required<string>();

  private readonly http = inject(HttpClient);
  private readonly destroyRef = inject(DestroyRef);
  private readonly api = `${inject(BASE_PATH) as string}/api/v1`;

  protected readonly rows = signal<readonly TimelineRow[]>([]);
  protected readonly loading = signal(false);
  protected readonly failed = signal(false);
  protected readonly done = signal(false);
  protected readonly expanded = signal<ReadonlySet<number>>(new Set());
  protected readonly entry = signal<string | null>(null);

  private cursor: string | undefined;

  readonly strategy = new RowHeightStrategy(
    (i) => (this.expanded().has(i) ? EXPANDED_PX : ROW_PX),
    (end) => {
      // After a failure only the Retry button asks again.
      if (end >= this.rows().length - PREFETCH_ROWS && !this.failed()) {
        this.load();
      }
    },
  );

  ngOnInit(): void {
    this.load();
  }

  protected load(): void {
    if (this.loading() || this.done()) {
      return;
    }
    this.loading.set(true);
    this.failed.set(false);
    const url = `${this.api}/sessions/${encodeURIComponent(this.sessionId())}/timeline`;
    this.http
      .get<Timeline>(url, {
        params: { conversation: true, ...(this.cursor ? { cursor: this.cursor } : {}) },
      })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (page) => {
          this.cursor = page.nextCursor ?? undefined;
          this.done.set(!this.cursor);
          this.loading.set(false);
          this.rows.update((rows) => [
            ...rows,
            ...(page.items ?? []).map((item, i) => timelineRow(item, rows.length + i)),
          ]);
        },
        error: () => {
          this.failed.set(true);
          this.loading.set(false);
        },
      });
  }

  protected toggle(index: number): void {
    const next = new Set(this.expanded());
    if (!next.delete(index)) {
      next.add(index);
    }
    this.expanded.set(next);
    this.strategy.refresh();
  }

  protected readonly trackRow = (_: number, row: TimelineRow) => row.index;
  protected readonly time = formatInstant;
}
