import { expect, test } from '@playwright/test';

test.describe('Tool patterns', () => {
  test('a new pattern previews its matches and saves into a finished job', async ({ page }) => {
    await page.goto('/patterns');
    await expect(page.getByTestId('grid-patterns')).toBeVisible();

    await page.locator('button.new-pattern').click();
    const editor = page.getByTestId('pattern-editor');
    await expect(editor).toBeVisible();

    await editor.locator('#pattern-name').fill('E2E git status');
    await editor.locator('#pattern-expression').fill('Bash(git status*)');

    const summary = page.getByTestId('preview-summary');
    await expect(summary.locator('.preview-matches')).toBeVisible();
    await expect(summary).toContainText('matches');

    await editor.locator('button.save').click();

    const job = page.getByTestId('job').first();
    await expect(job).toBeVisible();
    await expect(job.locator('.job-state')).toHaveText('done', { timeout: 60_000 });
  });

  test('the enable switch is vertically centred in its row', async ({ page }) => {
    await page.goto('/patterns');
    const box = page.getByTestId('grid-patterns').getByRole('switch').first();
    await expect(box).toBeVisible();

    const offset = await box.evaluate((input) => {
      const centre = (e: Element) => {
        const r = e.getBoundingClientRect();
        return r.top + r.height / 2;
      };
      return centre(input) - centre(input.closest('.ag-cell')!);
    });
    expect(Math.abs(offset)).toBeLessThanOrEqual(1);
  });
});
