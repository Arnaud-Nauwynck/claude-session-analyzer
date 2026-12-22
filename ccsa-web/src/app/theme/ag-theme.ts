import { colorSchemeDark, colorSchemeLight, themeQuartz } from 'ag-grid-community';
import { Palette, PALETTES, ThemeMode } from './palette';

/**
 * AG Grid Community "Quartz" theme for each mode, built from the same palette as the page chrome
 * so grids and surrounding UI stay in step.
 */
export function agGridTheme(mode: ThemeMode) {
  const palette: Palette = PALETTES[mode];
  const scheme = mode === 'dark' ? colorSchemeDark : colorSchemeLight;
  return themeQuartz.withPart(scheme).withParams({
    backgroundColor: palette.background,
    foregroundColor: palette.foreground,
    chromeBackgroundColor: palette.surface,
    borderColor: palette.border,
    accentColor: palette.accent,
  });
}
