import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'

const { default: ts } = await import('../student-web/node_modules/typescript/lib/typescript.js')

async function loadTs(relativePath) {
  const source = await readFile(new URL(relativePath, import.meta.url), 'utf8')
  const compiled = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 },
  }).outputText
  return import('data:text/javascript;base64,' + Buffer.from(compiled).toString('base64'))
}

const { parseMarkdown, parseInline } = await loadTs('../packages/web-api/markdown.ts')
const {
  createDrillSession,
  currentCard,
  flipCard,
  rateCurrentCard,
  undoRating,
  shuffleRemaining,
  drillSummary,
} = await loadTs('../packages/web-api/flashcards.ts')
const {
  computeStreaks,
  summarizeMaterialMastery,
  classifyReviewUrgency,
  buildAutoResultCard,
} = await loadTs('../packages/web-api/analytics.ts')

let passed = 0
function test(name, fn) {
  fn()
  passed++
  console.log(`✓ ${name}`)
}

test('Markdown parses headings, lists, blockquotes, hr, and fenced code', () => {
  const doc = [
    '# 标题一',
    '普通段落包含 **加粗**、*斜体* 和 `code`。',
    '',
    '- 无序一项',
    '- 无序二项',
    '',
    '1. 有序一',
    '2. 有序二',
    '',
    '> 引用内容',
    '',
    '---',
    '',
    '```ts',
    'const x = 1',
    '```',
  ].join('\n')
  const blocks = parseMarkdown(doc)
  assert.equal(blocks[0].kind, 'heading')
  assert.equal(blocks[0].level, 1)
  assert.equal(blocks[1].kind, 'paragraph')
  assert.deepEqual(blocks[1].tokens.map(t => t.kind), ['text', 'strong', 'text', 'em', 'text', 'code', 'text'])
  assert.equal(blocks[2].kind, 'list')
  assert.equal(blocks[2].ordered, false)
  assert.equal(blocks[2].items.length, 2)
  assert.equal(blocks[3].kind, 'list')
  assert.equal(blocks[3].ordered, true)
  assert.equal(blocks[3].items.length, 2)
  assert.equal(blocks[4].kind, 'quote')
  assert.equal(blocks[5].kind, 'hr')
  assert.equal(blocks[6].kind, 'code')
  assert.equal(blocks[6].lang, 'ts')
  assert.equal(blocks[6].text, 'const x = 1')
})

test('Markdown keeps raw HTML and XSS payloads strictly as inert text tokens', () => {
  const xss = '<img src=x onerror=alert(1)> <script>alert("xss")</script>'
  const blocks = parseMarkdown(xss)
  assert.equal(blocks.length, 1)
  assert.equal(blocks[0].kind, 'paragraph')
  assert.deepEqual(blocks[0].tokens, [{ kind: 'text', text: xss }])
})

test('Markdown plain paragraph matches exact text for E2E compatibility', () => {
  const blocks = parseMarkdown('栈顶允许插入和删除。')
  assert.deepEqual(blocks, [{ kind: 'paragraph', tokens: [{ kind: 'text', text: '栈顶允许插入和删除。' }] }])
})

test('Markdown inline & block parsing runs in linear time on 100KB adversarial input', () => {
  const hostile = ('*'.repeat(500) + ' ' + '`'.repeat(500) + '\n').repeat(100)
  const start = performance.now()
  const blocks = parseMarkdown(hostile)
  const elapsed = performance.now() - start
  assert.ok(blocks.length > 0)
  assert.ok(elapsed < 500, `Markdown parser took too long: ${elapsed.toFixed(1)}ms`)
  assert.ok(parseInline('**'.repeat(20000)).length > 0)
})

test('Flashcard drill session handles flip, AGAIN/FUZZY/KNOWN requeue, undo, and summary', () => {
  const cards = [
    { id: 'c1', question: 'Q1', answer: 'A1' },
    { id: 'c2', question: 'Q2', answer: 'A2' },
    { id: 'c3', question: 'Q3', answer: 'A3' },
    { id: 'c4', question: 'Q4', answer: 'A4' },
  ]
  let state = createDrillSession(cards)
  assert.equal(currentCard(state)?.id, 'c1')
  assert.equal(state.flipped, false)

  state = flipCard(state)
  assert.equal(state.flipped, true)

  // AGAIN re-inserts 2 cards later -> queue becomes [c2, c3, c1, c4]
  state = rateCurrentCard(state, 'AGAIN')
  assert.deepEqual(state.queue, ['c2', 'c3', 'c1', 'c4'])
  assert.equal(state.flipped, false)
  assert.deepEqual(state.weakIds, ['c1'])

  // Undo brings c1 back to front on back face with original counts
  state = undoRating(state)
  assert.deepEqual(state.queue, ['c1', 'c2', 'c3', 'c4'])
  assert.equal(state.flipped, true)
  assert.deepEqual(state.weakIds, [])
  assert.equal(state.counts.again, 0)

  // Rate c1 KNOWN, c2 FUZZY (tail), c3 AGAIN, c4 KNOWN
  state = rateCurrentCard(state, 'KNOWN')
  state = rateCurrentCard(state, 'FUZZY')
  assert.equal(state.queue[state.queue.length - 1], 'c2')
  state = rateCurrentCard(state, 'AGAIN')
  state = rateCurrentCard(state, 'KNOWN')

  // Clear remaining cards
  while (state.queue.length) state = rateCurrentCard(state, 'KNOWN')

  const summary = drillSummary(state)
  assert.equal(summary.completed, true)
  assert.equal(summary.cleared, 4)
  assert.equal(summary.firstKnown, 2)
  assert.equal(summary.accuracy, 50)
  assert.deepEqual(summary.weakCards.map(c => c.id), ['c2', 'c3'])
})

test('Flashcard shuffleRemaining preserves card set without duplicates', () => {
  const cards = ['a', 'b', 'c', 'd', 'e'].map(id => ({ id, question: id, answer: id }))
  let state = createDrillSession(cards)
  state = shuffleRemaining(state, () => 0.25)
  assert.equal(state.queue.length, 5)
  assert.deepEqual([...state.queue].sort(), ['a', 'b', 'c', 'd', 'e'])
})

test('Analytics computes streaks, material mastery, review urgency, and auto result card', () => {
  const streaks = computeStreaks([
    { day: '2026-11-28', recitations: 1, reviews: 0, focusMs: 0 },
    { day: '2026-11-29', recitations: 0, reviews: 1, focusMs: 0 },
    { day: '2026-11-30', recitations: 0, reviews: 0, focusMs: 0 },
    { day: '2026-12-01', recitations: 0, reviews: 0, focusMs: 60000 },
    { day: '2026-12-02', recitations: 1, reviews: 1, focusMs: 0 },
    { day: '2026-12-03', recitations: 0, reviews: 0, focusMs: 0 },
  ])
  assert.deepEqual(streaks, { current: 2, longest: 2, activeDays: 4 })

  const sampleReviews = [
    { id: '1', materialId: 'm1', title: '栈与队列', point: 'P1', due: '2026-12-01', dueNow: true, state: 'PENDING', rating: 'MISSED' },
    { id: '2', materialId: 'm1', title: '栈与队列', point: 'P2', due: '2026-12-03', dueNow: true, state: 'PENDING', rating: 'UNSURE' },
    { id: '3', materialId: 'm1', title: '栈与队列', point: 'P3', due: '2026-12-06', dueNow: false, state: 'MASTERED', rating: 'MASTERED' },
    { id: '4', materialId: 'm2', title: 'TCP协议', point: 'P4', due: '2026-12-08', dueNow: false, state: 'PENDING', rating: 'UNSURE' },
  ]
  const mastery = summarizeMaterialMastery(sampleReviews)
  assert.equal(mastery.length, 2)
  assert.equal(mastery[0].materialId, 'm2')
  assert.equal(mastery[0].rate, 0)
  assert.equal(mastery[1].materialId, 'm1')
  assert.equal(mastery[1].rate, 33)

  const urgency = classifyReviewUrgency(sampleReviews, '2026-12-03')
  assert.deepEqual(urgency, { overdue: 1, dueToday: 1, upcoming: 1, mastered: 1, total: 4, masteryRate: 25 })

  const card = buildAutoResultCard('RECITATION', '栈与队列', 'V2')
  assert.equal(card, '完成《栈与队列》费曼复述与自评 · V2')
  assert.ok(buildAutoResultCard('STUDY', 'x'.repeat(200)).length <= 120)
})

const guardedFiles = [
  '../student-web/src/components/MarkdownView.vue',
  '../admin-web/src/components/MarkdownView.vue',
  '../student-web/src/components/KnowledgePointEditor.vue',
  '../admin-web/src/components/KnowledgePointEditor.vue',
  '../student-web/src/components/FollowUpTraining.vue',
  '../student-web/src/components/FlashcardDrill.vue',
  '../student-web/src/pages/Recite.vue',
  '../student-web/src/pages/Library.vue',
  '../student-web/src/pages/Report.vue',
  '../student-web/src/pages/Review.vue',
  '../student-web/src/pages/Circle.vue',
  '../student-web/src/pages/Focus.vue',
  '../admin-web/src/components/ClassRecords.vue',
]
for (const filePath of guardedFiles) {
  const content = await readFile(new URL(filePath, import.meta.url), 'utf8')
  assert.ok(!/\bv-html\b/.test(content), `Security violation: v-html found in ${filePath}`)
}
passed++
console.log(`✓ Static XSS guard: zero v-html across ${guardedFiles.length} workbench files`)
console.log(`Phase 1 workbench tests passed (${passed} checks).`)
