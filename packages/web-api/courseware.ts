/** Environment-neutral courseware extraction. Binary decoders are supplied by the caller. */
export type CoursewareFile = { name: string; size: number; arrayBuffer(): Promise<ArrayBuffer> };
export type ZipEntry = { name: string; size?: number; originalSize?: number };
export type CoursewareAdapters = {
  unzip?: (bytes: Uint8Array, filter: (entry: ZipEntry) => boolean) => Promise<Record<string, Uint8Array>>;
  extractPdf?: (bytes: Uint8Array, maxPages: number) => Promise<{ content: string; pages: number; totalPages: number }>;
};

const MIB = 1024 * 1024;
const MAX_EXPANDED = 25 * MIB;
function fail(message: string): never { throw new Error(message); }
function utf8(bytes: Uint8Array): string {
  try { return new TextDecoder('utf-8', { fatal: true }).decode(bytes); }
  catch { return fail('课件文字必须使用有效的 UTF-8 编码，请转换编码后重试。'); }
}
function normalize(text: string): string {
  const lines = text.replace(/\r\n?/g, '\n').trim().split('\n');
  const cleaned: string[] = [];
  let blank = false;
  for (const line of lines) {
    let end = line.length;
    while (end > 0 && (line[end - 1] === ' ' || line[end - 1] === '\t')) end--;
    if (end === 0) {
      if (cleaned.length && !blank) { cleaned.push(''); blank = true; }
    } else {
      cleaned.push(line.slice(0, end));
      blank = false;
    }
  }
  return cleaned.join('\n');
}
function selected(name: string, ext: string): boolean {
  return ext === 'docx' ? name === 'word/document.xml' : /^ppt\/slides\/slide[1-9][0-9]*\.xml$/.test(name);
}
type CentralEntry = { name: string; size: number; originalSize: number; crc: number };

/** Read metadata only; never inflate unselected ZIP members or trust local sizes alone. */
function inspectZip(bytes: Uint8Array): Map<string, CentralEntry> {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const bad = () => fail('课件 ZIP 结构损坏、大小不一致或使用了不支持的 ZIP64 格式。');
  let end = -1;
  for (let i = bytes.length - 22; i >= Math.max(0, bytes.length - 65557); i--) {
    if (view.getUint32(i, true) === 0x06054b50 && i + 22 + view.getUint16(i + 20, true) === bytes.length) { end = i; break; }
  }
  if (end < 0) return bad();
  const count = view.getUint16(end + 10, true);
  if (count > 500) fail('课件 ZIP 条目数量超过 500 个。');
  if (view.getUint16(end + 4, true) || view.getUint16(end + 6, true) || view.getUint16(end + 8, true) !== count) return bad();
  const length = view.getUint32(end + 12, true);
  const start = view.getUint32(end + 16, true);
  if (start + length !== end || start === 0xffffffff || length === 0xffffffff) return bad();
  const entries = new Map<string, CentralEntry>();
  const ranges: Array<[number, number]> = [];
  let offset = start, total = 0;
  for (let i = 0; i < count; i++) {
    if (offset + 46 > end || view.getUint32(offset, true) !== 0x02014b50) return bad();
    const flags = view.getUint16(offset + 8, true), method = view.getUint16(offset + 10, true);
    const crc = view.getUint32(offset + 16, true), size = view.getUint32(offset + 20, true), originalSize = view.getUint32(offset + 24, true);
    const nameLength = view.getUint16(offset + 28, true), extraLength = view.getUint16(offset + 30, true), commentLength = view.getUint16(offset + 32, true);
    const local = view.getUint32(offset + 42, true);
    if (originalSize > MAX_EXPANDED || (total += originalSize) > MAX_EXPANDED) fail('课件解压后大小超过 25 MiB，请拆分课件。');
    if (size === 0xffffffff || local === 0xffffffff || flags & 1 || (method !== 0 && method !== 8) || view.getUint16(offset + 34, true)) return bad();
    if (offset + 46 + nameLength + extraLength + commentLength > end || local + 30 > start) return bad();
    const name = utf8(bytes.subarray(offset + 46, offset + 46 + nameLength));
    if (!name || entries.has(name) || name.includes('\0')) return bad();
    if (view.getUint32(local, true) !== 0x04034b50 || view.getUint16(local + 6, true) !== flags || view.getUint16(local + 8, true) !== method) return bad();
    const localNameLength = view.getUint16(local + 26, true), localExtraLength = view.getUint16(local + 28, true);
    const dataStart = local + 30 + localNameLength + localExtraLength;
    if (dataStart + size > start || utf8(bytes.subarray(local + 30, local + 30 + localNameLength)) !== name) return bad();
    for (const [position, expected] of [[14, crc], [18, size], [22, originalSize]]) {
      const actual = view.getUint32(local + position, true);
      // Streaming writers may leave these fields zero until the data descriptor.
      if (actual !== expected && (!(flags & 8) || actual !== 0)) return bad();
    }
    // ZIP64 extra fields are rejected even when a forged normal-sized header is supplied.
    for (const [extraStart, extraEnd] of [[offset + 46 + nameLength, offset + 46 + nameLength + extraLength], [local + 30 + localNameLength, dataStart]]) {
      let p = extraStart;
      while (p < extraEnd) {
        if (p + 4 > extraEnd) return bad();
        const id = view.getUint16(p, true), n = view.getUint16(p + 2, true);
        if (id === 1 || p + 4 + n > extraEnd) return bad();
        p += 4 + n;
      }
    }
    ranges.push([local, dataStart + size]);
    entries.set(name, { name, size, originalSize, crc });
    offset += 46 + nameLength + extraLength + commentLength;
  }
  if (offset !== end) return bad();
  ranges.sort((a, b) => a[0] - b[0]);
  for (let i = 1; i < ranges.length; i++) if (ranges[i][0] < ranges[i - 1][1]) return bad();
  return entries;
}

function entities(text: string): string {
  const named: Record<string, string> = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" };
  let result = '', from = 0;
  for (let i = 0; i < text.length; i++) {
    if (text[i] !== '&') continue;
    result += text.slice(from, i);
    let end = i + 1;
    while (end < text.length && end - i <= 16 && text[end] !== ';') end++;
    if (text[end] !== ';') fail('课件 XML 实体损坏。');
    const name = text.slice(i + 1, end);
    let value = named[name];
    if (!value && /^#(?:[0-9]+|x[0-9a-f]+)$/i.test(name)) {
      const code = name[1].toLowerCase() === 'x' ? parseInt(name.slice(2), 16) : Number(name.slice(1));
      if (code === 9 || code === 10 || code === 13 || (code >= 32 && code <= 0x10ffff && !(code >= 0xd800 && code <= 0xdfff))) value = String.fromCodePoint(code);
    }
    if (!value) fail('课件 XML 包含不支持的实体。');
    result += value; i = end; from = end + 1;
  }
  return result + text.slice(from);
}

type XmlHandler = { open(name: string, attrs: Record<string, string>): void; close(name: string): void; text(value: string): void };
/** Linear lexical scan with bounded nesting; no DOM, DTD, external entity or dynamic regex. */
function scanXml(xml: string, handler: XmlHandler): void {
  const stack: string[] = [];
  const malformed = () => fail('课件 XML 结构损坏，无法读取正文。');
  let i = 0, rootSeen = false;
  const nameChar = (c: string | undefined) => !!c && /[A-Za-z0-9_.:\-]/.test(c);
  const space = (c: string | undefined) => !!c && /\s/.test(c);
  const readName = () => { const start = i; while (nameChar(xml[i])) i++; if (start === i) malformed(); return xml.slice(start, i); };
  while (i < xml.length) {
    if (xml[i] !== '<') {
      const end = xml.indexOf('<', i), stop = end < 0 ? xml.length : end;
      const value = entities(xml.slice(i, stop));
      if (!stack.length && value.trim()) malformed();
      handler.text(value); i = stop; continue;
    }
    if (xml.startsWith('<!--', i)) { const end = xml.indexOf('-->', i + 4); if (end < 0) malformed(); i = end + 3; continue; }
    if (xml.startsWith('<![CDATA[', i)) { const end = xml.indexOf(']]>', i + 9); if (end < 0 || !stack.length) malformed(); handler.text(xml.slice(i + 9, end)); i = end + 3; continue; }
    if (xml.startsWith('<?', i)) { const end = xml.indexOf('?>', i + 2); if (end < 0) malformed(); i = end + 2; continue; }
    if (xml.startsWith('<!', i)) fail('课件 XML 禁止 DOCTYPE、ENTITY 和外部实体声明。');
    i++;
    if (xml[i] === '/') {
      i++; const name = readName(); while (space(xml[i])) i++;
      if (xml[i++] !== '>' || stack.pop() !== name) malformed();
      handler.close(name); continue;
    }
    const name = readName(), attrs: Record<string, string> = Object.create(null);
    while (true) {
      const before = i;
      while (space(xml[i])) i++;
      if (xml[i] === '>' || xml[i] === '/') break;
      if (before === i) malformed();
      const attr = readName(); while (space(xml[i])) i++;
      if (xml[i++] !== '=') malformed();
      while (space(xml[i])) i++;
      const quote = xml[i++]; if (quote !== '"' && quote !== "'") malformed();
      const end = xml.indexOf(quote, i); if (end < 0 || Object.prototype.hasOwnProperty.call(attrs, attr)) malformed();
      const raw = xml.slice(i, end);
      if (raw.includes('<')) malformed();
      attrs[attr] = entities(raw); i = end + 1;
    }
    const self = xml[i] === '/'; if (self) i++;
    if (xml[i++] !== '>') malformed();
    if (!stack.length) { if (rootSeen) malformed(); rootSeen = true; }
    handler.open(name, attrs);
    if (self) handler.close(name); else { stack.push(name); if (stack.length > 256) malformed(); }
  }
  if (stack.length || !rootSeen) malformed();
}

function officeText(xml: string, ext: string): string {
  const output: string[] = [];
  const stack: Array<{ text: string; heading: number }> = [];
  let textDepth = 0, shapeTitle = false;
  const tag = ext === 'docx' ? 'w:p' : 'a:p';
  scanXml(xml, {
    open(name, attrs) {
      if (name === 'p:sp') shapeTitle = false;
      if (name === 'p:ph' && (attrs.type === 'title' || attrs.type === 'ctrTitle')) shapeTitle = true;
      if (name === tag) stack.push({ text: '', heading: ext === 'pptx' && shapeTitle ? 2 : 0 });
      const paragraph = stack[stack.length - 1];
      if (paragraph && name === 'w:pStyle') {
        const style = attrs['w:val'] || '';
        const match = /^(?:Heading|标题)\s*([1-9])?$/i.exec(style);
        if (match) paragraph.heading = Math.min(6, Number(match[1] || 1));
      }
      if (paragraph && (name === 'w:t' || name === 'a:t')) textDepth++;
      if (paragraph && name === 'w:tab') paragraph.text += '\t';
      if (paragraph && (name === 'w:br' || name === 'a:br' || name === 'w:cr')) paragraph.text += '\n';
    },
    close(name) {
      if (name === 'w:t' || name === 'a:t') textDepth = Math.max(0, textDepth - 1);
      if (name === tag && stack.length) {
        const closed = stack.pop()!;
        const text = closed.text.trim();
        if (text) output.push((closed.heading ? '#'.repeat(closed.heading) + ' ' : '') + text);
      }
    },
    text(value) { const paragraph = stack[stack.length - 1]; if (paragraph && textDepth) paragraph.text += value; },
  });
  return output.join('\n');
}

export async function parseCourseware(file: CoursewareFile, adapters: CoursewareAdapters = {}): Promise<{ title: string; content: string; source: string; summary: string; warning: string }> {
  const ext = file.name.split('.').pop()?.toLowerCase() || '';
  if (ext === 'doc' || ext === 'ppt') fail(`旧版 .${ext} 暂不支持，请在 Office 中另存为 .${ext}x 后上传。`);
  if (!['txt', 'md', 'markdown', 'pdf', 'docx', 'pptx'].includes(ext)) fail('不支持此课件格式，请上传 TXT、Markdown、PDF、DOCX 或 PPTX。');
  const limit = ['txt', 'md', 'markdown'].includes(ext) ? MIB : 20 * MIB;
  if (!Number.isSafeInteger(file.size) || file.size < 0) fail('课件文件大小无效。');
  if (file.size > limit) fail(`课件文件大小不得超过 ${limit / MIB} MiB。`);
  const bytes = new Uint8Array(await file.arrayBuffer());
  if (bytes.byteLength !== file.size || bytes.byteLength > limit) fail('课件实际大小与文件声明不一致或超过大小限制。');
  let content = '';
  const warnings: string[] = [];
  if (ext === 'pdf') {
    if (bytes.length < 5 || String.fromCharCode(...bytes.subarray(0, 5)) !== '%PDF-') fail('PDF 文件标识不正确，文件可能损坏。');
    if (!adapters.extractPdf) fail('当前环境未启用 PDF 解析，请转换为文字课件。');
    const result = await adapters.extractPdf(bytes, 80);
    content = result.content;
    if (result.totalPages > result.pages) warnings.push(`PDF 共 ${result.totalPages} 页，仅提取前 ${result.pages} 页（最多 80 页）。`);
    if (!content.trim()) fail('PDF 未提取到文字，可能是扫描件，请先进行 OCR 文字识别后重试。');
  } else if (ext === 'docx' || ext === 'pptx') {
    if (bytes.length < 4 || bytes[0] !== 0x50 || bytes[1] !== 0x4b || bytes[2] !== 3 || bytes[3] !== 4) fail('Office 课件文件标识不正确，文件可能损坏。');
    const metadata = inspectZip(bytes);
    if (!adapters.unzip) fail('当前环境未启用 Office 课件解析。');
    let count = 0, total = 0;
    const seen = new Set<string>();
    const entries = await adapters.unzip(bytes, (entry) => {
      if (++count > 500) fail('课件 ZIP 条目数量超过 500 个。');
      const expected = metadata.get(entry.name);
      if (!expected) fail('课件 ZIP 条目不存在于中央目录，元数据不一致。');
      if (seen.has(entry.name)) fail('课件 ZIP 中发现重复条目。');
      seen.add(entry.name);
      // Streaming ZIP readers leave descriptor sizes undefined. The inspected
      // central directory supplies their budget; supplied values must match it.
      if ((entry.size !== undefined && entry.size !== expected.size) || (entry.originalSize !== undefined && entry.originalSize !== expected.originalSize)) fail('课件 ZIP 条目大小与中央目录元数据不一致。');
      if (expected.originalSize > MAX_EXPANDED || (total += expected.originalSize) > MAX_EXPANDED) fail('课件解压后大小超过 25 MiB。');
      return selected(entry.name, ext);
    });
    const names = Object.keys(entries).filter(name => selected(name, ext));
    names.sort((a, b) => ext === 'pptx' ? Number(a.slice(16, -4)) - Number(b.slice(16, -4)) : a.localeCompare(b));
    content = names.map(name => {
      if (!metadata.has(name) || entries[name].byteLength !== metadata.get(name)!.originalSize) fail('课件解压后大小与 ZIP 元数据不一致。');
      return officeText(utf8(entries[name]), ext);
    }).join(ext === 'pptx' ? '\n\n' : '\n');
  } else content = utf8(bytes);
  content = normalize(content);
  if (!content) fail('课件正文为空或未找到可读取的文字。');
  const heading = /^#{1,6}[ \t]+(.+)$/m.exec(content);
  const title = (heading?.[1] || file.name.replace(/\.[^.]*$/, '')).trim().slice(0, 200);
  if (content.length > 16000) {
    const prefix = content.slice(0, 16000);
    // Keep most of the available context; prefer the last complete paragraph,
    // then a sentence, within the final fifth of the allowed text.
    let boundary = prefix.lastIndexOf('\n');
    if (boundary < 12800) {
      boundary = -1;
      for (let i = prefix.length - 1; i >= 12800; i--) {
        if ('。！？；'.includes(prefix[i]) || ('.!?;'.includes(prefix[i]) && /\s/.test(content[i + 1] || ''))) { boundary = i + 1; break; }
      }
    }
    content = prefix.slice(0, boundary >= 12800 ? boundary : 16000).trimEnd();
    const last = content.charCodeAt(content.length - 1);
    if (last >= 0xd800 && last <= 0xdbff) content = content.slice(0, -1);
    warnings.push('课件文字超过 16000 字符，已截取前 16000 字符，请按章节拆分以获得完整结果。');
  }
  return { title, content, source: file.name, summary: '内容摘要：' + content.replace(/^#{1,6}\s+/gm, '').replace(/\s+/g, ' ').slice(0, 240), warning: warnings.join(' ') };
}
