import { expect, test, type Page } from '@playwright/test'

const classId = 'class-a'
const userId = 'mock-student'
const draft = {id:'ordinary',classId,materialId:'material',versionId:'version',title:'缓存专题',
  version:1,mode:'CHALLENGE',state:'DRAFT',stage:'DRAFT',body:'普通草稿',updated:'2026-12-03T00:00:00Z',revision:1,flow:'F3_V02'}
const material = {id:'material',classId,versionId:'version',title:draft.title,version:1,content:'缓存复用已有结果。',
  points:['缓存复用'],parseStatus:'READY',keywords:['缓存提示'],sourceType:'STUDENT_PERSONAL',ownerId:userId}
const review = {id:'review-a',classId,versionId:'version',state:'PENDING',point:'缓存复用'}

async function setup(page:Page,{ordinary=false,foreign=false,practice=false}={}) {
  const sends: Array<{path:string;data:Record<string,unknown>}> = []
  const reads:string[] = []
  let active={...draft,id:'created',body:''}
  let linked={...draft,id:'linked',reviewId:review.id,body:'复习任务草稿'}
  let staleWrite=false
  await page.addInitScript(({ordinary, draft, userId, classId})=>{
    sessionStorage.setItem('zhishi.student.access','synthetic-test')
    if (ordinary && !localStorage.getItem('fsm-fixture-seeded')) {
      const key='zhishi.recite.'+userId+'.'+classId
      localStorage.setItem(key,draft.id)
      localStorage.setItem(key+'.draft.'+draft.id,JSON.stringify({...draft,text:draft.body}))
      localStorage.setItem('fsm-fixture-seeded','true')
    }
  },{ordinary,draft,userId,classId})
  await page.route('**/api/v1/**',async route=>{
    const url = new URL(route.request().url())
    const path = url.pathname.slice('/api/v1'.length)
    const method=route.request().method()
    let data:unknown={}
    let status=200
    if (method!=='GET') sends.push({path,data:route.request().postDataJSON()})
    else reads.push(path)
    if(path==='/users/me') data={id:userId,displayName:'测试学生',role:'STUDENT',status:'ACTIVE'}
    else if(path==='/classes/mine') data=[{class:{id:classId,name:'本班'}},{class:{id:'class-b',name:'另一班'}}]
    else if(path==='/materials') data={items:[material],page:1,size:100,total:1}
    else if(path==='/reviews') data=[{...review,...(foreign?{classId:'class-b'}:{})}]
    else if(path==='/reviews/review-a/practice-draft') data=practice?{id:'linked'}:{}
    else if(path==='/recitations' && method==='GET') data=ordinary?[draft]:[]
    else if(path==='/recitations' && method==='POST'){
      const body=route.request().postDataJSON()
      active={...active,id:body.reviewId?'linked':'created',flow:body.flow,...(body.reviewId?{reviewId:body.reviewId}:{})}
      data=active
      status=201
    }
    else if(path==='/recitations/ordinary') data=draft
    else if(path==='/recitations/linked' && practice) {
      if (method==='PATCH') linked={...linked,...route.request().postDataJSON(),revision:linked.revision+1}
      data=linked
    }
    else if(path==='/recitations/'+active.id && method==='GET') data=active
    else if(path==='/recitations/'+active.id && method==='PATCH'){
      if(staleWrite){
        staleWrite=false
        active={...active,revision:active.revision+1,body:'另一端已保存'}
        await route.fulfill({status:409,json:{code:'REVISION_CONFLICT',message:'草稿已更新'}})
        return
      }
      active={...active,...route.request().postDataJSON(),revision:active.revision+1}
      data=active
    }
    else if(path==='/recitations/'+active.id+'/seal-first'){
      active={...active,body:route.request().postDataJSON().body,stage:'SUPPLEMENT',revision:active.revision+1}
      data=active
    }
    else if(path=== '/recitations/'+active.id+'/challenge-keywords') data={terms:['缓存提示']}
    else if(path.endsWith('/my-keywords')) data={terms:['缓存提示']}
    await route.fulfill({status,json:{code:'OK',data}})
  })
  return {sends,reads,conflict:()=>{staleWrite=true}}
}

test('材料挑战以 F3 创建，409 保留文本，封存后才揭词并恢复补充',async ({page})=>{
  const {sends,reads,conflict}=await setup(page)
  await page.goto('/#recite?material=material')
  await page.getByRole('button',{name:/挑战模式/}).click()
  await page.getByRole('button',{name:'开始复述'}).click()
  await expect.poll(()=>sends.find(row=>row.path==='/recitations')?.data.flow).toBe('F3_V02')
  expect(reads.filter(path=>path.endsWith('/challenge-keywords'))).toEqual([])
  const first=page.getByRole('textbox',{name:'独立复述'})
  await first.fill('我未保存的首轮')
  conflict()
  await page.getByRole('button',{name:'保存草稿'}).click()
  await expect(page.getByText('我未保存的首轮',{exact:true})).toBeVisible()
  page.once('dialog',dialog=>dialog.accept())
  await page.getByRole('button',{name:'重新加载服务器草稿'}).click()
  await expect(first).toHaveValue('另一端已保存')
  await page.getByRole('button',{name:'封存首轮并看词'}).click()
  await expect(page.getByText('缓存提示',{exact:true})).toBeVisible()
  await page.getByRole('textbox',{name:'补充复述'}).fill('看词后的记录')
  await page.getByRole('button',{name:'保存草稿'}).click()
  await expect.poll(()=>sends.some(row=>row.data.supplementBody==='看词后的记录' && !('body' in row.data))).toBe(true)
  await page.reload()
  await expect(page.getByRole('textbox',{name:'补充复述'})).toHaveValue('看词后的记录')
})

test('复习新建绑定本任务，普通草稿并存时不抢占',async ({page})=>{
  const {sends}=await setup(page,{ordinary:true})
  await page.goto('/#recite?review=review-a')
  await expect.poll(()=>sends.find(row=>row.path==='/recitations')?.data).toMatchObject(
    {reviewId:'review-a',versionId:'version',mode:'CHALLENGE',flow:'F3_V02'})
  await expect(page.getByRole('textbox',{name:'独立复述'})).toHaveValue('')
  expect(sends.filter(row=>row.path.endsWith('/complete'))).toEqual([])
})

test('关联复习草稿优先恢复，双班成员不能从当前班新建别班复习',async ({page,browser})=>{
  const {sends}=await setup(page,{ordinary:true,practice:true})
  await page.goto('/#recite?review=review-a')
  await expect(page.getByRole('textbox',{name:'独立复述'})).toHaveValue('复习任务草稿')
  expect(sends).toEqual([])
  const foreignPage=await browser.newPage()
  try {
    const scenario=await setup(foreignPage,{foreign:true})
    await foreignPage.goto('/#recite?review=review-a')
    await expect(foreignPage.getByText(/不属于当前班级/)).toBeVisible()
    expect(scenario.sends).toEqual([])
  } finally {await foreignPage.close()}
})

test('编辑复习草稿后普通材料仍读普通草稿，旧通用指针也不会误入复习',async ({page})=>{
  const {sends,reads}=await setup(page,{ordinary:true,practice:true})
  const key='zhishi.recite.'+userId+'.'+classId
  const editor=page.getByRole('textbox',{name:'独立复述'})
  await page.goto('/#recite?review=review-a')
  await editor.fill('任务自己的输入')
  await page.getByRole('button',{name:'保存草稿'}).click()
  await expect.poll(()=>sends.filter(row=>row.path==='/recitations/linked').length).toBe(1)
  await expect(page.getByText(/已同步/)).toBeVisible()
  expect(await page.evaluate(key=>localStorage.getItem(key),key)).toBe('ordinary')
  await page.goto('/#recite?material=material')
  await expect(editor).toHaveValue('普通草稿')
  await page.goto('/#recite?review=review-a')
  await expect(editor).toHaveValue('任务自己的输入')

  await page.goto('/#home')
  await expect(page.getByRole('textbox',{name:'独立复述'})).toHaveCount(0)
  await page.evaluate(key=>{
    localStorage.setItem(key,'linked')
    const cached=JSON.parse(localStorage.getItem(key+'.draft.linked')!)
    delete cached.reviewId
    localStorage.setItem(key+'.draft.linked',JSON.stringify(cached))
  },key)
  const priorReads=reads.filter(path=>path==='/recitations/linked').length
  await page.goto('/#recite?material=material')
  await page.reload()
  await expect(page.getByRole('button',{name:'开始复述'})).toBeVisible()
  await expect(editor).toHaveCount(0)
  expect(reads.filter(path=>path==='/recitations/linked').length).toBeGreaterThan(priorReads)
  expect(sends.some(row=>row.path.endsWith('/complete'))).toBe(false)
})
