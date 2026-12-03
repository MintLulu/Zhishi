import { expect, test } from '@playwright/test'
import { isSecureAiSettingsTransport } from '../../packages/web-api/ai-settings.ts'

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
      data = {storageReady:true, configured, presets, ...(configured ? {protocol, endpoint, model} : {})}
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

test('HTTP 非回环页面停用密钥输入和保存', async ({page, baseURL}) => {
  const insecureOrigin = 'http://zhishi-transport-test.invalid'
  let writes = 0
  await page.addInitScript(() => {
    sessionStorage.setItem('zhishi.student.access', 'synthetic-test-session')
  })
  await page.route(insecureOrigin + '/**', async route => {
    const {pathname, search} = new URL(route.request().url())
    if (!pathname.startsWith('/api/v1/')) {
      const response = await route.fetch({url: new URL(pathname + search, baseURL).href})
      await route.fulfill({response})
      return
    }
    if (route.request().method() === 'PUT') writes++
    const path = pathname.slice('/api/v1'.length)
    let data: unknown = []
    if (path === '/users/me') data = {id:'transport-test-student', account:'student', displayName:'测试学生', role:'STUDENT', status:'ACTIVE'}
    else if (path === '/classes/mine') data = [{class:{id:'transport-test-class', name:'测试班'}}]
    else if (path === '/overview/activity') data = null
    else if (path === '/ai/settings') data = {configured:true, storageReady:true, protocol, endpoint, model:'fixture-model', presets}
    await route.fulfill({json:{code:'OK', message:'', data}})
  })
  await page.goto(insecureOrigin + '/#profile')
  const settings = page.getByRole('region', {name:'AI 连接'})
  await expect(settings.getByText('请通过 HTTPS 或本机回环地址连接智识有方后保存密钥。')).toBeVisible()
  await expect(settings.getByLabel('API 密钥', {exact:true})).toBeDisabled()
  await expect(settings.getByRole('button', {name:'保存连接'})).toBeDisabled()
  expect(writes).toBe(0)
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
      data = {configured:false, storageReady, presets, ...(hasSaved ? {protocol, endpoint, model:'fixture-model'} : {})}
    }
    await route.fulfill({json:{code:'OK', message:'', data}})
  })

  await page.goto('/#profile')
  const settings = page.getByRole('region', {name:'AI 连接'})
  const deleteButton = settings.getByRole('button', {name:'删除连接'})
  await expect(settings.getByText('已保存的 API 密钥不可用')).toBeVisible()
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
