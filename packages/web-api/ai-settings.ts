export type AiProtocol = 'OPENAI_CHAT_COMPLETIONS' | 'ANTHROPIC_MESSAGES'
export type AiPreset = { id: string; label: string; protocol: AiProtocol; endpoint: string; model?: string }
export type AiSettings = {
  configured: boolean
  storageReady: boolean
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
