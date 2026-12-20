import { createApp, watch } from 'vue'
import { connectAndroid, inAndroid, saveAndroidSession } from './android'
import { session } from './api'
// 共享 tokens.css 先载入，学生端旧版灰白主题样式后载入并覆盖绿色实验主题
import '../../packages/web-ui/tokens.css'
import App from './App.vue'
import './style.css'
import './workspace.css'
import './android.css'
// 2026-12-20 UI 视觉统一换肤（设计文档：中性灰白 + 薄荷绿），最后载入覆盖旧主题色
import './beautify.css'

async function start() {
  if (inAndroid) {
    const saved = await connectAndroid()
    // Native storage is authoritative on relaunch, including after explicit logout.
    if (saved) Object.assign(session, saved)
    else if (saved === null) {
      Object.assign(session, { token: '', refreshToken: '', classId: '' })
      for (const field of ['access', 'refresh', 'class']) sessionStorage.removeItem('zhishi.student.android.' + field)
    }
    watch(() => [session.token, session.refreshToken, session.classId], () => saveAndroidSession(session))
  }
  createApp(App).mount('#app')
}
void start()
