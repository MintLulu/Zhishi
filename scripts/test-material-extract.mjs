import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

// 与 test-courseware-parser.mjs 相同的“读取 TS 源码并转译后导入”方式，避免引入构建器。
const source = await readFile(new URL('../packages/web-api/extract.ts', import.meta.url), 'utf8');
const { default: ts } = await import('../student-web/node_modules/typescript/lib/typescript.js');
const compiled = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } }).outputText;
const moduleUrl = 'data:text/javascript;base64,' + Buffer.from(compiled).toString('base64');
const { ExtractRunner, joinBlocks, isAbort } = await import(moduleUrl);

const file = (name) => new File(['x'], name);
const block = (text, source = '第1页', kind = 'OCR', continuation) => ({ source, kind, text, continuation, reviewLines: [], confidence: null });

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

await test('joinBlocks 按 continuation 拼接：续段直接追加、独立块加换行、首块不加', async () => {
  // 文档示例：同源三块 "甲 "(false) / " 乙"(true) / "丙"(false) → "甲  乙\n丙"，中间空格保留
  assert.equal(
    joinBlocks([block('甲 ', '正文', 'TEXT', false), block(' 乙', '正文', 'TEXT', true), block('丙', '正文', 'TEXT', false)]),
    '甲  乙\n丙',
  );
  // 跨批长正文续段：首块 false + 续段 true → 直接拼接，不补换行
  assert.equal(joinBlocks([block('长文前半', '正文', 'TEXT', false), block('长文后半', '正文', 'TEXT', true)]), '长文前半长文后半');
  // 同 source 独立表格行（都 false）→ 换行分隔
  assert.equal(joinBlocks([block('第1行', '工作表 1', 'TEXT', false), block('第2行', '工作表 1', 'TEXT', false)]), '第1行\n第2行');
  // 不同来源（都 false）→ 换行分隔
  assert.equal(joinBlocks([block('正文', '正文', 'TEXT', false), block('配图文字', '正文 · 配图', 'OCR', false)]), '正文\n配图文字');
  // 旧版缺失/null 字段 → 视为独立块加换行（近似预览）
  assert.equal(joinBlocks([block('旧版块一', 'x'), block('旧版块二', 'y')]), '旧版块一\n旧版块二');
  assert.equal(joinBlocks([block('旧版块一', 'x', 'TEXT', null), block('旧版块二', 'y', 'TEXT', null)]), '旧版块一\n旧版块二');
  // 不 strip 块末尾空格，切分处空格保留；块自身换行与空格原样保留
  assert.equal(joinBlocks([block('第1页  ', '第 1 页', 'TEXT', false), block('续段', '第 1 页', 'TEXT', true)]), '第1页  续段');
  assert.equal(joinBlocks([block('a  \nb', 'x', 'TEXT', false), block('c', 'y', 'TEXT', false)]), 'a  \nb\nc');
  // 空块与新批次边界不额外换行
  assert.equal(joinBlocks([block('', 'x', 'TEXT', false), block('b', 'y', 'TEXT', true)]), 'b');
  assert.equal(joinBlocks([]), '');
});

console.log(`Material extract: ${passed} checks passed.`);
