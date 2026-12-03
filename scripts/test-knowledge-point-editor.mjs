import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { createRequire } from 'node:module'

const require = createRequire(new URL('../student-web/package.json', import.meta.url))
const ts = require('typescript')

// Execute the actual SFC setup script with Vue's real reactivity. Only the
// compiler macros are supplied by this harness, as they normally are by Vue.
async function loadTs(relativePath) {
  const source = await readFile(new URL(relativePath, import.meta.url), 'utf8')
  const script = source.match(/<script setup lang="ts">([\s\S]*?)<\/script>/)?.[1]
  assert.ok(script, `Missing TypeScript setup script in ${relativePath}`)
  const compiled = ts.transpileModule(script, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  }).outputText
  const setup = new Function('require', 'exports', 'defineProps', 'defineEmits', compiled +
    '\nreturn { rows, newPoint, bulkMode, bulkText, autoCount, validCount, switchMode, addPoint, move, removeRow, submit }')
  return points => {
    const events = []
    const editor = setup(require, {}, () => ({ points }), () => (...args) => events.push(args))
    return { ...editor, events }
  }
}

let passed = 0
let failed = 0
function test(name, fn) {
  try {
    fn()
    passed++
    console.log(`✓ ${name}`)
  } catch (error) {
    failed++
    console.error(`✗ ${name}`)
    console.error(error)
  }
}

for (const app of ['student-web', 'admin-web']) {
  const createEditor = await loadTs(`../${app}/src/components/KnowledgePointEditor.vue`)
  const points = [
    { id: 'auto-1', pointText: '栈的规则', origin: 'AUTO' },
    { id: 'manual-2', pointText: '队列的规则', origin: 'MANUAL' },
    { id: 'removed-3', pointText: '待删除知识点', origin: 'MANUAL' },
  ]

  test(`${app}: clicking the active card mode preserves edits, additions, deletions, order and IDs`, () => {
    const editor = createEditor(points)
    editor.rows.value[0].pointText = '栈仅允许从栈顶操作'
    editor.removeRow(2)
    editor.newPoint.value = '哈希冲突'
    editor.addPoint()
    editor.move(2, -1)
    const originalRows = [...editor.rows.value]

    editor.switchMode(false)
    editor.switchMode(false)

    assert.deepEqual(editor.rows.value.map(row => row.pointText), ['栈仅允许从栈顶操作', '哈希冲突', '队列的规则'])
    editor.rows.value.forEach((row, index) => assert.equal(row, originalRows[index]))
    assert.equal(editor.autoCount.value, 1)
    editor.submit()
    assert.deepEqual(editor.events, [['save', [
      { id: 'auto-1', pointText: '栈仅允许从栈顶操作' },
      { pointText: '哈希冲突' },
      { id: 'manual-2', pointText: '队列的规则' },
    ]]])
  })

  test(`${app}: clicking the active bulk mode preserves the typed draft and saves it`, () => {
    const editor = createEditor(points)
    editor.switchMode(true)
    editor.bulkText.value = ' 队列的规则 \n\n栈的规则\n批量新知识点  '

    editor.switchMode(true)
    editor.switchMode(true)

    assert.equal(editor.bulkText.value, ' 队列的规则 \n\n栈的规则\n批量新知识点  ')
    assert.equal(editor.validCount.value, 3)
    editor.submit()
    assert.deepEqual(editor.events, [['save', [
      { id: 'manual-2', pointText: '队列的规则' },
      { id: 'auto-1', pointText: '栈的规则' },
      { pointText: '批量新知识点' },
    ]]])
    assert.equal(editor.rows.value[1].origin, 'AUTO')
  })

  test(`${app}: actual mode changes sync drafts and retain existing IDs and AUTO origins`, () => {
    const editor = createEditor(points)
    editor.rows.value[0].pointText = '修改后的栈规则'
    const originalAutoRow = editor.rows.value[0]

    editor.switchMode(true)
    assert.equal(editor.bulkMode.value, true)
    assert.equal(editor.bulkText.value, '修改后的栈规则\n队列的规则\n待删除知识点')
    editor.bulkText.value = '队列的规则\n 修改后的栈规则 \n新增知识点'
    editor.switchMode(false)

    assert.equal(editor.bulkMode.value, false)
    assert.equal(editor.rows.value[1], originalAutoRow)
    assert.equal(editor.rows.value[1].id, 'auto-1')
    assert.equal(editor.rows.value[1].origin, 'AUTO')
    assert.equal(editor.rows.value[2].origin, 'MANUAL')
    editor.submit()
    assert.deepEqual(editor.events, [['save', [
      { id: 'manual-2', pointText: '队列的规则' },
      { id: 'auto-1', pointText: '修改后的栈规则' },
      { pointText: '新增知识点' },
    ]]])
  })
}

console.log(`Knowledge point editor tests: ${passed} passed, ${failed} failed.`)
if (failed) process.exitCode = 1
