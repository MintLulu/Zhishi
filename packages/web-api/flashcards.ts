export type FlashcardItem = {
  id: string
  question: string
  answer: string
  chapterTitle?: string
}

export type DrillRating = 'AGAIN' | 'FUZZY' | 'KNOWN'

type HistoryEntry = {
  queue: string[]
  cleared: string[]
  weakIds: string[]
  firstRatings: Record<string, DrillRating>
  counts: { known: number; fuzzy: number; again: number }
}

export type DrillState = {
  cardsById: Record<string, FlashcardItem>
  total: number
  queue: string[]
  cleared: string[]
  weakIds: string[]
  firstRatings: Record<string, DrillRating>
  counts: { known: number; fuzzy: number; again: number }
  flipped: boolean
  history: HistoryEntry[]
}

export function createDrillSession(cards: FlashcardItem[]): DrillState {
  const cardsById: Record<string, FlashcardItem> = {}
  const queue: string[] = []
  for (const card of cards) {
    if (!cardsById[card.id]) {
      cardsById[card.id] = card
      queue.push(card.id)
    }
  }
  return {
    cardsById,
    total: queue.length,
    queue,
    cleared: [],
    weakIds: [],
    firstRatings: {},
    counts: { known: 0, fuzzy: 0, again: 0 },
    flipped: false,
    history: [],
  }
}

export function currentCard(state: DrillState): FlashcardItem | undefined {
  const id = state.queue[0]
  return id ? state.cardsById[id] : undefined
}

export function flipCard(state: DrillState): DrillState {
  if (!state.queue.length) return state
  return { ...state, flipped: !state.flipped }
}

export function rateCurrentCard(state: DrillState, rating: DrillRating): DrillState {
  if (!state.queue.length) return state
  const [cardId, ...rest] = state.queue
  if (!cardId) return state

  const snapshot: HistoryEntry = {
    queue: [...state.queue],
    cleared: [...state.cleared],
    weakIds: [...state.weakIds],
    firstRatings: { ...state.firstRatings },
    counts: { ...state.counts },
  }

  const nextCounts = { ...state.counts }
  const nextFirst = { ...state.firstRatings }
  const nextWeak = [...state.weakIds]
  const nextCleared = [...state.cleared]
  const nextQueue = [...rest]

  if (!nextFirst[cardId]) nextFirst[cardId] = rating

  if (rating === 'KNOWN') {
    nextCounts.known++
    if (!nextCleared.includes(cardId)) nextCleared.push(cardId)
  } else if (rating === 'FUZZY') {
    nextCounts.fuzzy++
    if (!nextWeak.includes(cardId)) nextWeak.push(cardId)
    nextQueue.push(cardId)
  } else {
    nextCounts.again++
    if (!nextWeak.includes(cardId)) nextWeak.push(cardId)
    const insertAt = Math.min(2, nextQueue.length)
    nextQueue.splice(insertAt, 0, cardId)
  }

  return {
    ...state,
    queue: nextQueue,
    cleared: nextCleared,
    weakIds: nextWeak,
    firstRatings: nextFirst,
    counts: nextCounts,
    flipped: false,
    history: [...state.history.slice(-39), snapshot],
  }
}

export function undoRating(state: DrillState): DrillState {
  if (!state.history.length) return state
  const prev = state.history[state.history.length - 1]!
  return {
    ...state,
    queue: prev.queue,
    cleared: prev.cleared,
    weakIds: prev.weakIds,
    firstRatings: prev.firstRatings,
    counts: prev.counts,
    flipped: true,
    history: state.history.slice(0, -1),
  }
}

export function shuffleRemaining(state: DrillState, random = Math.random): DrillState {
  if (state.queue.length <= 1) return state
  const copy = [...state.queue]
  for (let i = copy.length - 1; i > 0; i--) {
    const j = Math.floor(random() * (i + 1))
    const tmp = copy[i]!
    copy[i] = copy[j]!
    copy[j] = tmp
  }
  return { ...state, queue: copy, flipped: false }
}

export function drillSummary(state: DrillState) {
  const firstKnown = Object.values(state.firstRatings).filter(rating => rating === 'KNOWN').length
  const accuracy = state.total ? Math.round((firstKnown / state.total) * 100) : 0
  const progress = state.total ? Math.round((state.cleared.length / state.total) * 100) : 100
  const weakCards = state.weakIds.map(id => state.cardsById[id]).filter((item): item is FlashcardItem => !!item)
  return {
    completed: state.total > 0 && state.queue.length === 0,
    remaining: state.queue.length,
    cleared: state.cleared.length,
    total: state.total,
    firstKnown,
    accuracy,
    progress,
    weakCards,
  }
}
