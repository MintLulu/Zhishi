import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import http from 'node:http'

const base = process.env.TEST_URL
assert.ok(base && new URL(base).hostname === '127.0.0.1', 'Isolated loopback TEST_URL is required')
const fixturePassword = 'Synthetic-Byok-Test7!'
const apiKey = 'synthetic-' + randomUUID()
const settingsPath = '/ai/settings'
const deepSeek = {
  protocol: 'OPENAI_CHAT_COMPLETIONS',
  endpoint: 'https://api.deepseek.com/chat/completions',
}
const anthropicDeepSeek = {
  protocol: 'ANTHROPIC_MESSAGES',
  endpoint: 'https://api.deepseek.com/anthropic/v1/messages',
}

async function request(path, options = {}) {
  const { token, method = 'GET', body, status = 200 } = options
  const response = await fetch(base + path, {
    method,
    redirect: 'error',
    headers: {
      ...(token ? { Authorization: 'Bearer ' + token } : {}),
      ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const text = await response.text()
  assert.equal(text.includes(apiKey), false, 'a response revealed a key')
  if (status !== null) assert.equal(response.status, status, method + ' ' + path)
  const decoded = JSON.parse(text)
  if (response.ok && path.startsWith(settingsPath)) {
    assert.equal(response.headers.get('cache-control'), 'no-store')
    assert.equal('apiKey' in decoded.data, false)
  }
  return status === null ? response.status : decoded.data
}

async function student() {
  const account = 'byok-test-' + randomUUID().slice(0, 20)
  await request('/auth/register', {
    method: 'POST', status: 201,
    body: { account, password: fixturePassword, displayName: 'Synthetic AI settings test' },
  })
  const data = await request('/auth/login', {
    method: 'POST', body: { account, password: fixturePassword },
  })
  return data.accessToken
}

await request(settingsPath, { status: 401 })
const alice = await student()
const bob = await student()
const before = await request(settingsPath, { token: alice })
assert.equal(before.storageReady, true)
assert.equal(before.configured, false)
assert.equal(before.presets.length, 4)
assert.deepEqual(await request(settingsPath + '/test', { method: 'POST', token: alice }), { available: false })
await request(settingsPath, { token: alice, method: 'PUT', status: 400, body: deepSeek })
const rejected = await new Promise((resolve, reject) => {
  const payload = JSON.stringify({ ...deepSeek, apiKey })
  const req = http.request(base + settingsPath, {
    method: 'PUT',
    headers: {
      Host: 'classroom.example',
      Authorization: 'Bearer ' + alice,
      'Content-Type': 'application/json',
      'Content-Length': Buffer.byteLength(payload),
    },
  }, response => {
    response.resume()
    response.once('end', () => resolve(response.statusCode))
  })
  req.once('error', reject)
  req.end(payload)
})
assert.equal(rejected, 403)
assert.equal((await request(settingsPath, { token: alice })).configured, false)

await request(settingsPath, { token: alice, method: 'PUT', status: 400, body: {
  ...deepSeek, endpoint: 'https://gateway.example.com/' + apiKey + '/v1/chat/completions',
  model: 'fixture-model', apiKey,
} })
assert.equal((await request(settingsPath, { token: alice })).configured, false)

const saved = await request(settingsPath, { token: alice, method: 'PUT', body: { ...deepSeek, apiKey } })
assert.equal(saved.configured, true)
assert.equal(saved.model, 'deepseek-flash')
await request(settingsPath, { token: alice, method: 'PUT', status: 400, body: {
  ...deepSeek, model: 'namespace/' + apiKey,
} })
assert.equal((await request(settingsPath, { token: alice })).model, 'deepseek-flash')
assert.equal((await request(settingsPath, { token: bob })).configured, false)
await request(settingsPath, { token: bob, method: 'DELETE' })
assert.equal((await request(settingsPath, { token: alice })).configured, true)
const reused = await request(settingsPath, { token: alice, method: 'PUT', body: anthropicDeepSeek })
assert.equal(reused.protocol, anthropicDeepSeek.protocol)
assert.equal(reused.configured, true)
await request(settingsPath, { token: alice, method: 'PUT', status: 400, body: {
  protocol: 'ANTHROPIC_MESSAGES', endpoint: 'https://api.anthropic.com/v1/messages', model: 'alias',
} })
assert.equal((await request(settingsPath, { token: alice })).endpoint, anthropicDeepSeek.endpoint)

const [deleteStatus, retainedStatus] = await Promise.all([
  request(settingsPath, { token: alice, method: 'DELETE', status: null }),
  request(settingsPath, { token: alice, method: 'PUT', status: null, body: anthropicDeepSeek }),
])
assert.equal(deleteStatus, 200)
assert.ok([200, 400].includes(retainedStatus))
assert.equal((await request(settingsPath, { token: alice })).configured, false)
if (process.env.TEST_ADMIN_ACCOUNT && process.env.TEST_ADMIN_PASSWORD) {
  const admin = await request('/auth/login', { method: 'POST', body: {
    account: process.env.TEST_ADMIN_ACCOUNT, password: process.env.TEST_ADMIN_PASSWORD,
  } })
  await request(settingsPath, { token: admin.accessToken, status: 403 })
}
console.log('Passed BYOK settings, isolation, protected ingress, key retention and delete race.')
