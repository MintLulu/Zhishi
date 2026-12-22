<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ArrowLeft, ArrowRight, BookOpen, CalendarCheck, Clock3, Eye, EyeOff, LogOut, Settings, Users } from 'lucide-vue-next'
import { api, logout as endSession, message, session, setUser, type UserProfile } from '../api'
import type { Stats } from '../types'
import JoinClass from '../components/JoinClass.vue'
import AiConnectionSettings from '../components/AiConnectionSettings.vue'
import { applyPreferences, avatarLabel, downloadJson, preferences, type Preferences } from '../workspace'

const name = ref(session.user?.name || '')
const passwords = ref({ oldPassword: '', newPassword: '', confirmPassword: '' })
const pwdVisible = ref({ old: false, next: false, confirm: false })
const stats = ref<Stats>()
const loading = ref(true)
const busy = ref(false)
const error = ref('')
const notice = ref('')
const props = defineProps<{route?: string}>()
const section = computed(() => {
  const value = new URLSearchParams((props.route ?? '').split('?')[1] ?? '').get('section')
  return ['settings', 'preferences', 'ai'].includes(value ?? '') ? value : 'overview'
})
const pageTitle = computed(() => ({overview:'个人中心',settings:'账号设置',preferences:'学习偏好',ai:'API Key 配置'}[section.value!] ?? '个人中心'))
function navigate(target: string) { location.hash = target === 'overview' ? 'profile' : 'profile?section=' + target }
const settingsReady = ref(false)
const settings = ref<Preferences>({ ...preferences })

async function load() {
  loading.value = true
  error.value = ''
  try {
    stats.value = await api<Stats>('/overview')
  } catch (e) {
    error.value = message(e)
  } finally {
    loading.value = false
  }
}

async function act(work: () => Promise<void>) {
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await work()
  } catch (e) {
    error.value = message(e)
  } finally {
    busy.value = false
  }
}

function updateProfile() {
  return act(async () => {
    setUser(await api<UserProfile>('/profile', 'PUT', { name: name.value }))
    notice.value = '个人信息已保存'
  })
}

// 修改密码的成败提示就地展示在表单内，不再放到页面顶部横幅
const pwdBusy = ref(false)
const pwdError = ref('')
const pwdNotice = ref('')

async function changePassword() {
  pwdError.value = ''
  pwdNotice.value = ''
  pwdBusy.value = true
  try {
    // 校验顺序由服务端保证：原密码错误最优先，其次新密码格式，最后两次一致
    const { oldPassword, newPassword, confirmPassword } = passwords.value
    await api('/auth/password', 'PUT', { oldPassword, newPassword, confirmPassword })
    passwords.value = { oldPassword: '', newPassword: '', confirmPassword: '' }
    pwdVisible.value = { old: false, next: false, confirm: false }
    // 改密保留当前会话，无需重新登录；其他设备会话已被服务端注销
    pwdNotice.value = '密码已更新，当前登录继续有效，其他设备需重新登录'
  } catch (e) {
    pwdError.value = message(e)
  } finally {
    pwdBusy.value = false
  }
}

onMounted(() => { if (section.value === 'overview') void load() })
async function loadSettings() {
  error.value = ''
  try {
    settings.value = await api<Preferences>('/settings')
    settingsReady.value = true
  } catch (e) {
    error.value = message(e)
  }
}
onMounted(() => { if (section.value === 'preferences') void loadSettings() })

function saveSettings() {
  return act(async () => {
    applyPreferences(await api<Preferences>('/settings', 'PUT', settings.value))
    notice.value = '学习偏好已保存'
  })
}

// 主题下拉选择后立即生效并自动保存，不需要再点「保存偏好」
async function onThemeChange() {
  error.value = ''
  notice.value = ''
  const previous = { ...preferences }
  const next = { ...settings.value }
  applyPreferences(next)
  try {
    const saved = await api<Preferences>('/settings', 'PUT', next)
    settings.value = saved
    applyPreferences(saved)
    notice.value = saved.theme === 'DARK' ? '已切换为深色主题' : saved.theme === 'LIGHT' ? '已切换为浅色主题' : '主题已设为跟随系统'
  } catch (e) {
    applyPreferences(previous)
    settings.value = { ...previous }
    error.value = message(e)
  }
}

function exportData() {
  return act(async () => {
    downloadJson(await api('/settings/export'), '智识有方-个人学习数据.json')
    notice.value = '已准备个人学习数据下载'
  })
}

// 个人中心「退出登录」：注销当前会话并清除本地登录状态，回到登录页
const loggingOut = ref(false)
async function signOutNow() {
  if (loggingOut.value) return
  loggingOut.value = true
  try { await endSession() }
  catch { /* logout 内部已清除本地会话 */ }
  finally { loggingOut.value = false }
}

async function revoke() {
  if (!window.confirm('注销所有其他设备或浏览器上的登录？')) return
  await act(async () => {
    await api('/settings/sessions', 'DELETE')
    notice.value = '其他会话已注销'
  })
}
</script>

<template>
  <div class="page-title">
    <div>
      <h1>{{ pageTitle }}</h1>
      <p>{{ section === 'overview' ? '回顾学习进展，管理你的班级。' : section === 'settings' ? '管理个人资料、登录安全与数据。' : section === 'preferences' ? '让工作台适合你的学习节奏。' : '管理个人 AI 连接与获授权的班级来源。' }}</p>
    </div>
    <button v-if="section === 'overview'" class="primary" type="button" @click="navigate('settings')">
      <Settings :size="17" /> 账号设置
    </button>
  </div>
  <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="section === 'preferences' ? loadSettings() : load()">重新载入</button></p>
  <p v-if="notice" class="notice" role="status">{{ notice }}</p>

  <template v-if="section === 'overview'">
    <div class="quick-grid metric-grid">
      <div class="quick-card"><BookOpen :size="22" /><strong>{{ stats?.recitations ?? '—' }}</strong><small>完成复述</small></div>
      <div class="quick-card"><Clock3 :size="22" /><strong>{{ stats ? Math.floor(stats.focusMs / 60000) : '—' }}</strong><small>累计自习分钟</small></div>
      <div class="quick-card"><CalendarCheck :size="22" /><strong>{{ stats?.due ?? '—' }}</strong><small>到期复习</small></div>
      <div class="quick-card"><Users :size="22" /><strong>{{ stats?.posts ?? '—' }}</strong><small>学习成果</small></div>
    </div>

    <section class="panel class-panel">
      <div class="section-head"><h2>我的班级</h2><span v-if="loading" class="pill">载入中</span></div>
      <ul v-if="session.classes.length">
        <li v-for="item in session.classes" :key="item.id">
          {{ item.name }} <span v-if="item.id === session.classId" class="pill">当前班级</span>
        </li>
      </ul>
      <p v-else class="muted">还没有加入班级。可以在下方加入，或等待老师邀请。</p>
      <details><summary>加入其他班级</summary><JoinClass /></details>
    </section>

    <section class="panel logout-panel">
      <div class="section-head"><h2>退出登录</h2></div>
      <p class="muted">退出当前账号，下次登录需要重新输入账号和密码。</p>
      <button class="secondary logout-button" type="button" :disabled="loggingOut" @click="signOutNow"><LogOut :size="17" /> {{ loggingOut ? '正在退出…' : '退出登录' }}</button>
    </section>
  </template>

  <section v-else-if="section === 'settings'" class="settings-view">
    <button class="link back" type="button" @click="navigate('overview')"><ArrowLeft :size="16" /> 返回个人中心</button>
    <div class="account-layout">
    <section class="panel account-card"><h2>个人资料</h2><p class="muted">用户名用于登录，昵称用于展示。</p>
    <form class="settings-block" @submit.prevent="updateProfile">
      <label>账号<input :value="session.user?.username" readonly /></label>
      <label>昵称<input v-model.trim="name" required maxlength="60" /></label>
      <button class="primary" :disabled="busy">保存信息</button>
    </form>

    </section>
    <section class="panel account-card"><h2>修改密码</h2><p class="muted">请先验证原密码，再设置新密码。</p>
    <form class="settings-block" @submit.prevent="changePassword">
      <label>原密码<span class="pwd-field"><input v-model="passwords.oldPassword" :type="pwdVisible.old ? 'text' : 'password'" autocomplete="current-password" required /><button type="button" class="pwd-eye" :aria-label="pwdVisible.old ? '隐藏原密码' : '显示原密码'" @click="pwdVisible.old = !pwdVisible.old"><Eye v-if="pwdVisible.old" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
      <label>新密码<span class="pwd-field"><input v-model="passwords.newPassword" :type="pwdVisible.next ? 'text' : 'password'" autocomplete="new-password" minlength="8" maxlength="72" placeholder="至少 8 个字符，最多 72 字节" required /><button type="button" class="pwd-eye" :aria-label="pwdVisible.next ? '隐藏新密码' : '显示新密码'" @click="pwdVisible.next = !pwdVisible.next"><Eye v-if="pwdVisible.next" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
      <label>确认新密码<span class="pwd-field"><input v-model="passwords.confirmPassword" :type="pwdVisible.confirm ? 'text' : 'password'" autocomplete="new-password" minlength="8" maxlength="72" required /><button type="button" class="pwd-eye" :aria-label="pwdVisible.confirm ? '隐藏确认密码' : '显示确认密码'" @click="pwdVisible.confirm = !pwdVisible.confirm"><Eye v-if="pwdVisible.confirm" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
      <p v-if="pwdError" class="error" role="alert">{{ pwdError }}</p>
      <p v-if="pwdNotice" class="notice" role="status">{{ pwdNotice }}</p>
      <button class="secondary" :disabled="pwdBusy">修改密码</button>
    </form>

    </section>
    </div>
    <nav class="settings-shortcuts" aria-label="更多账号设置">
      <button class="panel settings-shortcut" type="button" @click="navigate('preferences')"><span><strong>学习偏好</strong><small>主题、字号、头像、学习目标与提醒</small></span><ArrowRight :size="20" /></button>
      <button class="panel settings-shortcut" type="button" @click="navigate('ai')"><span><strong>API Key 配置</strong><small>个人连接、测试与班级共享来源</small></span><ArrowRight :size="20" /></button>
    </nav>
    <section class="panel privacy-section">
      <h2>隐私与数据</h2>
      <p class="muted">导出你的学习记录，或结束其他设备上的登录。当前会话会保留。</p>
      <div class="actions"><button class="secondary" type="button" :disabled="busy" @click="exportData">导出学习数据</button><button class="link" type="button" :disabled="busy" @click="revoke">注销其他会话</button></div>
    </section>
  </section>
  <section v-else class="panel settings-detail">
    <button class="link back" type="button" @click="navigate('settings')"><ArrowLeft :size="16" /> 返回账号设置</button>
    <template v-if="section === 'preferences'">
      <form @submit.prevent="saveSettings">
        <div class="field-pair">
          <label>主题<select v-model="settings.theme" aria-label="主题" :disabled="!settingsReady" @change="onThemeChange"><option value="SYSTEM">跟随系统</option><option value="LIGHT">浅色</option><option value="DARK">深色</option></select><small class="field-hint">切换后立即生效并自动保存</small></label>
          <label>字号<select v-model="settings.fontSize" aria-label="字号"><option value="NORMAL">标准</option><option value="LARGE">大字</option></select></label>
        </div>
        <label>头像样式<select v-model="settings.avatar" aria-label="头像样式"><option v-for="(label, id) in avatarLabel" :key="id" :value="id">{{ label || '昵称首字' }}</option></select></label>
        <div class="field-pair"><label>每日自习目标（分钟）<input v-model.number="settings.focusGoal" type="number" min="1" max="240" required /></label><label>每日复习目标（项）<input v-model.number="settings.reviewGoal" type="number" min="1" max="100" required /></label></div>
        <label class="checkbox"><input v-model="settings.reminders" type="checkbox" /> 首页显示到期复习建议</label>
        <button class="primary" :disabled="busy || !settingsReady">保存偏好</button>
      </form>


    </template>
    <AiConnectionSettings v-else :key="session.user?.id" />
  </section>
</template>

<style scoped>
.settings-view { display: grid; gap: 22px; max-width: 1080px; margin-inline: auto; }
.back { justify-self: start; margin-bottom: 12px; }
.account-layout { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 20px; align-items: stretch; }
.account-card { min-width: 0; margin: 0; }
.account-card > .muted { margin-top: 8px; }
.field-hint { color: var(--text-secondary); font-size: 11.5px; font-weight: 400; line-height: 1.4; }
.settings-block { display: block; }
.settings-shortcuts { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 20px; }
.settings-shortcut { display: flex; align-items: center; justify-content: space-between; gap: 16px; text-align: left; color: inherit; font: inherit; margin: 0; }
.settings-shortcut:hover { border-color: var(--primary); }
.settings-shortcut strong { display: block; font-size: 16px; }
.settings-shortcut small { display: block; color: var(--muted); margin-top: 7px; line-height: 1.6; white-space: normal; }
.privacy-section .actions { margin-top: 16px; }
.privacy-section p { margin-top: 8px; }
.settings-detail { max-width: 850px; margin-inline: auto; }
.settings-detail form { max-width: 670px; }
.class-panel li { padding: 14px 0; border-bottom: 1px solid var(--line); }
.class-panel details { margin-top: 20px; }
.logout-panel { margin-top: 14px; }
.logout-panel > .muted { margin-top: 6px; }
.logout-button { margin-top: 12px; }
@media (max-width: 760px) {
  .account-layout, .settings-shortcuts { grid-template-columns: minmax(0, 1fr); }
}
</style>
