import { expect, test, type Page } from '@playwright/test'

const classId = 'class-a'
const userId = 'keyword-student'
const materialA = {
  id: 'material-a', classId, versionId: 'version-a', title: '材料A 栈', version: 1,
  content: '栈后进先出。', points: ['栈顶操作'], parseStatus: 'READY',
  sourceType: 'STUDENT_PERSONAL', ownerId: userId, course: '数据结构',
}
const materialB = {
  id: 'material-b', classId, versionId: 'version-b', title: '材料B 队列', version: 1,
  content: '队列先进先出。', points: ['队尾入队'], parseStatus: 'READY',
  sourceType: 'STUDENT_PERSONAL', ownerId: userId, course: '数据结构',
}

async function setup(page: Page) {
  const terms: Record<string, string[]> = { 'version-a': [], 'version-b': [] }
  const puts: Array<{ versionId: string; terms: string[] }> = []
  let created: Record<string, unknown> | undefined
  await page.addInitScript(id => {
    sessionStorage.setItem('zhishi.student.access', 'synthetic-keyword-token')
    sessionStorage.setItem('zhishi.student.class', JSON.stringify({ id }))
  }, classId)
  await page.route('**/api/v1/**', async route => {
    const url = new URL(route.request().url())
    const path = url.pathname.slice('/api/v1'.length)
    const method = route.request().method()
    let data: unknown = {}
    let status = 200
    const versionMatch = path.match(/^\/material-versions\/([^/]+)\/my-keywords$/)
    if (path === '/users/me') data = { id: userId, displayName: '关键词学生', role: 'STUDENT', status: 'ACTIVE' }
    else if (path === '/classes/mine') data = [{ class: { id: classId, name: '本班' } }]
    else if (path.startsWith('/materials')) data = { items: [materialA, materialB], page: 1, size: 100, total: 2 }
    else if (path === '/recitations' && method === 'GET') data = created ? [created] : []
    else if (path === '/recitations' && method === 'POST') {
      const body = route.request().postDataJSON() as { id: string; versionId: string; mode: string; flow?: string }
      const material = body.versionId === materialB.versionId ? materialB : materialA
      created = {
        id: body.id, mode: body.mode, stage: 'DRAFT', state: 'DRAFT', flow: body.flow,
        versionId: body.versionId, materialId: material.id, title: material.title, version: material.version,
        revision: 1, body: '', text: '', updated: '2026-12-11T00:00:00Z',
        ...(body.mode === 'HINT' ? { keywords: [...(terms[body.versionId] || [])] } : {}),
      }
      data = created
      status = 201
    }
    else if (created && path === '/recitations/' + (created as { id: string }).id) data = created
    else if (versionMatch) {
      const versionId = versionMatch[1]
      if (method === 'PUT') {
        const body = route.request().postDataJSON() as { terms: string[] }
        terms[versionId] = body.terms
        puts.push({ versionId, terms: body.terms })
      }
      data = { terms: terms[versionId] || [] }
    }
    await route.fulfill({ status, json: { code: 'OK', data } })
  })
  return { puts, terms }
}

test('T1 空表可新增，保存后重开仍在，A 的关键词不会出现在 B', async ({ page }) => {
  const { puts } = await setup(page)
  await page.goto('/#recite')
  await page.getByRole('button', { name: /材料A 栈/ }).click()
  await expect(page.getByText('你还没有为此版本设置关键词。', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '编辑关键词' }).click()
  await page.getByRole('button', { name: '添加关键词' }).click()
  await page.getByLabel('关键词 1').fill('后进先出')
  await page.getByRole('button', { name: '保存关键词' }).click()
  await expect(page.getByText('后进先出', { exact: true })).toBeVisible()
  expect(puts).toEqual([{ versionId: 'version-a', terms: ['后进先出'] }])

  await page.getByRole('button', { name: /材料B 队列/ }).click()
  await expect(page.getByText('后进先出', { exact: true })).toHaveCount(0)
  await expect(page.getByText('你还没有为此版本设置关键词。', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '编辑关键词' }).click()
  await page.getByRole('button', { name: '添加关键词' }).click()
  await page.getByLabel('关键词 1').fill('先进先出')
  await page.getByRole('button', { name: '保存关键词' }).click()
  await expect(page.getByText('先进先出', { exact: true })).toBeVisible()
  await expect(page.getByText('后进先出', { exact: true })).toHaveCount(0)

  await page.getByRole('button', { name: /材料A 栈/ }).click()
  await expect(page.getByText('后进先出', { exact: true })).toBeVisible()
  await expect(page.getByText('先进先出', { exact: true })).toHaveCount(0)
  expect(puts.map(row => row.versionId)).toEqual(['version-a', 'version-b'])
})

test('T2 提示过程可见关键词脚手架，挑战过程不揭词', async ({ page }) => {
  const { puts } = await setup(page)
  await page.goto('/#recite')
  await page.getByRole('button', { name: /材料A 栈/ }).click()
  await page.getByRole('button', { name: '编辑关键词' }).click()
  await page.getByRole('button', { name: '添加关键词' }).click()
  await page.getByLabel('关键词 1').fill('后进先出')
  await page.getByRole('button', { name: '保存关键词' }).click()
  await expect.poll(() => puts.length).toBe(1)

  await page.getByRole('button', { name: /提示模式/ }).click()
  await page.getByRole('button', { name: '开始复述' }).click()
  await expect(page.getByText('思路脚手架', { exact: true })).toBeVisible()
  await page.getByText('思路脚手架', { exact: true }).click()
  await expect(page.getByRole('button', { name: '后进先出', exact: true })).toBeVisible()
  await page.getByRole('button', { name: '返回材料' }).click()

  await page.getByRole('button', { name: /挑战模式/ }).click()
  await expect(page.getByText('后进先出', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '开始复述' }).click()
  await expect(page.getByText('挑战进行中，请独立完成复述。', { exact: true })).toBeVisible()
  await expect(page.getByText('思路脚手架', { exact: true })).toHaveCount(0)
  await expect(page.getByText('后进先出', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: /封存首轮并看词/ })).toBeVisible()
})
