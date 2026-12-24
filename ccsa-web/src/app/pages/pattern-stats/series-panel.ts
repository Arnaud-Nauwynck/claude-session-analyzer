import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  effect,
  inject,
  input,
  signal,
  viewChild,
} from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { PatternStatsService } from '../../api/api/pattern-stats.service';
import type { Row } from '../../grid/grid-model';
import { agChartTheme } from '../../theme/chart-theme';
import { ThemeService } from '../../theme/theme.service';
import { CHART_FACTORY } from '../session/tokens-chart';

/** Calls as bars, the error rate as a line on its own axis. */
@Component({
  selector: 'app-series-chart',
  template: `<div #host data-testid="series-chart" [style.height.rem]="18"></div>`,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SeriesChart {
  readonly points = input.required<readonly Row[]>();

  private readonly host = viewChild.required<ElementRef<HTMLElement>>('host');
  private readonly theme = inject(ThemeService);
  private readonly create = inject(CHART_FACTORY);

  constructor() {
    effect((onCleanup) => {
      const chart = this.create({
        container: this.host().nativeElement,
        theme: agChartTheme(this.theme.mode()),
        data: this.points().map((p) => ({ ...p, errorPercent: Number(p['errorRate']) * 100 })),
        series: [
          { type: 'bar', xKey: 'bucket', yKey: 'calls', yName: 'Calls' },
          {
            type: 'line',
            xKey: 'bucket',
            yKey: 'errorPercent',
            yName: 'Error rate (%)',
            yKeyAxis: 'ySecondary',
          },
        ],
        axes: {
          x: { type: 'category', position: 'bottom' },
          y: { type: 'number', position: 'left' },
          ySecondary: { type: 'number', position: 'right', min: 0 },
        },
      });
      onCleanup(() => chart.destroy());
    });
  }
}

/** The history of one pattern, per day or week. */
@Component({
  selector: 'app-series-panel',
  imports: [SeriesChart],
  template: `
    <div class="card">
      <div class="card-header d-flex align-items-center gap-2">
        <h2 class="h6 mb-0 me-auto text-break">{{ name() }}: calls and error rate</h2>
        <div class="btn-group btn-group-sm" role="group" aria-label="Bucket">
          @for (choice of buckets; track choice) {
            <button
              type="button"
              class="btn btn-outline-secondary"
              [class.active]="bucket() === choice"
              [attr.aria-pressed]="bucket() === choice"
              [attr.data-bucket]="choice"
              (click)="bucket.set(choice)"
            >
              {{ choice === 'day' ? 'Day' : 'Week' }}
            </button>
          }
        </div>
      </div>
      <div class="card-body">
        @if (series.error()) {
          <div class="alert alert-warning py-1 mb-0" role="alert">
            The history could not be loaded.
          </div>
        } @else if (series.hasValue()) {
          <app-series-chart [points]="series.value()!" />
        } @else {
          <p class="mb-0">Loading…</p>
        }
      </div>
    </div>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SeriesPanel {
  readonly patternId = input.required<number>();
  readonly name = input.required<string>();

  private readonly statsApi = inject(PatternStatsService);

  protected readonly buckets = ['day', 'week'] as const;
  protected readonly bucket = signal<'day' | 'week'>('day');
  protected readonly series = rxResource({
    params: () => ({ id: this.patternId(), bucket: this.bucket() }),
    stream: ({ params }) => this.statsApi.getPatternSeries(params),
  });
}
