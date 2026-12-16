import { expect, test, type Page } from '@playwright/test'

const path = '/recitations/assess-one'
const pointA = { id: 'ka', pointText: '缓存复用', positionNo: 1, origin: 'MANUAL' }
const pointB = { id: 'kb', pointText: '缓存失效', positionNo: 2, origin: 'MANUAL' }
const record = {
  id: 'assess-one', classId: 'class-one', materialId: 'material-one', versionId: 'version-one',
  title: '缓存材料', version: 1, mode: 'CHALLENGE', flow: 'F3_V02', stage: 'ASSESS',
  state: 'DRAFT', revision: 3, body: '缓存页面可以复用。', supplementBody: '失效时丢弃旧值。',
  updated: '2026-12-03T00:00:00Z',
}
type Saved = {knowledgePointId: string; result: string}
type Request = {method: string; path: string; body: any}
function gate() {
  let release!: () => void
  const promise = new Promise<void>(resolve => { release = resolve })
  return { release, promise }
}

async function setup(page: Page, options: { delayed?: Promise<void>; unavailable?: boolean; conflict?: boolean; delayedChat?: Promise<void>; loseCompleteReply?: boolean; classSource?: boolean; revoked?: boolean; reviewId?: string; prior?: any; commentsOnly?: boolean } = {}) {
  const writes: Request[] = []
  let revision = 3
  let items: Saved[] = []
  let complete = false
  let conflict = options.conflict
  await page.addInitScript(() => sessionStorage.setItem('zhishi.student.access', 'synthetic-assessment-test-token'))
  await page.route('**/api/v1/**', async route => {
    const name = new URL(route.request().url()).pathname.slice('/api/v1'.length)
    const method = route.request().method()
    const body = route.request().postDataJSON()
    if (method !== 'GET') writes.push({ method, path: name, body })
    let data: unknown = {}
    if (name === '/users/me') data = { id: 'student-one', account: 'fixture', displayName: '测试学员', role: 'STUDENT', status: 'ACTIVE' }
    else if (name === '/classes/mine') data = [{ class: {id: 'class-one', name: '测试班'} }]
    else if (name.endsWith('/ai-source')) data = {enabled:true, source:options.classSource ? 'CLASS' : 'PERSONAL',
      classId:options.classSource ? 'other-class' : undefined,
      options:[{enabled:true,source:'PERSONAL',provider:'DEEPSEEK'},
        ...(options.classSource ? [{enabled:true,source:'CLASS',classId:'other-class',className:'算法二班',provider:'DEEPSEEK',classConsent:'test-consent'}] : [])]}
    else if (name === '/materials') data = {items: [], total: 0}
    else if (name === '/material-versions/version-one') data = { classId: 'class-one' }
    else if (name.endsWith('/knowledge-points')) data = {items: [pointA, pointB]}
    else if (name === '/recitations') data = [record]
    else if (name === path) data = {...record, reviewId:options.reviewId, revision, assessmentItems:items, stage: complete ? 'COMPLETE' : 'ASSESS', state: complete ? 'COMPLETED' : 'DRAFT', aiResult: options.prior ? {preassessment: options.prior} : undefined}
    else if (name === path + '/assessments') {
      if (method === 'PUT') {
        if (conflict) {
          conflict = false
          revision++
          items = [{knowledgePointId:'kb', result:'UNSURE'}]
          await route.fulfill({status: 409, json:{code:'REVISION_CONFLICT', message:'复述已更新'}})
          return
        }
        items = body.items
        revision++
      }
      data = {items, revision}
    } else if (name === path + '/preassessment') {
      await options.delayed
      data = options.revoked ? {available:false,revision,refreshAiSource:true,message:'AI 来源已变更'} : options.unavailable ? {available: false, revision, message: 'AI 暂不可用'} : options.commentsOnly ? {available:true,revision,usedSource:{source:'PERSONAL'},items:[],comments:[{knowledgePointId:'ka',reason:'请举一个缓存命中的例子'}]} : {
        available: true, revision, usedSource: {source:'PERSONAL'}, items: [
          {knowledgePointId:'ka', result:'MASTERED', source:'INDEPENDENT', reason:'首轮有原文', quote:'缓存页面'},
          {knowledgePointId:'kb', result:'UNSURE', source:'SUPPLEMENT', reason:'补充提到了失效', quote:'失效时'},
        ],
      }
    } else if (name === path + '/assessment-chat') {
      await options.delayedChat
      data = { available: true, revision, kind: 'CHANGE', message: '按要求改评', knowledgePointId: 'ka', result: 'MASTERED' }
    } else if (name === path + '/complete') {
      items = body.items
      complete = true
      revision++
      if (options.loseCompleteReply) {
        await route.fulfill({status:503, json:{code:'UNAVAILABLE', message:'临时离线'}})
        return
      }
      data = {...record, revision, stage:'COMPLETE', state:'COMPLETED'}
    }
    await route.fulfill({json:{code:'OK',message:'',data}})
  })
  await page.goto('/#recite?record=assess-one')
  return writes
}

function rating(page: Page, point: string, value: string) {
  return page.getByRole('group', {name: point, exact: true}).getByRole('button', {name: value, exact: true})
}

test('F3 Web 自评自动预评，保留手选，聊天单点可撤销，确认后才完成', async ({page}) => {
  const pre = gate()
  const writes = await setup(page, {delayed: pre.promise})
  try {
    await expect.poll(() => writes[0]).toEqual({method:'POST', path:path+'/preassessment', body:{revision:3,source:'PERSONAL'}})
    await expect(rating(page, '缓存复用','遗漏')).toBeVisible({timeout: 3500})
    await rating(page, '缓存复用','遗漏').click()
  } finally { pre.release() }
  await expect(page.getByText('首轮有原文', {exact: false})).toBeVisible()
  await expect(rating(page, '缓存复用','遗漏')).toHaveAttribute('aria-pressed', 'true')
  await expect(rating(page, '缓存失效','存疑')).toHaveAttribute('aria-pressed', 'true')
  await page.getByLabel('改评目标').selectOption('ka')
  await page.getByLabel('给 AI 的文字').fill('请把缓存复用改为掌握')
  await page.getByRole('button', {name:'发送改评'}).click()
  await expect(page.getByRole('button',{name:'采纳这项建议'})).toBeVisible()
  await expect(rating(page, '缓存复用','遗漏')).toHaveAttribute('aria-pressed','true')
  await page.getByRole('button',{name:'采纳这项建议'}).click()
  await expect(rating(page, '缓存复用','已掌握')).toHaveAttribute('aria-pressed','true')
  await expect(writes.find(request => request.path.endsWith('/assessment-chat'))?.body)
    .toMatchObject({revision:3, message:'请把缓存复用改为掌握', targetKnowledgePointId:'ka'})
  await page.getByRole('button', {name:'撤销改评'}).click()
  await expect(rating(page, '缓存复用','遗漏')).toHaveAttribute('aria-pressed', 'true')
  await page.getByRole('button', {name:'保存自评'}).click()
  await expect.poll(() => writes.filter(request => request.path.endsWith('/assessments')).length).toBe(1)
  expect(writes.some(request => request.path.endsWith('/complete'))).toBe(false)
  await page.getByRole('button', {name:'确认并完成'}).click()
  await expect.poll(() => writes.at(-1)).toEqual({method:'POST', path:path+'/complete', body:{revision:4,items:[{knowledgePointId:'ka',result:'MISSED'},{knowledgePointId:'kb',result:'UNSURE'}]}})
  await expect(page.getByText('已完成', {exact:true})).toBeVisible()
})

test('再次预评展示本轮证据，保留手选并提示已掌握也会复习', async ({page}) => {
  await setup(page, {reviewId:'review-one'})
  const action = page.getByRole('button', {name:'获取 AI 逐点评估'})
  await expect(page.getByText('首轮有原文')).toBeVisible()
  await action.click()
  await rating(page, '缓存复用', '存疑').click()

  await page.route('**' + path + '/preassessment', route => route.fulfill({
    json:{code:'OK', data:{available:true, revision:3, feedback:'第二轮整体反馈', items:[
      {knowledgePointId:'ka', result:'MISSED', source:'NOT_FOUND', quote:'', reason:'第二轮遗漏理由'}
    ]}}
  }))
  await action.click()
  await expect(page.getByText('第二轮整体反馈')).toBeVisible()
  await expect(page.getByText('第二轮遗漏理由')).toBeVisible()
  await expect(page.getByText('首轮有原文')).toHaveCount(0)
  await expect(page.getByText('补充提到了失效')).toHaveCount(0)
  await expect(rating(page, '缓存复用', '存疑')).toHaveAttribute('aria-pressed','true')
  await expect(page.getByText('已掌握的知识点也会安排后续巩固。')).toBeVisible()
  await expect(page.getByRole('checkbox', {name:'掌握后仍安排下一次复习'})).toHaveCount(0)
})

test('F3 Web 自评可绕过不可用 AI，冲突时保留选择并显式读回服务器状态', async ({page}) => {
  const writes = await setup(page, { unavailable: true, conflict: true })
  await expect(page.getByText('AI 暂不可用，可继续手选。')).toBeVisible({timeout: 3500})
  await rating(page, '缓存复用','遗漏').click()
  await expect(page.getByRole('button', {name:'确认并完成'})).toBeDisabled()
  await page.getByRole('button', {name:'保存自评'}).click()
  await expect(page.getByText(/自评已在其他设备更新/)).toBeVisible()
  await expect(rating(page, '缓存复用','遗漏')).toHaveAttribute('aria-pressed', 'true')
  await expect(page.getByRole('button', {name:'保存自评'})).toBeDisabled()
  await page.getByRole('button', {name:'重新加载自评'}).click()
  await expect(rating(page, '缓存失效','存疑')).toHaveAttribute('aria-pressed', 'true')
  await expect(rating(page, '缓存复用','遗漏')).toHaveAttribute('aria-pressed', 'true')
  await page.getByRole('button', {name:'确认并完成'}).click()
  await expect.poll(() => writes.at(-1)).toEqual({method:'POST', path:path+'/complete', body:{revision:4,items:[{knowledgePointId:'ka',result:'MISSED'},{knowledgePointId:'kb',result:'UNSURE'}]}})
})

test('F3 Web 自评忽略晚到的改评，完成响应丢失后读取权威结果', async ({page}) => {
  const chat = gate()
  const writes = await setup(page, {delayedChat: chat.promise, loseCompleteReply: true})
  await expect(page.getByText('首轮有原文')).toBeVisible()
  await rating(page, '缓存复用','遗漏').click()
  try {
    await page.getByLabel('改评目标').selectOption('ka')
    await page.getByLabel('给 AI 的文字').fill('请改为已掌握')
    await page.getByRole('button', {name:'发送改评'}).click()
    await expect.poll(() => writes.some(request => request.path.endsWith('/assessment-chat'))).toBe(true)
    await rating(page, '缓存复用','存疑').click()
    await rating(page, '缓存复用','遗漏').click()
  } finally { chat.release() }
  await expect(page.getByText('这项已有新选择，已保留当前选择。')).toBeVisible()
  await expect(rating(page, '缓存复用','遗漏')).toHaveAttribute('aria-pressed', 'true')
  await expect(page.getByRole('button', {name:'撤销改评'})).toHaveCount(0)
  await page.getByRole('button', {name:'确认并完成'}).click()
  await expect.poll(() => writes.filter(request => request.path.endsWith('/complete')).length).toBe(1)
  await expect(page.getByText('已完成', {exact:true})).toBeVisible()
})


test('跨班来源自动使用已同意来源；授权撤销后不向个人额度重试', async ({page}) => {
  const writes = await setup(page,{classSource:true,revoked:true})
  await expect(page.getByText(/AI 来源已变更/)).toBeVisible()
  await expect(page.getByLabel('本次 AI 来源')).toHaveValue('')
  await expect(page.getByRole('option',{name:'班级 · 算法二班 · DEEPSEEK'})).toHaveCount(1)
  await expect(page.getByLabel('本次 AI 来源')).toHaveValue('')
  expect(writes.map(r=>r.body)).toEqual([{revision:3,source:'CLASS',classId:'other-class',classConsent:'test-consent'}])
  await rating(page,'缓存复用','已掌握').click()
  await rating(page,'缓存失效','存疑').click()
  await expect(page.getByRole('button',{name:'确认并完成'})).toBeEnabled()
})

test('评语定位到补充原句，切换当前来源仍显示已用来源', async ({page}) => {
  await setup(page,{classSource:true})
  await expect(page.getByText('首轮有原文')).toBeVisible()
  await page.getByLabel('本次 AI 来源').selectOption('PERSONAL')
  await page.getByRole('button',{name:'获取 AI 逐点评估'}).click()
  await page.getByLabel('本次 AI 来源').selectOption('CLASS:other-class')
  await expect(page.getByText('本次预评使用：个人配置')).toBeVisible()
  await page.getByRole('group',{name:'缓存失效'}).getByRole('button',{name:'定位原句'}).press('Enter')
  const highlighted = page.locator('mark.evidence-match')
  await expect(highlighted).toHaveText('失效时')
  await expect(highlighted).toBeFocused()
  await page.getByRole('group',{name:'缓存复用'}).getByRole('button',{name:'定位原句'}).click()
  await expect(highlighted).toHaveCount(1)
  await expect(highlighted).toHaveText('缓存页面')
})

test('无可定位引文的文字反馈可读，由学生手动评级', async ({page}) => {
  await setup(page, {commentsOnly: true})
  const point=page.getByRole('group',{name:'缓存复用'})
  await expect(point.getByText('请举一个缓存命中的例子')).toBeVisible()
  await expect(point.getByRole('button',{name:'定位原句'})).toHaveCount(0)
  await expect(point.locator('button[aria-pressed="true"]')).toHaveCount(0)
})


test('已保存的逐点建议（含默认遗漏）在刷新后默认选中且不重复调用 AI', async ({page}) => {
  const writes = await setup(page, {prior: {
    usedSource: {source:'PERSONAL'},
    items: [
      {knowledgePointId:'ka', result:'MISSED', source:'NOT_FOUND', quote:'', reason:'复述中未涉及该知识点，默认记为遗漏。'},
      {knowledgePointId:'kb', result:'MASTERED', source:'SUPPLEMENT', quote:'失效时', reason:'补充讲清失效'},
    ],
  }})
  await expect(rating(page, '缓存复用','遗漏')).toHaveAttribute('aria-pressed', 'true')
  await expect(rating(page, '缓存失效','已掌握')).toHaveAttribute('aria-pressed', 'true')
  expect(writes.filter(row => row.path.endsWith('/preassessment'))).toHaveLength(0)
})
