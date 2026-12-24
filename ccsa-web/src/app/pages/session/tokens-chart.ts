import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  InjectionToken,
  effect,
  inject,
  input,
  viewChild,
} from '@angular/core';
import {
  AgCharts,
  AllCommunityModule,
  ModuleRegistry,
  type AgCartesianChartOptions,
  type AgChartInstance,
} from 'ag-charts-community';
import type { Row } from '../../grid/grid-model';
import { agChartTheme } from '../../theme/chart-theme';
import { ThemeService } from '../../theme/theme.service';

/** Creates the chart; replaced in unit tests, which have no canvas. */
export const CHART_FACTORY = new InjectionToken<
  (options: AgCartesianChartOptions) => Pick<AgChartInstance, 'destroy'>
>('CHART_FACTORY', {
  providedIn: 'root',
  factory: () => {
    ModuleRegistry.registerModules([AllCommunityModule]);
    return (options) => AgCharts.create(options);
  },
});

const BARS: readonly [string, string][] = [
  ['inputTokens', 'Input'],
  ['cacheReadTokens', 'Cache read'],
  ['cacheCreationTokens', 'Cache creation'],
  ['outputTokens', 'Output'],
];

/** Tokens per turn as stacked bars, with the context size as a line. */
@Component({
  selector: 'app-tokens-chart',
  template: `<div #host data-testid="token-chart" [style.height.rem]="20"></div>`,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TokensChart {
  readonly turns = input.required<readonly Row[]>();

  private readonly host = viewChild.required<ElementRef<HTMLElement>>('host');
  private readonly theme = inject(ThemeService);
  private readonly create = inject(CHART_FACTORY);

  constructor() {
    effect((onCleanup) => {
      const chart = this.create({
        container: this.host().nativeElement,
        theme: agChartTheme(this.theme.mode()),
        data: this.turns().map((t, i) => ({ ...t, turn: String(i + 1) })),
        series: [
          ...BARS.map(([yKey, yName]) => ({
            type: 'bar' as const,
            xKey: 'turn',
            yKey,
            yName,
            stacked: true,
          })),
          { type: 'line' as const, xKey: 'turn', yKey: 'contextTokens', yName: 'Context' },
        ],
      });
      onCleanup(() => chart.destroy());
    });
  }
}
