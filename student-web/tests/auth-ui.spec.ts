import { test, expect } from '@playwright/test'

test('登录页移除顶部双按钮，底部单入口切换注册与登录', async ({ page }) => {
  await page.goto('/')
  await expect(page.getByRole('heading', { name: '登录学习空间' })).toBeVisible()
  await expect(page.getByRole('tablist')).toHaveCount(0)
  await page.getByRole('button', { name: '没有账号，去注册' }).click()
  await expect(page.getByRole('heading', {name:'创建学习账号'})).toBeVisible()
  await page.getByRole('button', { name: '已有账号，去登录' }).click()
  await expect(page.getByRole('heading', {name:'登录学习空间'})).toBeVisible()
})

test('停用账号统一提示账号或密码错误，不单独暴露停用状态', async ({ page }) => {
  await page.route('**/api/v1/auth/login', route => route.fulfill({
    status: 401,
    contentType: 'application/json',
    body: JSON.stringify({
      code: 'INVALID_CREDENTIALS',
      message: '账号或密码错误',
      data: null,
    }),
  }))
  await page.goto('/')
  await page.locator('input[name=account]').fill('disabled_user')
  await page.locator('input[name=password]').fill('Whatever123!')
  await page.locator('.auth-button').click()
  await expect(page.getByRole('alert')).toHaveText('账号或密码错误')
})
