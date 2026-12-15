import { reactive } from 'vue'
import { createClient, initialState, RequestError, type StorageLike } from '../../packages/web-api'
import type { AiProtocol, AiSettings } from '../../packages/web-api'
import { sealAiSettings } from '../../packages/web-api/ai-envelope'
export { RequestError, dateLabel, message, newId } from '../../packages/web-api'
export type { AiProtocol, AiSettings, Classroom, Membership, Page, Session, User, UserProfile } from '../../packages/web-api'

const key = 'zhishi.student'
// 手机端（安卓套壳 WebView / 手机浏览器）在切换系统深浅色、进程回收或重建页面时会清空 sessionStorage，
// 这里只在手机端把登录态改存 localStorage；桌面浏览器保持会话级存储不变。
const mobileClient = typeof window !== 'undefined' && (
  /Android|iPhone|iPad|iPod/i.test(navigator.userAgent) || window.matchMedia('(max-width: 760px)').matches
)
const persistentStorage: StorageLike = {
  getItem: name => {
    try { return localStorage.getItem(name) ?? sessionStorage.getItem(name) } catch { return null }
  },
  setItem: (name, value) => {
    try { localStorage.setItem(name, value) } catch { /* storage restricted */ }
    try { sessionStorage.removeItem(name) } catch { /* storage restricted */ }
  },
  removeItem: name => {
    try { localStorage.removeItem(name) } catch { /* storage restricted */ }
    try { sessionStorage.removeItem(name) } catch { /* storage restricted */ }
  },
}
const mobileStorage = mobileClient ? persistentStorage : sessionStorage
export const session = reactive(initialState(key, mobileStorage))
const client = createClient(session, key, import.meta.env.VITE_API_BASE_URL, mobileStorage)
export const { api, aiSettingsTransport, keepalive, blob, media, setUser, signIn, signOut, logout, revokeToken, loadClasses, selectClass, joinClass, startSessionMonitor } =
  client

export function saveAiSettings(data: { protocol: AiProtocol; endpoint: string; model: string; apiKey?: string }) {
  return client.saveAiSettings<AiSettings>('/ai/settings', data, async (challenge, input) => {
    try {
      const {default: forge} = await import('node-forge')
      return sealAiSettings(forge, challenge, input)
    } catch {
      throw new RequestError(0, '无法加密 AI 设置', 'AI_SETTINGS_ENCRYPTION_FAILED')
    }
  })
}
