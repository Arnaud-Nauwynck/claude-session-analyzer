import { expect, test } from '@playwright/test';

const PROJECT = '-mnt-a-4t-homeData-user-user-downloadTools-llm-qxoticai-qxotic';

test.describe('File tree, focus and context', () => {
  test('file tree opens a focus page with tiles, messages and a context panel', async ({
    page,
  }) => {
    await page.goto(`/projects/${PROJECT}/files`);
    const files = page.getByTestId('grid-files');
    await expect(files).toBeVisible();
    await expect(files.locator('.ag-row').first()).toBeVisible();

    await files.locator('.ag-row').first().click();
    await expect(page).toHaveURL(/\/projects\/[^/]+\/files\/[^/]+$/);
    await expect(page.getByTestId('breadcrumb')).toBeVisible();
    await expect(page.getByTestId('tiles')).toBeVisible();

    const messages = page.getByTestId('grid-messages');
    await expect(messages).toBeVisible();
    const message = messages.locator('.ag-row[row-index="0"]');
    // The messages come in blocks: a row is a loading placeholder until its block arrives.
    await expect(message.locator('.ag-cell').nth(1)).not.toBeEmpty();
    await message.locator('.ag-cell').nth(1).click();
    await expect(page.getByRole('heading', { name: 'Message context' })).toBeVisible();
  });
});
