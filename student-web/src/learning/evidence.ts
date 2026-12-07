import type { AiPointSuggestion } from '../types'

type FrozenText = {mode?:string; text?:string; body?:string; supplementBody?:string|null}

export function hasQuotedPassage(record:FrozenText, item:AiPointSuggestion) {
  if (typeof item.quote !== 'string' || !item.quote.trim()) return false
  if (record.mode === 'CHALLENGE' && item.source === 'SUPPLEMENT') {
    return Boolean(record.supplementBody?.includes(item.quote))
  }
  const firstRound = record.mode === 'CHALLENGE' && item.source === 'INDEPENDENT'
  const hintMode = record.mode === 'HINT' && item.source === 'HINT'
  return (firstRound || hintMode) && (record.body ?? record.text ?? '').includes(item.quote)
}
