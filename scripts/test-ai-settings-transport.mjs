import assert from 'node:assert/strict'
import {execFileSync} from 'node:child_process'
import { constants, createCipheriv, createPublicKey, publicEncrypt, randomBytes, randomUUID } from 'node:crypto'
import http from 'node:http'

const api = process.env.TEST_URL
const peer = process.env.TEST_AI_SECONDARY_URL || api
for (const candidate of [api, peer]) {
  assert.ok(candidate && new URL(candidate).hostname === '127.0.0.1', 'Isolated loopback API required')
}
const recreateReleaseCompose = process.argv.includes('--recreate-release-compose')
const composeProject = 'zhishi-ci-byok'
if (recreateReleaseCompose) {
  assert.equal(api, 'http://127.0.0.1:18088/api/v1', 'Isolated release Compose endpoint required')
  assert.equal(peer, api, 'Release Compose fixture must use the same endpoint after recreation')
  assert.equal(process.env.COMPOSE_PROJECT_NAME, composeProject, 'Isolated Compose project required')
}

function compose(...args) {
  return execFileSync('docker', ['compose', '--project-name', composeProject, '-f', 'compose.release.yml', ...args], {
    encoding: 'utf8',
  }).trim()
}

const settings = '/ai/settings'
const transport = settings + '/transport'
const sample = {protocol:'OPENAI_CHAT_COMPLETIONS', endpoint:'https://api.deepseek.com/chat/completions'}
const longKey = 'q"\\'.repeat(682) + 'zz'
assert.equal(Buffer.byteLength(longKey), 2048)

async function request(base, path, {auth, method = 'GET', body, raw, status = 200} = {}) {
  const response = await fetch(base + path, {
    method, redirect:'error',
    headers: {
      // The release test stops the proxy between requests. Each leg needs a new socket.
      ...(recreateReleaseCompose ? {Connection:'close'} : {}),
      ...(auth ? {Authorization:'Bearer ' + auth} : {}),
      ...(body !== undefined || raw !== undefined ? {'Content-Type':'application/json'} : {}),
    },
    body: raw ?? (body === undefined ? undefined : JSON.stringify(body)),
  })
  assert.equal(response.status, status, method + ' ' + path)
  const document = await response.json()
  assert.equal(JSON.stringify(document).includes('q"\\'.repeat(6)), false)
  if (response.ok && path.startsWith(settings)) assert.equal(response.headers.get('Cache-Control'), 'no-store')
  return document
}

async function student() {
  const account = 'ai-http-test-' + randomUUID()
  const password = 'Fixture-Only-HTTP7!'
  await request(api, '/auth/register', {
    method:'POST', status:201, body:{account, displayName:'AI HTTP synthetic fixture', password},
  })
  return (await request(api, '/auth/login', {method:'POST', body:{account, password}})).data.accessToken
}

function envelope(challenge, body) {
  const {kid,n,e} = challenge
  assert.equal(Buffer.from(n, 'base64url').length, 256)
  assert.equal(e, 'AQAB')
  const header = Buffer.from(JSON.stringify({alg:'RSA-OAEP-256',enc:'A256GCM',kid})).toString('base64url')
  const key = randomBytes(32)
  const iv = randomBytes(12)
  try {
    const publicKey = createPublicKey({key:{kty:'RSA',n,e},format:'jwk'})
    const wrappedKey = publicEncrypt({key:publicKey,padding:constants.RSA_PKCS1_OAEP_PADDING,oaepHash:'sha256'}, key)
    const cipher = createCipheriv('aes-256-gcm', key, iv)
    cipher.setAAD(Buffer.from(header, 'ascii'))
    const plaintext = typeof body === 'string' ? body : JSON.stringify(body)
    const ciphertext = Buffer.concat([cipher.update(plaintext, 'utf8'), cipher.final()])
    return [header, wrappedKey.toString('base64url'), iv.toString('base64url'),
      ciphertext.toString('base64url'), cipher.getAuthTag().toString('base64url')].join('.')
  } finally {
    key.fill(0)
  }
}

async function issue(auth) {
  return (await request(api, transport, {auth, method:'POST'})).data
}
async function submit(auth, token, status = 200) {
  return await request(peer, transport, {auth, method:'PUT', body:{envelope:token}, status})
}

const alice = await student()
const bob = await student()
await request(api, transport, {method:'POST', status:401})
const rawStatus = await new Promise((resolve,reject) => {
  const body = JSON.stringify({...sample, apiKey:'Never-A-Real-Key'})
  const req = http.request(api + settings, {
    method:'PUT', headers:{
      Host:'course.example:8088', Authorization:'Bearer ' + alice,
      'Content-Type':'application/json', 'Content-Length':Buffer.byteLength(body),
    },
  }, response => {
    response.resume()
    response.once('end', () => resolve(response.statusCode))
  })
  req.once('error',reject)
  req.end(body)
})
assert.equal(rawStatus,403)

const challenge = await issue(alice)
const token = envelope(challenge, {...sample,apiKey:longKey})
const wrong = await submit(bob, token, 409)
assert.equal(wrong.code, 'AI_SETTINGS_TRANSPORT_EXPIRED')
const malformedJson = '{"envelope":"' + token + '","envelope":"' + token + '"}'
assert.equal((await request(peer, transport, {auth:alice,method:'PUT',raw:malformedJson,status:400})).code,
  'AI_SETTINGS_ENVELOPE_INVALID')
const pieces = token.split('.')
pieces[4] = (pieces[4][0] === 'A' ? 'B' : 'A') + pieces[4].slice(1)
assert.equal((await submit(alice, pieces.join('.'), 400)).code, 'AI_SETTINGS_ENVELOPE_INVALID')
assert.equal((await request(api, settings, {auth:alice})).data.configured, false)
const {data:saved} = await submit(alice, token)
assert.equal(saved.configured,true)
assert.equal(saved.model,'deepseek-flash')
assert.equal('apiKey' in saved,false)
assert.equal(typeof saved.workflowReady,'boolean')
assert.equal((await submit(alice,token,409)).code,'AI_SETTINGS_TRANSPORT_EXPIRED')
assert.equal((await request(api, settings, {auth:bob})).data.configured,false)

if (recreateReleaseCompose) {
  const oldServer = compose('ps', '-q', 'server')
  assert.ok(oldServer, 'Initial Compose server container is required')
  compose('up', '-d', '--no-deps', '--force-recreate', '--wait', '--wait-timeout', '150', 'server')
  const newServer = compose('ps', '-q', 'server')
  assert.ok(newServer, 'Recreated Compose server container is required')
  assert.notEqual(newServer, oldServer, 'Compose server must actually be recreated')

  // Restart the test proxy so its upstream name is resolved against the new container.
  compose('restart', 'web')
  compose('up', '-d', '--no-deps', '--wait', '--wait-timeout', '90', 'web')
  const health = execFileSync('curl', [
    '--fail', '--silent', '--show-error', '--retry', '6', '--retry-delay', '1',
    '--retry-all-errors', '--max-time', '4', api + '/health',
  ], {encoding:'utf8'})
  assert.equal(JSON.parse(health).status, 'ok', 'The restarted proxy must reach the API')
  const reopened = (await request(api, settings, {auth:alice})).data
  assert.equal(reopened.storageReady, true)
  assert.equal(reopened.configured, true)
  assert.equal(reopened.model, 'deepseek-flash')
  assert.equal('apiKey' in reopened, false)

  // The original provider Key is neither resent nor exposed. Saving this model needs the stored Key.
  const reused = (await submit(alice, envelope(await issue(alice), {...sample, model:'compose-keystore-fixture'}))).data
  assert.equal(reused.configured, true)
  assert.equal(reused.model, 'compose-keystore-fixture')
  console.log('Default release Compose saved, reopened and reused a stored key after recreating the server container.')
}

const invalidated = await issue(alice)
await request(peer, settings, {auth:alice,method:'DELETE'})
assert.equal((await submit(alice,envelope(invalidated,{...sample,apiKey:longKey}),409)).code,
  'AI_SETTINGS_TRANSPORT_EXPIRED')

// A new challenge on the same account expires the older challenge regardless of arrival order.
const old = await issue(bob)
const current = await issue(bob)
assert.notEqual(current.kid,old.kid)
assert.equal((await submit(bob,envelope(old,{...sample,apiKey:longKey}),409)).code,
  'AI_SETTINGS_TRANSPORT_EXPIRED')
assert.equal((await submit(bob,envelope(current,{...sample,apiKey:longKey}))).data.configured,true)
await request(peer, settings, {auth:bob,method:'DELETE'})
console.log('Passed HTTP settings envelope, a 2048-byte escaped synthetic key, raw guard, tampering, scope, replay and invalidation.')
if (peer !== api) console.log('Separate Spring instances used one database: issued at A, saved at B and read back at A.')
