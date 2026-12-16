import { expect, test } from '@playwright/test'

test('首页入口、复习到期与圈子发布班级', async ({ page }) => {
  const user = { id: 'u1', account: 'demo', username: 'demo', displayName: '测试同学', name: '测试同学', role: 'STUDENT', status: 'ACTIVE' }
  const days = Array.from({ length: 7 }, (_, i) => ({ recitations: 1, day: '2026-12-' + String(4 + i).padStart(2, '0'), focusMs: 25 * 60000, reviews: 2 }))
  const plan = { today: '2026-12-10', tasks: [
    { id: 't1', title: '今天整理错题', notes: '', kind: 'TASK', priority: 'HIGH', due: '2026-12-10', done: false, completedAt: null, parentId: null, courseId: null, course: null, sourceKind: null, sourceId: null, sourcePost: null, revision: 1, recitationId: null, studyId: null },
    { id: 't2', title: '补交复述', notes: '', kind: 'TASK', priority: 'NORMAL', due: '2026-12-09', done: false, completedAt: null, parentId: null, courseId: null, course: null, sourceKind: null, sourceId: null, sourcePost: null, revision: 1, recitationId: null, studyId: null },
  ] }
  const reviews = [{ id: 'r1', title: '数据结构', version: 1, point: '栈与队列', pointIndex: 0, state: 'PENDING', due: '2026-12-10', dueNow: true, rating: 'UNSURE', classId: 'c1' }]
  const recitation = { id: 'rec1', title: '本周复述', version: 1, state: 'COMPLETE', updated: '2026-12-10T08:00:00Z', classId: 'c1' }

  await page.addInitScript(() => {
    sessionStorage.setItem('zhishi.student.access', 'test-token')
    sessionStorage.setItem('zhishi.student.refresh', 'test-refresh')
    sessionStorage.setItem('zhishi.student.class', 'c1')
  })
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname.replace('/api/v1', '')
    let data: unknown
    if (path === '/users/me') data = user
    else if (path === '/classes/mine') data = [{ membershipId: 'm1', class: { id: 'c1', name: '软件工程 1 班' }, memberRole: 'STUDENT', state: 'ACTIVE', joinedAt: '2026-09-01T00:00:00Z' }]
    else if (path === '/settings') data = { theme: 'SYSTEM', fontSize: 'NORMAL', avatar: 'INITIAL', focusGoal: 25, reviewGoal: 3, reminders: true }
    else if (path === '/overview') data = { today: '2026-12-10', mastered: 7, pending: 3, recitations: 12 }
    else if (path === '/overview/activity') data = { mastered: 7, pending: 3, days }
    else if (path === '/reviews') data = reviews
    else if (path === '/learning-plan') data = plan
    else if (path === '/materials') data = { items: [], page: 1, size: 20, total: 0 }
    else if (path === '/library/courses' || path === '/posts/courses' || path === '/studies' || path === '/posts' || path === '/notices') data = []
    else if (path === '/recitations') data = [recitation]
    else if (path === '/recitations/rec1/share-targets') data = [{ id: 'c1', name: '软件工程 1 班' }]
    else if (path === '/weak-points') data = { items: [], page: 1, size: 20, total: 0 }
    else if (path === '/circle/settings') data = { likesEnabled: true, commentsEnabled: true, reportsEnabled: true }
    else data = []
    await route.fulfill({ json: { code: 'OK', message: 'ok', data } })
  })

  await page.goto('/#home')
  await expect(page.getByRole('heading', { name: /测试同学/ })).toBeVisible()
  await expect(page.locator('a.hero-progress')).toHaveAttribute('href', '#report')
  await expect(page.getByRole('heading', { name: '学习工具' })).toHaveCount(0)
  await expect(page.locator('.home-tools')).toHaveCount(0)
  await expect(page.locator('.mobile-tools')).toBeHidden()
  await expect(page.getByText('今天截止').first()).toBeVisible()

  await page.locator('.main-nav a[href="#review"]').click()
  await expect(page.getByRole('heading', { name: '复习中心', exact: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: '学习计划到期' })).toBeVisible()
  await expect(page.locator('.plan-due a[href="#plan?task=t1"]')).toHaveCount(1)

  await page.locator('.main-nav a[href="#circle"]').click()
  await page.getByRole('button', { name: '发布成果' }).click()
  await page.getByLabel('关联有效记录').selectOption('RECITATION:rec1')
  await expect(page.getByText('发布班级 · 软件工程 1 班')).toBeVisible()
  await page.getByLabel('公开文案').fill('复述记录')
  const sent = page.waitForRequest(r => r.url().endsWith('/api/v1/posts') && r.method() === 'POST')
  await page.getByRole('button', { name: '确认发布' }).click()
  expect((await sent).postDataJSON()).toMatchObject({ classId: 'c1', recordId: 'rec1' })
})

test('本人可切换成果公开状态', async ({ page }) => {
  const user = { id: 'u1', account: 'demo', username: 'demo', displayName: '测试同学', name: '测试同学', role: 'STUDENT', status: 'ACTIVE' }
  const post = {
    id: 'p1', text: '我的成果', kind: 'STUDY', tags: [], images: [], state: 'VISIBLE', visibility: 'PUBLIC',
    author: '测试同学', mine: true, created: '2026-12-10T08:00:00Z', commentCount: 0, course: '软件工程',
    resultCard: '专注 25 分钟', likeCount: 0, liked: false, saved: false, comments: [],
  }
  let visibility = 'PUBLIC'

  await page.addInitScript(() => {
    sessionStorage.setItem('zhishi.student.access', 'test-token')
    sessionStorage.setItem('zhishi.student.refresh', 'test-refresh')
    sessionStorage.setItem('zhishi.student.class', 'c1')
  })
  await page.route('**/api/v1/**', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname.replace('/api/v1', '')
    let data: unknown = []
    if (path === '/users/me') data = user
    else if (path === '/classes/mine') data = [{ membershipId: 'm1', class: { id: 'c1', name: '软件工程 1 班' }, memberRole: 'STUDENT', state: 'ACTIVE', joinedAt: '2026-09-01T00:00:00Z' }]
    else if (path === '/settings') data = { theme: 'SYSTEM', fontSize: 'NORMAL', avatar: 'INITIAL', focusGoal: 25, reviewGoal: 3, reminders: true }
    else if (path === '/circle/settings') data = { likesEnabled: true, commentsEnabled: true, reportsEnabled: true }
    else if (path === '/notices') data = []
    else if (path === '/posts/p1/visibility' && request.method() === 'PUT') {
      visibility = (request.postDataJSON() as { visibility: string }).visibility
      data = { ...post, visibility }
    } else if (path === '/posts/p1') data = { ...post, visibility }
    else if (path === '/posts') data = [{ ...post, visibility }]
    await route.fulfill({ json: { code: 'OK', message: 'ok', data } })
  })
  page.on('dialog', dialog => dialog.accept())

  await page.goto('/#circle?post=p1')
  await expect(page.getByRole('button', { name: '设为非公开' })).toBeVisible()
  await page.getByRole('button', { name: '设为非公开' }).click()
  await expect(page.getByText('成果已设为非公开')).toBeVisible()
  expect(visibility).toBe('PRIVATE')
  await page.getByRole('button', { name: '0 条评论' }).click()
  await page.getByRole('button', { name: '设为公开', exact: true }).click()
  await expect(page.getByText('成果已公开')).toBeVisible()
  expect(visibility).toBe('PUBLIC')
})

test('本人可切换并删除自己的评论', async ({ page }) => {
  const user = { id: 'u1', account: 'demo', username: 'demo', displayName: '测试同学', name: '测试同学', role: 'STUDENT', status: 'ACTIVE' }
  const comment = {
    id: 'c1', text: '我的评论', author: '测试同学', state: 'VISIBLE', created: '2026-12-10T08:00:00Z',
    replyTo: null, replyAuthor: null, mine: true, visibility: 'PUBLIC',
  }
  let visibility = 'PUBLIC'
  let deleted = false
  const post = {
    id: 'p1', text: '我的成果', kind: 'STUDY', tags: [], images: [], state: 'VISIBLE', visibility: 'PUBLIC',
    author: '测试同学', mine: true, created: '2026-12-10T08:00:00Z', commentCount: 1, course: '软件工程',
    resultCard: '专注 25 分钟', likeCount: 0, liked: false, saved: false,
  }
  const detail = () => ({ ...post, commentCount: deleted ? 0 : 1, comments: deleted ? [] : [{ ...comment, visibility }] })

  await page.addInitScript(() => {
    sessionStorage.setItem('zhishi.student.access', 'test-token')
    sessionStorage.setItem('zhishi.student.refresh', 'test-refresh')
    sessionStorage.setItem('zhishi.student.class', 'c1')
  })
  await page.route('**/api/v1/**', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname.replace('/api/v1', '')
    let data: unknown = []
    if (path === '/users/me') data = user
    else if (path === '/classes/mine') data = [{ membershipId: 'm1', class: { id: 'c1', name: '软件工程 1 班' }, memberRole: 'STUDENT', state: 'ACTIVE', joinedAt: '2026-09-01T00:00:00Z' }]
    else if (path === '/settings') data = { theme: 'SYSTEM', fontSize: 'NORMAL', avatar: 'INITIAL', focusGoal: 25, reviewGoal: 3, reminders: true }
    else if (path === '/circle/settings') data = { likesEnabled: true, commentsEnabled: true, reportsEnabled: true, publishEnabled: true }
    else if (path === '/notices') data = []
    else if (path === '/comments/c1/visibility' && request.method() === 'PUT') {
      visibility = (request.postDataJSON() as { visibility: string }).visibility
      data = detail()
    } else if (path === '/comments/c1' && request.method() === 'DELETE') {
      deleted = true
      data = detail()
    } else if (path === '/posts/p1') data = detail()
    else if (path === '/posts') data = [post]
    await route.fulfill({ json: { code: 'OK', message: 'ok', data } })
  })
  page.on('dialog', dialog => dialog.accept())

  await page.goto('/#circle?post=p1')
  const commentRow = page.locator('.comment').filter({ hasText: '我的评论' })
  await expect(commentRow.getByRole('button', { name: '设为非公开' })).toBeVisible()
  await commentRow.getByRole('button', { name: '设为非公开' }).click()
  await expect(commentRow.getByRole('button', { name: '恢复公开' })).toBeVisible()
  expect(visibility).toBe('PRIVATE')
  await commentRow.getByRole('button', { name: '删除', exact: true }).click()
  await expect(page.getByText('还没有评论。')).toBeVisible()
  expect(deleted).toBe(true)
})

test('移动端举报反馈与失败重试', async ({ page }) => {
  const user = { id: 'u1', account: 'demo', username: 'demo', displayName: '测试同学', name: '测试同学', role: 'STUDENT', status: 'ACTIVE' }
  const post = {
    id: 'p1', text: '我的成果', kind: 'STUDY', tags: [], images: [], state: 'VISIBLE', visibility: 'PUBLIC',
    author: '测试同学', mine: false, created: '2026-12-10T08:00:00Z', commentCount: 0, course: '软件工程',
    resultCard: '专注 25 分钟', likeCount: 0, liked: false, saved: false, comments: [],
  }
  let attempts = 0

  await page.addInitScript(() => {
    sessionStorage.setItem('zhishi.student.access', 'test-token')
    sessionStorage.setItem('zhishi.student.refresh', 'test-refresh')
    sessionStorage.setItem('zhishi.student.class', 'c1')
  })
  await page.route('**/api/v1/**', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname.replace('/api/v1', '')
    let data: unknown = []
    if (path === '/users/me') data = user
    else if (path === '/classes/mine') data = [{ membershipId: 'm1', class: { id: 'c1', name: '软件工程 1 班' }, memberRole: 'STUDENT', state: 'ACTIVE', joinedAt: '2026-09-01T00:00:00Z' }]
    else if (path === '/settings') data = { theme: 'SYSTEM', fontSize: 'NORMAL', avatar: 'INITIAL', focusGoal: 25, reviewGoal: 3, reminders: true }
    else if (path === '/circle/settings') data = { likesEnabled: true, commentsEnabled: true, reportsEnabled: true }
    else if (path === '/notices') data = []
    else if (path === '/posts/p1/reports') {
      expect(request.postDataJSON().reason).toBe('请复核')
      if (++attempts === 1) return route.fulfill({ status: 503, json: { code: 'UNAVAILABLE', message: '服务不可用' } })
      data = { id: 'r1', state: 'OPEN' }
    } else if (path === '/posts/p1') data = post
    else if (path === '/posts') data = [post]
    await route.fulfill({ json: { code: 'OK', message: 'ok', data } })
  })
  await page.goto('/#circle?post=p1')
  await page.getByRole('button', { name: '举报成果' }).click()
  await page.getByLabel('举报原因').fill('请复核')
  const submit = page.getByRole('button', { name: '提交举报' })
  await submit.click()
  await expect(page.getByText(/举报提交未确认/)).toBeVisible()
  await expect(page.getByLabel('举报原因')).toHaveValue('请复核')
  await submit.click()
  await expect(page.getByText(/举报已提交/)).toBeVisible()
  await page.getByRole('button', { name: '知道了' }).click()
  await expect(page.getByRole('button', { name: '举报成果' })).toBeVisible()
})
