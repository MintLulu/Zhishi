import { expect, test, type Page } from '@playwright/test'

const classId = 'f3-class'
const legacyStorage = 'zhishi.recite.f3-web-test-user'
const storage = legacyStorage + '.' + classId
const point = {id:'f3-point', pointText:'缓存复用', positionNo:1, origin:'MANUAL'}
const record = {
  classId, materialId:'f3-material', versionId:'f3-version', title:'F3 测试材料', version:1,
  revision:2, updated:'2026-12-01T00:00:00Z', content:'缓存减少重复读取。',
}
type FixtureRecord = typeof record & {
  id:string; mode:'CHALLENGE'|'HINT'; stage:'DRAFT'|'SUPPLEMENT'|'ASSESS'|'COMPLETE';
  flow?:'F3_V02'; body:string; supplementBody?:string;
}

async function openRecitation(page: Page, item: FixtureRecord, options: {
  draftStorage?:string; holdDetail?:Promise<void>; onDetail?:()=>void;
  openByRecord?:boolean; omitFromHistory?:boolean;
} = {}) {
  const mutations: string[] = []
  await page.addInitScript(({item, draftStorage}) => {
    sessionStorage.setItem('zhishi.student.access', 'synthetic-web-test-token')
    if (draftStorage) {
      const {id, materialId, versionId, mode, title, version} = item
      localStorage.setItem(draftStorage, id)
      localStorage.setItem(draftStorage+'.draft.'+id, JSON.stringify({
        id, materialId, versionId, mode, title, version, text:'旧网页本地草稿', revision:1,
      }))
    }
  }, {item, draftStorage:options.draftStorage})
  await page.route('**/api/v1/**', async route => {
    const url = new URL(route.request().url())
    const path = url.pathname.slice('/api/v1'.length)
    const method = route.request().method()
    if (method !== 'GET' && (path.startsWith('/recitations') || path.startsWith('/ai/recitations'))) {
      mutations.push(method+' '+path)
    }
    let data: unknown = {}
    if (path === '/users/me') {
      data = {id:'f3-web-test-user', account:'f3-web-test', displayName:'测试学生', role:'STUDENT', status:'ACTIVE'}
    } else if (path === '/classes/mine') {
      data = [{class:{id:classId, name:'测试班'}}, {class:{id:'other-class', name:'另一个班'}}]
    } else if (path === '/ai') {
      data = {enabled:true}
    } else if (path === '/materials') {
      data = {items:[], total:0, page:1, size:100}
    } else if (path === '/recitations') {
      data = !options.omitFromHistory && (!url.searchParams.has('classId') || item.classId === url.searchParams.get('classId')) ? [item] : []
    } else if (path === '/recitations/'+item.id) {
      if (method === 'GET') {
        options.onDetail?.()
        await options.holdDetail
      }
      const {classId: unusedClassId, ...detail} = item
      data = detail
    } else if (path === '/material-versions/'+item.versionId) {
      data = {classId:item.classId}
    } else if (path === '/material-versions/'+item.versionId+'/knowledge-points') {
      data = {items:[point]}
    } else if (path === '/recitations/'+item.id+'/assessments') {
      data = {revision:item.revision,items:[{knowledgePointId:point.id,result:'MASTERED'}]}
    } else if (path.endsWith('/share-targets') || path.endsWith('/follow-up')) {
      data = []
    } else if (path.endsWith('/preassessment')) {
      data = {available:false,revision:item.revision,items:[]}
    } else if (path.endsWith('/challenge-keywords')) {
      data = {terms:[]}
    }
    await route.fulfill({json:{code:'OK',message:'',data}})
  })
  await page.goto(options.openByRecord === false ? '/#recite' : '/#recite?record='+item.id)
  return mutations
}

test('F3 草稿复核期间不自动保存，旧本地文本保留且可显式重载补充', async ({page}) => {
  let releaseDetail!: () => void
  let detailStarted!: () => void
  const holdDetail = new Promise<void>(resolve => releaseDetail = resolve)
  const detailRequested = new Promise<void>(resolve => detailStarted = resolve)
  const item: FixtureRecord = {...record, id:'f3-supplement', flow:'F3_V02', stage:'SUPPLEMENT',
    mode:'CHALLENGE', body:'首轮原文', supplementBody:'第二段原文'}
  const mutations = await openRecitation(page, item, {draftStorage:legacyStorage, holdDetail, onDetail:detailStarted})
  try {
    await detailRequested
    await expect(page.getByText('正在确认服务端草稿…')).toBeVisible()
    await page.evaluate(() => window.dispatchEvent(new Event('online')))
    await expect(page.getByLabel('我的复述')).toHaveCount(0, {timeout:1800})
    await expect(page.getByRole('button',{name:'保存草稿'})).toHaveCount(0)
    expect(mutations).toEqual([])
  } finally {
    releaseDetail()
  }
  await expect(page.getByText('旧网页本地草稿',{exact:true})).toBeVisible({timeout:2500})
  expect(await page.evaluate(key => localStorage.getItem(key), legacyStorage+'.draft.'+item.id)).toBeNull()
  expect(await page.evaluate(key => localStorage.getItem(key), storage+'.draft.'+item.id)).toContain('旧网页本地草稿')
  page.once('dialog',dialog=>dialog.accept())
  await page.getByRole('button',{name:'重新加载服务器草稿'}).click()
  await expect(page.getByLabel('补充复述')).toHaveValue('第二段原文')
  await expect(page.getByRole('button',{name:'删除记录'})).toHaveCount(0)
  await page.getByRole('button',{name:'返回材料'}).click()
  await expect(page.getByRole('heading',{name:'复述记录'})).toBeVisible()
  expect(mutations).toEqual([])
})

test('已有新版提示复述在 Vue 可继续自评', async ({page}) => {
  const mutations = await openRecitation(page, {...record, id:'f3-assess', flow:'F3_V02', stage:'ASSESS',
    mode:'HINT', body:'提示稿'})
  await expect(page.getByRole('heading',{name:'知识点自评'})).toBeVisible({timeout:2500})
  await expect(page.getByRole('group',{name:point.pointText})).toBeVisible()
  await expect(page.getByRole('button',{name:'提交自评'})).toHaveCount(0)
  await expect(page.getByRole('button',{name:'删除记录'})).toHaveCount(0)
  await expect(page.getByRole('button',{name:'获取 AI 建议'})).toHaveCount(0)
  expect(mutations.filter(method=>!method.endsWith('/preassessment'))).toEqual([])
})

test('F3 已完成挑战在 Web 分开显示独立复述和补充', async ({page}) => {
  await openRecitation(page, {...record, id:'f3-complete', flow:'F3_V02', stage:'COMPLETE',
    mode:'CHALLENGE', body:'独立段实际内容', supplementBody:'补充段实际内容'})
  await page.getByText('查看本次复述和材料快照',{exact:true}).click()
  await expect(page.getByRole('heading',{name:'独立复述',exact:true})).toBeVisible({timeout:2500})
  await expect(page.getByText('独立段实际内容',{exact:true})).toBeVisible()
  await expect(page.getByRole('heading',{name:'看词后的补充',exact:true})).toBeVisible()
  await expect(page.getByText('补充段实际内容',{exact:true})).toBeVisible()
  await expect(page.getByRole('button',{name:'导出复述'})).toBeEnabled()
  await expect(page.getByRole('link',{name:'发布学习成果'})).toHaveCount(0)
  await expect(page.getByRole('button',{name:'删除记录'})).toHaveCount(0)
})

test('提示记录只有一段，旧挑战标为历史复述', async ({page}) => {
  const hint: FixtureRecord = {...record, id:'f3-hint', flow:'F3_V02', stage:'COMPLETE',
    mode:'HINT', body:'提示段实际内容'}
  const legacy: FixtureRecord = {...record, id:'legacy-challenge', stage:'COMPLETE',
    mode:'CHALLENGE', body:'旧挑战实际内容'}
  for (const item of [hint, legacy]) {
    await openRecitation(page, item)
    await page.getByText('查看本次复述和材料快照',{exact:true}).click()
    await expect(page.getByText(item.body,{exact:true})).toBeVisible()
    await expect(page.getByRole('heading',{name:'看词后的补充',exact:true})).toHaveCount(0)
    if (item.flow) {
      await expect(page.getByRole('heading',{name:'提示复述',exact:true})).toBeVisible({timeout:2500})
    } else {
      await expect(page.getByRole('heading',{name:'历史复述',exact:true})).toBeVisible({timeout:2500})
      await expect(page.getByRole('button',{name:'删除记录'})).toBeVisible()
    }
  }
})

test('旧草稿经材料班级确认后迁移，并能通过既有接口保存', async ({page}) => {
  const item: FixtureRecord = {...record, id:'legacy-draft', revision:1, stage:'DRAFT',
    mode:'HINT', body:'服务端旧稿'}
  const mutations = await openRecitation(page, item, {draftStorage:legacyStorage, openByRecord:false, omitFromHistory:true})
  const editor = page.getByLabel('我的复述')
  await expect(editor).toHaveValue('旧网页本地草稿')
  const keys = await page.evaluate(({legacyStorage, storage, id}) => ({
    oldDraft:localStorage.getItem(legacyStorage+'.draft.'+id),
    current:localStorage.getItem(storage),
    newDraft:localStorage.getItem(storage+'.draft.'+id),
  }), {legacyStorage, storage, id:item.id})
  expect(keys.oldDraft).toBeNull()
  expect(keys.current).toBe(item.id)
  expect(JSON.parse(keys.newDraft ?? 'null')).toMatchObject({id:item.id, text:'旧网页本地草稿', revision:1})
  expect(mutations).toEqual([])
  await editor.fill('新版旧流程草稿')
  await page.getByRole('button',{name:'保存草稿'}).click()
  await expect.poll(() => mutations).toContain('PATCH /recitations/legacy-draft')
})

test('别班旧草稿保留原数据，当前班级不恢复或同步', async ({page}) => {
  const item: FixtureRecord = {...record, id:'another-class-draft', classId:'other-class',
    revision:1, stage:'DRAFT', mode:'HINT', body:'另一个班的服务端草稿'}
  const mutations = await openRecitation(page, item, {draftStorage:legacyStorage, openByRecord:false})
  await expect(page.getByRole('heading',{name:'复述记录'})).toBeVisible()
  await expect(page.getByLabel('我的复述')).toHaveCount(0)
  await page.evaluate(() => window.dispatchEvent(new Event('online')))
  expect(await page.evaluate(key => localStorage.getItem(key), legacyStorage)).toBe(item.id)
  expect(await page.evaluate(key => localStorage.getItem(key), legacyStorage+'.draft.'+item.id)).toContain('旧网页本地草稿')
  expect(await page.evaluate(key => localStorage.getItem(key), storage+'.draft.'+item.id)).toBeNull()
  expect(mutations).toEqual([])
})

test('失去原材料权限后按最新授权导出自己的两段及等级', async ({page}) => {
  const item:FixtureRecord={...record,id:'export-owned',stage:'COMPLETE',flow:'F3_V02',mode:'CHALLENGE',body:'首轮内容',supplementBody:'补充内容'}
  await openRecitation(page,item)
  const authorizedSnapshot = {...item,stage:'COMPLETE',materialAccessible:false,content:undefined,points:undefined,
    assessmentItems:[{knowledgePointId:'retired-point',result:'UNSURE'}],aiResult:null}
  await page.route('**/recitations/export-owned/export',route=>route.fulfill({json:{code:'OK',data:authorizedSnapshot}}))
  const download=page.waitForEvent('download')
  await page.getByRole('button',{name:'导出复述'}).click()
  const file=await download
  const stream=await file.createReadStream()
  const chunks:Buffer[]=[]
  for await (const chunk of stream!) chunks.push(Buffer.from(chunk))
  const text=Buffer.concat(chunks).toString('utf8')
  expect(text).toContain('首轮内容')
  expect(text).toContain('补充内容')
  expect(text).toContain('知识点 1：存疑')
  expect(text).not.toContain(point.pointText)
  expect(text).not.toContain(record.content)
})

test('历史评语只定位指定段首次匹配，旧引用失效仍保留评语', async ({page}) => {
  const suggestion={knowledgePointId:point.id,result:'UNSURE',source:'SUPPLEMENT',reason:'看词后才补出',quote:'缓存'}
  const item={...record,id:'history-evidence',mode:'CHALLENGE' as const,stage:'COMPLETE' as const,flow:'F3_V02' as const,
    body:'缓存',supplementBody:'先说缓存，再说缓存。',aiResult:{
      preassessment:{usedSource:{source:'CLASS',classId,className:'算法一班'},items:[suggestion,
        {...suggestion,knowledgePointId:'old',source:'INDEPENDENT',quote:'不存在',reason:'旧评语仍可回看'}]},
      chats:[{question:'为什么？',message:'这是旧讨论。'}]}}
  await openRecitation(page,item,{openByRecord:true})
  await page.getByText('查看 AI 建议和讨论记录').click()
  await expect(page.getByText('本次预评使用：班级 · 算法一班')).toBeVisible()
  await expect(page.getByText('来源未记录',{exact:true})).toBeVisible()
  await expect(page.getByText('旧评语仍可回看',{exact:false})).toBeVisible()
  const links=page.getByRole('button',{name:'定位原句'})
  await expect(links).toHaveCount(1)
  await links.press('Enter')
  const mark=page.locator('mark.evidence-match')
  await expect(mark).toBeFocused()
  await expect(mark.locator('..')).toHaveText('先说缓存，再说缓存。')
  expect(await mark.evaluate(el=>el.previousSibling?.textContent)).toBe('先说')
})
