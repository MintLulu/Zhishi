<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { GraduationCap, KeyRound, ExternalLink, LogOut, Eye, EyeOff, Hash } from 'lucide-vue-next'
import Admin from './pages/Admin.vue'
import Dialog from './components/Dialog.vue'
import { api, loadClasses, logout as endSession, message, revokeToken, selectClass, session, setUser, signIn, type Session, type UserProfile } from './api/client'

const account = ref('')
const password = ref('')
const loading = ref(!!session.token)
const error = ref('')
const busy = ref(false)

const showPassword = ref(false)
const pwdOld = ref('')
const pwdNew = ref('')
const pwdConfirm = ref('')
const pwdBusy = ref(false)
const pwdError = ref('')
const pwdDone = ref(false)
// 登录框密码也支持小眼睛切换明文/密文
const loginVisible = ref(false)
// 密码被重置后的强制改密：弹窗不可关闭，改完才能继续使用后台
const pwdForced = ref(false)
const mustChange = computed(() => session.user?.mustChangePassword === true)
const isAdmin = computed(() => session.user?.role === 'ADMIN')
// 小眼睛：逐框独立切换明文/密文
const pwdOldVisible = ref(false)
const pwdNewVisible = ref(false)
const pwdConfirmVisible = ref(false)

// 学生端线上同域部署在 /，本地联调默认指向学生端 dev server；可用 VITE_STUDENT_WEB_URL 覆盖
const studentUrl = import.meta.env.VITE_STUDENT_WEB_URL || (import.meta.env.DEV ? 'http://localhost:5173/' : '/')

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
      // 密码已被重置：先弹窗引导设置新密码，班级数据等改完后再加载（否则会被 403 拦下报错）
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
  } catch (cause) { error.value = message(cause) }
  finally { busy.value = false }
}

async function logout() {
  error.value = ''
  try { await endSession() }
  catch (cause) { error.value = message(cause) }
}

// —— 管理端闲置自动登出：30 分钟无键鼠操作即退出（防离开工位被旁人使用后台）——
const IDLE_LOGOUT_MS = 30 * 60 * 1000
let lastActive = Date.now()
let idleTimer: ReturnType<typeof setInterval> | undefined
const markActive = () => { lastActive = Date.now() }
async function idleLogout() {
  if (!session.token || Date.now() - lastActive <= IDLE_LOGOUT_MS) return
  lastActive = Date.now()
  try { await endSession() }
  catch { /* 接口失败也照常清除本地会话 */ }
  error.value = '长时间未操作，已自动退出登录'
}

function changeClass(event: Event) {
  selectClass((event.target as HTMLSelectElement).value)
}

// 顶栏展示管理员可复制的当前班级入班码。
const currentClass = computed(() => session.classes.find(item => item.id === session.classId))
const copied = ref(false)
let copiedTimer: ReturnType<typeof setTimeout> | undefined
async function copyJoinCode() {
  const code = currentClass.value?.joinCode
  if (!code) return
  try { await navigator.clipboard.writeText(code) } catch { /* 剪贴板不可用时仅提示 */ }
  copied.value = true
  if (copiedTimer !== undefined) clearTimeout(copiedTimer)
  copiedTimer = setTimeout(() => { copied.value = false; copiedTimer = undefined }, 1600)
}

async function revokeOtherSessions() {
  if (!window.confirm('注销其他设备上的登录？当前这个浏览器继续可用。')) return
  try {
    await api('/settings/sessions', 'DELETE')
    window.alert('其他会话已注销。')
  } catch (cause) { error.value = message(cause) }
}

async function resetOwnDefaultPassword() {
  if (!isAdmin.value) return
  if (!window.confirm('将自己的密码重置为 12345678，并退出所有登录？')) return
  try {
    await api('/admin/me/password', 'PUT')
    window.alert('已重置为 12345678，请重新登录并立即改密。')
    await logout()
  } catch (cause) { error.value = message(cause) }
}

function openPasswordDialog() {
  pwdOld.value = pwdNew.value = pwdConfirm.value = ''
  pwdError.value = ''
  pwdDone.value = false
  pwdForced.value = mustChange.value
  showPassword.value = true
}

// 登录/会话恢复后发现密码被重置：自动弹出强制改密弹窗（双保险，正常路径已在 restore/login 里打开）
watch(mustChange, value => { if (value && !showPassword.value) openPasswordDialog() })

async function changePassword() {
  pwdError.value = ''
  pwdBusy.value = true
  try {
    // 后端会撤销该账号全部旧会话并返回新会话，必须 signIn 接住，否则马上被登出；
    // 校验顺序由服务端保证：原密码错误最优先，其次新密码格式，最后两次一致
    signIn(await api<Session>('/auth/password', 'PUT', {
      oldPassword: pwdOld.value, newPassword: pwdNew.value, confirmPassword: pwdConfirm.value,
    }))
    pwdDone.value = true
    if (pwdForced.value) {
      // 强制改密完成：标志位已随新会话清除，关弹窗、清旧报错并重新载入班级
      pwdForced.value = false
      error.value = ''
      setTimeout(async () => { showPassword.value = false; await restore() }, 900)
    } else {
      setTimeout(() => { showPassword.value = false }, 1500)
    }
  } catch (cause) { pwdError.value = message(cause) }
  finally { pwdBusy.value = false }
}

onMounted(() => {
  void restore()
  for (const type of ['pointerdown', 'pointermove', 'keydown', 'wheel', 'touchstart'] as const)
    window.addEventListener(type, markActive, { passive: true })
  idleTimer = setInterval(() => void idleLogout(), 60 * 1000)
})
onUnmounted(() => {
  if (idleTimer !== undefined) clearInterval(idleTimer)
  for (const type of ['pointerdown', 'pointermove', 'keydown', 'wheel', 'touchstart'] as const)
    window.removeEventListener(type, markActive)
})
</script>

<template>
  <p v-if="loading" class="loading-screen" role="status">正在载入管理后台…</p>
  <div v-else class="shell">
    <header class="topbar">
      <div class="identity"><span class="mark">知</span><span>智识有方</span></div>
      <div class="account">
        <span>管理后台</span>
        <span v-if="!session.user" class="role">教师 / 管理员</span>
        <template v-else>
          <span class="role">{{ session.user.displayName }}</span>
          <select v-if="session.classes.length" aria-label="当前班级" :value="session.classId" @change="changeClass">
            <option v-for="item in session.classes" :key="item.id" :value="item.id">{{ item.name }}</option>
          </select>
          <button v-if="currentClass?.joinCode" class="join-code" type="button" :title="'点击复制入班码 '+currentClass.joinCode" @click="copyJoinCode">
            <Hash :size="14" /><span>入班码</span><strong>{{ copied ? '已复制 ✓' : currentClass.joinCode }}</strong>
          </button>
          <button class="icon-button" title="修改密码" aria-label="修改密码" @click="openPasswordDialog"><KeyRound :size="18" /></button>
          <button class="icon-button" title="注销其他会话" aria-label="注销其他会话" @click="revokeOtherSessions"><LogOut :size="18" /></button>
          <button v-if="isAdmin" class="icon-button" title="重置我的密码为默认" aria-label="重置我的密码为默认" @click="resetOwnDefaultPassword"><KeyRound :size="18" /></button>
          <button class="icon-button" title="退出登录" aria-label="退出登录" @click="logout"><LogOut :size="18" /></button>
          <a class="icon-button" :href="studentUrl" title="前往学生端" aria-label="前往学生端"><ExternalLink :size="18" /></a>
        </template>
      </div>
    </header>
    <main v-if="!session.user" class="login-page">
      <form class="panel auth-form" @submit.prevent="login">
        <div class="motion-icon"><GraduationCap :size="22" /></div>
        <h1>管理后台登录</h1>
        <label>账号<input v-model.trim="account" required maxlength="254" autocomplete="username" /></label>
        <label>密码<span class="pwd-field"><input v-model="password" required :type="loginVisible ? 'text' : 'password'" autocomplete="current-password" /><button type="button" class="pwd-eye" :aria-label="loginVisible ? '隐藏密码' : '显示密码'" @click="loginVisible = !loginVisible"><EyeOff v-if="loginVisible" :size="16" /><Eye v-else :size="16" /></button></span></label>
        <p v-if="error || session.authNotice" class="error" role="alert">{{ error || session.authNotice }}</p>
        <button class="primary" :disabled="busy">{{ busy ? '正在登录…' : '登录' }}</button>
        <a class="link auth-student-link" :href="studentUrl">学生 / 教师浏览学习内容？前往学生端</a>
      </form>
    </main>
    <Admin v-else-if="session.classId || session.user.role === 'ADMIN'" :key="session.classId" :error="error" />
    <main v-else class="login-page">
      <section class="panel">
        <h1>选择班级</h1>
        <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="restore">重新载入班级</button></p>
        <p v-else>当前账号暂无可管理的班级。</p>
      </section>
    </main>
    <Dialog v-if="showPassword" :title="pwdForced ? '设置新密码' : '修改密码'" :locked="pwdForced" @close="!pwdForced && (showPassword = false)">
      <form @submit.prevent="changePassword">
        <p v-if="pwdForced && !pwdDone" class="pwd-forced-notice" role="status">您的密码已被管理员重置。为保障账号安全，请先设置新密码，完成后即可继续使用后台。</p>
        <label>原密码
          <span class="pwd-field"><input v-model="pwdOld" required :type="pwdOldVisible ? 'text' : 'password'" autocomplete="current-password" placeholder="被重置后请输入管理员告知的默认密码" /><button type="button" class="pwd-eye" :aria-label="pwdOldVisible ? '隐藏原密码' : '显示原密码'" @click="pwdOldVisible = !pwdOldVisible"><EyeOff v-if="pwdOldVisible" :size="16" /><Eye v-else :size="16" /></button></span>
        </label>
        <label>新密码
          <span class="pwd-field"><input v-model="pwdNew" required :type="pwdNewVisible ? 'text' : 'password'" autocomplete="new-password" placeholder="至少 8 个字符" /><button type="button" class="pwd-eye" :aria-label="pwdNewVisible ? '隐藏新密码' : '显示新密码'" @click="pwdNewVisible = !pwdNewVisible"><EyeOff v-if="pwdNewVisible" :size="16" /><Eye v-else :size="16" /></button></span>
        </label>
        <label>确认新密码
          <span class="pwd-field"><input v-model="pwdConfirm" required :type="pwdConfirmVisible ? 'text' : 'password'" autocomplete="new-password" placeholder="再次输入新密码" /><button type="button" class="pwd-eye" :aria-label="pwdConfirmVisible ? '隐藏确认密码' : '显示确认密码'" @click="pwdConfirmVisible = !pwdConfirmVisible"><EyeOff v-if="pwdConfirmVisible" :size="16" /><Eye v-else :size="16" /></button></span>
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
