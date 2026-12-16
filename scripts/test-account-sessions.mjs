// Destructive fixtures are restricted to an explicitly selected loopback test API.
import assert from 'node:assert/strict'

const base = process.env.TEST_URL
if (!base || !['127.0.0.1', 'localhost', '[::1]'].includes(new URL(base).hostname)) {
  throw new Error('请显式设置本机隔离测试 API 的 TEST_URL')
}
const account = process.env.TEST_ADMIN_ACCOUNT
const password = process.env.TEST_ADMIN_PASSWORD
assert.ok(account && password, '必须提供独立测试库管理员凭据')
let passed = 0
async function request(path, method = 'GET', body, session) {
  const response = await fetch(base.replace(/\/$/, '') + path, {
    method, headers: { 'Content-Type': 'application/json', ...(session ? { Authorization: 'Bearer ' + session.accessToken } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const payload = await response.json()
  return { status: response.status, ...payload }
}
function check(condition, label) { assert.ok(condition, label); console.log('ok ' + (++passed) + ' - ' + label) }
async function login(name, secret) {
  const result = await request('/auth/login', 'POST', { account: name, password: secret })
  assert.equal(result.code, 'OK', result.message)
  return result.data
}
const suffix = Date.now().toString(36)
const admin = await login(account, password)
const teacherAccount = 'session_t_' + suffix
const teacher = await request('/admin/admins', 'POST', { account: teacherAccount, displayName: '会话回归教师' }, admin)
assert.equal(teacher.code, 'OK', teacher.message)
const setup = { account: teacherAccount, setupToken: teacher.data.setupToken,
  newPassword: 'TeacherInitial2026!', confirmPassword: 'TeacherInitial2026!' }
check(typeof setup.setupToken === 'string' && setup.setupToken.length >= 8, '教师开户返回初始化凭证')
check((await request('/auth/password-setup', 'POST', setup)).data?.accepted === true, '教师首次设置密码')
check((await request('/auth/password-setup', 'POST', setup)).status === 401, '初始化凭证不可重复使用')
const initial = await login(teacherAccount, setup.newPassword)
check(initial.user.mustChangePassword === false, '完成初始化后无需强制改密')
const changed = await request('/auth/password', 'PUT', { oldPassword: setup.newPassword, newPassword: 'Session2026!', confirmPassword: 'Session2026!' }, initial)
check(changed.code === 'OK' && changed.data.user.mustChangePassword === false, '教师改密后签发新会话')
const current = changed.data
check((await request('/users/me', 'GET', undefined, initial)).status === 401, '改密吊销旧登录')
check((await request('/auth/password', 'PUT', { newPassword: 'Another2026!', confirmPassword: 'Another2026!' }, current)).status === 401, '正常改密不可省略原密码')
const classroom = await request('/admin/classes', 'POST', { name: '账号回归班' + suffix }, admin)
assert.equal(classroom.code, 'OK', classroom.message)
const classId = classroom.data.id
check((await request('/admin/admins/' + teacher.data.id, 'PUT', { displayName: '编辑后教师', classIds: [classId] }, admin)).code === 'OK', '教师姓名与班级单次保存')
const invalid = await request('/admin/admins/' + teacher.data.id, 'PUT', { displayName: '不应提交的姓名', classIds: ['00000000-0000-0000-0000-000000000099'] }, admin)
check(invalid.status >= 400, '非法班级使整笔编辑失败')
const teachers = await request('/admin/admins', 'GET', undefined, admin)
check(teachers.data.find(t => t.id === teacher.data.id)?.displayName === '编辑后教师', '失败编辑回滚姓名')
const studentAccount = 'session_s_' + suffix
const studentRegistered = await request('/auth/register', 'POST', { account: studentAccount, password: 'Student2026!', displayName: '会话回归学生' })
assert.equal(studentRegistered.code, 'OK', studentRegistered.message)
for (const [role, name, secret, owner] of [
  ['管理员', account, password, admin],
  ['教师', teacherAccount, 'Session2026!', current],
  ['学生', studentAccount, 'Student2026!', await login(studentAccount, 'Student2026!')],
]) {
  const other = await login(name, secret)
  const result = await request('/settings/sessions', 'DELETE', undefined, owner)
  check(result.code === 'OK' && result.data.revoked >= 1, role + '可注销其他会话')
  check((await request('/users/me', 'GET', undefined, owner)).code === 'OK', role + '保留当前会话')
  check((await request('/users/me', 'GET', undefined, other)).status === 401, role + '其他访问令牌失效')
  check((await request('/auth/refresh', 'POST', { refreshToken: other.refreshToken })).status === 401, role + '其他刷新令牌失效')
  if (role !== '学生') check((await request('/settings', 'GET', undefined, owner)).status === 403, role + '未获得学生设置权限')
}
for (let index = 0; index < 3; index++) {
  const other = await login(teacherAccount, 'Session2026!')
  const [refresh, revoked] = await Promise.all([
    request('/auth/refresh', 'POST', { refreshToken: other.refreshToken }),
    request('/settings/sessions', 'DELETE', undefined, current),
  ])
  check(revoked.code === 'OK', '并发刷新时注销成功 ' + index)
  check(refresh.status === 401 || refresh.code === 'OK', '并发刷新返回可预期结果 ' + index)
  if (refresh.code === 'OK') {
    check((await request('/users/me', 'GET', undefined, refresh.data)).status === 401, '并发刷新产生的会话仍被吊销 ' + index)
    check((await request('/auth/refresh', 'POST', { refreshToken: refresh.data.refreshToken })).status === 401, '并发新刷新令牌不可逃逸 ' + index)
  }
  check((await request('/users/me', 'GET', undefined, current)).code === 'OK', '并发注销仍保留当前会话 ' + index)
}
console.log(`Account/session integration: ${passed}/${passed} passed.`)
