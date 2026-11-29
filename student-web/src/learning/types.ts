export type Signal = 'DEFINITION' | 'REASON' | 'EXAMPLE'
export type KeywordUse = 'EXPANSION_CUE' | 'MENTIONED' | 'NOT_FOUND'
export type ExpressionInsight = {
  structure: {kind:Signal;detected:boolean}[]
  keywords: {word:string;use:KeywordUse}[]
}
export type GrowthEntry = {
  recitationId:string
  created:string
  rating:string
  linkedPractice:boolean
}
export type Trajectory = {
  point:string
  version:number
  note:string
  total:number
  entries:GrowthEntry[]
}
