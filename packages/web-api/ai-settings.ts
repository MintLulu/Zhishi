export type AiProtocol = 'OPENAI_CHAT_COMPLETIONS' | 'ANTHROPIC_MESSAGES'
export type AiPreset = { id: string; label: string; protocol: AiProtocol; endpoint: string; model?: string }
export type AiSettings = {
  configured: boolean
  storageReady: boolean
  workflowReady?: boolean
  presets: AiPreset[]
  protocol?: AiProtocol
  endpoint?: string
  model?: string
}

function isSecureAiUrl(url: URL) {
  return !!url.hostname && !url.username && !url.password && (
    url.protocol === 'https:' ||
    (url.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname))
  )
}

export function isSecureAiSettingsTransport(pageUrl: string, apiUrl: string, secureContext: boolean) {
  if (!secureContext) return false
  try {
    return isSecureAiUrl(new URL(pageUrl)) && isSecureAiUrl(new URL(apiUrl, pageUrl))
  } catch {
    return false
  }
}

export type AiSettingsTransport = 'direct' | 'encrypted-http' | 'unavailable'
export type AiSettingsChallenge = { kid: string; n: string; e: string }
export type AiSettingsSealer = (challenge: AiSettingsChallenge, data: object) => string | Promise<string>

export function isSameOriginAiSettingsHttp(pageUrl: string, apiUrl: string) {
  try {
    const page = new URL(pageUrl)
    const api = new URL(apiUrl, page)
    return page.protocol === 'http:' && page.origin === api.origin &&
      !page.username && !page.password && !api.username && !api.password
  } catch {
    return false
  }
}
