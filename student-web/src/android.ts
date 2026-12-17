// The UA is a presentation hint. Persistent state requires the native top-frame port.
export const inAndroid = /(?:^|\s)ZhishiStudent\/[\w.-]+ \(AndroidWebView\)/.test(navigator.userAgent)
type Snapshot = { token: string; refreshToken: string; classId: string }
let native: MessagePort | undefined
let systemNight: boolean | undefined
let themeChanged: (() => void) | undefined

export function androidNight() { return systemNight }
export function observeAndroidTheme(callback: () => void) { themeChanged = callback }
export function tellAndroid(value: string) { native?.postMessage(value) }
export function reportFocus(state: 'running' | 'paused' | 'idle') {
  tellAndroid('focus:' + state)
}
export function saveAndroidSession({token, refreshToken, classId}: Snapshot) {
  tellAndroid(token && refreshToken ? 'save:' + JSON.stringify({token, refreshToken, classId}) : 'clear')
}

export function connectAndroid(): Promise<Snapshot | null | undefined> {
  if (!inAndroid) return Promise.resolve(undefined)
  document.documentElement.dataset.client = 'android'
  document.querySelector('meta[name="viewport"]')?.setAttribute('content',
    'width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no')
  return new Promise(resolve => {
    // Keep the login page usable if a non-app client sent a matching user agent.
    const timer = window.setTimeout(() => {
      window.removeEventListener('message', connect)
      native?.close()
      native = undefined
      resolve(undefined)
    }, 5000)
    function connect(event: MessageEvent) {
      if (event.data !== 'zhishi:student:v1' || event.source !== null || !event.ports[0]) return
      window.removeEventListener('message', connect)
      native = event.ports[0]
      native.onmessage = ({data}) => {
        if (data === 'background') {
          window.dispatchEvent(new Event('zhishi:background'))
          return
        }
        if (data === 'dark' || data === 'light') {
          systemNight = data === 'dark'
          themeChanged?.()
          return
        }
        clearTimeout(timer)
        try {
          const reply = JSON.parse(data)
          systemNight = reply.night === true
          themeChanged?.()
          if (reply.session) {
            const {token, refreshToken, classId} = JSON.parse(reply.session)
            if (typeof token === 'string' && typeof refreshToken === 'string' && typeof classId === 'string') {
              resolve({token, refreshToken, classId})
              return
            }
          }
        } catch { tellAndroid('clear') }
        resolve(null)
      }
      tellAndroid('ready')
    }
    window.addEventListener('message', connect)
  })
}
