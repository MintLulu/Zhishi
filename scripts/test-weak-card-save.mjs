import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { randomUUID } from 'node:crypto'
import ts from '../student-web/node_modules/typescript/lib/typescript.js'
import { ref, watch } from '../student-web/node_modules/vue/dist/vue.runtime.esm-bundler.js'

const source = await readFile(new URL('../student-web/src/pages/Recite.vue', import.meta.url), 'utf8')
const declarations = source.slice(source.indexOf('type LibraryCourse ='), source.indexOf('const query ='))
const functions = source.slice(source.indexOf('async function loadChaptersForCourse('), source.indexOf('async function chooseVersion('))
function component(api) {
  const code = ts.transpileModule(declarations + functions + `
return { loadChaptersForCourse, openWeakCardsModal, saveWeakCards, flashcardModal,
flashcardLoading, flashcardChapterLoading, flashcardBusy, flashcardError, flashcardDone, libraryChapters,
targetCourseId, targetChapterId, weakCardDrafts }`, { compilerOptions: { target: ts.ScriptTarget.ES2022 } }).outputText
  return new Function('ref', 'watch', 'onBeforeUnmount', 'api', 'message', 'newId', 'record', 'weakPoints', code)(
    ref, watch, () => {}, api, e => e.message, randomUUID,
    ref({ title: '材料', version: 1 }), ref([{ id: 'p1', pointText: '概念一' }, { id: 'p2', pointText: '概念二' }]))
}
const deferred = () => { let resolve; const promise = new Promise(r => { resolve = r }); return { promise, resolve } }
let failures = 0
async function test(name, work) { try { await work(); console.log('PASS', name) } catch (e) { failures++; console.error('FAIL', name, e.message) } }

await test('A/B out-of-order responses retain only selected B chapters', async () => {
  const a = deferred(), b = deferred()
  const c = component(path => path.endsWith('/A') ? a.promise : b.promise)
  c.flashcardModal.value = true
  c.targetCourseId.value = 'A'; const first = c.loadChaptersForCourse('A')
  c.targetCourseId.value = 'B'; const second = c.loadChaptersForCourse('B')
  b.resolve({ chapters: [{ id: 'B1', archived: false }] }); await second
  a.resolve({ chapters: [{ id: 'A1', archived: false }] }); await first
  assert.equal(c.targetChapterId.value, 'B1')
})
await test('closing and reopening isolates old course-list responses', async () => {
  const first = deferred(), second = deferred(); let count = 0
  const c = component(() => ++count === 1 ? first.promise : second.promise)
  const opening = c.openWeakCardsModal(); c.flashcardModal.value = false
  const reopening = c.openWeakCardsModal(); second.resolve([]); await reopening
  first.resolve([{ id: 'old' }]); await opening
  assert.equal(c.targetCourseId.value, '')
})
await test('loading prevents save even if submitted directly', async () => {
  let writes = 0
  const c = component(async () => { writes++; return { id: 'created' } })
  c.flashcardModal.value = true; c.flashcardLoading.value = true
  c.weakCardDrafts.value = [{ pointId: 'p', included: true, question: 'Q', answer: 'A' }]
  await c.saveWeakCards(); assert.equal(writes, 0)
})
await test('pending chapter load blocks direct save until selected chapters arrive', async () => {
  const pending = deferred(); let writes = 0
  const c = component(async (path, method) => {
    if (method) { writes++; return { id: randomUUID() } }
    return path.endsWith('/B') ? pending.promise : []
  })
  await c.openWeakCardsModal(); c.targetCourseId.value = 'B'
  const loading = c.loadChaptersForCourse('B')
  await c.saveWeakCards(); assert.equal(writes, 0)
  pending.resolve({ chapters: [{ id: 'B1', archived: false }] }); await loading
  await c.saveWeakCards(); assert.equal(writes, 2)
  assert.equal(c.flashcardDone.value.courseId, 'B')
})
for (const stage of ['course', 'chapter']) {
  await test(`lost ${stage} creation response retries exact ID without duplicates`, async () => {
    const writes = [], stored = new Map(); let lost = false
    const c = component(async (path, method, body) => {
      if (!method) return []
      writes.push({ path, ...body }); stored.set(body.id, { path, ...body })
      const matches = stage === 'course' ? path === '/library/courses' : path.endsWith('/chapters')
      if (matches && !lost) { lost = true; throw new Error('response lost') }
      return { id: body.id }
    })
    await c.openWeakCardsModal(); await c.saveWeakCards(); await c.saveWeakCards()
    assert.equal(stored.size, 4)
    const replay = writes.filter(x => stage === 'course' ? x.path === '/library/courses' : x.path.endsWith('/chapters'))
    assert.equal(replay.length, 2); assert.deepEqual(replay[0], replay[1])
    assert.equal(c.flashcardDone.value.count, 2)
  })
}
await test('partial success and lost responses retry the same immutable IDs and payload', async () => {
  const writes = [], stored = new Map(); let lost = false
  const c = component(async (path, method, body) => {
    if (!method) return []
    writes.push({ path, ...body })
    const id = body.id || randomUUID()
    stored.set(id, { path, ...body })
    if (path.endsWith('/cards') && writes.filter(x => x.path.endsWith('/cards')).length === 2 && !lost) { lost = true; throw new Error('response lost') }
    return { id }
  })
  await c.openWeakCardsModal(); await c.saveWeakCards()
  assert.equal(c.flashcardDone.value, undefined)
  const initial = structuredClone(writes)
  c.weakCardDrafts.value[0].answer = 'edited after partial save'
  await c.saveWeakCards()
  assert.equal(stored.size, 4, 'one course, one chapter and two cards')
  const cards = writes.filter(x => x.path.endsWith('/cards'))
  assert.equal(cards.length, 3, 'confirmed card is skipped on retry')
  assert.deepEqual(cards[1], cards[2], 'lost response reuses exact ID and content')
  assert.deepEqual([...stored.values()][2], initial[2], 'already saved content remains explicit and unchanged')
  assert.equal(c.flashcardDone.value.count, 2)
})
await test('closing during save cannot update a reopened modal', async () => {
  const pending = deferred(); let posts = 0
  const c = component(async (path, method) => !method ? [] : (++posts === 1 ? pending.promise : { id: randomUUID() }))
  await c.openWeakCardsModal(); const saving = c.saveWeakCards()
  c.flashcardModal.value = false; await c.openWeakCardsModal()
  pending.resolve({ id: randomUUID() }); await saving
  assert.equal(posts, 1); assert.equal(c.flashcardDone.value, undefined); assert.equal(c.flashcardBusy.value, false)
})
if (failures) process.exitCode = 1
