import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  effect,
  inject,
  input,
  viewChild,
} from '@angular/core';
import type { Row } from '../../grid/grid-model';
import { agChartTheme } from '../../theme/chart-theme';
import { ThemeService } from '../../theme/theme.service';
import { CHART_FACTORY } from '../session/tokens-chart';

const KINDS: readonly [string, string][] = [
  ['scanned', 'Scanned'],
  ['read', 'Read'],
  ['written', 'Written'],
  ['deleted', 'Deleted'],
];

/** Events per day, stacked by kind. */
@Component({
  selector: 'app-focus-chart',
  template: `<div #host data-testid="activity-chart" [style.height.rem]="16"></div>`,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class FocusChart {
  readonly days = input.required<readonly Row[]>();

  private readonly host = viewChild.required<ElementRef<HTMLElement>>('host');
  private readonly theme = inject(ThemeService);
  private readonly create = inject(CHART_FACTORY);

  constructor() {
    effect((onCleanup) => {
      const chart = this.create({
        container: this.host().nativeElement,
        theme: agChartTheme(this.theme.mode()),
        data: [...this.days()],
        series: KINDS.map(([yKey, yName]) => ({
          type: 'bar' as const,
          xKey: 'bucket',
          yKey,
          yName,
          stacked: true,
        })),
      });
      onCleanup(() => chart.destroy());
    });
  }
}
