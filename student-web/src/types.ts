export type Material = { courseNo?:string;sourceType?:string; id: string; versionId: string; version: number; title: string; course?: string; content: string; points: string[]; parseStatus?: string; ownerId?: string; archived: boolean }
export type AiRating = 'MASTERED'|'MISSED'|'UNSURE'
export type AiPointSuggestion = {knowledgePointId:string; result:AiRating; source:string; reason:string; quote:string}
export type UsedAiSource = {source:'PERSONAL'} | {source:'CLASS'; classId:string; className:string}
export function usedSourceLabel(source?:UsedAiSource) {
  if (source?.source === 'PERSONAL') return '个人配置'
  if (source?.source === 'CLASS' && source.className) return '班级 · ' + source.className
  return '来源未记录'
}
export type AiPointComment = {knowledgePointId:string; reason:string}
export type SavedPreassessment = {comments?:AiPointComment[];usedSource?:UsedAiSource;feedback?:string; items?:AiPointSuggestion[]}
export type Recitation = { id: string; versionId: string; materialId: string; version: number; title: string; text: string; state: string; mode: string; revision: number; keywords?: string[]; points?: string[]; ratings?: string[]; content?: string; reviewId?: string; taskId?:string|null; updated: string }
export type Review = { available?:boolean; classId?:string; id: string; versionId: string; materialId: string; title: string; point: string; version: number; pointIndex: number; due: string; dueNow: boolean; state: string; rating: string; stage: number }
export type Study = { id: string; state: string; mode: 'NORMAL' | 'FOCUS'; goal: number; confirmedMs: number; seq: number; summary: string; eligible: boolean; eligibilityReason?:string|null; studyLeaseMs?:number; endedAt?:string|null; updated: string; events?: { seq: number; action: string; reason: string; created: string }[]; timerKind?:'COUNTDOWN'|'STOPWATCH'|'POMODORO'; courseLabel?:string; objective?:string; rounds?:number; currentRound?:number; onBreak?:boolean; breakMs?:number; taskId?:string|null }
export type Post = { id: string; text: string; kind: string; tags: string[]; images: string[]; state: string; author: string; mine: boolean; created: string; commentCount: number; recordId?: string; comments?: Comment[] }
export type Comment = { id: string; text: string; author: string; state: string; created: string }
export type Stats = { recitations: number; studies: number; focusMs: number; due: number; posts: number; today: string }
export type LearningDay = { day:string; recitations:number; focusMs:number; reviews:number }
export type LearningActivity = { days:LearningDay[]; pending:number; mastered:number }
export type ClassDay = { day:string; registrations:number; posts:number; comments:number }
export type ClassActivity = { days:ClassDay[]; courses:{course:string;count:number}[] }
