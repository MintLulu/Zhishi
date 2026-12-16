import { expect, test } from '@playwright/test'
import { adminLogin } from './fixtures'

test('管理端 · 深链恢复当前模块', async ({ page }) => {
  await adminLogin(page)
  await page.getByRole('button', { name: '班级成员', exact: true }).click()
  await expect(page).toHaveURL(/#admin\/members$/)
  await expect(page.getByRole('heading', { name: '班级成员与账号管理' })).toBeVisible()

  await page.reload()
  await expect(page).toHaveURL(/#admin\/members$/)
  await expect(page.getByRole('heading', { name: '班级成员与账号管理' })).toBeVisible()
})

test('管理端 · Dialog 支持 Escape 和焦点回退', async ({ page }) => {
  await adminLogin(page)
  await page.getByRole('button', { name: '班级成员', exact: true }).click()
  const trigger = page.getByRole('button', { name: '调整成员', exact: true })
  await trigger.click()
  const dialog = page.getByRole('dialog', { name: /调整成员/ })
  await expect(dialog).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await expect(trigger).toBeFocused()
})

test('管理端 · 移动端不产生横向溢出', async ({ page }) => {
  await adminLogin(page)
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
})
