// 剪贴板写入：优先异步 Clipboard API（仅 HTTPS/localhost 等安全上下文提供），
// HTTP 部署（如线上 120.78.x.x）降级为隐藏 textarea + execCommand('copy')。
export async function writeClipboard(text: string): Promise<boolean> {
  if (!text) return false
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch { /* 安全上下文限制或权限拒绝，走降级 */ }
  try {
    const area = document.createElement('textarea')
    area.value = text
    area.setAttribute('readonly', '')
    area.style.position = 'fixed'
    area.style.opacity = '0'
    document.body.appendChild(area)
    area.select()
    area.setSelectionRange(0, text.length)
    const ok = document.execCommand('copy')
    document.body.removeChild(area)
    return ok
  } catch { return false }
}
