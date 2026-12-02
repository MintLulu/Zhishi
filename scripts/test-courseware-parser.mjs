import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { createRequire } from 'node:module';

const require = createRequire(new URL('../student-web/package.json', import.meta.url));
let parseCourseware;
let coreModuleUrl;
try {
  const source = await readFile(new URL('../packages/web-api/courseware.ts', import.meta.url), 'utf8');
  const { default: ts } = await import('../student-web/node_modules/typescript/lib/typescript.js');
  const compiled = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } }).outputText;
  coreModuleUrl = 'data:text/javascript;base64,' + Buffer.from(compiled).toString('base64');
  ({ parseCourseware } = await import(coreModuleUrl));
} catch (error) {
  assert.fail(`课件解析模块应可导入：${error.message}`);
}
const { zipSync, unzip, strToU8, Zip, ZipDeflate, Unzip, UnzipInflate } = require('fflate');
const file = (name, data) => {
  const bytes = typeof data === 'string' ? strToU8(data) : data;
  return { name, size: bytes.byteLength, arrayBuffer: async () => Uint8Array.from(bytes).buffer };
};
const adapters = { unzip: (bytes, filter) => new Promise((resolve, reject) => {
  unzip(bytes, { filter }, (error, entries) => error ? reject(error) : resolve(entries));
}) };
const zip = (entries) => zipSync(Object.fromEntries(Object.entries(entries).map(([name, text]) => [name, strToU8(text)])));
const word = (body) => `<w:document xmlns:w="w"><w:body>${body}</w:body></w:document>`;
const slide = (body) => `<p:sld xmlns:p="p" xmlns:a="a"><p:cSld><p:spTree>${body}</p:spTree></p:cSld></p:sld>`;
const shape = (text, title = false) => `<p:sp>${title ? '<p:nvSpPr><p:nvPr><p:ph type="ctrTitle"/></p:nvPr></p:nvSpPr>' : ''}<p:txBody><a:p><a:r><a:t>${text}</a:t></a:r></a:p></p:txBody></p:sp>`;
let passed = 0;
async function test(name, fn) { await fn(); passed++; console.log(`PASS ${name}`); }

await test('UTF-8 text and Markdown preserve headings, normalize line endings and derive title', async () => {
  const result = await parseCourseware(file('课件.MD', '\ufeff# 软件工程\r\n\r\n\r\n需求分析\r第二行'));
  assert.equal(result.title, '软件工程');
  assert.equal(result.content, '# 软件工程\n\n需求分析\n第二行');
  assert.match(result.source, /课件.MD/);
  assert.match(result.summary, /软件工程|需求分析/);
  assert.equal(result.warning, '');
});
await test('empty and invalid UTF-8 text are rejected', async () => {
  await assert.rejects(parseCourseware(file('a.txt', ' \n\t')), /空|文字/);
  await assert.rejects(parseCourseware(file('a.txt', new Uint8Array([0xc3, 0x28]))), /UTF-8/);
  assert.equal((await parseCourseware(file('lesson.markdown', '正文'))).title, 'lesson');
});
await test('declared sizes are checked before reading and actual sizes are checked afterward', async () => {
  const unread = { name: 'huge.txt', size: 1024 * 1024 + 1, arrayBuffer: () => { throw Error('不应读取'); } };
  await assert.rejects(parseCourseware(unread), /1\s*MiB|1\s*MB/);
  await assert.rejects(parseCourseware({ ...unread, name: 'huge.pdf', size: 20 * 1024 * 1024 + 1 }), /20/);
  await assert.rejects(parseCourseware({ ...file('a.txt', '正文'), size: -1 }), /大小/);
  await assert.rejects(parseCourseware({ ...file('a.txt', '正文'), size: 1 }), /大小|不一致/);
});
await test('legacy Office and unsupported formats give usable Chinese errors', async () => {
  for (const name of ['old.doc', 'old.ppt']) await assert.rejects(parseCourseware(file(name, 'abc')), /另存.*docx|另存.*pptx/);
  await assert.rejects(parseCourseware(file('a.exe', 'abc')), /支持|格式/);
});
await test('PDF and OOXML require magic bytes', async () => {
  for (const name of ['x.pdf', 'x.docx', 'x.pptx']) await assert.rejects(parseCourseware(file(name, 'fake')), /格式|标识|损坏/);
});
await test('real DOCX paragraphs, headings, tabs, breaks and XML entities', async () => {
  const bytes = zip({ 'word/document.xml': word('<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>需求&amp;设计</w:t></w:r></w:p><w:p><w:r><w:t>第一段&#x4e2d;&#25991;</w:t><w:tab/><w:t>下一项</w:t><w:br/><w:t>&lt;完成&gt;</w:t></w:r></w:p>'), 'word/media/ignored.bin': 'ignored' });
  const result = await parseCourseware(file('lesson.docx', bytes), adapters);
  assert.equal(result.title, '需求&设计');
  assert.equal(result.content, '# 需求&设计\n第一段中文\t下一项\n<完成>');
  for (const [style, prefix] of [['标题', '#'], ['标题2', '##'], ['Heading9', '######']]) {
    const localized = zip({ 'word/document.xml': word('<w:p><w:pPr><w:pStyle w:val="' + style + '"/></w:pPr><w:r><w:t>本地标题</w:t></w:r></w:p>') });
    assert.equal((await parseCourseware(file('heading.docx', localized), adapters)).content, prefix + ' 本地标题');
  }
});
await test('real PPTX slides sort numerically and identify title placeholders', async () => {
  const result = await parseCourseware(file('slides.pptx', zip({
    'ppt/slides/slide10.xml': slide(shape('第十页', true) + shape('十页正文')),
    'ppt/slides/slide2.xml': slide(shape('第二页', true) + shape('二页正文')),
    'ppt/notesSlides/notesSlide1.xml': '<a:t>不读取备注</a:t>',
  })), adapters);
  assert.equal(result.title, '第二页');
  assert.equal(result.content, '## 第二页\n二页正文\n\n## 第十页\n十页正文');
});
await test('XML declarations with external entities are rejected without expansion', async () => {
  for (const prefix of ['<!DOCTYPE x SYSTEM "file:///etc/passwd">', '<!ENTITY x "evil">']) {
    await assert.rejects(parseCourseware(file('x.docx', zip({ 'word/document.xml': prefix + word('<w:p><w:r><w:t>x</w:t></w:r></w:p>') })), adapters), /XML|实体|DOCTYPE/);
  }
  await assert.rejects(parseCourseware(file('x.docx', zip({ 'word/document.xml': word('<w:p><w:t>broken</w:p>') })), adapters), /XML|损坏/);
});
await test('missing document content is rejected', async () => {
  await assert.rejects(parseCourseware(file('x.docx', zip({ 'other.xml': 'nothing' })), adapters), /正文|文字|课件/);
});
await test('ZIP rejects oversized ignored entries before invoking decompression', async () => {
  const bytes = zip({ 'word/document.xml': word('<w:p><w:t>安全</w:t></w:p>'), 'media.bin': 'x' });
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  for (let i = 0; i < bytes.length - 46; i++) if (view.getUint32(i, true) === 0x02014b50) view.setUint32(i + 24, 26 * 1024 * 1024, true);
  let invoked = false;
  await assert.rejects(parseCourseware(file('bomb.docx', bytes), { unzip: async () => { invoked = true; return {}; } }), /25|大小|解压/);
  assert.equal(invoked, false);
});
await test('ZIP rejects excessive entries and central/local size mismatches', async () => {
  const many = Object.fromEntries(Array.from({ length: 501 }, (_, i) => [`f${i}`, '']));
  await assert.rejects(parseCourseware(file('many.docx', zip(many)), adapters), /500|数量/);
  const bytes = zip({ 'word/document.xml': word('<w:p><w:t>x</w:t></w:p>') });
  new DataView(bytes.buffer).setUint32(22, 0, true);
  await assert.rejects(parseCourseware(file('broken.docx', bytes), adapters), /不一致|损坏|大小/);
});
await test('ZIP64 sentinels and combined inflated sizes are rejected before decompression', async () => {
  for (const field of ['uncompressed', 'compressed', 'offset']) {
    const bytes = zip({ 'word/document.xml': word('<w:p><w:t>正文</w:t></w:p>') });
    const view = new DataView(bytes.buffer);
    for (let i = 0; i < bytes.length - 46; i++) if (view.getUint32(i, true) === 0x02014b50) view.setUint32(i + ({ uncompressed: 24, compressed: 20, offset: 42 }[field]), 0xffffffff, true);
    let invoked = false;
    await assert.rejects(parseCourseware(file('zip64.docx', bytes), { unzip: async () => { invoked = true; return {}; } }), /ZIP64|25|大小/);
    assert.equal(invoked, false);
  }
  const bytes = zip({ 'word/document.xml': word('<w:p><w:t>正文</w:t></w:p>'), 'media1': 'a'.repeat(13 * 1024 * 1024), 'media2': 'b'.repeat(13 * 1024 * 1024) });
  let invoked = false;
  await assert.rejects(parseCourseware(file('combined.docx', bytes), { unzip: async () => { invoked = true; return {}; } }), /25|解压|大小/);
  assert.equal(invoked, false);
});
await test('data-descriptor ZIP flags cannot hide forged local size sentinels', async () => {
  const bytes = zip({ 'word/document.xml': word('<w:p><w:t>正文</w:t></w:p>') });
  const view = new DataView(bytes.buffer);
  view.setUint16(6, view.getUint16(6, true) | 8, true);
  view.setUint32(22, 0xffffffff, true);
  for (let i = 0; i < bytes.length - 46; i++) if (view.getUint32(i, true) === 0x02014b50) view.setUint16(i + 8, view.getUint16(i + 8, true) | 8, true);
  await assert.rejects(parseCourseware(file('forged.docx', bytes), adapters), /ZIP64|大小|不一致|损坏/);
});
await test('high-nesting and long malformed XML terminate with readable errors', async () => {
  for (const xml of ['<w:p>'.repeat(300) + '<w:t>x</w:t>' + '</w:p>'.repeat(300), '<w:document attr="' + ' '.repeat(100000)]) {
    await assert.rejects(parseCourseware(file('bad.docx', zip({ 'word/document.xml': xml })), adapters), /XML|损坏/);
  }
});
await test('XML requires one root and forbids literal markup inside attributes', async () => {
  const body = word('<w:p><w:t>正文</w:t></w:p>');
  for (const xml of [body + body, 'unexpected' + body, body + 'unexpected', '<w:document x="<">' + '<w:p><w:t>正文</w:t></w:p></w:document>']) {
    await assert.rejects(parseCourseware(file('bad.docx', zip({ 'word/document.xml': xml })), adapters), /XML|损坏/);
  }
});
await test('ZIP filter binds entries to central metadata and rejects unknown or repeated names', async () => {
  const bytes = zip({ 'word/document.xml': word('<w:p><w:t>x</w:t></w:p>') });
  const abuse = (...entries) => ({ unzip: async (_, filter) => { entries.forEach(filter); return {}; } });
  await assert.rejects(parseCourseware(file('x.docx', bytes), abuse({ name: 'unknown', size: 1, originalSize: 1 })), /元数据|目录|不一致/);
  await assert.rejects(parseCourseware(file('x.docx', bytes), abuse({ name: 'word/document.xml', size: 1, originalSize: 1 })), /元数据|大小|不一致/);
  await assert.rejects(parseCourseware(file('x.docx', bytes), abuse({ name: 'word/document.xml', size: NaN })), /元数据|大小|不一致/);
  await assert.rejects(parseCourseware(file('x.docx', bytes), abuse({ name: 'word/document.xml', originalSize: NaN })), /元数据|大小|不一致/);
  await assert.rejects(parseCourseware(file('x.docx', bytes), abuse({ name: 'word/document.xml' }, { name: 'word/document.xml' })), /重复/);
});
await test('real data-descriptor ZIP works with absent streaming size metadata', async () => {
  const chunks = [];
  const writer = new Zip((error, data) => { if (error) throw error; chunks.push(data); });
  const entry = new ZipDeflate('word/document.xml');
  writer.add(entry);
  entry.push(strToU8(word('<w:p><w:t>流式描述符正文</w:t></w:p>')), true);
  writer.end();
  const bytes = Buffer.concat(chunks);
  const streaming = { unzip: async (data, filter) => {
    const entries = {};
    const reader = new Unzip((entry) => {
      if (!filter({ name: entry.name, size: entry.size, originalSize: entry.originalSize })) return;
      const parts = [];
      entry.ondata = (error, chunk, final) => {
        if (error) throw error;
        parts.push(chunk);
        if (final) entries[entry.name] = Buffer.concat(parts);
      };
      entry.start();
    });
    reader.register(UnzipInflate);
    reader.push(data, true);
    return entries;
  } };
  assert.equal((await parseCourseware(file('descriptor.docx', bytes), streaming)).content, '流式描述符正文');
});
await test('16000 character boundary truncates without broken surrogate pairs', async () => {
  assert.equal((await parseCourseware(file('a.txt', 'a'.repeat(16000)))).warning, '');
  const result = await parseCourseware(file('a.txt', 'a'.repeat(15999) + '😀END'));
  assert.ok(result.content.length <= 16000);
  assert.ok(!/[\uD800-\uDBFF]$/.test(result.content));
  assert.match(result.warning, /截|16000/);
});
await test('long content truncates on nearby paragraph and sentence boundaries', async () => {
  const paragraph = await parseCourseware(file('a.txt', 'a'.repeat(15000) + '\n' + 'b'.repeat(2000)));
  assert.equal(paragraph.content, 'a'.repeat(15000));
  const sentence = await parseCourseware(file('a.txt', 'a'.repeat(15000) + '。' + 'b'.repeat(2000)));
  assert.equal(sentence.content, 'a'.repeat(15000) + '。');
  const english = await parseCourseware(file('a.txt', 'a'.repeat(15000) + '. ' + 'b'.repeat(2000)));
  assert.equal(english.content, 'a'.repeat(15000) + '.');
});
await test('PDF adapter receives page cap and produces visible partial/scan warnings', async () => {
  const result = await parseCourseware(file('x.pdf', '%PDF-1.7\n'), { extractPdf: async (_, maxPages) => {
    assert.equal(maxPages, 80); return { content: 'PDF正文', pages: 80, totalPages: 120 };
  } });
  assert.equal(result.content, 'PDF正文');
  assert.match(result.warning, /80/);
  await assert.rejects(parseCourseware(file('scan.pdf', '%PDF-1.7\n'), { extractPdf: async () => ({ content: '', pages: 1, totalPages: 1 }) }), /扫描|OCR|文字/);
});
await test('production streaming adapter rejects forged expansion sizes during inflate', async () => {
  const { default: ts } = await import('../student-web/node_modules/typescript/lib/typescript.js');
  const wrapper = (await readFile(new URL('../student-web/src/courseware.ts', import.meta.url), 'utf8'))
    .replace("'../../packages/web-api/courseware'", JSON.stringify(coreModuleUrl))
    .replace("import('fflate')", 'import(' + JSON.stringify(new URL('../student-web/node_modules/fflate/esm/browser.js', import.meta.url).href) + ')');
  const compiled = ts.transpileModule(wrapper, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } }).outputText;
  const production = await import('data:text/javascript;base64,' + Buffer.from(compiled).toString('base64'));
  const normal = zip({ 'word/document.xml': word('<w:p><w:t>实际适配器正文</w:t></w:p>') });
  assert.equal((await production.parseCourseware(file('normal.docx', normal))).content, '实际适配器正文');
  const bytes = zip({ 'word/document.xml': 'a'.repeat(26 * 1024 * 1024) });
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  view.setUint32(22, 1, true);
  for (let i = 0; i < bytes.length - 46; i++) {
    if (view.getUint32(i, true) === 0x02014b50) view.setUint32(i + 24, 1, true);
  }
  await assert.rejects(production.parseCourseware(file('forged.docx', bytes)), /实际解压.*25|25.*MiB/);
});
await test('normalize handles long whitespace runs linearly without backtracking', async () => {
  const start = performance.now();
  assert.equal((await parseCourseware(file('spaces.txt', ' '.repeat(200_000) + 'a'))).content, 'a');
  assert.equal((await parseCourseware(file('nl-spaces.txt', '\n' + ' '.repeat(200_000) + 'a'))).content, 'a');
  assert.ok(performance.now() - start < 250);
});
await test('nested DOCX paragraphs inside shapes or text boxes preserve outer text', async () => {
  const nested = word('<w:p><w:r><w:t>外层段落前 </w:t></w:r><w:txbxContent><w:p><w:r><w:t>文本框内容</w:t></w:r></w:p></w:txbxContent><w:r><w:t>外层段落后</w:t></w:r></w:p>');
  const result = await parseCourseware(file('nested.docx', zip({ 'word/document.xml': nested })), adapters);
  assert.equal(result.content, '文本框内容\n外层段落前 外层段落后');
});
console.log(`Courseware parser: ${passed} checks passed.`);
