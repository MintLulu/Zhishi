import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import test from 'node:test'
import ts from 'typescript'
import { computed, ref, reactive, watch } from 'vue'
import * as icons from 'lucide-vue-next'

function setup(file, responses = {}, forced = false) {
  const source = readFileSync(new URL('../src/' + file, import.meta.url), 'utf8')
  const script = source.match(/<script setup lang="ts">([\s\S]*?)<\/script>/)[1]
    .replace(/^import\s+[\s\S]*?\s+from\s+['"][^'"]+['"]\s*$/gm, '')
    .replace(/^import\s+['"][^'"]+['"]\s*$/gm, '')
  const calls = []; const hooks = {}
  const session = reactive({ token: 'current-token', user: { id: 'admin', role: 'ADMIN', mustChangePassword: forced }, classes: [], classId: '' })
  const context = {
    ...icons, computed, ref, reactive, watch, onMounted: fn => hooks.mount = fn, onUnmounted: fn => hooks.unmount = fn, onBeforeUnmount() {},
    defineProps: () => ({}), defineEmits: () => () => {}, session, currentClassDisabled: computed(() => false),
    api: async (path, method, data) => { calls.push({ path, method, data }); const result = responses[path]; if (result instanceof Error) throw result; return result ?? [] },
    loadClasses: async () => {}, message: e => e.message, setUser: x => x, signIn() {}, endSession: async () => {}, revokeToken() {},
    startSessionMonitor: () => { hooks.monitorStarted = true; return () => { hooks.monitorStopped = true } },
    setTimeout: () => 1, clearTimeout() {}, setInterval: () => 1, clearInterval() {}, URLSearchParams,
    window: { location: { protocol: 'http:', hostname: 'localhost' }, addEventListener() {}, removeEventListener() {} },
  }
  const js = ts.transpileModule(script.replaceAll('import.meta.env.VITE_API_BASE_URL', 'undefined').replaceAll('import.meta.env.VITE_STUDENT_WEB_URL', 'undefined').replaceAll('import.meta.env.DEV', 'true') + '\nglobalThis.read = expression => eval(expression)', { compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.None } }).outputText
  runInNewContext(js, context)
  return { get: expression => context.read(expression), calls, session, source, hooks }
}
const classes = [{ id: 'active', name: '一班', status: 'ACTIVE' }, { id: 'frozen', name: '禁用班', status: 'DISABLED' }, { id: 'other-frozen', name: '另一禁用班', status: 'DISABLED' }]
const teacher = { id: 't1', account: 'teacher', displayName: '原姓名', role: 'TEACHER', classIds: ['frozen', 'active'] }

test('teacher edit prefills a copy, cancellation discards changes and reopening restores saved fields', async () => {
  const h = setup('pages/Admin.vue', { '/admin/classes/all': classes })
  await h.get('openTeacherEdit')(teacher)
  const draft = h.get('teacherEditDraft.value')
  assert.equal(draft.displayName, '原姓名')
  assert.deepEqual(Array.from(draft.classIds), teacher.classIds)
  draft.displayName = '新姓名'; draft.classIds.pop()
  h.get('closeTeacherEdit')()
  assert.equal(h.get('teacherEditDraft.value'), null)
  assert.equal(teacher.classIds.length, 2)
  await h.get('openTeacherEdit')(teacher)
  assert.equal(h.get('teacherEditDraft.value.displayName'), '原姓名')
  assert.match(h.source, /@click="openTeacherEdit\(row\)"/)
})
test('teacher edit saves name and classes in one request and keeps draft on failure', async () => {
  const h = setup('pages/Admin.vue', { '/admin/classes/all': classes, '/admin/admins/t1': new Error('保存失败') })
  await h.get('openTeacherEdit')(teacher)
  h.get('teacherEditDraft.value').displayName = '新姓名'
  await h.get('saveTeacherEdit')()
  const updates = h.calls.filter(c => c.method === 'PUT')
  assert.equal(updates.length, 1)
  assert.equal(updates[0].path, '/admin/admins/t1')
  assert.equal(updates[0].data.displayName, '新姓名')
  assert.deepEqual(Array.from(updates[0].data.classIds), teacher.classIds)
  assert.equal(h.get('teacherEditDraft.value.displayName'), '新姓名')
  assert.equal(h.get('modalError.value'), '保存失败')
})
test('frozen membership cannot be added or removed even by stale/programmatic selection', async () => {
  for (const ids of [['active'], ['active', 'frozen', 'other-frozen']]) {
    const h = setup('pages/Admin.vue', { '/admin/classes/all': classes })
    await h.get('openTeacherEdit')(teacher)
    h.get('teacherEditDraft.value').classIds = ids
    await h.get('saveTeacherEdit')()
    assert.equal(h.calls.filter(c => c.method === 'PUT').length, 0)
    assert.match(h.get('modalError.value'), /禁用班级.*冻结/)
  }
})
test('forced password change omits old password while voluntary change supplies it', async () => {
  for (const forced of [true, false]) {
    const h = setup('App.vue', {}, forced)
    h.get('openPasswordDialog')()
    h.get('pwdOld').value = 'old-secret'; h.get('pwdNew').value = 'new-secret'; h.get('pwdConfirm').value = 'new-secret'
    await h.get('changePassword')()
    const payload = h.calls.find(c => c.path === '/auth/password').data
    assert.equal(Object.hasOwn(payload, 'oldPassword'), !forced)
    if (!forced) assert.equal(payload.oldPassword, 'old-secret')
    assert.match(h.source, /<label v-if="!pwdForced">原密码/)
  }
})
test('revoking other sessions waits for explicit confirmation and uses settings endpoint', async () => {
  const h = setup('App.vue', { '/settings/sessions': { revoked: 2 } })
  h.get('openLogoutOthersConfirm')()
  assert.equal(h.calls.length, 0)
  assert.equal(h.get('logoutOthersConfirm.value'), true)
  h.get('closeLogoutOthersConfirm')()
  assert.equal(h.calls.length, 0)
  h.get('openLogoutOthersConfirm')()
  await h.get('logoutOtherSessions')()
  assert.equal(h.calls[0].path, '/settings/sessions')
  assert.equal(h.calls[0].method, 'DELETE')
  assert.equal(h.session.token, 'current-token')
  assert.equal(h.get('logoutOthersConfirm.value'), false)
})
test('session watcher is installed and disposed with app lifecycle', () => {
  const h = setup('App.vue')
  h.hooks.mount(); h.hooks.unmount()
  assert.equal(h.hooks.monitorStarted, true)
  assert.equal(h.hooks.monitorStopped, true)
})

test('revocation errors preserve confirmation for retry and never clear current session', async () => {
  const h = setup('App.vue', { '/settings/sessions': new Error('网络错误') })
  h.get('openLogoutOthersConfirm')()
  await h.get('logoutOtherSessions')()
  assert.equal(h.get('logoutOthersConfirm.value'), true)
  assert.equal(h.get('logoutOthersBusy.value'), false)
  assert.equal(h.get('error.value'), '网络错误')
  assert.equal(h.session.token, 'current-token')
})
test('session expiry dismisses password and account confirmations before returning to login', () => {
  const h = setup('App.vue', {}, true)
  h.get('openPasswordDialog')(); h.get('openLogoutOthersConfirm')()
  h.session.user = null
  assert.equal(h.get('showPassword.value'), false)
  assert.equal(h.get('logoutOthersConfirm.value'), false)
})
