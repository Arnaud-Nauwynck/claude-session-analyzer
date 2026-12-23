import { defineConfig, devices } from '@playwright/test';

const CI = !!process.env['CI'];
const WEB = 'http://localhost:4200';

/**
 * End-to-end suite (PRD §Testing strategy, Web). The server runs on a seeded corpus (see
 * e2e/start-server.mjs); the Angular dev server proxies /api to it (proxy.conf.json).
 */
export default defineConfig({
  testDir: './e2e',
  testMatch: '**/*.spec.ts',
  globalSetup: './e2e/global-setup.ts',
  fullyParallel: false,
  workers: 1,
  forbidOnly: CI,
  retries: CI ? 1 : 0,
  reporter: [['list'], ['html', { open: 'never' }]],
  timeout: 60_000,
  expect: { timeout: 15_000 },
  use: {
    baseURL: WEB,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: [
    {
      command: 'node e2e/start-server.mjs',
      url: 'http://127.0.0.1:7878/api/v1/index/status',
      reuseExistingServer: false,
      timeout: 120_000,
      stdout: 'pipe',
      stderr: 'pipe',
    },
    {
      command: 'npx ng serve --port 4200',
      url: WEB,
      reuseExistingServer: !CI,
      timeout: 180_000,
    },
  ],
});
