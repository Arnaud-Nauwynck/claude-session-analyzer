import { CdkVirtualScrollViewport, VirtualScrollStrategy } from '@angular/cdk/scrolling';
import { Observable, Subject, distinctUntilChanged } from 'rxjs';

/** Rendered beyond each edge of the viewport. */
const BUFFER_PX = 200;

/**
 * CDK virtual scrolling for rows whose heights differ but are known up front: the CDK only ships a
 * fixed-size strategy, and expanded timeline rows are taller than collapsed ones.
 */
export class RowHeightStrategy implements VirtualScrollStrategy {
  private readonly index = new Subject<number>();
  readonly scrolledIndexChange: Observable<number> = this.index.pipe(distinctUntilChanged());

  private viewport: CdkVirtualScrollViewport | null = null;
  /** `offsets[i]` is the top of row i; the last one is the total height. */
  private offsets = [0];

  constructor(
    private readonly heightOf: (index: number) => number,
    /** Told the end (exclusive) of the rendered range, to load more rows. */
    private readonly rendered: (end: number) => void,
  ) {}

  attach(viewport: CdkVirtualScrollViewport): void {
    this.viewport = viewport;
    this.refresh();
  }

  detach(): void {
    this.viewport = null;
  }

  /** Call when the height of a row changes. */
  refresh(): void {
    const viewport = this.viewport;
    if (!viewport) {
      return;
    }
    const length = viewport.getDataLength();
    this.offsets = [0];
    for (let i = 0; i < length; i++) {
      this.offsets.push(this.offsets[i] + this.heightOf(i));
    }
    viewport.setTotalContentSize(this.offsets[length]);
    this.onContentScrolled();
  }

  onContentScrolled(): void {
    const viewport = this.viewport;
    if (!viewport) {
      return;
    }
    const length = this.offsets.length - 1;
    const top = viewport.measureScrollOffset();
    const bottom = top + viewport.getViewportSize() + BUFFER_PX;
    let start = 0;
    while (start < length && this.offsets[start + 1] <= top - BUFFER_PX) {
      start++;
    }
    let end = start;
    while (end < length && this.offsets[end] < bottom) {
      end++;
    }
    viewport.setRenderedRange({ start, end });
    viewport.setRenderedContentOffset(this.offsets[start]);
    this.index.next(start);
    if (length) {
      this.rendered(end);
    }
  }

  onDataLengthChanged(): void {
    this.refresh();
  }

  onContentRendered(): void {
    // Heights are known, nothing to measure.
  }

  onRenderedOffsetChanged(): void {
    // The offset is set together with the range.
  }

  scrollToIndex(index: number, behavior: ScrollBehavior): void {
    this.viewport?.scrollToOffset(this.offsets[index] ?? 0, behavior);
  }
}
