import { test, expect } from '@playwright/test'

test('登录页只保留顶栏切换，不重复放注册入口', async ({ page }) => {
  await page.goto('/')
  await expect(page.getByRole('heading', { name: '登录学习空间' })).toBeVisible()
  await expect(page.getByRole('button', { name: '没有账号，去注册' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '已有账号，去登录' })).toHaveCount(0)
})

test('停用账号且密码正确时提示账号已停用', async ({ page }) => {
  await page.route('**/api/v1/auth/login', route => route.fulfill({
    status: 401,
    contentType: 'application/json',
    body: JSON.stringify({
      code: 'ACCOUNT_DISABLED',
      message: '账号已停用，无法登录',
      data: null,
    }),
  }))
  await page.goto('/')
  await page.locator('input[name=account]').fill('disabled_user')
  await page.locator('input[name=password]').fill('Whatever123!')
  await page.locator('.auth-button').click()
  await expect(page.getByRole('alert')).toHaveText('账号已停用')
})
