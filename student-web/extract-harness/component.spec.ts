import { test, expect } from '@playwright/test'

const block = (text: string, source = '正文') => ({ source, kind: 'TEXT', text, reviewLines: [], confidence: null })
const cont = (text: string, source = '正文', continuation: boolean | null) =>
  ({ source, kind: 'TEXT', text, continuation, reviewLines: [], confidence: null })

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => {
    ;(window as any).__mockExtract = (file: File, mode: string, offset: number, signal: AbortSignal) => {
      const cfg = (window as any).__mockConfig || { plan: {} }
      const calls = ((window as any).__mockCalls = (window as any).__mockCalls || [])
      calls.push(offset)
      const r = cfg.plan[offset]
      if (r === undefined) return Promise.reject(new Error('no plan for offset ' + offset))
      return new Promise((resolve, reject) => {
        const delay = typeof cfg.delay === 'number' ? cfg.delay : 0
        const timer = setTimeout(() => {
          if (cfg.failOffsets?.includes(offset)) reject(new Error(cfg.error || 'mock fail'))
          else resolve(r)
        }, delay)
        signal?.addEventListener('abort', () => { clearTimeout(timer); reject(new DOMException('Aborted', 'AbortError')) })
      })
    }
  })
})

async function setPlan(page, plan, extra: Record<string, unknown> = {}) {
  await page.evaluate(({ plan, extra }) => {
    ;(window as any).__mockConfig = { plan, ...extra }
    ;(window as any).__mockCalls = []
  }, { plan, extra })
}

async function probe(page) {
  return JSON.parse((await page.locator('#probe').textContent()) || '{}')
}

const fileInput = (page) => page.locator('input[aria-label="课件文件"]')

test('多批续读与应用', async ({ page }) => {
  await page.goto('/')
  await setPlan(page, {
    0: { blocks: [block('第一段')], warnings: [], nextOffset: 4 },
    4: { blocks: [block('第二段')], warnings: [], nextOffset: null },
  })
  await fileInput(page).setInputFiles({ name: 'a.png', mimeType: 'image/png', buffer: Buffer.from('x') })
  await expect(page.getByRole('button', { name: '应用识别文本到正文' })).toBeEnabled()
  await page.getByRole('button', { name: '应用识别文本到正文' }).click()
  const p = await probe(page)
  expect(p.content).toBe('第一段\n第二段')
})

test('解析中取消不写正文、busy 复位', async ({ page }) => {
  await page.goto('/')
  await setPlan(page, { 0: { blocks: [block('慢')], warnings: [], nextOffset: null } }, { delay: 2000 })
  await fileInput(page).setInputFiles({ name: 'slow.png', mimeType: 'image/png', buffer: Buffer.from('x') })
  await expect(page.getByRole('button', { name: '取消解析' })).toBeVisible()
  await page.getByRole('button', { name: '取消解析' }).click()
  const p = await probe(page)
  expect(p.busy).toBe(false)
  expect(p.content).toBe('')
})

test('切换文件忽略迟到响应', async ({ page }) => {
  await page.goto('/')
  // 第一个文件慢，第二个文件快；旧响应晚到不应覆盖
  await setPlan(page, { 0: { blocks: [block('慢文件')], warnings: [], nextOffset: null } }, { delay: 1500 })
  await fileInput(page).setInputFiles({ name: 'slow.png', mimeType: 'image/png', buffer: Buffer.from('x') })
  await setPlan(page, { 0: { blocks: [block('快文件')], warnings: [], nextOffset: null } }, { delay: 0 })
  await fileInput(page).setInputFiles({ name: 'fast.png', mimeType: 'image/png', buffer: Buffer.from('x') })
  await expect(page.getByRole('button', { name: '应用识别文本到正文' })).toBeEnabled()
  await page.getByRole('button', { name: '应用识别文本到正文' }).click()
  await page.waitForTimeout(1800)
  const p = await probe(page)
  expect(p.content).toBe('快文件')
})

test('应用覆盖需确认：取消保留、确认覆盖', async ({ page }) => {
  await page.goto('/')
  await setPlan(page, { 0: { blocks: [block('第一版')], warnings: [], nextOffset: null } })
  await fileInput(page).setInputFiles({ name: 'a.png', mimeType: 'image/png', buffer: Buffer.from('x') })
  await expect(page.getByRole('button', { name: '应用识别文本到正文' })).toBeEnabled()
  await page.getByRole('button', { name: '应用识别文本到正文' }).click()
  expect((await probe(page)).content).toBe('第一版')

  // 换内容重新解析后，应用需先确认
  await setPlan(page, { 0: { blocks: [block('第二版')], warnings: [], nextOffset: null } })
  await fileInput(page).setInputFiles({ name: 'b.png', mimeType: 'image/png', buffer: Buffer.from('x') })
  await expect(page.getByRole('button', { name: '应用识别文本到正文' })).toBeEnabled()
  await page.getByRole('button', { name: '应用识别文本到正文' }).click()
  await expect(page.getByText(/正文已有内容，应用将覆盖/)).toBeVisible()
  await page.getByRole('button', { name: '取消' }).click()
  expect((await probe(page)).content).toBe('第一版')

  await page.getByRole('button', { name: '应用识别文本到正文' }).click()
  await page.getByRole('button', { name: '确认覆盖' }).click()
  expect((await probe(page)).content).toBe('第二版')
})

test('失败保留部分结果并重试续读', async ({ page }) => {
  await page.goto('/')
  await setPlan(page, {
    0: { blocks: [block('已得')], warnings: [], nextOffset: 4 },
    4: { blocks: [block('续段')], warnings: [], nextOffset: null },
  }, { failOffsets: [4], error: '临时失败' })
  await fileInput(page).setInputFiles({ name: 'a.png', mimeType: 'image/png', buffer: Buffer.from('x') })
  await expect(page.getByText(/临时失败/)).toBeVisible()
  // 部分结果保留，重试续读成功
  await setPlan(page, {
    0: { blocks: [block('已得')], warnings: [], nextOffset: 4 },
    4: { blocks: [block('续段')], warnings: [], nextOffset: null },
  })
  await page.getByRole('button', { name: '重试' }).click()
  await expect(page.getByRole('button', { name: '应用识别文本到正文' })).toBeEnabled()
  await page.getByRole('button', { name: '应用识别文本到正文' }).click()
  expect((await probe(page)).content).toBe('已得\n续段')
})

test('跨批续段（continuation）无损拼接：续段不加换行、独立行加换行', async ({ page }) => {
  await page.goto('/')
  // 长正文跨批：首块 false + 续段 true → 直接拼接；同 source 独立表格行 false → 加换行
  await setPlan(page, {
    0: { blocks: [cont('甲 ', '正文', false), cont(' 乙', '正文', true), cont('丙', '工作表 1', false)] },
  })
  await fileInput(page).setInputFiles({ name: 'a.xlsx', mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', buffer: Buffer.from('x') })
  await expect(page.getByRole('button', { name: '应用识别文本到正文' })).toBeEnabled()
  await page.getByRole('button', { name: '应用识别文本到正文' }).click()
  expect((await probe(page)).content).toBe('甲  乙\n丙')
})

test('旧版缺失 continuation 时提示近似预览，仍以独立块换行拼接', async ({ page }) => {
  await page.goto('/')
  await setPlan(page, {
    0: { blocks: [block('旧版块一'), block('旧版块二')] },
  })
  await fileInput(page).setInputFiles({ name: 'b.txt', mimeType: 'text/plain', buffer: Buffer.from('x') })
  await expect(page.getByText(/未返回续段标记/)).toBeVisible()
  await page.getByRole('button', { name: '应用识别文本到正文' }).click()
  expect((await probe(page)).content).toBe('旧版块一\n旧版块二')
})
