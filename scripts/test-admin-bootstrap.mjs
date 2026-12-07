import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'

const { TEST_URL: base, TEST_ADMIN_ACCOUNT: account, TEST_ADMIN_PASSWORD: password } = process.env
assert.ok(base && new URL(base).hostname === '127.0.0.1' && account && password,
  'Set TEST_URL, TEST_ADMIN_ACCOUNT and TEST_ADMIN_PASSWORD for an isolated empty database')

async function request(path, { method = 'GET', body, token, status = 200 } = {}) {
  const response = await fetch(base + path, {
    method,
    headers: {
      ...(token ? { Authorization: 'Bearer ' + token } : {}),
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  assert.equal(response.status, status, method + ' ' + path)
  return (await response.json()).data
}

const admin = await request('/auth/login', { method: 'POST', body: { account, password } })
assert.equal(admin.user.role, 'ADMIN')
assert.equal(admin.user.displayName, '超级管理员')
const token = admin.accessToken
assert.deepEqual(await request('/admin/classes/all', { token }), [])
await request('/profile', { method: 'PUT', token, body: { displayName: 'Other name' }, status: 403 })

const classroom = await request('/admin/classes', {
  method: 'POST', token, body: { name: 'Bootstrap Test Class' },
})
assert.ok(classroom.id && classroom.joinCode)
assert.equal((await request('/admin/classes', { token }))[0].id, classroom.id)

const student = await request('/auth/register', {
  method: 'POST', status: 201,
  body: { account: 'bootstrap-fixture-' + randomUUID(), displayName: 'Bootstrap Student', password: 'Fixture-Only-Bootstrap7!' },
})
assert.equal(student.user.role, 'STUDENT')
const membership = await request('/classes/join', {
  method: 'POST', token: student.accessToken, body: { joinCode: classroom.joinCode },
})
assert.equal(membership.class.id, classroom.id)
await request('/admin/classes', {
  method: 'POST', token: student.accessToken, body: { name: 'Unexpected class' }, status: 403,
})
console.log('Initial administrator signed in, created the first class, and let a student join.')
