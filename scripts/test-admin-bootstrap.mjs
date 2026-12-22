// Regression: two-tier administration on the original role set.
// ADMIN (seeded bootstrap account) = super admin; TEACHER = ordinary admin scoped
// to classes assigned via admin_class. Run against a freshly migrated database.
const BASE = (process.env.TEST_URL || 'http://127.0.0.1:8081/api/v1').replace(/\/$/, '')
const ADMIN_ACCOUNT = process.env.TEST_ADMIN_ACCOUNT || 'dengyunqing'
const ADMIN_PASSWORD = process.env.TEST_ADMIN_PASSWORD || 'Zhishi2026Local'
const NEW_PASSWORD = 'Teacher-2026-Ok!'

let passed = 0, failed = 0
function check(label, cond, extra) {
  if (cond) { passed++; console.log('  ok  ' + label) }
  else { failed++; console.log('  FAIL ' + label + (extra === undefined ? '' : ' -> ' + JSON.stringify(extra).slice(0, 300))) }
}

async function request(path, { method = 'GET', body, token, headers } = {}) {
  const res = await fetch(BASE + path, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: 'Bearer ' + token } : {}),
      ...(headers || {}),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  let payload = null
  try { payload = await res.json() } catch { /* non-JSON */ }
  return { status: res.status, code: payload?.code, data: payload?.data, message: payload?.message }
}

function unique(prefix) { return prefix + Math.random().toString(36).slice(2, 10) }

// --- super admin (bootstrap ADMIN) ---
const superLogin = await request('/auth/login', { method: 'POST', body: { account: ADMIN_ACCOUNT, password: ADMIN_PASSWORD } })
check('bootstrap admin can sign in', superLogin.code === 'OK' && !!superLogin.data?.accessToken, superLogin)
const superToken = superLogin.data?.accessToken
check('bootstrap admin role is ADMIN (super tier)', superLogin.data?.user?.role === 'ADMIN', superLogin.data?.user)

// --- create a class (super only) ---
const className = '回归班级' + unique('')
const created = await request('/admin/classes', { method: 'POST', token: superToken, body: { name: className } })
check('super admin creates a class on an empty database', created.code === 'OK' && !!created.data?.id, created)
const classId = created.data?.id
const joinCode = created.data?.joinCode
check('class exposes a plain join code', typeof joinCode === 'string' && joinCode.length >= 6, created.data)

// --- ordinary admin lifecycle (TEACHER tier) ---
const teacherAccount = unique('teacher_')
const teacherCreated = await request('/admin/admins', {
  method: 'POST', token: superToken,
  body: { account: teacherAccount, displayName: '普通管理员回归' },
})
check('super admin creates an ordinary admin (TEACHER)', teacherCreated.code === 'OK' && typeof teacherCreated.data?.setupToken === 'string' && teacherCreated.data.setupToken.length >= 8, teacherCreated)
const adminsAfterCreate = await request('/admin/admins', { token: superToken })
const createdEntry = (adminsAfterCreate.data || []).find(row => row.account === teacherAccount)
check('created administrator appears in the list as TEACHER', !!createdEntry && createdEntry.role === 'TEACHER' && createdEntry.mustChangePassword === true, createdEntry)
const teacherId = createdEntry?.id

const teacherLogin1 = await request('/auth/login', { method: 'POST', body: { account: teacherAccount, password: teacherCreated.data?.setupToken } })
check('initial setup token works as normal login password and forces password change', teacherLogin1.code === 'OK' && teacherLogin1.data?.user?.mustChangePassword === true, teacherLogin1)
const teacherToken1 = teacherLogin1.data?.accessToken
const teacherSetup = await request('/auth/password', {
  method: 'PUT', token: teacherToken1,
  body: { newPassword: NEW_PASSWORD, confirmPassword: NEW_PASSWORD },
})
check('ordinary admin completes forced password change with two new passwords only', teacherSetup.code === 'OK' && teacherSetup.data?.loginRequired === false, teacherSetup)
check('session survives the forced password change (no re-login required)', (await request('/users/me', { token: teacherToken1 })).code === 'OK', teacherSetup)
check('old setup token stops working after the password change', (await request('/auth/login', { method: 'POST', body: { account: teacherAccount, password: teacherCreated.data?.setupToken } })).status === 401, teacherCreated)
const teacherLogin2 = await request('/auth/login', { method: 'POST', body: { account: teacherAccount, password: NEW_PASSWORD } })
check('ordinary admin re-signs in after the password change', teacherLogin2.code === 'OK' && teacherLogin2.data?.user?.mustChangePassword === false, teacherLogin2)
const teacherToken = teacherLogin2.data?.accessToken

// --- class assignment ---
const assigned = await request('/admin/admins/' + teacherId + '/classes', {
  method: 'PUT', token: superToken, body: { classIds: [classId] },
})
check('super admin assigns classes to the ordinary admin', assigned.code === 'OK', assigned)

const teacherClasses = await request('/admin/classes', { token: teacherToken })
check('ordinary admin sees exactly the assigned classes', teacherClasses.code === 'OK' &&
  Array.isArray(teacherClasses.data) && teacherClasses.data.length === 1 && teacherClasses.data[0].id === classId, teacherClasses)

// --- permission boundaries ---
const deniedCreate = await request('/admin/classes', { method: 'POST', token: teacherToken, body: { name: unique('越权班') } })
check('ordinary admin cannot create classes', deniedCreate.status === 403, deniedCreate)
const deniedListAdmins = await request('/admin/admins', { token: teacherToken })
check('ordinary admin cannot list administrator accounts', deniedListAdmins.status === 403, deniedListAdmins)
const deniedAssign = await request('/admin/admins/' + teacherId + '/classes', {
  method: 'PUT', token: teacherToken, body: { classIds: [] },
})
check('ordinary admin cannot reassign classes', deniedAssign.status === 403, deniedAssign)
const deniedAudit = await request('/admin/audit', { token: teacherToken })
check('audit log is super-admin only', deniedAudit.status === 403, deniedAudit)
const deniedCreateAdmin = await request('/admin/admins', {
  method: 'POST', token: teacherToken, body: { account: unique('escape_'), displayName: '越权' },
})
check('ordinary admin cannot create administrators', deniedCreateAdmin.status === 403, deniedCreateAdmin)

// ordinary admin still manages users inside the assigned class
const studentAccount = unique('student_')
const studentReg = await request('/auth/register', {
  method: 'POST',
  body: { account: studentAccount, password: 'Student-2026-Ok!', displayName: '回归学生' },
})
check('student account registers', studentReg.status === 201 || studentReg.code === 'OK', studentReg)
const studentLogin = await request('/auth/login', {
  method: 'POST', body: { account: studentAccount, password: 'Student-2026-Ok!' },
})
const joined = await request('/classes/join', {
  method: 'POST', token: studentLogin.data?.accessToken, body: { joinCode },
})
check('student joins the class with the join code', joined.code === 'OK', joined)
const teacherUsers = await request('/admin/users', { token: teacherToken, headers: { 'X-Class-Id': classId } })
check('ordinary admin manages users of assigned classes', teacherUsers.code === 'OK' &&
  Array.isArray(teacherUsers.data) && teacherUsers.data.some(row => row.username === studentAccount), teacherUsers)

// --- password reset by super admin ---
const reset = await request('/admin/admins/' + teacherId + '/password', { method: 'PUT', token: superToken })
check('super admin resets the ordinary admin password', reset.code === 'OK', reset)
const staleToken = await request('/users/me', { token: teacherToken })
check('sessions are revoked after the reset', staleToken.status === 401 || staleToken.status === 403, staleToken)
check('reset returns a one-time setup token', typeof reset.data?.setupToken === 'string' && reset.data.setupToken.length >= 8, reset)
const teacherLogin3 = await request('/auth/login', { method: 'POST', body: { account: teacherAccount, password: NEW_PASSWORD } })
check('old password stops working after reset', teacherLogin3.code === 'INVALID_CREDENTIALS' || teacherLogin3.status === 401, teacherLogin3)
const teacherLogin4 = await request('/auth/login', { method: 'POST', body: { account: teacherAccount, password: reset.data?.setupToken } })
check('reset setup token works as normal login password and forces password change', teacherLogin4.code === 'OK' && teacherLogin4.data?.user?.mustChangePassword === true, teacherLogin4)
const teacherSetup2 = await request('/auth/password', {
  method: 'PUT', token: teacherLogin4.data?.accessToken,
  body: { newPassword: 'Teacher-2026-New!', confirmPassword: 'Teacher-2026-New!' },
})
check('ordinary admin can complete forced password change after reset', teacherSetup2.code === 'OK' && teacherSetup2.data?.loginRequired === false, teacherSetup2)
check('no re-login needed after the forced change following reset', (await request('/users/me', { token: teacherLogin4.data?.accessToken })).code === 'OK', teacherSetup2)

// --- audit trail (super admin only) ---
const audit = await request('/admin/audit', { token: superToken })
const actions = (audit.data || []).map(row => row.action)
check('audit records class creation', actions.includes('CLASS_CREATE'), actions)
check('audit records administrator creation', actions.includes('ADMIN_CREATE'), actions)
check('audit records class assignment', actions.includes('ADMIN_CLASS_ASSIGN'), actions)
check('audit records password reset', actions.includes('ADMIN_PASSWORD_RESET'), actions)

console.log(`\nbootstrap regression: ${passed} passed, ${failed} failed`)
process.exit(failed === 0 ? 0 : 1)
