import { constants, createDecipheriv, generateKeyPairSync, privateDecrypt } from 'node:crypto'
import { expect, test } from '@playwright/test'
import { fileURLToPath } from 'node:url'
import { build } from 'esbuild'
import { isSecureAiSettingsTransport } from '../../packages/web-api/ai-settings.ts'

test.use({trace:'off',video:'off',screenshot:'off'})

const endpoint = 'https://provider.example/v1/chat/completions'
const protocol = 'OPENAI_CHAT_COMPLETIONS'
const presets = [{id:'OPENAI', label:'OpenAI', protocol, endpoint}]
const dummyKey = 'synthetic-connection-test-key'

test('个人中心保存、测试、替换和删除个人 AI 连接', async ({page}) => {
  let configured = false
  let model = ''
  const operations: string[] = []
  await page.addInitScript(() => {
    sessionStorage.setItem('zhishi.student.access', 'synthetic-test-session')
  })
  await page.route('**/api/v1/**', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname.slice('/api/v1'.length)
    const method = request.method()
    let data: unknown = null
    if (path === '/users/me') data = {id:'ai-settings-student', account:'student', displayName:'连接测试学生', role:'STUDENT', status:'ACTIVE'}
    else if (path === '/classes/mine') data = [{class:{id:'settings-class', name:'连接测试班'}}]
    else if (path === '/overview') data = {recitations:0, focusMs:0, due:0, posts:0}
    else if (path === '/settings') data = {theme:'LIGHT', fontSize:'NORMAL', avatar:'INITIAL', focusGoal:25, reviewGoal:3, reminders:true}
    else if (path === '/overview/activity') data = null
    else if (path === '/ai/settings') {
      expect(request.headers()['x-class-id']).toBeUndefined()
      if (method === 'PUT') {
        const expectedKey = configured ? dummyKey + '-replacement' : dummyKey
        expect(request.postDataJSON()).toEqual({protocol, endpoint, model: 'fixture-model', apiKey: expectedKey})
        operations.push('save')
        configured = true
        model = 'fixture-model'
      }
      if (method === 'DELETE') {
        operations.push('delete')
        configured = false
      }
      data = {storageReady:true, workflowReady:true, configured, presets, ...(configured ? {protocol, endpoint, model} : {})}
    } else if (path === '/ai/settings/test') {
      expect(request.headers()['x-class-id']).toBeUndefined()
      expect(request.postData()).toBeNull()
      expect(configured).toBe(true)
      operations.push('test')
      data = {available:true}
    } else data = []
    await route.fulfill({json:{code:'OK', message:'', data}})
  })

  await page.goto('/#profile')
  const settings = page.getByRole('region', {name:'AI 连接'})
  await expect(settings.getByText('尚未保存 API 密钥')).toBeVisible()
  const key = settings.getByLabel('API 密钥', {exact:true})
  await expect(key).toHaveAttribute('type', 'password')
  await settings.getByLabel('服务预设').selectOption('OPENAI')
  await expect(settings.getByLabel('服务地址')).toHaveValue(endpoint)
  await settings.getByLabel('模型').fill('fixture-model')
  await key.fill(dummyKey)
  await settings.getByRole('button', {name:'保存连接'}).click()
  await expect(settings.getByText('已保存 API 密钥')).toBeVisible()
  await expect(key).toHaveValue('')
  await expect(settings.getByText(dummyKey)).toHaveCount(0)

  await page.reload()
  await expect(settings.getByLabel('模型')).toHaveValue('fixture-model')
  await expect(key).toHaveValue('')
  await settings.getByRole('button', {name:'测试已保存的连接'}).click()
  await expect(settings.getByText('连接测试通过')).toBeVisible()
  await key.fill(dummyKey + '-replacement')
  await settings.getByRole('button', {name:'保存连接'}).click()
  await expect(settings.getByText('连接已保存')).toBeVisible()
  await expect(key).toHaveValue('')
  expect(await page.evaluate(key => [JSON.stringify(localStorage), JSON.stringify(sessionStorage)]
    .some(storage => storage.includes(key)), dummyKey)).toBe(false)

  page.once('dialog', dialog => dialog.accept())
  await settings.getByRole('button', {name:'删除连接'}).click()
  await expect(settings.getByText('尚未保存 API 密钥')).toBeVisible()
  await expect(settings.getByRole('button', {name:'测试已保存的连接'})).toBeDisabled()
  expect(operations).toEqual(['save', 'test', 'save', 'delete'])
})

test('HTTP 非回环正常入口封装完整密钥并在失败后保留待提交内容', async ({page, baseURL}) => {
  const origin = 'http://zhishi-transport-test.invalid'
  const {publicKey, privateKey} = generateKeyPairSync('rsa', {modulusLength:2048})
  const {n,e} = publicKey.export({format:'jwk'})
  const firstKey = ('A' + String.fromCharCode(34, 92)).repeat(682) + 'BC'
  const replacement = firstKey.slice(0, 400)
  let challenge = ''
  let challenges = 0
  let written = false
  let saves = 0
  let invalidBody = false
  let tests = 0
  let followedRedirects = 0
  await page.addInitScript(() => {
    sessionStorage.setItem('zhishi.student.access', 'synthetic-test-session')
  })
  await page.route(origin + '/**', async route => {
    const request = route.request()
    const {pathname, search} = new URL(request.url())
    if (pathname === '/api/v1/rejected-ai-redirect') {
      followedRedirects++
      await route.fulfill({status:204})
      return
    }
    if (!pathname.startsWith('/api/v1/')) {
      const response = await route.fetch({url: new URL(pathname + search, baseURL).href})
      await route.fulfill({response})
      return
    }
    const path = pathname.slice('/api/v1'.length)
    const method = request.method()
    let data: unknown = []
    if (path === '/users/me') data = {id:'transport-test-student', account:'student', displayName:'测试学生', role:'STUDENT', status:'ACTIVE'}
    else if (path === '/classes/mine') data = [{class:{id:'transport-test-class', name:'测试班'}}]
    else if (path === '/overview/activity') data = null
    else if (path === '/ai/settings/test') {
      tests++
      data = {available:true}
    } else if (path === '/ai/settings/transport') {
      invalidBody ||= !!request.headers()['x-class-id']
      if (method === 'POST') {
        challenge = ('00000000-0000-0000-0000-00000000000' + ++challenges)
        invalidBody ||= request.postData() !== null
        if (challenges === 1) {
          await route.fulfill({status:307,headers:{location:'/api/v1/rejected-ai-redirect'}})
          return
        }
        data = {kid:challenge,n,e}
      } else if (method === 'PUT') {
        saves++
        try {
          const raw = request.postData() ?? ''
          const outer = JSON.parse(raw)
          const pieces = String(outer.envelope).split('.')
          const [header, wrapped, iv, ciphertext, tag] = pieces.map(value => Buffer.from(value, 'base64url'))
          const protectedFields = JSON.parse(header.toString('utf8'))
          const secret = privateDecrypt({key: privateKey, padding:constants.RSA_PKCS1_OAEP_PADDING, oaepHash:'sha256'}, wrapped)
          const decipher = createDecipheriv('aes-256-gcm', secret, iv)
          decipher.setAAD(Buffer.from(pieces[0], 'ascii'))
          decipher.setAuthTag(tag)
          const payload = JSON.parse(Buffer.concat([decipher.update(ciphertext), decipher.final()]).toString('utf8'))
          const expectedKey = saves <= 3 ? firstKey : saves === 4 ? undefined : replacement
          invalidBody ||= Object.keys(outer).join(',') !== 'envelope' || pieces.length !== 5 ||
            pieces.some((value,index) => value !== [header,wrapped,iv,ciphertext,tag][index].toString('base64url')) ||
            protectedFields.alg !== 'RSA-OAEP-256' || protectedFields.enc !== 'A256GCM' ||
            protectedFields.kid !== challenge || Object.keys(protectedFields).length !== 3 ||
            iv.length !== 12 || tag.length !== 16 || secret.length !== 32 ||
            payload.protocol !== protocol || payload.endpoint !== endpoint || payload.model !== 'fixture-model' ||
            payload.apiKey !== expectedKey || /apiKey/.test(raw)
        } catch {
          invalidBody = true
        }
        if (saves === 1) {
          await route.fulfill({status:307,headers:{location:'/api/v1/rejected-ai-redirect'}})
          return
        }
        if (saves === 2) {
          await route.fulfill({status:409,json:{code:'AI_SETTINGS_TRANSPORT_EXPIRED', message:'', data:null}})
          return
        }
        written = true
        data = {configured:true,storageReady:true,workflowReady:false,protocol,endpoint,model:'fixture-model',presets}
      } else invalidBody = true
    } else if (path === '/ai/settings') {
      if (method === 'PUT') invalidBody = true
      if (method === 'DELETE') written = false
      data = {configured:written,storageReady:true,workflowReady:false,presets,
        ...(written ? {protocol,endpoint,model:'fixture-model'} : {})}
    }
    await route.fulfill({json:{code:'OK', message:'', data}})
  })

  await page.goto(origin + '/#profile')
  expect(await page.evaluate(() => ({secure:isSecureContext, subtle:!!crypto.subtle, rng:!!crypto.getRandomValues})))
    .toEqual({secure:false,subtle:false,rng:true})
  const settings = page.getByRole('region', {name:'AI 连接'})
  const key = settings.getByLabel('API 密钥', {exact:true})
  const save = settings.getByRole('button', {name:'保存连接'})
  await expect(settings.getByText(/HTTP 课程模式/)).toBeVisible()
  await expect(settings.getByText(/AI_DIFY_WORKFLOW_KEY/)).toBeVisible()
  await settings.getByLabel('服务预设').selectOption('OPENAI')
  await settings.getByLabel('模型').fill('fixture-model')
  await expect(key).toBeEnabled()
  await key.fill(firstKey)
  await save.click()
  await expect(settings.getByRole('alert')).toHaveText(/保存失败/)
  expect(await key.inputValue() === firstKey).toBe(true)
  await save.click()
  await expect(settings.getByRole('alert')).toHaveText(/保存失败/)
  expect(await key.inputValue() === firstKey).toBe(true)
  await save.click()
  await expect(settings.getByRole('alert')).toHaveText(/重新保存/)
  expect(await key.inputValue() === firstKey).toBe(true)
  await save.click()
  await expect(settings.getByText('连接已保存')).toBeVisible()
  await expect(key).toHaveValue('')
  await page.reload()
  await expect(settings.getByText('已保存 API 密钥')).toBeVisible()
  await expect(key).toHaveValue('')
  await save.click()
  await expect(settings.getByText('连接已保存')).toBeVisible()
  await key.fill(replacement)
  await save.click()
  await expect(key).toHaveValue('')
  await settings.getByRole('button', {name:'测试已保存的连接'}).click()
  await expect(settings.getByText('连接测试通过')).toBeVisible()
  page.once('dialog', dialog => dialog.accept())
  await settings.getByRole('button', {name:'删除连接'}).click()
  await expect(settings.getByText('尚未保存 API 密钥')).toBeVisible()
  expect({challenges,saves,tests,invalidBody,followedRedirects})
    .toEqual({challenges:6,saves:5,tests:1,invalidBody:false,followedRedirects:0})
})

test('HTTP 发送守卫隔离明文字段、跨源地址和已切换会话', async () => {
  const clientSource = fileURLToPath(new URL('../../packages/web-api/index.ts', import.meta.url))
  const bundled = await build({entryPoints:[clientSource], bundle:true, write:false, format:'esm'})
  const clientModule = 'data:text/javascript;base64,' + Buffer.from(bundled.outputFiles[0].contents).toString('base64')
  const {createClient} = await import(clientModule) as typeof import('../../packages/web-api/index.ts')
  const originals = Object.fromEntries(['location','window','fetch','sessionStorage','crypto'].map(name =>
    [name, Object.getOwnPropertyDescriptor(globalThis,name)],
  ))
  const global = (name: string, value: unknown) =>
    Object.defineProperty(globalThis,name,{configurable:true,writable:true,value})
  const calls: {path:string;redirect:RequestRedirect|undefined;bare:boolean}[] = []
  const origin = 'http://course.example:8088'
  const challenge = {kid:'fixture',n:'fixture',e:'fixture'}
  const dummy = {protocol,endpoint,model:'fixture-model',apiKey:dummyKey}
  const route = '/ai/settings'
  let waiting = (_value: string) => {}
  let sealing = () => {}
  const startSealing = new Promise<void>(resolve => { sealing = resolve })
  try {
    global('location',new URL(origin))
    global('window',{isSecureContext:false})
    global('sessionStorage',{setItem() {}})
    global('crypto',{getRandomValues() { throw new Error('RNG unavailable') }})
    global('fetch',async (url: string, request: RequestInit) => {
      const path = new URL(url,origin).pathname
      calls.push({ path, redirect:request.redirect, bare:String(request.body ?? '').includes(dummyKey) })
      return Response.json({code:'OK',data:challenge})
    })
    const account = () => ({token:'a',refreshToken:'',classId:'',classes:[]})
    const client = createClient(account(),'spec')
    const https = createClient(account(),'spec','https://other.example:8088')
    await expect(client.api(route,'PUT',dummy)).rejects.toMatchObject({code:'AI_SETTINGS_INSECURE_TRANSPORT'})
    await expect(client.api(route + '/transport','PUT',{...dummy,envelope:'a.b.c.d.e'})).rejects.toMatchObject({code:'AI_SETTINGS_INSECURE_TRANSPORT'})
    const inheritedEnvelope = Object.assign(Object.create({envelope:'a.b.c.d.e'}),{apiKey:dummyKey})
    const misleadingEnvelope = Object.defineProperty({envelope:'a.b.c.d.e'},'toJSON',{value:() => dummy})
    await expect(client.api(route + '/transport','put',inheritedEnvelope)).rejects.toMatchObject({code:'AI_SETTINGS_INSECURE_TRANSPORT'})
    await expect(client.api(route + '/transport','PUT',misleadingEnvelope)).rejects.toMatchObject({code:'AI_SETTINGS_INSECURE_TRANSPORT'})
    await expect(https.saveAiSettings(route,dummy,() => 'a.b.c.d.e')).rejects.toMatchObject({code:'AI_SETTINGS_INSECURE_TRANSPORT'})
    expect(calls).toEqual([])
    global('crypto',{})
    await expect(client.saveAiSettings(route,dummy,() => 'a.b.c.d.e')).rejects.toMatchObject({code:'AI_SETTINGS_INSECURE_TRANSPORT'})
    expect(calls).toEqual([])
    global('crypto',{getRandomValues() { throw new Error('RNG unavailable') }})
    await expect(client.saveAiSettings(route,dummy,() => { throw new Error('RNG unavailable') })).rejects.toThrow('RNG unavailable')
    const pending = client.saveAiSettings(route,dummy,() => {
      sealing()
      return new Promise<string>(resolve => { waiting = resolve })
    })
    const rejection = expect(pending).rejects.toMatchObject({code:'UNAUTHENTICATED'})
    await startSealing
    client.signIn({accessToken:'b',refreshToken:'r',tokenType:'Bearer',expiresIn:60,
      user:{id:'b',role:'STUDENT',status:'ACTIVE',account:'b',displayName:'b'}})
    waiting('a.b.c.d.e')
    await rejection
    global('crypto',{getRandomValues(value: Uint8Array) { return value }})
    await client.saveAiSettings(route,dummy,() => 'a.b.c.d.e')
    expect(calls.map(call => call.path)).toEqual([
      '/api/v1/ai/settings/transport','/api/v1/ai/settings/transport',
      '/api/v1/ai/settings/transport','/api/v1/ai/settings/transport',
    ])
    expect(calls.every(call => call.redirect === 'error' && !call.bare)).toBe(true)
  } finally {
    for (const [name,descriptor] of Object.entries(originals)) {
      if (descriptor) Object.defineProperty(globalThis,name,descriptor)
      else Reflect.deleteProperty(globalThis,name)
    }
  }
})

test('安全页面仍需检查实际 API 地址', () => {
  const securePage = 'https://study.example'
  expect(isSecureAiSettingsTransport(securePage, 'http://192.0.2.44/api/v1/ai/settings', true)).toBe(false)
  expect(isSecureAiSettingsTransport(securePage, 'http://[invalid]/api/v1/ai/settings', true)).toBe(false)
  expect(isSecureAiSettingsTransport(securePage, 'https://api.example/api/v1/ai/settings', true)).toBe(true)
  expect(isSecureAiSettingsTransport('http://127.0.0.1:15203', '/api/v1/ai/settings', true)).toBe(true)
})

test('密钥无法解密时仍能删除保存的连接', async ({page}) => {
  let storageReady = false
  let hasSaved = true
  let deletions = 0
  await page.addInitScript(() => {
    sessionStorage.setItem('zhishi.student.access', 'synthetic-test-session')
  })
  await page.route('**/api/v1/**', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname.slice('/api/v1'.length)
    let data: unknown = []
    if (path === '/users/me') data = {id:'unreadable-settings-user', account:'student', displayName:'测试学生', role:'STUDENT', status:'ACTIVE'}
    else if (path === '/classes/mine') data = [{class:{id:'test-class', name:'测试班'}}]
    else if (path === '/overview/activity') data = null
    else if (path === '/ai/settings') {
      if (request.method() === 'DELETE') {
        hasSaved = false
        deletions++
      }
      data = {configured:false, storageReady, workflowReady:true, presets, ...(hasSaved ? {protocol, endpoint, model:'fixture-model'} : {})}
    }
    await route.fulfill({json:{code:'OK', message:'', data}})
  })

  await page.goto('/#profile')
  const settings = page.getByRole('region', {name:'AI 连接'})
  const deleteButton = settings.getByRole('button', {name:'删除连接'})
  await expect(settings.getByText('已保存的 API 密钥不可用')).toBeVisible()
  await expect(settings.getByLabel('服务预设')).toBeEnabled()
  await expect(settings.getByLabel('API 密钥', {exact:true})).toBeDisabled()
  await expect(settings.getByRole('button', {name:'测试已保存的连接'})).toBeDisabled()
  await expect(deleteButton).toBeEnabled()

  storageReady = true
  await page.reload()
  await expect(settings.getByText('请重新输入 API 密钥以恢复连接。')).toBeVisible()
  await expect(settings.getByLabel('API 密钥', {exact:true})).toHaveAttribute('required', '')
  page.once('dialog', dialog => dialog.accept())
  await deleteButton.click()
  await expect(settings.getByText('尚未保存 API 密钥')).toBeVisible()
  await expect(deleteButton).toHaveCount(0)
  expect(deletions).toBe(1)
})
