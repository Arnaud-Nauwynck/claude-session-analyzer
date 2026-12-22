import { ChangeDetectionStrategy, Component, computed } from '@angular/core';
import type { ICellRendererParams } from 'ag-grid-community';
import { Cell } from './cell-renderers';

export interface SparklineCellParams extends ICellRendererParams {
  /** Marks the last value with a dot; true unless set to false. */
  lastDot?: boolean;
}

/** The last values drawn: `daily[]` has one per day. */
const DAYS = 30;
/** The viewBox, stretched to the cell; the margin keeps the line and dot inside it. */
const WIDTH = 100;
const HEIGHT = 20;
const MARGIN = 3;

/** A tenth is finer than a pixel, and keeps the markup short. */
const round = (n: number) => Math.round(n * 10) / 10;

/**
 * An inline SVG line of the cell's `number[]` value (the row's `daily[]`), scaled from its minimum
 * to its maximum, both named in the tooltip. Lines and the dot keep their width however the
 * viewBox is stretched; the dot is a zero-length line with round caps, so it stays round.
 */
@Component({
  selector: 'app-sparkline-cell',
  template: `
    @if (chart(); as c) {
      <svg
        class="d-block w-100 h-100"
        [attr.viewBox]="viewBox"
        preserveAspectRatio="none"
        role="img"
        [attr.aria-label]="c.label"
        fill="none"
        stroke="currentColor"
        stroke-linecap="round"
        stroke-linejoin="round"
      >
        <title>{{ c.label }}</title>
        <!-- Transparent, so the tooltip shows over the whole cell and not only on the line. -->
        <rect width="100%" height="100%" fill="transparent" stroke="none" />
        <polyline [attr.points]="c.points" stroke-width="1.5" vector-effect="non-scaling-stroke" />
        @if (c.dot) {
          <path [attr.d]="c.dot" stroke-width="5" vector-effect="non-scaling-stroke" />
        }
      </svg>
    }
  `,
  styles: `
    :host {
      display: block;
      height: 100%;
      color: var(--ccsa-accent);
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SparklineCell extends Cell<SparklineCellParams> {
  protected readonly viewBox = `0 0 ${WIDTH} ${HEIGHT}`;

  protected readonly chart = computed(() => {
    const params = this.params();
    const value: unknown = params?.value;
    const values = Array.isArray(value)
      ? value.filter((v): v is number => Number.isFinite(v)).slice(-DAYS)
      : [];
    if (!values.length) {
      return null;
    }
    const min = Math.min(...values);
    const max = Math.max(...values);
    const x = (i: number) =>
      round(MARGIN + (i * (WIDTH - 2 * MARGIN)) / Math.max(values.length - 1, 1));
    const y = (v: number) =>
      max === min
        ? HEIGHT / 2
        : round(HEIGHT - MARGIN - ((v - min) * (HEIGHT - 2 * MARGIN)) / (max - min));
    const points = values.map((v, i) => `${x(i)},${y(v)}`);
    // A single day still needs two points to make a line.
    if (points.length === 1) {
      points.push(`${WIDTH - MARGIN},${y(values[0])}`);
    }
    const [lastX, lastY] = points[points.length - 1].split(',');
    return {
      points: points.join(' '),
      dot: params!.lastDot === false ? null : `M${lastX},${lastY}h0`,
      label: `min ${min}, max ${max}`,
    };
  });
}
