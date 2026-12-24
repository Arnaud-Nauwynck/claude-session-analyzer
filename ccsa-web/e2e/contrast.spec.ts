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

  for (const mode of ['light', 'dark'] as ThemeMode[]) {
    test(`Bootstrap's own colours follow the palette in ${mode} mode`, async ({ page }) => {
      const palette = PALETTES[mode];
      await page.emulateMedia({ colorScheme: mode });
      await page.goto('/patterns');
      await expect(page.locator('.new-pattern')).toBeVisible();

      // What Bootstrap's classes resolve to on elements of their own.
      const computed = await page.evaluate(() => {
        const probe = (html: string) => {
          document.body.insertAdjacentHTML('beforeend', html);
          const element = document.body.lastElementChild!;
          const { color, backgroundColor, borderTopColor } = getComputedStyle(element);
          element.remove();
          return { color, backgroundColor, borderTopColor };
        };
        return {
          page: probe('<div class="bg-body"></div>').backgroundColor,
          control: probe('<input class="form-control">').backgroundColor,
          checkbox: probe('<input type="checkbox" class="form-check-input">').borderTopColor,
          link: probe('<button class="btn btn-link">x</button>').color,
        };
      });

      expect(computed).toEqual({
        page: rgb(palette.background),
        control: rgb(palette.background),
        checkbox: rgb(palette.border),
        link: rgb(palette.accent),
      });
    });
  }
});
