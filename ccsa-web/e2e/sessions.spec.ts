import { expect, test } from '@playwright/test';

const PROJECT = '-mnt-a-4t-homeData-user-user-downloadTools-llm-qxoticai-qxotic';

test.describe('Sessions grid', () => {
  test('lists the indexed sessions', async ({ page }) => {
    await page.goto('/sessions');
    const grid = page.getByTestId('grid-sessions');
    await expect(grid).toBeVisible();
    await expect(grid.locator('.ag-row').first()).toBeVisible();
  });

  test('filters by project from the URL', async ({ page }) => {
    await page.goto(`/sessions?project=${PROJECT}`);
    await expect(page.getByTestId('project-filter')).toContainText(PROJECT);
    await expect(page.getByTestId('grid-sessions').locator('.ag-row').first()).toBeVisible();
  });

  test('sorts by a column when its header is clicked', async ({ page }) => {
    await page.goto('/sessions');
    const grid = page.getByTestId('grid-sessions');
    await expect(grid.locator('.ag-row').first()).toBeVisible();
    const header = grid.locator('.ag-header-cell', { hasText: 'Duration' }).first();
    await header.click();
    await expect(header).toHaveAttribute('aria-sort', 'ascending');
    await header.click();
    await expect(header).toHaveAttribute('aria-sort', 'descending');
  });

  test('opens the session detail from a row', async ({ page }) => {
    await page.goto('/sessions');
    await page.getByTestId('grid-sessions').locator('.ag-row').first().click();
    await expect(page).toHaveURL(/\/sessions\/[^/]+$/);
    await expect(page.getByTestId('session-header')).toBeVisible();
  });

  test('exports every session as CSV', async ({ page }) => {
    await page.goto('/sessions');
    await expect(page.getByTestId('grid-sessions').locator('.ag-row').first()).toBeVisible();
    await page.getByRole('combobox', { name: 'Export format' }).selectOption('csv');
    const download = page.waitForEvent('download');
    await page.locator('button.export-all').click();
    const file = await download;
    expect(file.suggestedFilename()).toMatch(/\.csv$/);
    const path = await file.path();
    expect(path).toBeTruthy();
  });
});
