import { computed, reactive } from 'vue'
import { createClient, initialState } from '../../../packages/web-api'
import { sealAiSettings } from '../../../packages/web-api/ai-envelope'
export { RequestError, createRequestGeneration, dateLabel, message, newId } from '../../../packages/web-api'
export type { Classroom, Membership, Page, Session, User, UserProfile } from '../../../packages/web-api'

const key = 'zhishi.admin'
export const session = reactive(initialState(key))
export const currentClassDisabled = computed(() =>
  (session.classes.find(item => item.id === session.classId) as { status?: string } | undefined)?.status === 'DISABLED',
)
const client = createClient(session, key, import.meta.env.VITE_API_BASE_URL)
export const { api, extractBatch, aiSettingsTransport, blob, media, setUser, signIn, signOut, logout, revokeToken, startSessionMonitor, loadClasses, selectClass, joinClass } =
  client

export function saveClassAiSettings<T>(path: string, input: object) {
  return client.saveAiSettings<T>(path, input, async (challenge, settings) => {
    const {default: forge} = await import('node-forge')
    return sealAiSettings(forge, challenge, settings)
  })
}
