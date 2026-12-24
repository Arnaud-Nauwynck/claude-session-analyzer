import type { AgChartTheme } from 'ag-charts-community';
import { PALETTES, ThemeMode } from './palette';

/** AG Charts' theme for each mode, on the page background rather than the theme's own. */
export function agChartTheme(mode: ThemeMode): AgChartTheme {
  return {
    baseTheme: mode === 'dark' ? 'ag-default-dark' : 'ag-default',
    overrides: { common: { background: { fill: PALETTES[mode].background } } },
  };
}
