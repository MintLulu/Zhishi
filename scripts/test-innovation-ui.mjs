import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { createRequire } from 'node:module'

const require = createRequire(new URL('../student-web/package.json', import.meta.url))
const ts = require('typescript')
const source = await readFile(new URL('../student-web/src/learning/highlights.ts', import.meta.url), 'utf8')
const { outputText } = ts.transpileModule(source, {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ES2022 },
})
const { highlightKeywords } = await import('data:text/javascript;base64,' + Buffer.from(outputText).toString('base64'))

for (const [text, words, expected] of [
  ['ＡＰＩ是一种接口规范', ['API'], ['ＡＰＩ']],
  ['cache nocache cacheable CACHE', ['cache'], ['cache', 'CACHE']],
  ['缓存命中与缓存', ['缓存', '缓存命中'], ['缓存命中', '缓存']],
  ['😀 cafe\u0301 与 Café', ['café'], ['cafe\u0301', 'Café']],
  ['<img src=x onerror=alert(1)> 缓存', ['缓存'], ['缓存']],
  ['原始正文没有需要高亮的内容', [], []],
  ['', ['缓存'], []],
]) {
  const segments = highlightKeywords(text, words)
  assert.equal(segments.map(segment => segment.text).join(''), text, 'Original text must be preserved')
  assert.deepEqual(segments.filter(segment => segment.highlight).map(segment => segment.text), expected)
}
console.log('7 keyword highlight cases passed, preserving raw text and server-style boundaries.')
