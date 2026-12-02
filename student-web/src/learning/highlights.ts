export type TextSegment = { text: string; highlight: boolean }

// Preserve original text offsets while matching the server's NFKC and Latin word boundaries.
export function highlightKeywords(text: string, words: string[]): TextSegment[] {
  let normalized = ''
  const starts: number[] = []
  const ends: number[] = []
  for (const match of text.matchAll(/[^\p{M}]\p{M}*|\p{M}+/gu)) {
    const folded = match[0].normalize('NFKC').toLowerCase()
    normalized += folded
    for (let index = 0; index < folded.length; index++) {
      starts.push(match.index!)
      ends.push(match.index! + match[0].length)
    }
  }
  const terms = [...new Set(words.map(word => word.normalize('NFKC').toLowerCase()).filter(Boolean))]
  const matches: { start: number; end: number }[] = []
  const latin = (character: string) => /^[a-z0-9_]$/.test(character)
  for (const term of terms) {
    let index = normalized.indexOf(term)
    while (index >= 0) {
      const startBoundary = !latin(term[0]!) || !latin(normalized[index - 1] || '')
      const endBoundary = !latin(term[term.length - 1]!) || !latin(normalized[index + term.length] || '')
      if (startBoundary && endBoundary) matches.push({ start: index, end: index + term.length })
      index = normalized.indexOf(term, index + 1)
    }
  }
  matches.sort((a, b) => a.start - b.start || b.end - a.end)
  const parts: TextSegment[] = []
  let cursor = 0
  for (const match of matches) {
    const start = starts[match.start]!
    const end = ends[match.end - 1]!
    if (start < cursor) continue
    if (start > cursor) parts.push({ text: text.slice(cursor, start), highlight: false })
    parts.push({ text: text.slice(start, end), highlight: true })
    cursor = end
  }
  if (cursor < text.length) parts.push({ text: text.slice(cursor), highlight: false })
  return parts
}
