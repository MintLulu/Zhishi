export type InlineToken =
  | { kind: 'text'; text: string }
  | { kind: 'strong'; text: string }
  | { kind: 'em'; text: string }
  | { kind: 'code'; text: string }

export type MarkdownBlock =
  | { kind: 'heading'; level: 1 | 2 | 3 | 4; tokens: InlineToken[] }
  | { kind: 'paragraph'; tokens: InlineToken[] }
  | { kind: 'list'; ordered: boolean; items: InlineToken[][] }
  | { kind: 'quote'; lines: InlineToken[][] }
  | { kind: 'code'; lang: string; text: string }
  | { kind: 'hr' }

/**
 * Linear-time inline tokenizer supporting `code`, **bold**, and *italic*.
 * Never produces raw HTML; callers render tokens as safe text nodes.
 */
export function parseInline(input: string): InlineToken[] {
  const tokens: InlineToken[] = []
  let plain = ''
  const flush = () => {
    if (plain) {
      tokens.push({ kind: 'text', text: plain })
      plain = ''
    }
  }
  let i = 0
  const len = input.length
  while (i < len) {
    const ch = input[i]
    if (ch === '`') {
      const close = input.indexOf('`', i + 1)
      if (close > i + 1) {
        flush()
        tokens.push({ kind: 'code', text: input.slice(i + 1, close) })
        i = close + 1
        continue
      }
    } else if (ch === '*' && input[i + 1] === '*') {
      const close = input.indexOf('**', i + 2)
      if (close > i + 2 && !input.slice(i + 2, close).includes('\n')) {
        flush()
        tokens.push({ kind: 'strong', text: input.slice(i + 2, close) })
        i = close + 2
        continue
      }
    } else if (ch === '*' && input[i + 1] !== ' ' && input[i + 1] !== '*') {
      const close = input.indexOf('*', i + 1)
      if (close > i + 1 && input[close - 1] !== ' ' && !input.slice(i + 1, close).includes('\n')) {
        flush()
        tokens.push({ kind: 'em', text: input.slice(i + 1, close) })
        i = close + 1
        continue
      }
    }
    plain += ch
    i++
  }
  flush()
  return tokens.length ? tokens : [{ kind: 'text', text: '' }]
}

function isHrLine(trimmed: string): boolean {
  if (trimmed.length < 3) return false
  const ch = trimmed[0]
  if (ch !== '-' && ch !== '*' && ch !== '_') return false
  let count = 0
  for (let i = 0; i < trimmed.length; i++) {
    const c = trimmed[i]
    if (c === ch) count++
    else if (c !== ' ') return false
  }
  return count >= 3
}

function parseHeading(line: string): { level: 1 | 2 | 3 | 4; text: string } | null {
  let hashes = 0
  while (hashes < line.length && hashes < 6 && line[hashes] === '#') hashes++
  if (hashes === 0 || line[hashes] !== ' ') return null
  const text = line.slice(hashes + 1).trim()
  if (!text) return null
  const level = (hashes > 4 ? 4 : hashes) as 1 | 2 | 3 | 4
  return { level, text }
}

function parseUnorderedItem(line: string): string | null {
  const trimmed = line.trimStart()
  if (trimmed.length < 3) return null
  const marker = trimmed[0]
  if ((marker === '-' || marker === '*' || marker === '•') && trimmed[1] === ' ') {
    return trimmed.slice(2).trim()
  }
  return null
}

function parseOrderedItem(line: string): string | null {
  const trimmed = line.trimStart()
  let digits = 0
  while (digits < trimmed.length && digits < 4) {
    const code = trimmed.charCodeAt(digits)
    if (code >= 48 && code <= 57) digits++
    else break
  }
  if (digits === 0) return null
  const sep = trimmed[digits]
  if ((sep === '.' || sep === ')') && trimmed[digits + 1] === ' ') {
    return trimmed.slice(digits + 2).trim()
  }
  return null
}

/**
 * Linear-time block Markdown parser with zero regex backtracking.
 */
export function parseMarkdown(source: string): MarkdownBlock[] {
  if (!source) return []
  const normalized = source.replace(/\r\n?/g, '\n')
  const lines = normalized.split('\n')
  const blocks: MarkdownBlock[] = []
  let i = 0

  while (i < lines.length) {
    const raw = lines[i]!
    const trimmed = raw.trim()

    if (!trimmed) {
      i++
      continue
    }

    if (trimmed.startsWith('```')) {
      const lang = trimmed.slice(3).trim().slice(0, 24)
      const codeLines: string[] = []
      i++
      while (i < lines.length && !lines[i]!.trim().startsWith('```')) {
        codeLines.push(lines[i]!)
        i++
      }
      if (i < lines.length) i++
      blocks.push({ kind: 'code', lang, text: codeLines.join('\n') })
      continue
    }

    if (isHrLine(trimmed)) {
      blocks.push({ kind: 'hr' })
      i++
      continue
    }

    const heading = parseHeading(trimmed)
    if (heading) {
      blocks.push({ kind: 'heading', level: heading.level, tokens: parseInline(heading.text) })
      i++
      continue
    }

    if (trimmed.startsWith('>')) {
      const quoteLines: InlineToken[][] = []
      while (i < lines.length && lines[i]!.trim().startsWith('>')) {
        const content = lines[i]!.trim().slice(1).trimStart()
        quoteLines.push(parseInline(content))
        i++
      }
      blocks.push({ kind: 'quote', lines: quoteLines })
      continue
    }

    const unordered = parseUnorderedItem(raw)
    if (unordered !== null) {
      const items: InlineToken[][] = []
      while (i < lines.length) {
        const item = parseUnorderedItem(lines[i]!)
        if (item === null) break
        items.push(parseInline(item))
        i++
      }
      blocks.push({ kind: 'list', ordered: false, items })
      continue
    }

    const ordered = parseOrderedItem(raw)
    if (ordered !== null) {
      const items: InlineToken[][] = []
      while (i < lines.length) {
        const item = parseOrderedItem(lines[i]!)
        if (item === null) break
        items.push(parseInline(item))
        i++
      }
      blocks.push({ kind: 'list', ordered: true, items })
      continue
    }

    const paraLines: string[] = []
    while (i < lines.length) {
      const line = lines[i]!
      const t = line.trim()
      if (!t || t.startsWith('```') || isHrLine(t) || parseHeading(t) || t.startsWith('>')
        || parseUnorderedItem(line) !== null || parseOrderedItem(line) !== null) {
        break
      }
      paraLines.push(line)
      i++
    }
    blocks.push({ kind: 'paragraph', tokens: parseInline(paraLines.join('\n')) })
  }

  return blocks
}
