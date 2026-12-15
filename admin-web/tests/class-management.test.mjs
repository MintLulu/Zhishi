import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import test from 'node:test'
import ts from 'typescript'
import { computed, ref, reactive, watch, nextTick } from 'vue'
import * as icons from 'lucide-vue-next'

// Execute real component setup; replace network and browser lifecycle boundaries only.
function setup(file, responses = {}, role = 'ADMIN', disabled = false) {
  const source = readFileSync(new URL('../src/' + file, import.meta.url), 'utf8')
  const script = source.match(/<script setup lang="ts">([\s\S]*?)<\/script>/)[1]
    .replace(/^import\s+[\s\S]*?\s+from\s+['"][^'"]+['"]\s*$/gm, '')
    .replace(/^import\s+['"][^'"]+['"]\s*$/gm, '')
  const calls = []
  const session = reactive({ user: { id: 'admin', role }, classId: 'c1', classes: [{ id: 'c1', name: '一班', status: disabled ? 'DISABLED' : 'ACTIVE' }] })
  const context = {
    ...icons, Map, Set, computed, ref, reactive, watch, onMounted() {}, onBeforeUnmount() {},
    defineProps: () => ({ view: 'class', classId: 'c1', className: '一班', disabled }), defineEmits: () => () => {},
    session, currentClassDisabled: computed(() => session.classes[0].status === 'DISABLED'),
    createRequestGeneration: () => { let current = 0; return { next: () => ++current, isCurrent: generation => generation === current, invalidate: () => ++current } },
    api: async (path, method, data) => { calls.push({ path, method, data }); const value = responses[path]; if (value instanceof Error) throw value; return value ?? [] },
    loadClasses: async () => {}, newId: () => 'new', message: e => e.message,
    setTimeout: () => 1, clearTimeout() {}, URLSearchParams,
  }
  const js = ts.transpileModule(script.replaceAll('import.meta.env.VITE_API_BASE_URL', 'undefined') + '\n globalThis.read = (expression) => eval(expression)', { compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.None } }).outputText
  runInNewContext(js, context)
  return { get: expression => context.read(expression), calls, session, source }
}
const teachers = [{ id: 't1', role: 'TEACHER', account: 'teacher', displayName: '教师' }]
const students = [{ id: 's1', role: 'STUDENT', account: 'one', displayName: '一' }, { id: 's2', role: 'STUDENT', account: 'Two', displayName: '李同学' }]
const row = { id: 'c1', name: '一班', status: 'ACTIVE' }
const responses = { '/admin/admins': teachers, '/admin/global/students': students, '/admin/classes/c1/members': [teachers[0], students[0]] }

test('membership, role and name/account search restrict real candidates and clear hidden selections', async () => {
  const h = setup('pages/Admin.vue', responses)
  await h.get('openClassMembersModal')(row)
  assert.equal(h.get('modalError.value'), '')
  assert.deepEqual(Array.from(h.get('filteredCandidates.value'), x => x.id), ['s2'])
  const modal = h.get('classMemberModal.value')
  modal.selectedIds = ['s2']; modal.search = ' 李同 '
  await nextTick()
  assert.equal(h.get('modalError.value'), '')
  assert.deepEqual(Array.from(h.get('filteredCandidates.value'), x => x.id), ['s2'])
  assert.equal(modal.selectedIds.length, 0)
  modal.search = ' tWo '
  await nextTick()
  assert.equal(h.get('filteredCandidates.value.length'), 1)
  modal.search = ''; modal.selectedIds = ['s2']; modal.action = 'REMOVE'
  await nextTick()
  assert.deepEqual(Array.from(h.get('filteredCandidates.value'), x => x.id), ['t1', 's1'])
  assert.equal(modal.selectedIds.length, 0)
  modal.selectedIds = ['t1']; modal.roleFilter = 'STUDENT'
  await nextTick()
  assert.deepEqual(Array.from(h.get('filteredCandidates.value'), x => x.id), ['s1'])
  assert.equal(modal.selectedIds.length, 0)
})
test('disabled class cannot open member adjustment or submit either operation from a stale dialog', async () => {
  const h = setup('pages/Admin.vue', responses, 'ADMIN', true)
  await h.get('openClassMembersModal')({ ...row, status: 'DISABLED' })
  assert.equal(h.get('classMemberModal.value'), null)
  const active = setup('pages/Admin.vue', responses)
  await active.get('openClassMembersModal')(row)
  const modal = active.get('classMemberModal.value')
  active.session.classes[0].status = 'DISABLED'
  for (const action of ['ADD', 'REMOVE']) {
    modal.action = action
    modal.selectedIds = ['s1', 's2']
    await active.get('submitClassMembersBatch')()
  }
  assert.equal(active.calls.some(c => c.method === 'POST'), false)
  assert.match(h.get('modalError.value'), /恢复班级后可调整成员/)
})
test('disabled detail editor never loads candidates or submits add/remove', async () => {
  const h = setup('components/ClassMemberAdjust.vue', {}, 'ADMIN', true)
  for (const action of ['ADD', 'REMOVE']) {
    h.get('action').value = action
    h.get('candidates').value = [{ id: 's1', role: 'STUDENT', account: 'one', displayName: '一' }]
    h.get('selectedIds').value = ['s1']
    await h.get('submit')()
    await h.get('loadCandidates')()
  }
  assert.equal(h.calls.length, 0)
  assert.match(h.get('error.value'), /恢复班级后可调整成员/)
})
test('disabled classes cannot open/reset join codes or rename from class details', async () => {
  const h = setup('pages/Admin.vue', {}, 'ADMIN', true)
  h.get('resetJoinCode')({ ...row, status: 'DISABLED' })
  assert.equal(h.get('joinCodeDraft.value'), null)
  const room = setup('components/AdminClassroom.vue', {}, 'ADMIN', true)
  room.get('openResetJoinCode')()
  assert.equal(room.get('resetDialog.value'), false)
  room.get('resetDialog').value = true
  await room.get('confirmResetJoinCode')()
  await room.get('rename')()
  assert.equal(room.calls.some(c => c.method === 'PUT'), false)
})
test('disabled class refuses material, assignment and announcement compose actions', () => {
  for (const [file, handler, draft] of [['pages/Admin.vue', 'edit', 'editing'], ['components/AdminClassroom.vue', 'compose', 'editing'], ['components/AdminSocial.vue', 'compose', 'draft']]) {
    const h = setup(file, {}, 'ADMIN', true)
    h.get(handler)(null)
    assert.equal(h.get(draft + '.value'), undefined)
  }
})
for (const file of ['pages/Admin.vue', 'components/AdminClassroom.vue']) {
  const open = h => file.includes('pages') ? h.get('resetJoinCode')(row) : h.get('openResetJoinCode')()
  test(file + ' sends custom input or random reset and preserves API errors', async () => {
    const h = setup(file, { '/admin/classes/c1': { joinCode: 'MY-CODE' } })
    open(h); h.get('joinCodeInput').value = ' my-code '
    await h.get('confirmResetJoinCode')()
    const data = h.calls.find(c => c.method === 'PUT').data
    assert.equal(data.joinCode, 'MY-CODE'); assert.equal(data.resetJoinCode, undefined)
    const failed = setup(file, { '/admin/classes/c1': new Error('入班码已被使用') })
    open(failed); await failed.get('confirmResetJoinCode')()
    assert.equal(failed.calls.find(c => c.method === 'PUT').data.resetJoinCode, true)
    assert.match(failed.get('modalError.value'), /已被使用/)
    assert.ok(failed.get(file.includes('pages') ? 'joinCodeDraft.value' : 'resetDialog.value'))
  })
  test(file + ' preserves teacher random reset but rejects teacher custom code', async () => {
    if (file.includes('components')) {
      const teacher = setup(file)
      teacher.session.user.role = 'TEACHER'
      open(teacher)
      assert.ok(teacher.get('resetDialog.value'))
      await teacher.get('confirmResetJoinCode')()
      assert.equal(teacher.calls.find(c => c.method === 'PUT').data.resetJoinCode, true)
      const custom = setup(file, {}, 'TEACHER')
      open(custom); custom.get('joinCodeInput').value = 'CUSTOM'
      await custom.get('confirmResetJoinCode')()
      assert.equal(custom.calls.some(c => c.method === 'PUT'), false)
    }
    const invalid = setup(file)
    open(invalid); invalid.get('joinCodeInput').value = 'a'.repeat(33)
    await invalid.get('confirmResetJoinCode')()
    assert.equal(invalid.calls.some(c => c.method === 'PUT'), false)
    assert.match(invalid.get('modalError.value'), /32/)
  })
}
test('overview drops platform-wide class metric and disabled classes retain details entry', () => {
  const h = setup('pages/Admin.vue')
  assert.doesNotMatch(h.source, /本班教师 · 开放班级/)
  assert.match(h.source, /不能自主入班/)
  assert.match(h.source, /<ElButton link type="primary" @click="enterClass\(row.id\)">详情/)
})




test('teacher member editor uses scoped candidates and submits only visible students', async () => {
  const h = setup('components/ClassMemberAdjust.vue', {
    '/admin/classes/c1/member-candidates': [
      { id: 's1', role: 'STUDENT', account: 'one', displayName: '一', isMember: true },
      { id: 's2', role: 'STUDENT', account: 'two', displayName: '二', isMember: false },
      { id: 't1', role: 'TEACHER', account: 'teacher', displayName: '教师', isMember: false },
    ],
  }, 'TEACHER')
  await h.get('loadCandidates')()
  assert.deepEqual(Array.from(h.get('shownCandidates.value'), x => x.id), ['s2'])
  h.get('selectedIds').value = ['s2', 't1', 'hidden']
  await h.get('submit')()
  const post = h.calls.find(c => c.method === 'POST')
  assert.deepEqual(Array.from(post.data.userIds), ['s2'])
  assert.equal(h.calls.some(c => /global|admins/.test(c.path)), false)
})
test('member editor removes only existing members and preserves dialog errors', async () => {
  const h = setup('components/ClassMemberAdjust.vue', {
    '/admin/classes/c1/members?role=STUDENT': [{ id: 's1', role: 'STUDENT', account: 'one', displayName: '一' }],
    '/admin/classes/c1/members/batch': new Error('操作失败'),
  }, 'TEACHER')
  h.get('action').value = 'REMOVE'
  await h.get('loadCandidates')()
  assert.deepEqual(Array.from(h.get('shownCandidates.value'), x => x.id), ['s1'])
  h.get('selectedIds').value = ['s1']
  await h.get('submit')()
  assert.match(h.get('error.value'), /操作失败/)
  assert.equal(h.get('busy.value'), false)
})

test('teacher candidate search trims the query and immediately excludes stale visible rows', async () => {
  const h = setup('components/ClassMemberAdjust.vue', {
    '/admin/classes/c1/member-candidates': [
      { id: 's1', role: 'STUDENT', account: 'one', displayName: '一', isMember: false },
      { id: 's2', role: 'STUDENT', account: 'Two', displayName: '李同学', isMember: false },
    ],
    '/admin/classes/c1/member-candidates?q=Two': [
      { id: 's2', role: 'STUDENT', account: 'Two', displayName: '李同学', isMember: false },
    ],
  }, 'TEACHER')
  await h.get('loadCandidates')()
  h.get('selectedIds').value = ['s1']
  h.get('search').value = ' Two '
  assert.equal(h.get('selectedIds.value.length'), 0)
  assert.deepEqual(Array.from(h.get('shownCandidates.value'), x => x.id), ['s2'])
  await h.get('loadCandidates')()
  assert.equal(h.calls.at(-1).path, '/admin/classes/c1/member-candidates?q=Two')
})

test('disabled class details never mounts the AI configuration component', () => {
  const source = readFileSync(new URL('../src/components/AdminClassroom.vue', import.meta.url), 'utf8')
  assert.match(source, /<ClassAiConnectionSettings\s+v-if="!currentClassDisabled"/)
  assert.match(source, /v-else[^>]*>班级已禁用，恢复后可配置/)
})
