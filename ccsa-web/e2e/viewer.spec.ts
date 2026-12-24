import { Locator, expect, test } from '@playwright/test';
import { PALETTES, ThemeMode } from '../src/app/theme/palette';

/** `#rrggbb` as browsers report computed colours. */
function rgb(hex: string): string {
  const channel = (offset: number) => parseInt(hex.slice(offset, offset + 2), 16);
  return `rgb(${channel(1)}, ${channel(3)}, ${channel(5)})`;
}

async function expectColors(element: Locator, background: string, text: string): Promise<void> {
  await expect(element).toHaveCSS('background-color', rgb(background));
  await expect(element).toHaveCSS('color', rgb(text));
}

test.describe('Message viewer', () => {
  for (const mode of ['light', 'dark'] satisfies ThemeMode[]) {
    test(`uses the palette for the editor chrome in ${mode} mode`, async ({ page }) => {
      const palette = PALETTES[mode];
      await page.emulateMedia({ colorScheme: mode });
      await page.goto('/sessions');
      await page.getByTestId('grid-sessions').locator('.ag-row').first().click();
      await expect(page).toHaveURL(/\/sessions\/[^/]+$/);
      await page.goto(page.url() + '/timeline');
      await page.getByTestId('timeline').locator('.raw-entry').first().click();

      const viewer = page.locator('app-raw-entry-panel app-message-viewer');
      await expectColors(viewer.locator('.cm-gutters'), palette.surface, palette.muted);

      await viewer.locator('.mv-search').click();
      const panels = viewer.locator('.cm-panels');
      await expectColors(panels, palette.surface, palette.foreground);
      await expect(panels).toHaveCSS('border-bottom-color', rgb(palette.border));
      const button = panels.locator('.cm-button').first();
      await expectColors(button, palette.background, palette.foreground);
      await expect(button).toHaveCSS('background-image', 'none');
      await expectColors(
        panels.locator('.cm-textfield').first(),
        palette.background,
        palette.foreground,
      );

      await viewer.locator('.cm-foldGutter span[title="Fold line"]').first().click();
      await expectColors(
        viewer.locator('.cm-foldPlaceholder').first(),
        palette.surface,
        palette.muted,
      );
      await page.screenshot({ path: test.info().outputPath(`viewer-${mode}.png`) });
    });
  }
});
