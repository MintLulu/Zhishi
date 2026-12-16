<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { GraduationCap, Eye, EyeOff } from 'lucide-vue-next'
import Admin from './pages/Admin.vue'
import Dialog from './components/Dialog.vue'
import { api, loadClasses, logout as endSession, message, revokeToken, session, setUser, signIn, startSessionMonitor, type Session, type UserProfile } from './api/client'

const account = ref('')
const password = ref('')
const loading = ref(!!session.token)
const error = ref('')
const sessionNotice = ref('')
const busy = ref(false)

const showPassword = ref(false)
const pwdOld = ref('')
const pwdNew = ref('')
const pwdConfirm = ref('')
const pwdBusy = ref(false)
const pwdError = ref('')
const pwdDone = ref(false)
const loginVisible = ref(false)
const setupMode = ref(false)
const setupToken = ref('')
const setupNew = ref('')
const setupConfirm = ref('')
const pwdForced = ref(false)
const mustChange = computed(() => session.user?.mustChangePassword === true)
const pwdOldVisible = ref(false)
const pwdNewVisible = ref(false)
const pwdConfirmVisible = ref(false)

// 本地联调跟随当前访问 host（127.0.0.1 / localhost），避免跨源丢失登录态
const studentUrl = import.meta.env.VITE_STUDENT_WEB_URL
  || (import.meta.env.DEV ? `${window.location.protocol}//${window.location.hostname}:5173/` : '/')

async function restore() {
  if (!session.token) return
  loading.value = true
  try {
    const user = setUser(await api<UserProfile>('/users/me'))
    if (user.role === 'STUDENT') {
      await endSession()
      throw new Error('此管理端仅供教师和管理员使用。')
    }
    if (user.mustChangePassword) {
      openPasswordDialog()
      return
    }
    await loadClasses(true)
  } catch (cause) {
    error.value = message(cause)
  } finally {
    loading.value = false
  }
}

async function completeSetup() {
  error.value = ''
  session.authNotice = ''
  busy.value = true
  try {
    await api('/auth/password-setup', 'POST', {
      account: account.value, setupToken: setupToken.value, newPassword: setupNew.value, confirmPassword: setupConfirm.value,
    })
    setupMode.value = false
    setupToken.value = setupNew.value = setupConfirm.value = ''
    session.authNotice = '密码已设置，请登录'
  } catch (cause) {
    error.value = message(cause)
  } finally {
    busy.value = false
  }
}

async function login() {
  error.value = ''
  session.authNotice = ''
  busy.value = true
  try {
    const result = await api<Session>('/auth/login', 'POST', { account: account.value, password: password.value })
    if (result.user.role === 'STUDENT') {
      await revokeToken(result.accessToken)
      throw new Error('此管理端仅供教师和管理员使用。')
    }
    signIn(result)
    password.value = ''
    if (result.user.mustChangePassword) openPasswordDialog()
    else await loadClasses(true)
  } catch (cause) {
    error.value = message(cause)
  } finally {
    busy.value = false
  }
}

async function logout() {
  error.value = ''
  try { await endSession() }
  catch (cause) { error.value = message(cause) }
}

const logoutOthersConfirm = ref(false)
const logoutOthersBusy = ref(false)
function openLogoutOthersConfirm() { error.value = ''; logoutOthersConfirm.value = true }
function closeLogoutOthersConfirm() { if (!logoutOthersBusy.value) logoutOthersConfirm.value = false }
let noticeTimer: ReturnType<typeof setTimeout> | undefined
async function logoutOtherSessions() {
  if (!logoutOthersConfirm.value || logoutOthersBusy.value) return
  error.value = ''
  logoutOthersBusy.value = true
  try {
    const res = await api<{ revoked: number }>('/settings/sessions', 'DELETE')
    logoutOthersConfirm.value = false
    sessionNotice.value = res.revoked > 0 ? `已注销其他 ${res.revoked} 个设备的登录会话` : '当前没有其他在线设备会话'
    if (noticeTimer !== undefined) clearTimeout(noticeTimer)
    noticeTimer = setTimeout(() => { sessionNotice.value = ''; noticeTimer = undefined }, 4000)
  } catch (cause) {
    error.value = message(cause)
  } finally { logoutOthersBusy.value = false }
}

// 管理端闲置自动登出：30 分钟无键鼠操作即退出
const IDLE_LOGOUT_MS = 30 * 60 * 1000
let lastActive = Date.now()
let idleTimer: ReturnType<typeof setInterval> | undefined
const markActive = () => { lastActive = Date.now() }
async function idleLogout() {
  if (!session.token || Date.now() - lastActive <= IDLE_LOGOUT_MS) return
  lastActive = Date.now()
  try { await endSession() }
  catch { /* 忽略网络异常，强制清除本地会话 */ }
  error.value = '长时间未操作，已自动退出登录'
}

function openPasswordDialog() {
  pwdOld.value = pwdNew.value = pwdConfirm.value = ''
  pwdError.value = ''
  pwdDone.value = false
  pwdForced.value = mustChange.value
  showPassword.value = true
}

watch(mustChange, value => { if (value && !showPassword.value) openPasswordDialog() })
watch(() => session.user, user => {
  if (user) return
  showPassword.value = false
  pwdForced.value = false
  pwdOld.value = pwdNew.value = pwdConfirm.value = ''
  logoutOthersConfirm.value = false
  sessionNotice.value = ''
}, { flush: 'sync' })

async function changePassword() {
  pwdError.value = ''
  pwdBusy.value = true
  try {
    signIn(await api<Session>('/auth/password', 'PUT', {
      ...(pwdForced.value ? {} : { oldPassword: pwdOld.value }), newPassword: pwdNew.value, confirmPassword: pwdConfirm.value,
    }))
    pwdDone.value = true
    try { await endSession() } catch { /* password change already revoked the token; local sign-out still ran */ }
    session.authNotice = '密码已更新，请重新登录'
    showPassword.value = false
  } catch (cause) {
    pwdError.value = message(cause)
  } finally {
    pwdBusy.value = false
  }
}

let stopSessionMonitor: (() => void) | undefined
onMounted(() => {
  stopSessionMonitor = startSessionMonitor()
  void restore()
  for (const type of ['pointerdown', 'pointermove', 'keydown', 'wheel', 'touchstart'] as const)
    window.addEventListener(type, markActive, { passive: true })
  idleTimer = setInterval(() => void idleLogout(), 60 * 1000)
})
onUnmounted(() => {
  stopSessionMonitor?.()
  if (idleTimer !== undefined) clearInterval(idleTimer)
  if (noticeTimer !== undefined) clearTimeout(noticeTimer)
  for (const type of ['pointerdown', 'pointermove', 'keydown', 'wheel', 'touchstart'] as const)
    window.removeEventListener(type, markActive)
})
</script>

<template>
  <p v-if="loading" class="loading-screen" role="status">正在载入管理后台…</p>
  <div v-else class="shell">
    <template v-if="!session.user">
      <header class="topbar">
        <div class="identity"><span class="mark">知</span><span>智识有方</span></div>
        <div class="account">
          <span>管理后台</span>
          <span class="role">教师 / 管理员</span>
        </div>
      </header>
      <main class="login-page">
        <form class="panel auth-form" @submit.prevent="setupMode ? completeSetup() : login()">
          <div class="motion-icon"><GraduationCap :size="22" /></div>
          <h1>{{ setupMode ? '设置初始密码' : '管理后台登录' }}</h1>
          <label>账号<input v-model.trim="account" required maxlength="254" autocomplete="username" /></label>
          <label v-if="setupMode">一次性设置口令<span class="pwd-field"><input v-model="setupToken" required :type="loginVisible ? 'text' : 'password'" autocomplete="one-time-code" /><button type="button" class="pwd-eye" :aria-label="loginVisible ? '隐藏口令' : '显示口令'" @click="loginVisible = !loginVisible"><Eye v-if="loginVisible" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
          <label v-if="!setupMode">密码<span class="pwd-field"><input v-model="password" required :type="loginVisible ? 'text' : 'password'" autocomplete="current-password" /><button type="button" class="pwd-eye" :aria-label="loginVisible ? '隐藏密码' : '显示密码'" @click="loginVisible = !loginVisible"><Eye v-if="loginVisible" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
          <label v-if="setupMode">新密码<span class="pwd-field"><input v-model="setupNew" required minlength="8" :type="loginVisible ? 'text' : 'password'" autocomplete="new-password" /><button type="button" class="pwd-eye" :aria-label="loginVisible ? '隐藏密码' : '显示密码'" @click="loginVisible = !loginVisible"><Eye v-if="loginVisible" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
          <label v-if="setupMode">确认新密码<span class="pwd-field"><input v-model="setupConfirm" required minlength="8" :type="loginVisible ? 'text' : 'password'" autocomplete="new-password" /><button type="button" class="pwd-eye" :aria-label="loginVisible ? '隐藏密码' : '显示密码'" @click="loginVisible = !loginVisible"><Eye v-if="loginVisible" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
          <p v-if="error || session.authNotice" class="error" role="alert">{{ error || session.authNotice }}</p>
          <button class="primary full-btn" :disabled="busy">{{ busy ? (setupMode ? '正在保存…' : '正在登录…') : (setupMode ? '保存密码' : '登录') }}</button>
          <button type="button" class="link auth-student-link" @click="setupMode = !setupMode; error = ''">{{ setupMode ? '返回登录' : '使用一次性口令设置密码' }}</button>
          <a class="link auth-student-link" :href="studentUrl">学生账号请前往学生端登录</a>
        </form>
      </main>
    </template>

    <Admin
      v-else
      :key="session.classId || 'global'"
      :error="error"
      :session-notice="sessionNotice"
      :student-url="studentUrl"
      @open-password="openPasswordDialog"
      @logout="logout"
      @logout-others="openLogoutOthersConfirm"
    />

    <Dialog v-if="logoutOthersConfirm" title="注销其他会话" @close="closeLogoutOthersConfirm">
      <p>此操作将强制退出您在其他设备上的登录，当前浏览器不受影响。是否继续？</p>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <div class="dialog-actions-row">
        <button type="button" class="link" :disabled="logoutOthersBusy" @click="closeLogoutOthersConfirm">取消</button>
        <button class="danger-button" :disabled="logoutOthersBusy" @click="logoutOtherSessions">{{ logoutOthersBusy ? '正在注销…' : '确认注销' }}</button>
      </div>
    </Dialog>

    <Dialog v-if="showPassword" :title="pwdForced ? '设置新密码' : '修改密码'" :locked="pwdForced" @close="!pwdForced && (showPassword = false)">
      <form @submit.prevent="changePassword">
        <p v-if="pwdForced && !pwdDone" class="pwd-forced-notice" role="status">首次登录（或密码刚被管理员重置）：为保障账号安全，请先设置自己的新密码，完成后即可继续使用后台。</p>
        <label v-if="!pwdForced">原密码
          <span class="pwd-field"><input v-model="pwdOld" required :type="pwdOldVisible ? 'text' : 'password'" autocomplete="current-password" placeholder="请输入当前密码" /><button type="button" class="pwd-eye" :aria-label="pwdOldVisible ? '隐藏原密码' : '显示原密码'" @click="pwdOldVisible = !pwdOldVisible"><Eye v-if="pwdOldVisible" :size="16" /><EyeOff v-else :size="16" /></button></span>
        </label>
        <label>新密码
          <span class="pwd-field"><input v-model="pwdNew" required :type="pwdNewVisible ? 'text' : 'password'" autocomplete="new-password" placeholder="至少 8 个字符" /><button type="button" class="pwd-eye" :aria-label="pwdNewVisible ? '隐藏新密码' : '显示新密码'" @click="pwdNewVisible = !pwdNewVisible"><Eye v-if="pwdNewVisible" :size="16" /><EyeOff v-else :size="16" /></button></span>
        </label>
        <label>确认新密码
          <span class="pwd-field"><input v-model="pwdConfirm" required :type="pwdConfirmVisible ? 'text' : 'password'" autocomplete="new-password" placeholder="再次输入新密码" /><button type="button" class="pwd-eye" :aria-label="pwdConfirmVisible ? '隐藏确认密码' : '显示确认密码'" @click="pwdConfirmVisible = !pwdConfirmVisible"><Eye v-if="pwdConfirmVisible" :size="16" /><EyeOff v-else :size="16" /></button></span>
        </label>
        <p v-if="pwdError" class="error" role="alert">{{ pwdError }}</p>
        <p v-if="pwdDone" class="pwd-ok" role="status">密码已更新，本设备的登录状态已自动刷新。</p>
        <div class="pwd-actions">
          <button v-if="pwdForced" type="button" class="link" @click="logout">退出登录</button>
          <button v-else type="button" class="link" @click="showPassword = false">取消</button>
          <button class="primary" :disabled="pwdBusy || pwdDone">{{ pwdBusy ? '正在提交…' : pwdForced ? '设置新密码' : '确认修改' }}</button>
        </div>
      </form>
    </Dialog>
  </div>
</template>
