import { expect, type APIRequestContext, type Locator, type Page } from '@playwright/test'
import { calendarDateIso } from '../../packages/web-api/analytics'

type TokenPair = { accessToken: string }
type Class = { id: string; name: string }
type Membership = { class: Class }
type Scope = { classId: string; headers: Record<string, string> }

function fixture(name: string): string {
  const value = process.env[name]
  if (!value) throw new Error('请配置 Playwright 测试环境变量 ' + name)
  return value
}
export async function api<T = unknown>(request: APIRequestContext, path: string, method = 'GET', data?: object, headers?: Record<string,string>): Promise<T> {
  const response = await request.fetch('/api/v1' + path, { method, data, headers })
  expect(response.ok(), path + ' HTTP ' + response.status()).toBe(true)
  const result = await response.json()
  expect(result.code).toBe('OK')
  return result.data
}
export async function joinClass(page: Page) {
  await page.getByLabel('班级码', {exact: true}).fill(fixture('TEST_CLASS_JOIN_CODE'))
  const response = page.waitForResponse(result => result.url().endsWith('/api/v1/classes/join') && result.request().method() === 'POST')
  await page.getByRole('button', {name: '加入班级', exact: true}).click()
  const joined = await response
  expect(joined.ok()).toBe(true)
  const {data} = (await joined.json()) as {data: Membership}
  await expect(page.getByRole('navigation', {name: '学习导航'})).toBeVisible()
  return data.class
}
/** 学生 Web 注册后不自动登录：先断言回登录页提示，再用同一密码登录。 */
export async function registerAndLogin(page: Page, account: string, password: string, nickname = '验收学习者') {
  await page.getByRole('button', {name: '没有账号，去注册'}).click()
  await page.getByLabel('昵称').fill(nickname)
  await page.getByLabel('账号', {exact: true}).fill(account)
  await page.getByLabel('密码', {exact: true}).fill(password)
  await page.getByLabel('确认密码', {exact: true}).fill(password)
  await page.getByRole('button', {name: '注册', exact: true}).click()
  await expect(page.getByText('注册成功，请登录')).toBeVisible()
  await page.getByLabel('密码', {exact: true}).fill(password)
  await page.getByRole('button', {name: '登录', exact: true}).click()
}
export async function openLibraryMaterialImport(page: Page, courseTitle: string, chapterTitle: string) {
  await page.getByRole('link', {name:'知识库', exact:true}).click()
  await page.getByRole('button', {name:'新建课程'}).click()
  await page.getByLabel('标题', {exact:true}).fill(courseTitle)
  await page.getByRole('button', {name:'保存', exact:true}).click()
  await page.getByRole('button', {name:'新建章节'}).click()
  await page.getByLabel('标题', {exact:true}).fill(chapterTitle)
  await page.getByRole('button', {name:'保存', exact:true}).click()
  await page.getByRole('button', {name:'导入材料', exact:true}).click()
  return page.getByRole('dialog', {name:'导入材料'})
}
function bearer(token: string) { return { Authorization: 'Bearer ' + token } }
function scoped(token: string, classId: string): Scope {
  return { classId, headers: {...bearer(token), 'X-Class-Id': classId} }
}
export async function registerStudent(request: APIRequestContext, account: string, password: string, displayName: string) {
  await api(request, '/auth/register', 'POST', {account, displayName, password})
  const tokens = await api<TokenPair>(request, '/auth/login', 'POST', {account, password})
  const membership = await api<Membership>(request, '/classes/join', 'POST', {joinCode: fixture('TEST_CLASS_JOIN_CODE')}, bearer(tokens.accessToken))
  return scoped(tokens.accessToken, membership.class.id)
}
export async function studentHeaders(request: APIRequestContext, account: string, password: string) {
  const tokens = await api<TokenPair>(request, '/auth/login', 'POST', {account, password})
  const memberships = await api<Membership[]>(request, '/classes/mine', 'GET', undefined, bearer(tokens.accessToken))
  return scoped(tokens.accessToken, memberships[0].class.id)
}
export async function adminHeaders(request: APIRequestContext) {
  const tokens = await api<TokenPair>(request, '/auth/login', 'POST', {account: fixture('TEST_ADMIN_ACCOUNT'), password: fixture('TEST_ADMIN_PASSWORD')})
  const classes = await api<Class[]>(request, '/admin/classes', 'GET', undefined, bearer(tokens.accessToken))
  return scoped(tokens.accessToken, classes[0].id)
}
export async function adminLogin(page: Page, classId?: string) {
  await page.goto(process.env.TEST_ADMIN_WEB_URL || 'http://127.0.0.1:5174/admin/')
  await page.getByLabel('账号',{exact:true}).fill(fixture('TEST_ADMIN_ACCOUNT'))
  await page.getByLabel('密码',{exact:true}).fill(fixture('TEST_ADMIN_PASSWORD'))
  await page.getByRole('button',{name:'登录',exact:true}).click()
  // 超管登录后落在平台全局视图（默认班级管理），进班改为写入会话存储后刷新
  await expect(page.getByRole('heading',{name:'班级管理'}).first()).toBeVisible()
  if (classId) await adminEnterClass(page, classId)
  else await adminEnterFirstClass(page)
}

/** 管理员进入指定班级（产品动线为 班级设置→详情；测试直写会话存储后刷新，等价且更稳） */
export async function adminEnterClass(page: Page, classId: string) {
  await page.evaluate(id => sessionStorage.setItem('zhishi.admin.class', id), classId)
  await page.reload()
  await expect(page.getByRole('heading',{name:'数据概览'})).toBeVisible()
}

/** 管理员进入第一个班级（复刻旧自动进班语义：取 /admin/classes 列表首项） */
async function adminEnterFirstClass(page: Page) {
  await page.evaluate(() => {
    return (async () => {
      const token = sessionStorage.getItem('zhishi.admin.access') || ''
      const res = await fetch('/api/v1/admin/classes', {headers:{Authorization:'Bearer '+token}})
      const body = await res.json()
      const first = (body?.data ?? [])[0]?.id
      if (first) sessionStorage.setItem('zhishi.admin.class', first)
    })()
  })
  await page.reload()
  await expect(page.getByRole('heading',{name:'数据概览'})).toBeVisible()
}

/** 管理员退出班级回全局视图（走「返回平台管理」按钮，与产品动线一致） */
export async function adminExitClass(page: Page) {
  await page.getByRole('button',{name:'返回平台管理'}).click()
  await expect(page.getByRole('heading',{name:'班级管理'}).first()).toBeVisible()
}
export function createMaterial(request: APIRequestContext, scope: Scope, options: {title: string; course: string; points?: string[]; teacher?: boolean}) {  return api<{id:string; currentVersionId:string}>(request, '/materials', 'POST', {
    classId: scope.classId, sourceType: options.teacher ? 'TEACHER_CLASS' : 'STUDENT_PERSONAL',
    visibility: options.teacher ? 'CLASS' : 'OWNER_AND_TEACHERS', title: options.title,
    course: options.course, content:'班级验收材料正文', parseMode:'MANUAL', points: options.points || ['知识点定义'],
  }, scope.headers)
}
export async function completeRecitation(request: APIRequestContext, headers: Scope['headers'], versionId: string, body: string) {
  const {id} = await api<{id:string}>(request, '/recitations', 'POST', {versionId, mode:'HINT', body}, headers)
  const {items: points} = await api<{items:{id:string}[]}>(request, '/material-versions/'+versionId+'/knowledge-points', 'GET', undefined, headers)
  await api(request, '/recitations/'+id+'/assessments', 'PUT', {items:points.map(point=>({knowledgePointId:point.id,result:'MASTERED'}))}, headers)
  await api(request, '/recitations/'+id+'/complete', 'POST', undefined, headers)
  return id
}

/** 展开复习中心按材料折叠的分组（只有一个分组时界面会自动展开）。 */
export async function expandReviewGroups(page: Page) {
  const groups = page.locator('details.review-group')
  for (let index = 0; index < await groups.count(); index++) {
    const group = groups.nth(index)
    if (!await group.evaluate(element => (element as HTMLDetailsElement).open))
      await group.locator('summary').first().click()
  }
}

/** 打开复习任务行的「更多」菜单，供随后点击查看历史、卡壳档案等次级操作。 */
export async function openReviewActions(row: Locator) {
  const more = row.locator('details.row-more')
  if (!await more.evaluate(element => (element as HTMLDetailsElement).open))
    await more.locator('summary').click()
}

/**
 * 应用日历口径的“今天”（yyyy-mm-dd）。
 * 前端与后端统一使用 APP_CALENDAR_ZONE（Asia/Shanghai）判定复习是否到期，
 * 这里必须复用同一口径，否则在 UTC 机器上（CI 16:00-24:00 UTC）会比应用少一天。
 */
export function todayIso() {
  return calendarDateIso()
}

/** 应用日历口径的今天 + days 天。 */
export function dayOffsetIso(days: number) {
  return calendarDateIso(new Date(Date.now() + days * 86400000))
}

/** 打开学生端页面入口：桌面端直接点侧边导航；手机端被收起的入口经首页“更多学习功能”进入。 */
export async function openStudentPage(page: Page, href: string) {
  const nav = page.getByRole('navigation', { name: '学习导航' })
  await expect(nav).toBeVisible()
  const link = nav.locator('a[href="#' + href + '"]')
  if (await link.isVisible()) { await link.click(); return }
  const home = nav.locator('a[href="#home"]')
  if (await home.isVisible()) await home.click()
  const tool = page.locator('.mobile-tools a[href="#' + href + '"]')
  await expect(tool).toBeVisible()
  await tool.click()
}
