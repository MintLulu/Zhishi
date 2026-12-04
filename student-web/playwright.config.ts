import { defineConfig, devices } from '@playwright/test'

const studentUrl = 'http://127.0.0.1:5173'
const adminUrl = 'http://127.0.0.1:5174/admin/'

export default defineConfig({
  testDir: './tests',
  timeout: 45_000,
  workers: 1,
  use: { baseURL: process.env.TEST_WEB_URL || studentUrl, trace: 'retain-on-failure' },
  webServer: [
    ...(!process.env.TEST_WEB_URL ? [{ command: 'npm run dev', url: studentUrl, reuseExistingServer: !process.env.CI }] : []),
    ...(!process.env.TEST_ADMIN_WEB_URL ? [{ command: 'npm run dev', cwd: '../admin-web', url: adminUrl, reuseExistingServer: !process.env.CI }] : []),
  ],
  projects: [
    { name: 'Chrome', use: {
      ...devices['Desktop Chrome'], channel: 'chrome',
      ...(process.env.TEST_CHROME_EXECUTABLE ? { launchOptions: { executablePath: process.env.TEST_CHROME_EXECUTABLE } } : {}),
    } },
    { name: 'Edge', use: { ...devices['Desktop Edge'], channel: 'msedge' }, grep: /管理端/ },
    { name: 'Mobile', use: { ...devices['Pixel 7'], channel: 'chrome' }, grep: /移动端/ },
  ],
})
