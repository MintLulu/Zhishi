import type { Comment, Post } from './types'

export type CircleComment = Comment & {
  replyTo:string|null
  replyAuthor:string|null
  mine:boolean
}

export type CirclePost = Omit<Post,'comments'> & {
  visibility?:'PRIVATE'|'PUBLIC'
  course:string
  resultCard:string
  likeCount:number
  liked:boolean
  saved:boolean
  comments?:CircleComment[]
}

export type CircleSettings = { likesEnabled:boolean; commentsEnabled:boolean; reportsEnabled:boolean; bookmarksEnabled?:boolean; publishEnabled:boolean }
export type CircleNotice = {
  id:string
  kind:'ANNOUNCEMENT'|'COMMENT'|'REPLY'|'REPORT_RESULT'|'MODERATION'
  title:string
  body:string|null
  created:string
  postId:string|null
  commentId:string|null
  read:boolean
}

export type ClassAnnouncement = { id:string; title:string; body:string; created:string; visible:boolean }
export type CircleReport = {
  id:string
  state:'OPEN'|'HIDDEN'|'DELETED'|'DISMISSED'
  targetKind:'POST'|'COMMENT'
  reason:string
  excerpt:string|null
  postId:string|null
  withdrawn?:boolean
  created:string
  resolution:string|null
  resolvedAt:string|null
}
