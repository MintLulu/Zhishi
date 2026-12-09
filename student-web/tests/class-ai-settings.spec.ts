import { generateKeyPairSync } from 'node:crypto'
import { expect, test } from '@playwright/test'

test.use({trace:'off',video:'off',screenshot:'off'})

test('教师从班级与任务管理共享连接，公开 HTTP 只发送封装', async ({page}) => {
  const origin = 'http://class-ai-admin-test.invalid'
  const source = process.env.TEST_ADMIN_WEB_URL || 'http://127.0.0.1:5174/admin/'
  const {publicKey} = generateKeyPairSync('rsa',{modulusLength:2048})
  const {n,e} = publicKey.export({format:'jwk'})
  const saved = {protocol:'OPENAI_CHAT_COMPLETIONS',endpoint:'https://api.deepseek.com/chat/completions',model:'deepseek-flash'}
  const presets = [{id:'DEEPSEEK_OPENAI',label:'DeepSeek（OpenAI 兼容）',...saved}]
  const syntheticKey = 's'.repeat(400)
  const operations: string[] = []
  let badWire = false
  let currentClass = 'class-a'
  let storageReady = false
  let readFails = false
  const limits = new Map<string, number | null>()
  const limitWrites: (number | null)[] = []
  const settings = new Map<string, {configured:boolean; enabled:boolean; canRetainKey:boolean}>()
  const status = () => {
    const row = settings.get(currentClass)
    return {storageReady,workflowReady:true,
      configured:row?.configured ?? false, enabled:row?.enabled ?? false,
      usable:row?.enabled ?? false, canRetainKey:row?.canRetainKey ?? false,presets,...(row ? saved : {})}
  }
  await page.addInitScript(() => sessionStorage.setItem('zhishi.admin.access','synthetic-teacher-session'))
  await page.route(origin + '/**', async route => {
    const request = route.request()
    const {pathname,search} = new URL(request.url())
    if (!pathname.startsWith('/api/v1/')) {
      const response = await route.fetch({url:new URL(pathname+search,source).href})
      await route.fulfill({response})
      return
    }
    let data: unknown = []
    const path = pathname.slice('/api/v1'.length)
    const method = request.method()
    if (path === '/users/me') data = {id:'teacher',role:'TEACHER',status:'ACTIVE',account:'teacher',displayName:'合成老师'}
    else if (path === '/admin/classes') data = [{id:'class-a',name:'甲班'},{id:'class-b',name:'乙班'}]
    else if (path === '/admin/stats') data = {}
    else if (path === '/admin/activity') data = {days:[],courses:[]}
    else if (path === '/admin/classroom') data = {name:'测试班',cohort:'测试',students:3}
    else if (path.endsWith('/ai/daily-usage')) {
      const classId = path.split('/')[3]
      if (method === 'PUT') {
        const body = request.postDataJSON()
        expect(Object.keys(body)).toEqual(['dailyLimit'])
        limits.set(classId, body.dailyLimit)
        limitWrites.push(body.dailyLimit)
      }
      data = {dailyLimit:limits.get(classId) ?? null,todayCalls:classId === 'class-a' ? 8 : 0}
    }
    else if (path.startsWith('/admin/classes/') && path.includes('/ai/settings')) {
      const classId = path.split('/')[3]
      badWire ||= classId !== currentClass
      if (path.endsWith('/transport') && method === 'POST') {
        operations.push('challenge')
        data = {kid:'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee',n,e}
      } else if (path.endsWith('/transport') && method === 'PUT') {
        operations.push('sealed-save')
        const raw = request.postData() ?? ''
        const body = JSON.parse(raw)
        badWire ||= Object.keys(body).join() !== 'envelope' || body.envelope?.split('.').length !== 5 ||
          raw.includes(syntheticKey) || raw.includes('apiKey')
        settings.set(classId,{configured:true,enabled:true,canRetainKey:true})
        data = status()
      } else if (method === 'PATCH') {
        operations.push('disable')
        badWire ||= JSON.stringify(request.postDataJSON()) !== '{"enabled":false}'
        settings.set(classId,{configured:true,enabled:false,canRetainKey:true})
        data = status()
      } else if (method === 'DELETE') {
        operations.push('delete')
        settings.delete(classId)
        data = status()
      } else {
        badWire ||= method !== 'GET'
        if (readFails) {
          await route.fulfill({status:503,json:{code:'SERVICE_UNAVAILABLE',message:'',data:null}})
          return
        }
        data = status()
      }
    }
    await route.fulfill({json:{code:'OK',message:'',data}})
  })
  await page.goto(origin + '/admin/')
  expect(await page.evaluate(() => !isSecureContext && crypto.subtle === undefined)).toBe(true)
  await page.getByRole('button',{name:'班级信息',exact:true}).click()
  const region = page.getByRole('region',{name:'班级 AI 共享'})
  await expect(region).toBeVisible()
  const limit = region.getByLabel('每人每日调用上限')
  const saveLimit = region.getByRole('button',{name:'保存调用上限'})
  await expect(region.getByText('今日班级调用 8 次')).toBeVisible()
  await expect(limit).toHaveValue('')
  await limit.fill('10001')
  await saveLimit.click()
  expect(limitWrites).toEqual([])
  await limit.fill('1')
  await saveLimit.click()
  await expect.poll(() => limitWrites.slice()).toEqual([1])
  await limit.fill('')
  await saveLimit.click()
  await expect.poll(() => limitWrites.slice()).toEqual([1,null])
  const key = region.getByLabel('API 密钥',{exact:true})
  const toggle = region.getByLabel('启用班级 AI 连接')
  await expect(toggle).not.toBeChecked()
  await region.getByLabel('服务预设').selectOption('DEEPSEEK_OPENAI')
  await toggle.check()
  await key.click()
  await expect(key).toBeFocused()
  await page.keyboard.insertText(syntheticKey)
  const save = region.getByRole('button',{name:'保存班级配置'})
  const recheck = region.getByRole('button',{name:'重新检查保存条件'})
  await expect(save).toBeDisabled()
  readFails = true
  await recheck.click()
  await expect(region.getByRole('alert')).toHaveText(/无法读取/)
  await expect(key).toHaveValue(syntheticKey)
  await expect(save).toBeDisabled()
  readFails = false
  storageReady = true
  await recheck.click()
  await expect(save).toBeEnabled()
  await expect(toggle).toBeChecked()
  await expect(key).toHaveValue(syntheticKey)
  expect(operations).toEqual([])
  await save.click()
  await expect(region.getByText('班级配置已保存')).toBeVisible()
  await expect(key).toHaveValue('')
  await key.fill('discard-on-class-change')
  currentClass = 'class-b'
  await page.getByLabel('当前班级').selectOption('class-b')
  await page.getByRole('button',{name:'班级信息',exact:true}).click()
  await expect(region.getByText('尚未配置共享连接')).toBeVisible()
  await expect(region.getByText('今日班级调用 0 次')).toBeVisible()
  await expect(key).toHaveValue('')
  currentClass = 'class-a'
  settings.set(currentClass,{configured:true,enabled:true,canRetainKey:false})
  await page.getByLabel('当前班级').selectOption('class-a')
  await page.getByRole('button',{name:'班级信息',exact:true}).click()
  await expect(region.getByText(/更换或重新启用须填写自己的密钥/)).toBeVisible()
  await expect(key).toHaveAttribute('required','')
  await expect(key).toHaveValue('')
  await region.getByRole('button',{name:'停用共享'}).click()
  await expect(region.getByText('共享已停用')).toBeVisible()
  await expect(toggle).not.toBeChecked()
  page.once('dialog',dialog => dialog.accept())
  await region.getByRole('button',{name:'删除班级连接'}).click()
  await expect(region.getByText('尚未配置共享连接')).toBeVisible()
  expect({operations,badWire}).toEqual({operations:['challenge','sealed-save','disable','delete'],badWire:false})
})

test('学生先看到练习的班级提供商再确认，来源变化不自动发送', async ({page}) => {
  const id = 'synthetic-class-recitation'
  const versionId = 'synthetic-class-version'
  let optedIn = false
  let first = true
  const requests: boolean[] = []
  await page.addInitScript(() => sessionStorage.setItem('zhishi.student.access','synthetic-student-session'))
  await page.route('**/api/v1/**',async route => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname.slice('/api/v1'.length)
    let data: unknown = {}
    if (path === '/users/me') data = {id:'student',role:'STUDENT',status:'ACTIVE',account:'student',displayName:'合成学生'}
    else if (path === '/classes/mine') data = [{class:{id:'class-a',name:'甲班'}}]
    else if (path === '/materials') data = {items:[],total:0,page:1,size:100}
    else if (path === '/recitations') data = []
    else if (path === '/recitations/'+id) data = {
      id, classId:'class-a', versionId, materialId:'fixture-material', mode:'HINT',
      title:'受控提示记录', body:'合成复述', content:'合成材料',revision:2,stage:'ASSESS',version:1,
    }
    else if (path === '/material-versions/'+versionId+'/knowledge-points') data = {items:[{id:'point',pointText:'合成要点',positionNo:1}]}
    else if (path === '/recitations/'+id+'/assessments') data = {items:[]}
    else if (path === '/ai') data = url.searchParams.get('recitationId') === id
      ? {source:'CLASS',enabled:true,provider:first?'DEEPSEEK':'ANTHROPIC',classConsent:first?'fixture-a':'fixture-b'}
      : {enabled:false}
    else if (path === '/ai/recitations/'+id) {
      requests.push(optedIn && request.postDataJSON().classConsent === (first ? 'fixture-a' : 'fixture-b'))
      if (requests.length === 3) {
        await route.fulfill({status:429,json:{code:'CLASS_AI_DAILY_LIMIT',message:'本班今日的个人 AI 调用次数已达上限，可继续手选自评或选择其他可用来源',data:null}})
        return
      }
      data = first ? {available:false,refreshAiSource:true,message:'班级 AI 已更新'} : {available:true,suggestion:'受控建议'}
      first = false
      optedIn = false
    }
    await route.fulfill({json:{code:'OK',message:'',data}})
  })
  await page.goto('/#recite?record='+id)
  await expect(page.getByText(/AI 来源.*班级提供.*DeepSeek/)).toBeVisible()
  await expect(page.getByText(/Dify Cloud.*DeepSeek/)).toBeVisible()
  await expect(page.getByText('合成要点')).toBeVisible()
  expect(requests.length).toBe(0)
  const button = page.getByRole('button',{name:'获取 AI 建议'})
  page.once('dialog',dialog => dialog.dismiss())
  await button.click()
  expect(requests.length).toBe(0)
  page.once('dialog',async dialog => {optedIn = true; await dialog.accept()})
  await button.click()
  await expect(page.getByText('班级 AI 已更新')).toBeVisible()
  await expect(page.getByText(/AI 来源.*班级提供.*Anthropic/)).toBeVisible()
  expect(requests).toEqual([true])
  page.once('dialog',async dialog => {optedIn = true; await dialog.accept()})
  await button.click()
  await expect(page.getByText('受控建议')).toBeVisible()
  expect(requests).toEqual([true,true])
  page.once('dialog',async dialog => {optedIn = true; await dialog.accept()})
  await button.click()
  await expect(page.getByText(/今日.*已达上限.*手选自评/)).toBeVisible()
})
