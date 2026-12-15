import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

// 与 test-courseware-parser.mjs 相同的“读取 TS 源码并转译后导入”方式，避免引入构建器。
const source = await readFile(new URL('../packages/web-api/extract.ts', import.meta.url), 'utf8');
const { default: ts } = await import('../student-web/node_modules/typescript/lib/typescript.js');
const compiled = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } }).outputText;
const moduleUrl = 'data:text/javascript;base64,' + Buffer.from(compiled).toString('base64');
const { ExtractRunner, joinBlocks, isAbort } = await import(moduleUrl);

const file = (name) => new File(['x'], name);
const block = (text, source = '第1页', kind = 'OCR') => ({ source, kind, text, reviewLines: [], confidence: null });

let passed = 0;
async function test(name, fn) { await fn(); passed++; console.log(`PASS ${name}`); }

await test('单批解析即完成，保留块顺序', async () => {
  const batch = async () => ({ blocks: [block('第一段')], warnings: [], nextOffset: null });
  const runner = new ExtractRunner(file('a.png'), 'AUTO', batch);
  await runner.run();
  assert.equal(runner.done, true);
  assert.deepEqual(runner.blocks.map(b => b.text), ['第一段']);
  assert.deepEqual(runner.warnings, []);
});

await test('nextOffset 续读多批，按 offset 顺序累计，空块仍可继续', async () => {
  const plan = {
    0: { blocks: [block('一')], warnings: [], nextOffset: 4 },
    4: { blocks: [block('二')], warnings: ['本批含手写'], nextOffset: 9 },
    9: { blocks: [], warnings: ['末批无文字'], nextOffset: null },
  };
  const batch = async (_f, _m, offset) => plan[offset];
  const runner = new ExtractRunner(file('a.png'), 'AUTO', batch);
  await runner.run();
  assert.equal(runner.done, true);
  assert.deepEqual(runner.blocks.map(b => b.text), ['一', '二']);
  assert.deepEqual(runner.warnings, ['本批含手写', '末批无文字']);
});

await test('失败保留已取得结果，重试从失败 offset 续读且不重复', async () => {
  let failOnce = true;
  const batch = async (_f, _m, offset) => {
    if (offset === 0) return { blocks: [block('一')], warnings: [], nextOffset: 4 };
    if (offset === 4 && failOnce) { failOnce = false; throw new Error('临时失败'); }
    return { blocks: [block('二')], warnings: [], nextOffset: null };
  };
  const runner = new ExtractRunner(file('a.png'), 'AUTO', batch);
  await assert.rejects(runner.run(), /临时失败/);
  assert.equal(runner.done, false);
  assert.deepEqual(runner.blocks.map(b => b.text), ['一']); // 部分结果保留
  assert.equal(runner.error, '临时失败');
  await runner.run(); // 重试
  assert.equal(runner.done, true);
  assert.deepEqual(runner.blocks.map(b => b.text), ['一', '二']); // 无重复
});

await test('取消时中止并识别为 AbortError/ExtractCancelled', async () => {
  const controller = new AbortController();
  const batch = async () => { controller.abort(); throw new DOMException('Aborted', 'AbortError'); };
  const runner = new ExtractRunner(file('a.png'), 'AUTO', batch);
  await assert.rejects(runner.run(controller.signal), (error) => isAbort(error) || error.name === 'ExtractCancelled');
  assert.equal(runner.done, false);
});

await test('nextOffset 不前移时抛出可读错误', async () => {
  const batch = async () => ({ blocks: [block('一')], warnings: [], nextOffset: 0 });
  const runner = new ExtractRunner(file('a.png'), 'AUTO', batch);
  await assert.rejects(runner.run(), /续读位置异常/);
});

await test('joinBlocks 统一单换行分隔、不裁剪空白、不假设同源续段', async () => {
  // 统一单换行分隔；同 source 也不直接拼接，避免把 XLSX 独立行等错误粘连
  assert.equal(joinBlocks([block('第一段是长文', '正文'), block('本的延续', '正文')]), '第一段是长文\n本的延续');
  // 不 strip 块末尾空格，单换行分隔
  assert.equal(joinBlocks([block('第1页  ', '第 1 页'), block('第2页', '第 2 页')]), '第1页  \n第2页');
  // 块自身换行与空格原样保留
  assert.equal(joinBlocks([block('a  \nb', 'x'), block('c', 'y')]), 'a  \nb\nc');
  assert.equal(joinBlocks([]), '');
});

console.log(`Material extract: ${passed} checks passed.`);
