<script setup lang="ts">
import { computed, defineAsyncComponent, onMounted, ref, watch } from 'vue'
import { ArrowLeft, ArrowRight, BarChart3, BookOpen, CalendarCheck, CalendarDays, Eye, EyeOff, LayoutDashboard, LayoutGrid, LibraryBig, LogOut, Orbit, Timer, Users, UserRound, WifiOff } from 'lucide-vue-next'
import { api, loadClasses, logout as endSession, message, revokeToken, selectClass, session, setUser, signIn, type Session, type UserProfile } from './api'
import Home from './pages/Home.vue'
import Recite from './pages/Recite.vue'
import Focus from './pages/Focus.vue'
import Review from './pages/Review.vue'
import Circle from './pages/Circle.vue'
import Profile from './pages/Profile.vue'
import Brand from './components/Brand.vue'
import JoinClass from './components/JoinClass.vue'
import Plan from './pages/Plan.vue'
import Report from './pages/Report.vue'
import { avatarLabel,loadPreferences,preferences,resetPreferences,studyFloater } from './workspace'
import { invalidNewPassword, passwordHint } from './passwordRules'
const Library = defineAsyncComponent(() => import('./pages/Library.vue'))
// 线上同域部署在 /admin/，本地联调默认指向管理端 dev server；可用 VITE_ADMIN_WEB_URL 覆盖
const adminUrl = import.meta.env.VITE_ADMIN_WEB_URL || (import.meta.env.DEV ? `${window.location.protocol}//${window.location.hostname}:5174/admin/` : '/admin/')

const navigation = [
  { id: 'home', name: '学习首页', icon: LayoutGrid, page: Home },
  { id: 'plan', name: '学习计划', icon: CalendarDays, page: Plan },
  { id: 'library', name: '知识库', icon: LibraryBig, page: Library },
  { id: 'recite', name: '知识复述', icon: BookOpen, page: Recite },
  { id: 'focus', name: '自习专注', icon: Timer, page: Focus },
  { id: 'review', name: '复习中心', icon: CalendarCheck, page: Review },
  { id: 'circle', name: '学习圈子', icon: Users, page: Circle },
  { id: 'report', name: '学习报告', icon: BarChart3, page: Report },
  { id: 'profile', name: '个人中心', icon: UserRound, page: Profile },
]
const path = ref(location.hash.slice(1) || 'home')
const active = computed(() => navigation.find(item => item.id === path.value.split('?')[0]) || navigation[0])
const register = ref(false)
const setup = ref(false)
const busy = ref(false)
const loading = ref(!!session.token)
const classesFailed = ref(false)
const error = ref('')
const online = ref(navigator.onLine)
const minimal = ref(false)
const login = ref({ account: '', password: '', confirm: '', displayName: '', setupToken: '' })
// 密码被管理员重置后，登录必须先设置新密码才能进入工作台
const mustChange = computed(() => session.user?.mustChangePassword === true)
const forced = ref({ current: '', next: '', confirm: '', busy: false, error: '' })
// 小眼睛：强制改密页逐框独立切换明文/密文
const forcedVisible = ref({ current: false, next: false, confirm: false })
// 登录/注册框密码也支持小眼睛切换明文/密文
const loginVisible = ref(false)
async function forcedChange() {
  forced.value.error = ''
  // 先做与后端一致的前端校验，避免把明显不合规的密码发到服务端再被笼统拒绝
  const invalid = invalidNewPassword(forced.value.next)
  if (invalid) { forced.value.error = invalid; return }
  if (forced.value.next !== forced.value.confirm) {
    forced.value.error = '两次输入的新密码不一致'
    return
  }
  forced.value.busy = true
  try {
    // 强制改密接口会撤销全部旧会话，完成后必须回登录页重新认证。
    // 校验顺序由服务端保证：原密码错误最优先，其次新密码格式，最后两次一致
    await api<{ accepted: boolean }>('/auth/password-setup', 'POST', {
      oldPassword: forced.value.current, newPassword: forced.value.next, confirmPassword: forced.value.confirm,
    })
    forced.value = { current: '', next: '', confirm: '', busy: false, error: '' }
    // 改密后服务端已撤销全部会话，必须回到登录页重新认证。
    try { await endSession() } catch { /* server already revoked the token; logout still clears local state */ }
    classesFailed.value = false
    error.value = ''
  } catch (cause) { forced.value.error = message(cause) }
  finally { forced.value.busy = false }
}
watch(()=>session.user?.id,()=>{if(session.user?.role==='STUDENT')void loadPreferences().catch(()=>{});else resetPreferences()},{immediate:true})
const avatar=computed(()=>avatarLabel[preferences.avatar]||session.user?.name[0]||'学')
function changeRoute() {
  path.value = location.hash.slice(1) || 'home'
  if (active.value.id !== 'focus') minimal.value = false
  error.value = ''
}
window.addEventListener('hashchange', changeRoute)
window.addEventListener('online', () => online.value = true)
window.addEventListener('offline', () => online.value = false)
async function reloadClasses() {
  classesFailed.value = false
  error.value = ''
  try { await loadClasses() }
  catch (cause) { classesFailed.value = true; error.value = message(cause) }
}

async function restore() {
  if (!session.token) return
  loading.value = true
  try {
    const user = setUser(await api<UserProfile>('/users/me'))
    if (user.role !== 'STUDENT') {
      await endSession()
      throw new Error('教师和管理员请使用管理端登录。')
    }
    await reloadClasses()
  } catch (cause) {
    error.value = message(cause)
  } finally {
    loading.value = false
  }
}
onMounted(restore)

async function authenticate() {
  error.value = ''
  session.authNotice = ''
  const { account, password, displayName, setupToken } = login.value
  if (register.value || setup.value) {
    const invalid = invalidNewPassword(password)
    if (invalid) { error.value = invalid; return }
    if (password !== login.value.confirm) { error.value = '两次输入的密码不一致。'; return }
  }
  busy.value = true
  try {
    if (setup.value) {
      await api('/auth/password-setup', 'POST', {
        account, setupToken, newPassword: password, confirmPassword: login.value.confirm,
      })
      setup.value = false
      login.value = { account, password: '', confirm: '', displayName: '', setupToken: '' }
      session.authNotice = '密码已设置，请登录'
      return
    }
    if (register.value) {
      await api('/auth/register', 'POST', { account, password, displayName })
      register.value = false
      login.value = { account, password: '', confirm: '', displayName: '', setupToken: '' }
      session.authNotice = '注册成功，请登录'
      return
    }
    const result = await api<Session>('/auth/login', 'POST', { account, password })
    if (result.user.role !== 'STUDENT') {
      await revokeToken(result.accessToken)
      throw new Error('教师和管理员请使用管理端登录。')
    }
    signIn(result)
    login.value.password = ''
    if (result.user.mustChangePassword) forced.value.current = password
    if (!navigation.some(item => item.id === path.value.split('?')[0])) location.hash = 'home'
    await reloadClasses()
  } catch (cause) { error.value = message(cause) }
  finally { busy.value = false }
}

async function logout() {
  error.value = ''
  try { await endSession() }
  catch (cause) { error.value = message(cause) }
}

function switchClass(event: Event) {
  selectClass((event.target as HTMLSelectElement).value)
  location.hash = 'home'
}

function setAuthMode(toRegister: boolean, toSetup = false) {
  register.value = toRegister
  setup.value = toSetup
  error.value = ''
  session.authNotice = ''
  login.value.password = ''
  login.value.confirm = ''
  login.value.setupToken = ''
  loginVisible.value = false
}
</script>

<template>
  <div v-if="loading" class="loading-screen"><Orbit class="spin" /> 正在载入学习空间</div>
  <main v-else-if="!session.user" class="auth-layout">
    <section class="auth-cover">
      <Brand caption="学习工作台" />
      <div class="auth-intro">
        <div class="eyebrow"><span class="signal"></span> 知识复述 · 专注学习 · 巩固复习</div>
        <h1>把所学讲清楚，<br />把所疑练明白。</h1>
        <p>记录每一次复述，把今天的疑问变成下一次学习的起点。</p>
      </div>
      <div class="orbital" aria-hidden="true"><i></i><i></i><i></i><b></b><em></em></div>
    </section>
    <section class="auth-main">
      <form class="auth-form" @submit.prevent="authenticate">
        <div class="motion-icon"><BookOpen :size="24" /></div>
        <div class="auth-tabs" role="tablist" aria-label="学生账号">
          <button type="button" role="tab" :aria-selected="!register && !setup" :class="{ active: !register && !setup }" @click="setAuthMode(false)">登录</button>
          <button type="button" role="tab" :aria-selected="register" :class="{ active: register }" @click="setAuthMode(true)">注册</button>
          <button type="button" role="tab" :aria-selected="setup" :class="{ active: setup }" @click="setAuthMode(false, true)">设置初始密码</button>
        </div>
        <h2>{{ setup ? '设置登录密码' : register ? '创建学习账号' : '登录学习空间' }}</h2>
        <p>{{ setup ? '使用教师发给你的一次性口令设置自己的密码，完成后请再登录。' : register ? '用一个账号保存你的学习记录。' : '继续你的复述、专注与复习。' }}</p>
        <label v-if="register">昵称<input v-model.trim="login.displayName" name="displayName" required maxlength="80" autocomplete="nickname" placeholder="怎么称呼你" /></label>
        <label>账号<input v-model.trim="login.account" name="account" required maxlength="254" autocomplete="username" placeholder="输入账号" /></label>
        <label v-if="setup">一次性设置口令<span class="pwd-field"><input v-model="login.setupToken" name="setupToken" required :type="loginVisible ? 'text' : 'password'" maxlength="72" autocomplete="one-time-code" placeholder="教师告知的一次性口令" /><button type="button" class="pwd-eye" :aria-label="loginVisible ? '隐藏口令' : '显示口令'" @click="loginVisible = !loginVisible"><Eye v-if="loginVisible" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
        <label>{{ setup ? '新密码' : '密码' }}<span class="pwd-field"><input v-model="login.password" name="password" required :minlength="register || setup ? 8 : undefined" :type="loginVisible ? 'text' : 'password'" maxlength="72" :autocomplete="register || setup ? 'new-password' : 'current-password'" :placeholder="register || setup ? '至少 8 个字符，最多 72 字节' : '输入密码'" /><button type="button" class="pwd-eye" :aria-label="loginVisible ? '隐藏密码' : '显示密码'" @click="loginVisible = !loginVisible"><Eye v-if="loginVisible" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
        <label v-if="register || setup">确认密码<span class="pwd-field"><input v-model="login.confirm" name="confirmPassword" required minlength="8" :type="loginVisible ? 'text' : 'password'" maxlength="72" autocomplete="new-password" placeholder="再输入一次密码" /><button type="button" class="pwd-eye" :aria-label="loginVisible ? '隐藏确认密码' : '显示确认密码'" @click="loginVisible = !loginVisible"><Eye v-if="loginVisible" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
        <p v-if="register || setup" class="password-hint">{{ passwordHint }}</p>
        <p v-if="error || session.authNotice" :class="error ? 'error' : 'notice'" :role="error ? 'alert' : 'status'">{{ error || session.authNotice }}</p>
        <button class="primary auth-button" :disabled="busy">{{ busy ? (setup ? '正在保存…' : register ? '正在注册…' : '正在验证…') : (setup ? '保存密码' : register ? '注册' : '登录') }} <ArrowRight :size="16" /></button>
        <div class="auth-links">
          <button type="button" class="link" @click="setAuthMode(!register && !setup)">{{ register || setup ? '已有账号，去登录' : '没有账号，去注册' }}</button>
          <a v-if="adminUrl" :href="adminUrl">管理端入口</a>
        </div>
      </form>
    </section>
  </main>
  <main v-else-if="mustChange" class="loading-screen enrollment">
    <section class="panel">
      <Brand caption="学习工作台" />
      <h1>设置新密码</h1>
      <p>检测到你的密码刚被重置。为了账号安全，请先设置自己的新密码，再进入学习空间。</p>
      <form class="auth-form" @submit.prevent="forcedChange">
        <label>当前密码<span class="pwd-field"><input v-model="forced.current" required :type="forcedVisible.current ? 'text' : 'password'" maxlength="72" autocomplete="current-password" placeholder="教师重置的默认密码" /><button type="button" class="pwd-eye" :aria-label="forcedVisible.current ? '隐藏当前密码' : '显示当前密码'" @click="forcedVisible.current = !forcedVisible.current"><Eye v-if="forcedVisible.current" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
        <label>新密码<span class="pwd-field"><input v-model="forced.next" required :type="forcedVisible.next ? 'text' : 'password'" maxlength="72" autocomplete="new-password" placeholder="至少 8 个字符，最多 72 字节" /><button type="button" class="pwd-eye" :aria-label="forcedVisible.next ? '隐藏新密码' : '显示新密码'" @click="forcedVisible.next = !forcedVisible.next"><Eye v-if="forcedVisible.next" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
        <p class="password-hint">{{ passwordHint }}</p>
        <label>确认新密码<span class="pwd-field"><input v-model="forced.confirm" required :type="forcedVisible.confirm ? 'text' : 'password'" maxlength="72" autocomplete="new-password" /><button type="button" class="pwd-eye" :aria-label="forcedVisible.confirm ? '隐藏确认密码' : '显示确认密码'" @click="forcedVisible.confirm = !forcedVisible.confirm"><Eye v-if="forcedVisible.confirm" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
        <p v-if="forced.error" class="error" role="alert">{{ forced.error }}</p>
        <button class="primary auth-button" :disabled="forced.busy">{{ forced.busy ? '正在保存…' : '保存并进入学习空间' }} <ArrowRight :size="16" /></button>
        <button class="link" type="button" @click="logout">退出登录</button>
      </form>
    </section>
  </main>
  <main v-else-if="!session.classId && (classesFailed || !['library','recite','review','profile'].includes(active.id))" class="loading-screen enrollment">
    <section class="panel">
      <Brand caption="学习工作台" />
      <h1>加入班级</h1>
      <p v-if="classesFailed" class="error" role="alert">{{ error }} <button class="link" @click="reloadClasses">重新载入班级</button></p>
      <JoinClass v-else />
      <a v-if="!classesFailed" href="#library" class="secondary">进入个人知识库</a>
      <div class="enrollment-links">
        <a class="link" :href="adminUrl">教师 / 管理员？前往管理端</a>
        <button class="link" type="button" @click="logout">退出登录</button>
      </div>
    </section>
  </main>
  <div v-else class="workspace" :class="[{minimal}, 'work-area-'+active.id]">
    <aside v-if="!minimal" class="sidebar">
      <a href="#home" class="brand-link"><Brand caption="学习工作台" /></a>
      <nav class="main-nav" aria-label="学习导航">
        <a v-for="item in navigation" :key="item.id" :href="'#' + item.id" :aria-current="active.id===item.id?'page':undefined" :class="{ selected: active.id === item.id }">
          <component :is="item.icon" :size="20" /><span>{{ item.name }}</span>
        </a>
      </nav>
      <div class="side-footer">
        <a href="#profile" class="side-user"><span class="avatar">{{ avatar }}</span><span><strong>{{ session.user.name }}</strong><small>学生账号</small></span></a>
        <button class="icon-button" title="退出登录" aria-label="退出登录" @click="logout"><LogOut :size="17" /></button>
      </div>
    </aside>
    <div class="workspace-main">
      <header class="topbar">
        <a v-if="minimal" href="#home" class="link"><ArrowLeft :size="17" /> 学习首页</a>
        <span v-else>{{ active.name }}</span>
        <div class="top-actions"><select v-if="session.classes.length > 1 && !minimal" aria-label="当前班级" :value="session.classId" @change="switchClass"><option v-for="item in session.classes" :key="item.id" :value="item.id">{{ item.name }}</option></select><span v-if="!online" class="pill amber"><WifiOff :size="15" /> 离线</span><a :href="adminUrl" title="前往管理端（教师 / 管理员入口）" aria-label="前往管理端"><LayoutDashboard :size="19" /></a><a href="#review" title="查看复习任务" aria-label="查看复习任务"><CalendarCheck :size="19" /></a><a href="#profile" class="avatar" :aria-label="session.user.name">{{ avatar }}</a><button class="icon-button mobile-only" aria-label="退出登录" @click="logout"><LogOut :size="18" /></button></div>
      </header>
      <main class="content">
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <keep-alive include="StudyFocus" :max="1">
          <component :is="active.page" :key="session.classId + ':' + active.id + (active.id === 'focus' ? '' : ':' + path)" :route="path" @minimal="minimal = $event" />
        </keep-alive>
      </main>
    </div>
  </div>
  <a v-if="studyFloater.visible" class="study-floater" href="#focus">自习 {{ studyFloater.clock }}</a>
</template>


<style scoped>
.enrollment { padding: 1rem; }
.enrollment .panel { width: min(100%, 28rem); }
.enrollment h1 { margin: 1rem 0; }
.enrollment-logout { margin-top: 1rem; }
.enrollment-links { display: flex; justify-content: center; flex-wrap: wrap; gap: 6px 18px; margin-top: 1rem; }
.top-actions select { max-width: min(10rem, 30vw); }
.auth-form .password-hint { margin: -2px 0 2px; color: var(--muted); font-size: 12px; line-height: 1.6; }
.auth-form > p.notice { color: #136a63; }
</style>
