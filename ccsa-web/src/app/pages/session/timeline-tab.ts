import {
  CdkVirtualScrollViewport,
  ScrollingModule,
  VIRTUAL_SCROLL_STRATEGY,
} from '@angular/cdk/scrolling';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  Injector,
  OnInit,
  afterNextRender,
  computed,
  effect,
  forwardRef,
  inject,
  input,
  signal,
  untracked,
  viewChild,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { SessionsService } from '../../api/api/sessions.service';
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
 * The main chain of a session, or of one subagent (prompts, assistant text, tool calls), as a
 * virtual-scroll list, loaded page by page through the cursor of `/timeline`. With a target entry,
 * pages are loaded until it is found; it is then expanded, highlighted and scrolled to.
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
  /** The subagent shown; absent: the main agent. */
  readonly agentId = input<string>();
  /** The uuid of the entry to jump to. */
  readonly target = input<string>();
  /** Tells apart the tool calls of the target entry. */
  readonly targetTool = input<string>();

  private readonly sessionsApi = inject(SessionsService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly rows = signal<readonly TimelineRow[]>([]);
  protected readonly loading = signal(false);
  protected readonly failed = signal(false);
  protected readonly done = signal(false);
  protected readonly expanded = signal<ReadonlySet<number>>(new Set());
  protected readonly entry = signal<string | null>(null);

  private cursor: string | undefined;
  private readonly injector = inject(Injector);
  private readonly viewport = viewChild.required(CdkVirtualScrollViewport);

  /** The row of the target among the loaded ones, -1 when not there. */
  protected readonly targetIndex = computed(() => {
    const uuid = this.target();
    if (!uuid) {
      return -1;
    }
    const tool = this.targetTool();
    return this.rows().findIndex(
      (r) => r.item.entryUuid === uuid && (!tool || r.item.toolUseId === tool),
    );
  });
  protected readonly targetMissing = computed(
    () => !!this.target() && this.done() && this.targetIndex() < 0,
  );

  readonly strategy = new RowHeightStrategy(
    (i) => (this.expanded().has(i) ? EXPANDED_PX : ROW_PX),
    (end) => {
      // After a failure only the Retry button asks again.
      if (end >= this.rows().length - PREFETCH_ROWS && !this.failed()) {
        this.load();
      }
    },
  );

  constructor() {
    // Loads up to the target.
    effect(() => {
      if (this.target() && this.targetIndex() < 0 && this.rows().length && !this.failed()) {
        untracked(() => this.load());
      }
    });
    // Runs when the target is found, and again only if it moves.
    effect(() => {
      const index = this.targetIndex();
      if (index >= 0) {
        untracked(() => this.reveal(index));
      }
    });
  }

  private reveal(index: number): void {
    this.expanded.update((set) => new Set(set).add(index));
    // After the list has the rows, else there is nothing to scroll in.
    afterNextRender(
      () => {
        this.strategy.refresh();
        this.viewport().scrollToIndex(index);
      },
      { injector: this.injector },
    );
  }

  ngOnInit(): void {
    this.load();
  }

  protected load(): void {
    if (this.loading() || this.done()) {
      return;
    }
    this.loading.set(true);
    this.failed.set(false);
    this.sessionsApi
      .getSessionTimeline({
        id: this.sessionId(),
        conversation: true,
        agentId: this.agentId() || undefined,
        cursor: this.cursor,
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
