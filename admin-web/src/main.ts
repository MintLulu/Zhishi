import { createApp } from 'vue'
import App from './App.vue'
import './workspace.css'
import './style.css'
// 2026-12-20 管理端套用学生端主题（中性灰白 + 薄荷绿），最后载入覆盖旧配色
import './beautify.css'

// 深色主题：管理端自动跟随系统 prefers-color-scheme；支持 ?theme=dark|light 临时预览
const darkQuery = window.matchMedia('(prefers-color-scheme: dark)')
function applyAdminTheme() {
  const forced = new URLSearchParams(window.location.search).get('theme')
  const theme = forced === 'dark' || forced === 'light' ? forced : darkQuery.matches ? 'dark' : 'light'
  document.documentElement.dataset.theme = theme
}
applyAdminTheme()
darkQuery.addEventListener('change', applyAdminTheme)

createApp(App).mount('#app')
