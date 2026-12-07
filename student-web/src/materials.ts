import { api, session, type Page } from './api'
import type { Material } from './types'

export type KnowledgePoint = { id: string; pointText: string; positionNo: number; origin: 'AUTO' | 'MANUAL' }

export async function listMaterials(archived = false, scope: 'CLASS' | 'PERSONAL' = session.classId ? 'CLASS' : 'PERSONAL') {
  const rows: Material[] = []
  for (let page = 1; ; page++) {
    const query = new URLSearchParams({ archived: String(archived), page: String(page), size: '100' })
    if (scope === 'PERSONAL') query.set('scope', 'PERSONAL')
    else query.set('classId', session.classId)
    const result = await api<Page<Material>>('/materials?' + query)
    rows.push(...result.items)
    if (!result.items.length || rows.length >= result.total) return rows
  }
}

export function knowledgePoints(versionId: string) {
  return api<{items: KnowledgePoint[]}>('/material-versions/' + versionId + '/knowledge-points').then(result => result.items)
}
