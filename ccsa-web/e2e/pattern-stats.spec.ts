import { expect, test } from '@playwright/test';

test.describe('Pattern stats', () => {
  test('drills from the pattern groups down to their tool calls', async ({ page }) => {
    await page.goto('/stats/patterns');
    const grid = page.getByTestId('stats-grid');
    await expect(grid).toBeVisible();
    const calls = page.getByTestId('grid-pattern-calls');

    // The default group-by has three levels (group, pattern, project); each drill opens the next
    // one, and below the last the tool calls of the opened groups are listed.
    for (let level = 0; level < 3 && !(await calls.isVisible()); level++) {
      const before = page.url();
      await grid.locator('button.drill').first().click();
      await expect(page).not.toHaveURL(before);
    }

    await expect(calls).toBeVisible();
    await expect(calls.locator('.ag-row').first()).toBeVisible();
  });
});
