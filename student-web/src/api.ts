import { reactive } from 'vue'
import { createClient, initialState } from '../../packages/web-api'
export { RequestError, dateLabel, message, newId } from '../../packages/web-api'
export type { AiProtocol, AiSettings, Classroom, Membership, Page, Session, User, UserProfile } from '../../packages/web-api'

const key = 'zhishi.student'
export const session = reactive(initialState(key))
export const { api, canWriteAiSettings, keepalive, blob, media, setUser, signIn, signOut, logout, revokeToken, loadClasses, selectClass, joinClass } =
  createClient(session, key, import.meta.env.VITE_API_BASE_URL)
