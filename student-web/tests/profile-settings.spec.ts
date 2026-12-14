import { test, expect } from '@playwright/test'

test.beforeEach(async ({page}) => {
  await page.addInitScript(() => sessionStorage.setItem('zhishi.student.access', 'profile-fixture'))
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname.slice('/api/v1'.length)
    const values: Record<string, unknown> = {
      '/users/me': {id:'profile-student',account:'learner',displayName:'学习者',role:'STUDENT',status:'ACTIVE'},
      '/classes/mine': [{class:{id:'class-one',name:'示例班级'}}],
      '/overview': {recitations:12,focusMs:180000,due:2,posts:4},
      '/settings': {theme:'LIGHT',fontSize:'NORMAL',avatar:'INITIAL',focusGoal:25,reviewGoal:3,reminders:true},
      '/ai/settings': {configured:false,storageReady:true,presets:[]},
      '/ai/source-preference': {source:'PERSONAL',eligibleClasses:[{id:'class-one',name:'示例班级'}]},
    }
    await route.fulfill({json:{code:'OK',message:'',data:values[path] ?? []}})
  })
})

test('个人中心仅摘要班级，设置链接支持刷新和浏览器返回', async ({page}) => {
  await page.goto('/#profile')
  await expect(page.locator('.metric-grid .quick-card')).toHaveCount(4)
  await expect(page.getByRole('link',{name:'进入学习报告'})).toHaveCount(0)
  await expect(page.getByRole('navigation',{name:'学习导航'}).getByRole('link',{name:'学习报告',exact:true})).toBeVisible()
  await expect(page.getByRole('heading',{name:'我的班级'})).toBeVisible()
  await expect(page.getByRole('region',{name:'AI 连接'})).toHaveCount(0)
  await expect(page.locator('.profile-trend')).toHaveCount(0)
  await page.getByRole('button',{name:'账号设置',exact:true}).click()
  await expect(page).toHaveURL(/#profile\?section=settings$/)
  await expect(page.getByLabel('原密码',{exact:true})).toBeVisible()
  await expect(page.getByLabel('主题',{exact:true})).toHaveCount(0)
  await page.reload()
  await expect(page.getByRole('heading',{name:'账号设置',exact:true})).toBeVisible()
  await page.goBack()
  await expect(page.getByRole('heading',{name:'个人中心',exact:true})).toBeVisible()
})

test('移动端 · 偏好与AI二级页可直达且不溢出', async ({page}) => {
  await page.setViewportSize({width:390,height:844})
  for (const section of ['preferences','ai']) {
    await page.goto('/#profile?section=' + section)
    await expect(page.getByRole('heading',{name:section === 'ai' ? 'API Key 配置' : '学习偏好',exact:true})).toBeVisible()
    await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
    await page.getByRole('button',{name:'返回账号设置'}).click()
    await expect(page).toHaveURL(/section=settings$/)
  }
})

test('学习偏好提交全部字段并从服务端恢复', async ({page}) => {
  let saved = {theme:'LIGHT',fontSize:'NORMAL',avatar:'INITIAL',focusGoal:25,reviewGoal:3,reminders:true}
  await page.route('**/api/v1/settings', async route => {
    if (route.request().method() === 'PUT') saved = route.request().postDataJSON()
    await route.fulfill({json:{code:'OK',message:'',data:saved}})
  })
  await page.goto('/#profile?section=preferences')
  await page.getByLabel('主题',{exact:true}).selectOption('DARK')
  await page.getByLabel('字号',{exact:true}).selectOption('LARGE')
  await page.getByLabel('每日自习目标（分钟）').fill('45')
  await page.getByLabel('每日复习目标（项）').fill('8')
  await page.getByLabel('首页显示到期复习建议').uncheck()
  await page.getByRole('button',{name:'保存偏好'}).click()
  await expect(page.getByRole('status')).toContainText('学习偏好已保存')
  expect(saved).toMatchObject({theme:'DARK',fontSize:'LARGE',focusGoal:45,reviewGoal:8,reminders:false})
  await page.reload()
  await expect(page.getByLabel('主题',{exact:true})).toHaveValue('DARK')
  await expect(page.getByLabel('字号',{exact:true})).toHaveValue('LARGE')
  await expect(page.getByLabel('每日自习目标（分钟）')).toHaveValue('45')
  await expect(page.locator('html')).toHaveAttribute('data-theme','dark')
})

test('普通改密携带旧密码且失败保留表单，注销其他会话当前页面继续使用', async ({page}) => {
  await page.route('**/api/v1/auth/password', async route => {
    expect(route.request().postDataJSON()).toEqual({oldPassword:'wrong-old',newPassword:'NewPassword123!',confirmPassword:'NewPassword123!'})
    await route.fulfill({status:400,json:{code:'VALIDATION_ERROR',message:'原密码错误',data:null}})
  })
  let revoked = false
  await page.route('**/api/v1/settings/sessions', async route => {
    expect(route.request().method()).toBe('DELETE')
    expect(route.request().postData()).toBeNull()
    revoked = true
    await route.fulfill({json:{code:'OK',message:'',data:null}})
  })
  await page.goto('/#profile?section=settings')
  await page.getByLabel('原密码',{exact:true}).fill('wrong-old')
  await page.getByLabel('新密码',{exact:true}).fill('NewPassword123!')
  await page.getByLabel('确认新密码',{exact:true}).fill('NewPassword123!')
  await page.getByRole('button',{name:'修改密码',exact:true}).click()
  await expect(page.getByRole('alert')).toContainText('原密码错误')
  await expect(page.getByLabel('原密码',{exact:true})).toHaveValue('wrong-old')
  page.once('dialog', dialog => dialog.accept())
  await page.getByRole('button',{name:'注销其他会话'}).click()
  await expect(page.getByRole('status')).toHaveText('其他会话已注销')
  expect(revoked).toBe(true)
  await expect(page.getByRole('heading',{name:'账号设置',exact:true})).toBeVisible()
})
