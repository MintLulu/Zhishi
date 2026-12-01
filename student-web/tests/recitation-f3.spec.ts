import { expect, test, type Page } from '@playwright/test'

const storage = 'zhishi.recite.f3-web-test-user'
const point = {id:'f3-point', pointText:'缓存复用', positionNo:1, origin:'MANUAL'}
const record = {
  materialId:'f3-material', versionId:'f3-version', title:'F3 测试材料', version:1,
  revision:2, updated:'2026-12-01T00:00:00Z', content:'缓存减少重复读取。',
}
type FixtureRecord = typeof record & {
  id:string; mode:'CHALLENGE'|'HINT'; stage:'DRAFT'|'SUPPLEMENT'|'ASSESS'|'COMPLETE';
  flow?:'F3_V02'; body:string; supplementBody?:string;
}

async function openRecitation(page: Page, item: FixtureRecord, options: {
  restoreDraft?:boolean; holdDetail?:Promise<void>; onDetail?:()=>void;
} = {}) {
  const mutations: string[] = []
  await page.addInitScript(({storage, item, restoreDraft}) => {
    sessionStorage.setItem('zhishi.student.access', 'synthetic-web-test-token')
    if (restoreDraft) {
      const {id, materialId, versionId, mode, title, version} = item
      localStorage.setItem(storage+'.draft.'+id, JSON.stringify({
        id, materialId, versionId, mode, title, version, text:'旧网页本地草稿', revision:1,
      }))
    }
  }, {storage, item, restoreDraft:options.restoreDraft})
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname.slice('/api/v1'.length)
    const method = route.request().method()
    if (method !== 'GET' && path.startsWith('/recitations')) mutations.push(method+' '+path)
    let data: unknown = {}
    if (path === '/users/me') {
      data = {id:'f3-web-test-user', account:'f3-web-test', displayName:'测试学生', role:'STUDENT', status:'ACTIVE'}
    } else if (path === '/classes/mine') {
      data = [{class:{id:'f3-class', name:'测试班'}}]
    } else if (path === '/materials') {
      data = {items:[], total:0, page:1, size:100}
    } else if (path === '/recitations') {
      data = [item]
    } else if (path === '/recitations/'+item.id) {
      if (method === 'GET') {
        options.onDetail?.()
        await options.holdDetail
      }
      data = item
    } else if (path === '/material-versions/'+item.versionId+'/knowledge-points') {
      data = {items:[point]}
    } else if (path === '/recitations/'+item.id+'/assessments') {
      data = {items:[{knowledgePointId:point.id,result:'MASTERED'}]}
    }
    await route.fulfill({json:{code:'OK',message:'',data}})
  })
  await page.goto('/#recite?record='+item.id)
  return mutations
}

test('F3 草稿恢复确认前不自动保存，补充阶段在 Flutter 继续', async ({page}) => {
  let releaseDetail!: () => void
  let detailStarted!: () => void
  const holdDetail = new Promise<void>(resolve => releaseDetail = resolve)
  const detailRequested = new Promise<void>(resolve => detailStarted = resolve)
  const item: FixtureRecord = {...record, id:'f3-supplement', flow:'F3_V02', stage:'SUPPLEMENT',
    mode:'CHALLENGE', body:'首轮原文', supplementBody:'第二段原文'}
  const mutations = await openRecitation(page, item, {restoreDraft:true, holdDetail, onDetail:detailStarted})
  try {
    await detailRequested
    await page.evaluate(() => window.dispatchEvent(new Event('online')))
    await expect(page.getByLabel('我的复述')).toHaveCount(0, {timeout:1800})
    await expect(page.getByRole('button',{name:'保存草稿'})).toHaveCount(0)
    expect(mutations).toEqual([])
  } finally {
    releaseDetail()
  }
  await expect(page.getByText(/在 Flutter 学生端继续/)).toBeVisible({timeout:2500})
  await expect(page.getByRole('button',{name:'删除记录'})).toHaveCount(0)
  await page.getByRole('button',{name:'返回材料'}).click()
  await expect(page.getByRole('heading',{name:'复述记录'})).toBeVisible()
  expect(mutations).toEqual([])
})

test('F3 待自评草稿只提示在 Flutter 继续', async ({page}) => {
  const mutations = await openRecitation(page, {...record, id:'f3-assess', flow:'F3_V02', stage:'ASSESS',
    mode:'HINT', body:'提示稿'})
  await expect(page.getByText(/在 Flutter 学生端继续/)).toBeVisible({timeout:2500})
  await expect(page.getByRole('button',{name:'提交自评'})).toHaveCount(0)
  await expect(page.getByRole('button',{name:'删除记录'})).toHaveCount(0)
  await expect(page.getByRole('button',{name:'获取 AI 建议'})).toHaveCount(0)
  expect(mutations).toEqual([])
})

test('F3 已完成挑战在 Web 分开显示独立复述和补充', async ({page}) => {
  await openRecitation(page, {...record, id:'f3-complete', flow:'F3_V02', stage:'COMPLETE',
    mode:'CHALLENGE', body:'独立段实际内容', supplementBody:'补充段实际内容'})
  await page.getByText('查看本次复述和材料快照',{exact:true}).click()
  await expect(page.getByRole('heading',{name:'独立复述',exact:true})).toBeVisible({timeout:2500})
  await expect(page.getByText('独立段实际内容',{exact:true})).toBeVisible()
  await expect(page.getByRole('heading',{name:'看词后的补充',exact:true})).toBeVisible()
  await expect(page.getByText('补充段实际内容',{exact:true})).toBeVisible()
  await expect(page.getByRole('button',{name:'导出复述'})).toHaveCount(0)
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

test('旧草稿仍能编辑并通过既有接口保存', async ({page}) => {
  const item: FixtureRecord = {...record, id:'legacy-draft', revision:1, stage:'DRAFT',
    mode:'HINT', body:'服务端旧稿'}
  const mutations = await openRecitation(page, item, {restoreDraft:true})
  const editor = page.getByLabel('我的复述')
  await expect(editor).toHaveValue('旧网页本地草稿')
  await editor.fill('新版旧流程草稿')
  await page.getByRole('button',{name:'保存草稿'}).click()
  await expect.poll(() => mutations).toContain('PATCH /recitations/legacy-draft')
})
