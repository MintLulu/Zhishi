import { reactive } from 'vue'
import { inAndroid } from './android'
import { createClient, initialState, RequestError } from '../../packages/web-api'
import type { AiProtocol, AiSettings } from '../../packages/web-api'
import { sealAiSettings } from '../../packages/web-api/ai-envelope'
export { RequestError, createRequestGeneration, dateLabel, message, newId } from '../../packages/web-api'
export type { AiProtocol, AiSettings, Classroom, Membership, Page, Session, User, UserProfile } from '../../packages/web-api'

const key = inAndroid ? 'zhishi.student.android' : 'zhishi.student'
export const session = reactive(initialState(key))
const client = createClient(session, key, import.meta.env.VITE_API_BASE_URL)
export const { api, extractBatch, aiSettingsTransport, keepalive, blob, media, setUser, signIn, signOut, logout, revokeToken, loadClasses, selectClass, joinClass, startSessionMonitor } =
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
