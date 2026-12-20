import { createApp } from 'vue'
import App from './App.vue'
import './workspace.css'
import './style.css'
// 2026-12-20 管理端套用学生端主题（中性灰白 + 薄荷绿），最后载入覆盖旧配色
import './beautify.css'

createApp(App).mount('#app')
