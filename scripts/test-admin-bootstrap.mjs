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
// 引导账号直接建成超级管理员：空库启动即可建班、建管理员、分配班级
assert.equal(admin.user.role, 'SUPER_ADMIN')
assert.equal(admin.user.displayName, '超级管理员')
const token = admin.accessToken
assert.deepEqual(await request('/admin/classes/all', { token }), [])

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

// ===== 分级回归：超管建普通管理员、分配班级、普通管理员按分配管班 =====
const adminAccount = 'bootstrap-admin-' + randomUUID().slice(0, 8)
const created = await request('/admin/admins', {
  method: 'POST', token, body: { account: adminAccount, displayName: '分级测试管理员' },
})
assert.equal(created.initialPassword, '12345678')
const admins = await request('/admin/admins', { token })
assert.equal(admins.filter(row => row.account === adminAccount).length, 1)
assert.ok(admins.some(row => row.role === 'SUPER_ADMIN'))

const fresh = await request('/auth/login', { method: 'POST', body: { account: adminAccount, password: '12345678' } })
assert.equal(fresh.user.role, 'ADMIN')
assert.equal(fresh.user.mustChangePassword, true)
// 未改密前除改密接口外全部 403 PASSWORD_CHANGE_REQUIRED
await request('/admin/classes', { method: 'POST', token: fresh.accessToken, body: { name: 'Nope' }, status: 403 })
const changed = await request('/auth/password', {
  method: 'PUT', token: fresh.accessToken,
  body: { oldPassword: '12345678', newPassword: 'Fresh-Admin-2026!', confirmPassword: 'Fresh-Admin-2026!' },
})
const adminToken = changed.accessToken

// 未分配班级：看不到任何班、不能建班、不能进超管页面
assert.deepEqual(await request('/admin/classes', { token: adminToken }), [])
await request('/admin/classes', { method: 'POST', token: adminToken, body: { name: 'Nope' }, status: 403 })
await request('/admin/admins', { token: adminToken, status: 403 })
await request('/admin/audit', { token: adminToken, status: 403 })
await request('/admin/classes/all', { token: adminToken, status: 403 })

// 分配班级后：可见且只可见分配的班级，可管学生
await request('/admin/admins/' + changed.user.id + '/classes', {
  method: 'PUT', token, body: { classIds: [classroom.id] },
})
const scoped = await request('/admin/classes', { token: adminToken })
assert.equal(scoped.length, 1)
assert.equal(scoped[0].id, classroom.id)
assert.ok(scoped[0].joinCode)
const users = await request('/admin/users', { token: adminToken })
assert.ok(users.some(row => row.username === student.user.account))

// 超管重置普通管理员密码 → 旧密码立即失效，须用默认密码登录并强制改密
await request('/admin/admins/' + changed.user.id + '/password', { method: 'PUT', token })
await request('/auth/login', { method: 'POST', status: 401, body: { account: adminAccount, password: 'Fresh-Admin-2026!' } })
const relogin = await request('/auth/login', { method: 'POST', body: { account: adminAccount, password: '12345678' } })
assert.equal(relogin.user.mustChangePassword, true)

// 超管审计可见全部操作，普通管理员名字出现在其中
const audit = await request('/admin/audit', { token })
assert.ok(audit.some(row => row.action === 'ADMIN_CREATE' && row.target === changed.user.id))
assert.ok(audit.some(row => row.action === 'ADMIN_CLASS_ASSIGN'))

console.log('Super admin bootstrap, two-tier admins, class assignment and audit scoping all verified.')
