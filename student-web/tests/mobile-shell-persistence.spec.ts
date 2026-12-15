import { expect, test, type BrowserContext } from '@playwright/test'

const today = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
}).format(new Date())

const student = {
  id: 'u1', account: 'mobile', displayName: '手机同学', role: 'STUDENT', status: 'ACTIVE', mustChangePassword: false,
}

async function mockApi(context: BrowserContext) {
  await context.route('**/api/v1/**', async route => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname.slice('/api/v1'.length)
    let data: unknown = {}
    if (path === '/auth/login') {
      data = { user: student, accessToken: 'mobile-access-token', refreshToken: 'mobile-refresh-token', tokenType: 'Bearer', expiresIn: 900 }
    } else if (path === '/auth/refresh') {
      data = { user: student, accessToken: 'mobile-access-token-2', refreshToken: 'mobile-refresh-token-2', tokenType: 'Bearer', expiresIn: 900 }
    } else if (path === '/users/me') {
      data = student
    } else if (path === '/classes/mine') {
      data = [{ class: { id: 'c1', name: '24计科01班' } }]
    } else if (path === '/settings') {
      data = { theme: 'SYSTEM', fontSize: 'NORMAL', avatar: 'INITIAL', focusGoal: 25, reviewGoal: 3, reminders: true }
    } else if (path === '/overview') {
      data = { recitations: 0, studies: 0, focusMs: 0, due: 0, posts: 0, today }
    } else if (path === '/overview/activity') {
      data = { days: [], pending: 0, mastered: 0 }
    } else if (path === '/learning-plan') {
      data = { today, tasks: [] }
    } else if (path === '/notices') {
      data = []
    } else if (path === '/reviews') {
      data = []
    } else if (path === '/materials') {
      data = { items: [], total: 0, page: 1, size: 20 }
    }
    await route.fulfill({ json: { code: 'OK', message: '', data } })
  })
}

test('移动端：切换深浅色与重开页面（WebView 重建）后登录态不丢失', async ({ context, page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await mockApi(context)
  await page.goto('/')
  await page.getByLabel('账号', { exact: true }).fill('mobile')
  await page.getByLabel('密码', { exact: true }).fill('Mobile2026Ok')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page.getByRole('navigation', { name: '学习导航' })).toBeVisible()

  // 系统深浅色切换（WebView/浏览器派发 prefers-color-scheme 变化）不应退出登录
  await page.emulateMedia({ colorScheme: 'dark' })
  await expect(page.getByRole('navigation', { name: '学习导航' })).toBeVisible()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await page.emulateMedia({ colorScheme: 'light' })
  await expect(page.getByRole('navigation', { name: '学习导航' })).toBeVisible()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')

  // 新开页面/WebView 重建属于新的会话存储上下文，登录态应仍能恢复
  const rebuilt = await context.newPage()
  await rebuilt.setViewportSize({ width: 390, height: 844 })
  await rebuilt.goto('/')
  await expect(rebuilt.getByRole('navigation', { name: '学习导航' })).toBeVisible()
  await rebuilt.close()

  // 原页面退出登录后，重开页面不应再自动恢复
  await page.getByRole('button', { name: '退出登录' }).first().click()
  await expect(page.getByRole('button', { name: '登录', exact: true })).toBeVisible()
  const afterLogout = await context.newPage()
  await afterLogout.goto('/')
  await expect(afterLogout.getByRole('button', { name: '登录', exact: true })).toBeVisible()
})

test('桌面端：登录态仍为会话级，新标签页不自动恢复登录', async ({ context, page }) => {
  await page.setViewportSize({ width: 1280, height: 900 })
  await mockApi(context)
  await page.goto('/')
  await page.getByLabel('账号', { exact: true }).fill('desktop')
  await page.getByLabel('密码', { exact: true }).fill('Desktop2026Ok')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page.getByRole('navigation', { name: '学习导航' })).toBeVisible()

  const freshTab = await context.newPage()
  await freshTab.goto('/')
  await expect(freshTab.getByRole('button', { name: '登录', exact: true })).toBeVisible()
  await freshTab.close()
})
