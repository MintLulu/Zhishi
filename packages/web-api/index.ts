import { isSameOriginAiSettingsHttp, isSecureAiSettingsTransport } from './ai-settings'
import type { AiSettingsChallenge, AiSettingsSealer, AiSettingsTransport } from './ai-settings'
export { createRequestGeneration } from './async'
export type { RequestGeneration } from './async'
export type { AiProtocol, AiSettings } from './ai-settings'
import type { ExtractBatch, ExtractMode } from './extract'
export type { ExtractBatch, ExtractBlock, ExtractBlockKind, ExtractMode } from './extract'
export { EXTRACT_ACCEPT } from './extract'

export type User = {
  id: string
  account: string
  displayName: string
  name: string
  username: string
  role: 'STUDENT' | 'TEACHER' | 'ADMIN'
  status: string
  mustChangePassword?: boolean
}
export type UserProfile = Omit<User, 'name' | 'username'> & Partial<Pick<User, 'name' | 'username'>>
export type Session = {
  accessToken: string
  refreshToken: string
  tokenType: string
  expiresIn: number
  user: UserProfile
}
export type Classroom = { id: string; name: string; joinCode?: string }
export type Membership = { membershipId: string; class: Classroom; memberRole: string; state: string; joinedAt: string }
export type Page<T> = { items: T[]; page: number; size: number; total: number }

type State = { token: string; refreshToken: string; user?: User; classId: string; classes: Classroom[]; authNotice?: string }
type ErrorDetail = { field: string; reason: string }
type Envelope = { code: string; message: string; data: unknown; details?: ErrorDetail[]; requestId?: string }

const publicPaths = new Set(['/auth/login', '/auth/register', '/auth/refresh', '/auth/password-setup'])
const classIndependentPaths = new Set([
  '/auth/logout', '/auth/password', '/users/me', '/profile', '/classes/mine', '/classes/join',
  '/admin/classes', '/admin/classes/all', '/admin/admins', '/admin/global/students', '/admin/global/materials', '/admin/audit', '/admin/audit/export', '/settings', '/settings/export', '/settings/sessions', '/ai/settings', '/ai/settings/test', '/ai/settings/transport',
])
const errorLabels: Record<string, string> = {
  INVALID_CREDENTIALS: '账号或密码错误',
  ACCOUNT_DISABLED: '账号或密码错误',
  TOO_MANY_REQUESTS: '尝试次数过多，请稍后再试',
  MISSING_CLASS_ID: '请选择班级后再操作',
  WRONG_OLD_PASSWORD: '原密码错误，请重新输入',
  PASSWORD_CHANGE_REQUIRED: '请先设置新密码后再继续操作',
  TOKEN_EXPIRED: '登录已过期，请重新登录',
  REVISION_CONFLICT: '草稿已在其他设备修改，请保留当前文字并重新打开服务端版本。',
  VERSION_IN_USE: '该版本已有复述记录。请发布新版本后修改知识点。',
  ASSESSMENT_INCOMPLETE: '请完成此版本所有知识点的自评。',
  NO_KNOWLEDGE_POINTS: '请先确认该版本的知识点。',
}
// 后端校验错误 details 里的字段名 → 中文展示名
const fieldLabels: Record<string, string> = {
  account: '账号', password: '密码', oldPassword: '原密码', newPassword: '新密码', confirmPassword: '确认新密码',
  displayName: '昵称', name: '名称', joinCode: '入班码', reason: '原因', title: '标题', content: '正文',
}

export class RequestError extends Error {
  constructor(
    readonly status: number,
    message: string,
    readonly code?: string,
    readonly details: ErrorDetail[] = [],
    readonly requestId?: string,
  ) {
    super(message)
    this.name = 'RequestError'
  }
}

export function initialState(key: string): State {
  return {
    token: sessionStorage.getItem(key + '.access') || '',
    refreshToken: sessionStorage.getItem(key + '.refresh') || '',
    classId: sessionStorage.getItem(key + '.class') || '',
    classes: [],
  }
}

function isAiEnvelope(data: unknown): data is { envelope: string } {
  if (!data || typeof data !== 'object' || 'toJSON' in data || Object.keys(data).length !== 1) return false
  const field = Object.getOwnPropertyDescriptor(data, 'envelope')
  return !!field?.enumerable && typeof field.value === 'string' && field.value.length <= 12000 &&
    /^[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+){4}$/.test(field.value)
}

export function createClient(state: State, storageKey: string, baseUrl = '') {
  let refreshPending: Promise<void> | undefined
  let sessionGeneration = 0

  function setUser(user: UserProfile) {
    state.user = { ...user, name: user.displayName ?? user.name ?? '', username: user.account ?? user.username ?? '' }
    return state.user
  }

  function persistTokens(tokens: Session) {
    state.token = tokens.accessToken
    state.refreshToken = tokens.refreshToken
    sessionStorage.setItem(storageKey + '.access', state.token)
    sessionStorage.setItem(storageKey + '.refresh', state.refreshToken)
    setUser(tokens.user)
  }

  function signIn(tokens: Session) {
    sessionGeneration++
    state.authNotice = ''
    if (state.user && state.user.id !== tokens.user.id) {
      state.classes = []
      selectClass('')
    }
    persistTokens(tokens)
  }

  function clearUserLocalDrafts(userId?: string) {
    if (!userId) return
    try {
      const prefixes = [
        'zhishi.recite.' + userId,
        'zhishi.study.' + userId,
        'zhishi.timer.' + userId,
        'zhishi.exam-date.' + userId,
      ]
      const keys: string[] = []
      for (let i = 0; i < localStorage.length; i++) {
        const k = localStorage.key(i)
        if (k && prefixes.some(pref => k === pref || k.startsWith(pref + '.'))) keys.push(k)
      }
      for (const k of keys) localStorage.removeItem(k)
    } catch { /* ignore storage restrictions */ }
  }

  function signOut(reason = '') {
    sessionGeneration++
    const previousUserId = state.user?.id
    state.token = ''
    state.refreshToken = ''
    state.user = undefined
    state.classes = []
    state.classId = ''
    state.authNotice = reason
    for (const field of ['access', 'refresh', 'class']) sessionStorage.removeItem(storageKey + '.' + field)
    clearUserLocalDrafts(previousUserId)
  }

  async function revokeToken(token: string) {
    if (!token) return
    try { await send('/auth/logout', 'POST', undefined, token, '', 'application/json') }
    catch { /* best-effort token revocation */ }
  }

  function selectClass(id: string) {
    if (id && !state.classes.some(item => item.id === id)) return
    state.classId = id
    if (id) sessionStorage.setItem(storageKey + '.class', id)
    else sessionStorage.removeItem(storageKey + '.class')
  }

  function apiUrl(path: string) {
    return baseUrl.replace(/\/$/, '') + '/api/v1' + path
  }

  function aiSettingsTransport(path = '/ai/settings'): AiSettingsTransport {
    const target = apiUrl(path)
    if (isSecureAiSettingsTransport(location.href, target, window.isSecureContext)) return 'direct'
    if (isSameOriginAiSettingsHttp(location.href, target) &&
      typeof globalThis.crypto?.getRandomValues === 'function') return 'encrypted-http'
    return 'unavailable'
  }

  function settingsRedirect(path: string, method: string, data: unknown) {
    const pathname = new URL(apiUrl(path), 'https://api.invalid').pathname
    let decodedPath = pathname
    try { decodedPath = decodeURIComponent(pathname) } catch { /* leave invalid escapes for the normal request */ }
    const settings = /\/api\/v1\/(?:ai\/settings|admin\/classes\/[^/]+\/ai\/settings)(\/transport)?\/?$/
      .exec(decodedPath)
    const verb = method.toUpperCase()
    if (!settings || (verb !== 'PUT' && !(settings[1] && verb === 'POST'))) return undefined
    const mode = aiSettingsTransport(path)
    const valid = settings[1]
      ? mode === 'encrypted-http' && (verb === 'POST' ? data === undefined : isAiEnvelope(data))
      : mode === 'direct'
    if (!valid) throw new RequestError(0, '当前连接无法安全提交 API 密钥', 'AI_SETTINGS_INSECURE_TRANSPORT')
    return 'error' as const
  }

  async function send(path: string, method: string, data: unknown, token: string, classId: string, accept: string) {
    const redirect = settingsRedirect(path, method, data)
    const assessment = path.startsWith('/ai/recitations/') || /^\/recitations\/[^/]+\/(?:agent|preassessment|assessment-chat)$/.test(path)
    const timeout = assessment ? 55000 : /\/ai\/settings\/test$/.test(path) ? 45000 : 8000
    const headers = new Headers({ Accept: accept })
    if (token) headers.set('Authorization', 'Bearer ' + token)
    if (classId) headers.set('X-Class-Id', classId)
    const form = data instanceof FormData
    if (data !== undefined && !form) headers.set('Content-Type', 'application/json')
    let response: Response
    try {
      response = await fetch(apiUrl(path), {
        method,
        headers,
        body: form ? data : data === undefined ? undefined : JSON.stringify(data),
        redirect,
        signal: AbortSignal.timeout(timeout),
      })
    } catch (error) {
      const timedOut = error instanceof DOMException && error.name === 'TimeoutError'
      throw new RequestError(0, timedOut ? '请求超时，请稍后重试' : '网络连接失败，请联网后重试')
    }
    return response
  }

  async function responseError(response: Response, body?: Partial<Envelope>) {
    const payload = body ?? await response.json().catch(() => null)
    const error: Partial<Envelope> = payload && typeof payload === 'object' ? payload : {}
    // 后端 details 携带"哪个字段、什么原因"，优先展示具体原因，避免笼统的"请求参数不合法"
    const details = Array.isArray(error.details) ? error.details : []
    const detail = details.find(item => typeof item?.reason === 'string' && item.reason)
    const specific = detail ? `${fieldLabels[detail.field] ?? detail.field}：${detail.reason}` : undefined
    return new RequestError(
      response.status,
      specific || (error.code && errorLabels[error.code]) || error.message || '请求失败，请稍后重试',
      error.code, details, error.requestId ?? response.headers.get('X-Request-Id') ?? undefined,
    )
  }

  async function decode<T>(response: Response): Promise<T> {
    if (response.status === 204) return undefined as T
    const payload = await response.json()
    if (payload && typeof payload === 'object' && 'code' in payload && 'data' in payload) {
      const envelope = payload as Envelope
      if (envelope.code !== 'OK') throw await responseError(response, envelope)
      return envelope.data as T
    }
    return payload as T
  }

  async function refresh(oldToken: string) {
    if (refreshPending) return refreshPending
    if (oldToken !== state.token) return
    const generation = sessionGeneration
    const refreshToken = state.refreshToken
    if (!refreshToken) {
      signOut(errorLabels.TOKEN_EXPIRED)
      throw new RequestError(401, errorLabels.TOKEN_EXPIRED, 'TOKEN_EXPIRED')
    }
    refreshPending = (async () => {
      try {
        const response = await send('/auth/refresh', 'POST', { refreshToken }, '', '', 'application/json')
        if (!response.ok) throw await responseError(response)
        const tokens = await decode<Session>(response)
        if (generation === sessionGeneration) persistTokens(tokens)
      } catch (error) {
        if (generation === sessionGeneration && error instanceof RequestError && (error.status === 401 || error.status === 403)) signOut(errorLabels.TOKEN_EXPIRED)
        throw error
      }
    })()
    try { await refreshPending }
    finally { refreshPending = undefined }
  }

  async function request(path: string, method: string, data?: unknown, accept = 'application/json') {
    const normalizedPath = path.split('?')[0]
    const publicRequest = publicPaths.has(normalizedPath)
    const token = publicRequest ? '' : state.token
    const classIndependent = classIndependentPaths.has(normalizedPath)
      || normalizedPath.startsWith('/admin/admins/')
      || normalizedPath.startsWith('/admin/global/students/')
      || normalizedPath.startsWith('/admin/global/materials/')
    const classId = publicRequest || classIndependent ? '' : state.classId
    const generation = sessionGeneration
    let response = await send(path, method, data, token, classId, accept)
    if (response.status === 401 && token && generation === sessionGeneration) {
      // 改密的"原密码错误"是业务性 401：令牌其实有效，不能当会话失效去刷新/登出，直接抛给表单提示
      const body = await response.clone().json().catch(() => ({})) as Partial<Envelope>
      if (body.code === 'WRONG_OLD_PASSWORD') throw await responseError(response, body)
      await refresh(token)
      if (generation !== sessionGeneration) throw await responseError(response)
      response = await send(path, method, data, state.token, classId, accept)
      if (response.status === 401 && generation === sessionGeneration) signOut(errorLabels.TOKEN_EXPIRED)
    }
    if (!response.ok) throw await responseError(response)
    if (!publicRequest && generation !== sessionGeneration) throw new RequestError(401, '登录状态已变更', 'UNAUTHENTICATED')
    return response
  }

  async function api<T = any>(path: string, method = 'GET', data?: unknown): Promise<T> {
    return decode<T>(await request(path, method, data))
  }

  // 材料解析预览单批请求：multipart 上传，服务端最长 35 秒，支持外部取消。
  async function extractBatch(file: File, mode: ExtractMode, offset: number, signal?: AbortSignal): Promise<ExtractBatch> {
    const generation = sessionGeneration
    const body = new FormData()
    body.set('file', file, file.name)
    body.set('mode', mode)
    body.set('offset', String(offset))
    const sendBatch = async () => {
      const headers = new Headers({ Accept: 'application/json' })
      if (state.token) headers.set('Authorization', 'Bearer ' + state.token)
      if (state.classId) headers.set('X-Class-Id', state.classId)
      const timeout = AbortSignal.timeout(45000)
      const combined = signal ? AbortSignal.any([signal, timeout]) : timeout
      try {
        return await fetch(apiUrl('/materials/extract'), { method: 'POST', headers, body, signal: combined })
      } catch (error) {
        if (signal?.aborted) throw error
        const timedOut = error instanceof DOMException && error.name === 'TimeoutError'
        throw new RequestError(0, timedOut ? '解析超时，请稍后重试' : '网络连接失败，请联网后重试')
      }
    }
    let response = await sendBatch()
    if (response.status === 401 && state.token && generation === sessionGeneration) {
      await refresh(state.token)
      if (generation !== sessionGeneration) throw new RequestError(401, '登录状态已变更', 'UNAUTHENTICATED')
      response = await sendBatch()
    }
    if (!response.ok) {
      const error = await responseError(response)
      if (!error.code && response.status === 413) throw new RequestError(413, '文件过大，请拆分或压缩后上传', 'UPLOAD_TOO_LARGE')
      if (!error.code && response.status >= 502 && response.status <= 504) {
        throw new RequestError(response.status, '解析服务暂不可用，请稍后重试', 'OCR_UNAVAILABLE')
      }
      throw error
    }
    return decode<ExtractBatch>(response)
  }

  // Server validation also catches revoked sessions in other browsers/devices.
  // Multiple mounts share one monitor; each caller must release its subscription.
  let monitorUsers = 0
  let stopMonitor: (() => void) | undefined
  let monitorPending: Promise<void> | undefined
  function startSessionMonitor(): () => void {
    monitorUsers++
    if (!stopMonitor) {
      let active = true
      const check = () => {
        if (!active || !state.token || document.visibilityState === 'hidden' || monitorPending) return
        const generation = sessionGeneration
        monitorPending = api<UserProfile>('/users/me')
          .then(async user => {
          if (!active || generation !== sessionGeneration) return
          setUser(user)
          if(user.role==='STUDENT' && !user.mustChangePassword) await loadClasses()
        })
          .catch(() => { /* request handles invalid sessions; network failures preserve login */ })
          .finally(() => { monitorPending = undefined })
      }
      window.addEventListener('focus', check)
      document.addEventListener('visibilitychange', check)
      const timer = setInterval(check, 15000)
      stopMonitor = () => {
        active = false
        clearInterval(timer)
        window.removeEventListener('focus', check)
        document.removeEventListener('visibilitychange', check)
      }
      check()
    }
    let released = false
    return () => {
      if (released) return
      released = true
      if (--monitorUsers === 0) {
        stopMonitor?.()
        stopMonitor = undefined
      }
    }
  }

  async function saveAiSettings<T>(path: string, data: object, seal: AiSettingsSealer): Promise<T> {
    if (!/^\/(?:ai\/settings|admin\/classes\/[^/?#]+\/ai\/settings)$/.test(path)) {
      throw new RequestError(0, 'AI 设置地址无效', 'AI_SETTINGS_INSECURE_TRANSPORT')
    }
    const generation = sessionGeneration
    const mode = aiSettingsTransport(path)
    if (mode === 'direct') return api<T>(path, 'PUT', data)
    if (mode !== 'encrypted-http') {
      throw new RequestError(0, '当前连接无法安全提交 API 密钥', 'AI_SETTINGS_INSECURE_TRANSPORT')
    }
    const assertSession = () => {
      if (!state.token || generation !== sessionGeneration) {
        throw new RequestError(401, '登录状态已变更', 'UNAUTHENTICATED')
      }
    }
    assertSession()
    const transport = path + '/transport'
    const challenge = await api<AiSettingsChallenge>(transport, 'POST')
    assertSession()
    const envelope = await seal(challenge, data)
    assertSession()
    return api<T>(transport, 'PUT', {envelope})
  }

  async function keepalive(path: string, method: string, data: unknown): Promise<void> {
    const redirect = settingsRedirect(path, method, data)
    const headers = new Headers({ Accept: 'application/json', 'Content-Type': 'application/json' })
    if (state.token) headers.set('Authorization', 'Bearer ' + state.token)
    if (state.classId) headers.set('X-Class-Id', state.classId)
    await fetch(apiUrl(path), {
      method, headers, body: JSON.stringify(data), redirect, keepalive: true,
    })
  }
  async function blob(path: string): Promise<Blob> {
    return (await request(path, 'GET', undefined, '*/*')).blob()
  }

  async function media(id: string) {
    return URL.createObjectURL(await blob('/images/' + encodeURIComponent(id)))
  }

  async function logout() {
    try {
      if (state.token) await api('/auth/logout', 'POST')
    } finally {
      signOut()
    }
  }

  async function loadClasses(admin = false) {
    const generation = sessionGeneration
    const classes = admin
      ? await api<Classroom[]>('/admin/classes')
      : (await api<Membership[]>('/classes/mine')).map(item => item.class)
    if (generation !== sessionGeneration) return
    state.classes = classes
    // 超管默认停在全局视图（不自动选班，仅保留其主动选择过的班级）；教师/学生保持自动进班
    const remembered = classes.find(item => item.id === state.classId)?.id || ''
    const fallback = state.user?.role === 'ADMIN' ? '' : (classes[0]?.id || '')
    selectClass(remembered || fallback)
  }

  async function joinClass(joinCode: string) {
    const result = await api<Membership>('/classes/join', 'POST', { joinCode })
    await loadClasses()
    selectClass(result.class.id)
    return result
  }

  return { api, extractBatch, startSessionMonitor, aiSettingsTransport, saveAiSettings, keepalive, blob, media, setUser, signIn, signOut, logout, revokeToken, loadClasses, selectClass, joinClass }
}

export function message(error: unknown) { return error instanceof Error ? error.message : '操作失败，请重试' }
export function dateLabel(value: string) {
  const date = new Date(value)
  return Number.isNaN(date.valueOf()) ? '' : new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit',
  }).format(date)
}
export const newId = () => globalThis.crypto.randomUUID?.() ?? '10000000-1000-4000-8000-100000000000'.replace(/[018]/g, c => (
  Number(c) ^ crypto.getRandomValues(new Uint8Array(1))[0] & 15 >> Number(c) / 4
).toString(16))
