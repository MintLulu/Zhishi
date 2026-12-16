import { defineConfig, devices } from '@playwright/test'

export default defineConfig({
  testDir: '.',
  timeout: 30_000,
  workers: 1,
  fullyParallel: false,
  use: { baseURL: 'http://127.0.0.1:5199', ...devices['Desktop Chrome'], channel: 'chrome' },
  webServer: {
    command: 'npx vite --host 127.0.0.1',
    url: 'http://127.0.0.1:5199',
    reuseExistingServer: true,
  },
})
