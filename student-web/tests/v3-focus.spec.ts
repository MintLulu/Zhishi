import { expect, test } from '@playwright/test'
import { joinClass, submitRegisterThenLogin } from './fixtures'

test('专注计时在退出全屏和缩放后持续确认', async ({page})=>{
  await page.goto('/')
  await page.getByRole('button',{name:'创建账号'}).click()
  await page.getByLabel('昵称').fill('全屏验收')
  await page.getByLabel('账号',{exact:true}).fill('full_'+Date.now())
  await page.getByLabel('密码',{exact:true}).fill('Fullscreen-test-2026')
  await submitRegisterThenLogin(page, 'Fullscreen-test-2026')
  await joinClass(page)
  await page.getByRole('navigation').getByRole('link',{name:'自习专注',exact:true}).click()
  await page.getByRole('button',{name:'开始自习',exact:true}).click()
  await expect(page.getByText('进行中',{exact:true})).toBeVisible()
  await page.getByRole('button',{name:'切换全屏'}).click()
  await expect.poll(()=>page.evaluate(()=>!!document.fullscreenElement)).toBe(true)
  await page.evaluate(async()=>{await document.exitFullscreen()})
  await page.keyboard.press('Escape')
  await page.setViewportSize({width:1080,height:730})
  await expect(page.getByText('进行中',{exact:true})).toBeVisible()
  await expect.poll(async()=>Number((await page.getByText(/已确认 \d+ 秒/).innerText()).match(/\d+/)?.[0])).toBeGreaterThan(0)
  await expect(page.getByText('退出全屏',{exact:true})).toHaveCount(0)
})
