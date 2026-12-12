export type ActivityDay = {
  day: string
  recitations: number
  focusMs: number
  reviews: number
}

export type ReviewMetricItem = {
  id: string
  materialId: string
  title: string
  point: string
  due: string
  dueNow: boolean
  state: string
  rating: string
}

export type MaterialMasteryRow = {
  materialId: string
  title: string
  total: number
  mastered: number
  dueNow: number
  pending: number
  rate: number
}

export function computeStreaks(days: ActivityDay[]): { current: number; longest: number; activeDays: number } {
  if (!days.length) return { current: 0, longest: 0, activeDays: 0 }
  const sorted = [...days].sort((a, b) => a.day.localeCompare(b.day))
  let longest = 0
  let run = 0
  let activeDays = 0
  for (const item of sorted) {
    const active = item.recitations > 0 || item.reviews > 0 || item.focusMs > 0
    if (active) {
      activeDays++
      run++
      if (run > longest) longest = run
    } else {
      run = 0
    }
  }
  // Current streak counts back from today (or yesterday if today not started yet)
  let current = 0
  let idx = sorted.length - 1
  const last = sorted[idx]
  if (last && last.recitations === 0 && last.reviews === 0 && last.focusMs === 0) {
    idx--
  }
  while (idx >= 0) {
    const item = sorted[idx]!
    if (item.recitations > 0 || item.reviews > 0 || item.focusMs > 0) {
      current++
      idx--
    } else {
      break
    }
  }
  return { current, longest, activeDays }
}

export function summarizeMaterialMastery(reviews: ReviewMetricItem[]): MaterialMasteryRow[] {
  const map = new Map<string, MaterialMasteryRow>()
  for (const item of reviews) {
    const existing = map.get(item.materialId) || {
      materialId: item.materialId,
      title: item.title,
      total: 0,
      mastered: 0,
      dueNow: 0,
      pending: 0,
      rate: 0,
    }
    existing.total++
    if (item.rating === 'MASTERED') existing.mastered++
    else {
      existing.pending++
      if (item.dueNow) existing.dueNow++
    }
    map.set(item.materialId, existing)
  }
  return [...map.values()]
    .map(row => ({ ...row, rate: row.total ? Math.round((row.mastered / row.total) * 100) : 0 }))
    .sort((a, b) => a.rate - b.rate || b.dueNow - a.dueNow || a.title.localeCompare(b.title, 'zh-CN'))
}

export const APP_CALENDAR_ZONE = 'Asia/Shanghai'

export function calendarDateIso(now: Date | string = new Date(), timeZone = APP_CALENDAR_ZONE) {
  return new Intl.DateTimeFormat('en-CA', {
    timeZone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(new Date(now))
}

export function classifyReviewUrgency(reviews: ReviewMetricItem[], todayIso: string) {
  let overdue = 0
  let dueToday = 0
  let upcoming = 0
  let mastered = 0
  for (const item of reviews) {
    if (item.state === 'MASTERED') {
      mastered++
    } else if (item.due < todayIso) {
      overdue++
    } else if (item.due === todayIso || item.dueNow) {
      dueToday++
    } else {
      upcoming++
    }
  }
  const total = reviews.length
  const masteryRate = total ? Math.round((mastered / total) * 100) : 0
  return { overdue, dueToday, upcoming, mastered, total, masteryRate }
}

export function buildAutoResultCard(kind: 'RECITATION' | 'STUDY', label: string, detail?: string): string {
  const cleanLabel = label.trim()
  if (kind === 'RECITATION') {
    const core = cleanLabel ? `完成《${cleanLabel}》费曼复述与自评` : '完成一次费曼复述与自评'
    return (detail ? `${core} · ${detail}` : core).slice(0, 120)
  }
  const core = cleanLabel ? `专注自习 ${cleanLabel}` : '完成一次核验专注自习'
  return (detail ? `${core} · ${detail}` : core).slice(0, 120)
}
