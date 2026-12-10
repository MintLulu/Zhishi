import { expect, test } from '@playwright/test'

const courseId = 'availability-course'
const chapterId = 'availability-chapter'
const unavailableId = 'unavailable-material'
const availableId = 'available-material'

test('不可用材料不泄露详情或打开入口，活动课程内仍可移除关联', async ({ page }) => {
  let unavailableAttached = true
  const deletes: string[] = []

  await page.addInitScript(() => {
    sessionStorage.setItem('zhishi.student.access', 'route-mock-token')
  })
  await page.route('**/api/v1/**', async route => {
    const url = new URL(route.request().url())
    const path = url.pathname.slice('/api/v1'.length)
    const method = route.request().method()
    let data: unknown = {}

    if (path === '/users/me') {
      data = { id: 'mock-student', account: 'mock-student', displayName: '路由模拟学生', role: 'STUDENT', status: 'ACTIVE' }
    } else if (path === '/classes/mine') {
      data = [{ class: { id: 'mock-class', name: '模拟班级' } }]
    } else if (path === '/materials') {
      data = { items: [{
        id: availableId, versionId: 'available-v3', version: 3, title: '可用材料标题', content: '可用正文',
        points: [], ownerId: 'mock-student', archived: false,
      }], total: 1, page: 1, size: 100 }
    } else if (path === '/library/courses' && url.searchParams.get('archived') === 'false') {
      data = [{ id: courseId, title: '模拟课程', description: '', archived: false }]
    } else if (path === '/library/courses/' + courseId) {
      data = {
        id: courseId, title: '模拟课程', description: '', archived: false,
        chapters: [{
          id: chapterId, title: '模拟章节', archived: false, notes: [], cards: [],
          materials: [
            ...(unavailableAttached ? [{
              id: unavailableId, available: false,
              title: '不可泄露材料标题', version: 91, source: '不可泄露来源', content: '不可泄露正文',
            }] : []),
            { id: availableId, available: true, title: '可用材料标题', version: 3, source: '课堂讲义' },
          ],
        }],
      }
    } else if (path === '/library/chapters/' + chapterId + '/materials/' + unavailableId && method === 'DELETE') {
      deletes.push(method + ' ' + path)
      unavailableAttached = false
    }

    await route.fulfill({ json: { code: 'OK', message: '', data } })
  })
  page.on('dialog', dialog => dialog.accept())
  await page.goto('/#library')

  await expect(page.getByText('材料不可用', { exact: true })).toBeVisible()
  await expect(page.getByText(/不可泄露材料标题|不可泄露来源|不可泄露正文|版本 91/)).toHaveCount(0)
  const unavailableRow = page.locator('article.material-row').filter({ hasText: '材料不可用' })
  await expect(unavailableRow.locator('a')).toHaveCount(0)
  await expect(unavailableRow.getByRole('button', { name: '更新版本' })).toHaveCount(0)
  await expect(unavailableRow.getByRole('button', { name: '移除' })).toBeVisible()

  const availableRow = page.locator('article.material-row').filter({ hasText: '可用材料标题' })
  await expect(availableRow.getByRole('link', { name: /可用材料标题/ })).toHaveAttribute('href', '#recite?material=' + availableId)
  await expect(availableRow.getByText('版本 3 · 课堂讲义')).toBeVisible()
  await expect(availableRow.getByRole('link', { name: '关键词与知识点' })).toHaveAttribute('href', '#recite?material=' + availableId)
  await expect(availableRow.getByRole('button', { name: '更新版本' })).toBeVisible()

  await unavailableRow.getByRole('button', { name: '移除' }).click()
  await expect.poll(() => deletes).toEqual(['DELETE /library/chapters/' + chapterId + '/materials/' + unavailableId])
  await expect(page.getByText('材料不可用', { exact: true })).toHaveCount(0)
  await expect(page.getByText('可用材料标题', { exact: true })).toBeVisible()
})
