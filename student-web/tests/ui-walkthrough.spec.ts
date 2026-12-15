import { expect, test, type Page } from '@playwright/test'
import { dayOffsetIso, todayIso } from './fixtures'

const plus = dayOffsetIso
const today = todayIso()
const review = {
  id: 'r1', classId: 'c1', versionId: 'v1', materialId: 'm1', title: '第1章 软件发展史', point: '软件危机的表现',
  version: 1, pointIndex: 0, due: today, dueNow: true, state: 'PENDING', rating: 'MISSED', stage: 0,
}
const mastered = { ...review, id: 'r2', point: '软件工程的定义', rating: 'MASTERED', due: plus(6), dueNow: false }
const preferences = { theme: 'LIGHT', fontSize: 'NORMAL', avatar: 'INITIAL', focusGoal: 25, reviewGoal: 3, reminders: true }
const putBodies: { path: string; body: unknown }[] = []

async function mock(page: Page) {
  await page.addInitScript(() => sessionStorage.setItem('zhishi.student.access', 'ui-check-token'))
  await page.route('**/api/v1/**', async route => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname.slice('/api/v1'.length)
    let data: unknown = {}
    if (request.method() !== 'GET') {
      putBodies.push({ path, body: request.postDataJSON() })
      data = path === '/settings' ? request.postDataJSON() : review
    } else if (path === '/users/me') {
      data = { id: 'u1', account: 'ui', displayName: '界面同学', role: 'STUDENT', status: 'ACTIVE' }
    } else if (path === '/classes/mine') {
      data = [{ class: { id: 'c1', name: '24计科01班' } }]
    } else if (path === '/overview') {
      data = { recitations: 3, studies: 1, focusMs: 600000, due: 1, posts: 0, today }
    } else if (path === '/overview/activity') {
      data = { days: [{ day: today, recitations: 1, focusMs: 600000, reviews: 1 }], pending: 2, mastered: 5 }
    } else if (path === '/reviews') {
      data = [review, mastered]
    } else if (path === '/weak-points') {
      data = { items: [], total: 0, page: 1, size: 20 }
    } else if (path === '/materials') {
      data = { items: [], total: 0, page: 1, size: 100 }
    } else if (path === '/learning-plan') {
      data = { today, tasks: [] }
    } else if (path === '/library/courses') {
      data = [{ id: 'co1', title: '软件工程', description: '', archived: false }]
    } else if (path === '/library/courses/co1') {
      data = { id: 'co1', title: '软件工程', description: '', archived: false, chapters: [{ id: 'ch1', title: '第1章 软件发展史', archived: false, notes: [], cards: [], materials: [] }] }
    } else if (path === '/settings') {
      data = preferences
    } else if (path === '/notices') {
      data = []
    }
    await route.fulfill({ json: { code: 'OK', message: '', data } })
  })
}

test('首页就地设置每日目标并隐藏重复的学习工具卡片', async ({ page }) => {
  await mock(page)
  await page.goto('/#home')
  await expect(page.getByRole('heading', { name: '学习工具' })).toHaveCount(0)
  await page.getByRole('button', { name: '设置目标' }).click()
  const dialog = page.getByRole('dialog', { name: '设置每日目标' })
  await expect(dialog).toBeVisible()
  await dialog.getByLabel('确认自习时长（分钟）').fill('40')
  await dialog.getByLabel('提交复习次数（项）').fill('6')
  await dialog.getByRole('button', { name: '保存目标' }).click()
  await expect(dialog).toHaveCount(0)
  expect(putBodies[putBodies.length - 1]?.body).toMatchObject({ focusGoal: 40, reviewGoal: 6 })
  await expect(page.getByText('/ 40 分钟')).toBeVisible()
})

test('复习中心按材料折叠、更多菜单收纳、已掌握默认折叠', async ({ page }) => {
  await mock(page)
  await page.goto('/#review')
  const group = page.locator('details.review-group')
  await expect(group).toHaveCount(1)
  await expect(group.locator('summary').first()).toContainText('第1章 软件发展史')
  await expect(group.locator('.review-row')).toHaveCount(1)
  await expect(page.getByText('软件工程的定义', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '显示已掌握（1）' })).toBeVisible()
  await page.getByRole('button', { name: '显示已掌握（1）' }).click()
  await expect(page.getByText('软件工程的定义', { exact: true })).toBeVisible()

  const row = group.locator('.review-row').first()
  await row.locator('details.row-more summary').click()
  await row.getByRole('button', { name: '调整计划' }).click()
  const dialog = page.getByRole('dialog', { name: '调整复习计划' })
  const due = dialog.getByLabel('复习日期')
  await expect(due).toHaveAttribute('min', today)
  await expect(due).toHaveAttribute('max', plus(15))
  await expect(dialog).toContainText('系统推荐')
  await expect(dialog).toContainText(plus(1))
  await expect(due).toHaveValue(plus(1))
  await due.fill(plus(20))
  await dialog.getByRole('button', { name: '保存计划' }).click()
  await expect(dialog.getByRole('alert')).toContainText('最晚为今天起 15 天')
})

test('窄屏竖屏下首页、复习中心与导入弹窗无横向溢出', async ({ page }) => {
  await page.setViewportSize({ width: 360, height: 740 })
  await mock(page)
  for (const hash of ['/#home', '/#review', '/#library']) {
    await page.goto(hash)
    await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  }
  await page.goto('/#review')
  const row = page.locator('.review-row').first()
  await row.locator('details.row-more summary').click()
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await row.getByRole('button', { name: '调整计划' }).click()
  await expect(page.getByRole('dialog', { name: '调整复习计划' })).toBeVisible()
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.getByRole('button', { name: '关闭' }).click()
  await page.goto('/#library')
  await page.getByRole('button', { name: '导入材料' }).click()
  await page.getByRole('dialog', { name: '导入材料' }).locator('input[type=file]').setInputFiles({
    name: '很长的课件文件名用于检查窄屏换行效果.md', mimeType: 'text/markdown', buffer: Buffer.from('# 标题\n正文内容。'),
  })
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('导入材料选中文件后显示文件名而不是未选择文件', async ({ page }) => {
  await mock(page)
  await page.goto('/#library')
  await page.getByRole('button', { name: '导入材料' }).click()
  const dialog = page.getByRole('dialog', { name: '导入材料' })
  await expect(dialog.getByText('未选择文件')).toBeVisible()
  await dialog.locator('input[type=file]').setInputFiles({ name: '第二章笔记.md', mimeType: 'text/markdown', buffer: Buffer.from('# 需求分析\n需求分析包括获取和分析需求。') })
  await expect(dialog.getByText('第二章笔记.md')).toBeVisible()
  await expect(dialog.getByText('未选择文件')).toHaveCount(0)
  await expect(dialog.getByLabel('材料正文')).toHaveValue(/需求分析/)
})

test('移动端底部导航精简为四项，其余功能从首页进入；桌面端侧边导航保留全部入口', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await mock(page)
  await page.goto('/#home')
  const nav = page.getByRole('navigation', { name: '学习导航' })
  await expect(nav.getByRole('link')).toHaveCount(4)
  for (const name of ['学习首页', '知识库', '知识复述', '个人中心']) {
    await expect(nav.getByRole('link', { name, exact: true })).toBeVisible()
  }
  for (const name of ['学习计划', '自习专注', '复习中心', '学习圈子', '学习报告']) {
    await expect(nav.getByRole('link', { name, exact: true })).toBeHidden()
  }
  const tools = page.getByRole('region', { name: '更多学习功能' })
  for (const [name, id] of [['学习计划', 'plan'], ['自习专注', 'focus'], ['复习中心', 'review'], ['学习圈子', 'circle'], ['学习报告', 'report']]) {
    await expect(tools.getByRole('link', { name: new RegExp(name) })).toHaveAttribute('href', '#' + id)
  }
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)

  await page.setViewportSize({ width: 1280, height: 900 })
  await expect(nav.getByRole('link')).toHaveCount(9)
  await expect(page.locator('.mobile-tools')).toBeHidden()
})
