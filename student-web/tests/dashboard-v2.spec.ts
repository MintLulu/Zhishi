import { expect, test, type Page } from '@playwright/test'
import { adminLogin, adminHeaders, createMaterial, registerStudent } from './fixtures'

async function login(page:Page, username:string, password:string) {
  await page.goto('/#home')
  await page.getByLabel('账号',{exact:true}).fill(username)
  await page.getByLabel('密码',{exact:true}).fill(password)
  await page.getByRole('button',{name:'登录',exact:true}).click()
}
test('移动端 · 首页与报告统计可切换，个人中心保留摘要且主要页面无横向溢出', async ({page})=>{
  const username='dash_'+crypto.randomUUID().slice(0,8)
  const password='Dashboard-test-2026'
  await registerStudent(page.request,username,password,'看板验收')
  await login(page,username,password)
  await expect(page.getByRole('heading',{name:'学习活动'})).toBeVisible()
  const homeChart=page.getByRole('list',{name:'学习活动 · 自习'})
  await expect(homeChart.getByRole('listitem')).toHaveCount(7)
  await page.getByRole('button',{name:'复述',exact:true}).click()
  await expect(page.getByRole('list',{name:'学习活动 · 复述'}).getByRole('listitem')).toHaveCount(7)
  const navigation=page.getByRole('navigation',{name:'学习导航'})
  for(const name of ['知识复述','自习专注','复习中心','学习圈子','个人中心']) {
    await navigation.getByRole('link',{name,exact:true}).click()
    await expect(page.getByRole('heading',{name,exact:true})).toBeVisible()
    await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  }
  // 个人中心只保留摘要，详细统计经正式入口进入学习报告。
  await expect(page.locator('.metric-grid .quick-card')).toHaveCount(4)
  await expect(page.getByRole('heading',{name:'我的班级',exact:true})).toBeVisible()
  await expect(page.getByRole('heading',{name:'学习活动'})).toHaveCount(0)
  await navigation.getByRole('link',{name:'学习报告',exact:true}).click()
  await expect(page.getByRole('heading',{name:'学习报告',exact:true})).toBeVisible()
  await expect(page.getByRole('heading',{name:'学习活动'})).toBeVisible()
  await expect(page.getByRole('list',{name:'学习活动 · 自习'}).getByRole('listitem')).toHaveCount(7)
  await page.getByRole('button',{name:'复述',exact:true}).click()
  await expect(page.getByRole('list',{name:'学习活动 · 复述'}).getByRole('listitem')).toHaveCount(7)
  await page.getByLabel('统计周期').selectOption('30')
  await expect(page.getByRole('list',{name:'学习活动 · 复述'}).getByRole('listitem')).toHaveCount(30)
  await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
})
test('管理端 · 工作台统计周期、公开活动和课程分类联动', async ({page})=>{
  const admin=await adminHeaders(page.request)
  await createMaterial(page.request,admin,{title:'数据结构 · 栈与队列',course:'数据结构',teacher:true})
  await createMaterial(page.request,admin,{title:'软件工程 · 需求分析',course:'软件工程',teacher:true})
  await adminLogin(page)
  await expect(page.getByRole('heading',{name:'班级公开活动'})).toBeVisible()
  await expect(page.getByRole('list',{name:'班级公开活动 · 成果'}).getByRole('listitem')).toHaveCount(7)
  await page.getByLabel('统计区间').selectOption('14')
  await expect(page.getByRole('list',{name:'班级公开活动 · 成果'}).getByRole('listitem')).toHaveCount(14)
  await page.getByRole('button',{name:'评论',exact:true}).click()
  await expect(page.getByRole('list',{name:'班级公开活动 · 评论'}).getByRole('listitem')).toHaveCount(14)
  await page.getByRole('button',{name:/^数据结构\s+\d+\s*份$/}).click()
  await expect(page.getByLabel('课程筛选')).toHaveValue('数据结构')
  await expect(page.getByRole('row').filter({hasText:'栈与队列'}).first()).toBeVisible()
  await expect(page.getByRole('row').filter({hasText:'需求分析'})).toHaveCount(0)
})
