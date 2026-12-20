import { computed, ref } from 'vue'
import { api, message, session } from './api'

/** 班级消息（班级公告、评论/回复、举报处理、审核结果），首页卡片与顶栏「我的消息」共用同一份数据 */
export type ClassNotice = {
  id: string
  kind?: string
  title: string
  body: string | null
  postId: string | null
  commentId?: string | null
  created?: string
  read: boolean
}

export const notices = ref<ClassNotice[]>([])
export const noticesLoading = ref(false)
export const noticesError = ref('')

export const unreadNotices = computed(() => notices.value.filter(item => !item.read))

let generation = 0

/** 拉取当前班级的全部消息（含已读状态）。未入班时清空。 */
export async function loadNotices() {
  const current = ++generation
  if (!session.user || !session.classId) {
    notices.value = []
    noticesError.value = ''
    noticesLoading.value = false
    return
  }
  noticesLoading.value = true
  noticesError.value = ''
  try {
    const value = await api<ClassNotice[]>('/notices')
    if (current === generation) {
      // 消息中心按时间先后排列（最新在前）；同一时间按 id 倒序保持稳定
      notices.value = [...value].sort((a, b) =>
        String(b.created || '').localeCompare(String(a.created || '')) || String(b.id).localeCompare(String(a.id)),
      )
    }
  } catch (cause) {
    if (current === generation) noticesError.value = message(cause)
  } finally {
    if (current === generation) noticesLoading.value = false
  }
}

/** 标记单条消息已读：服务端落库后本地同步置为已读（未读列表随之移除该条）。 */
export async function markNoticeRead(id: string) {
  await api('/notices/' + id + '/read', 'PUT')
  notices.value = notices.value.map(item => item.id === id ? { ...item, read: true } : item)
}
