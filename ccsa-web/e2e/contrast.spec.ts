import { Locator, expect, test } from '@playwright/test';
import { PALETTES, ThemeMode } from '../src/app/theme/palette';

/** `#rrggbb` as the browser reports a computed colour. */
function rgb(hex: string): string {
  const channels = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));
  return `rgb(${channels.join(', ')})`;
}

test.describe('Colours of buttons and navigation', () => {
  for (const mode of ['light', 'dark'] as ThemeMode[]) {
    test(`come from the palette in ${mode} mode`, async ({ page }) => {
      const palette = PALETTES[mode];
      const text = (locator: Locator, colour: string) =>
        expect(locator).toHaveCSS('color', rgb(colour));
      await page.emulateMedia({ colorScheme: mode });
      await page.goto('/patterns');

      await expect(page.locator('header')).toHaveCSS('background-color', rgb(palette.surface));
      await text(page.locator('.theme-toggle'), palette.muted);
      await text(page.locator('header .nav-link:not(.active)').first(), palette.accent);
      await text(page.locator('.export'), palette.muted);
      const create = page.locator('.new-pattern');
      await text(create, palette.accent);

      await create.hover();
      await text(create, palette.background);
      await expect(create).toHaveCSS('background-color', rgb(palette.accent));
      await page.mouse.move(0, 0);
      await page.screenshot({ path: test.info().outputPath(`patterns-${mode}.png`) });
    });
  }
});
