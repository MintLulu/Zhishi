import { expect, test } from '@playwright/test'
import { joinClass, openLibraryMaterialImport, registerAndLogin } from './fixtures'

// 真实后端续段黑盒：长文本（>60000 字符）跨批续段，验证 UI 应用后正文无多余换行。
function longMarkdown(): Buffer {
  // 60000+ 字符，触发服务端按 60000 切段（跨批续段 continuation=true）
  const text = '甲'.repeat(60050) + '\n结尾一行'
  return Buffer.from(text, 'utf8')
}

test('学生端 · 长文本跨批续段应用后正文无多余换行', async ({ page }) => {
  await page.goto('/#home')
  await registerAndLogin(page, 'continuation_' + Math.random().toString(36).slice(2, 10), 'Continuation-test-2026', '续段验收')
  await joinClass(page)
  const modal = await openLibraryMaterialImport(page, '续段验收课程', '长章节')
  const upload = modal.locator('input[type=file]')
  await upload.setInputFiles({ name: '长文.md', mimeType: 'text/markdown', buffer: longMarkdown() })
  // 等待预览出现（识别长文本需时间）
  await expect(modal.getByRole('button', { name: '应用识别文本到正文' })).toBeEnabled({ timeout: 30000 })
  await modal.getByRole('button', { name: '应用识别文本到正文', exact: true }).click()
  // 正文应为原文（无多余换行、无截断）
  const body = await modal.getByLabel('材料正文').inputValue()
  expect(body).toBe(longMarkdown().toString('utf8'))
})
