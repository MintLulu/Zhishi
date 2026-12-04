<script setup lang="ts">
import { computed, defineAsyncComponent, onMounted, ref, watch } from 'vue'
import { ArrowLeft, ArrowRight, BarChart3, BookOpen, CalendarCheck, CalendarDays, LayoutGrid, LibraryBig, LogOut, Orbit, Timer, Users, UserRound, WifiOff } from 'lucide-vue-next'
import { api, loadClasses, logout as endSession, message, revokeToken, selectClass, session, setUser, signIn, type Session, type UserProfile } from './api'
import { invalidRegisterPassword, passwordHint } from './passwordRules'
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
import { avatarLabel,loadPreferences,preferences,resetPreferences } from './workspace'
const Library = defineAsyncComponent(() => import('./pages/Library.vue'))
const adminUrl = import.meta.env.VITE_ADMIN_WEB_URL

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
const busy = ref(false)
const loading = ref(!!session.token)
const classesFailed = ref(false)
const error = ref('')
const online = ref(navigator.onLine)
const minimal = ref(false)
const login = ref({ account: '', password: '', displayName: '' })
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
  busy.value = true
  error.value = ''
  session.authNotice = ''
  const { account, password, displayName } = login.value
  try {
    if (register.value) {
      const invalid = invalidRegisterPassword(password)
      if (invalid) throw new Error(invalid)
      await api('/auth/register', 'POST', { account, password, displayName })
      register.value = false
      login.value.password = ''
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
        <h2>{{ register ? '创建学习账号' : '登录学习空间' }}</h2>
        <p>{{ register ? '用一个账号保存你的学习记录。' : '继续你的复述、专注与复习。' }}</p>
        <label v-if="register">昵称<input v-model.trim="login.displayName" required maxlength="80" autocomplete="nickname" /></label>
        <label>账号<input v-model.trim="login.account" required maxlength="254" autocomplete="username" placeholder="学号或邮箱" /></label>
        <label>密码<input v-model="login.password" required type="password" :maxlength="register ? 25 : 72" :autocomplete="register ? 'new-password' : 'current-password'" placeholder="输入密码" /></label>
        <p v-if="register" class="password-rules">密码要求：{{ passwordHint }}</p>
        <p v-if="session.authNotice && !error" class="notice" role="status">{{ session.authNotice }}</p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <button class="primary auth-button" :disabled="busy">{{ busy ? '正在验证…' : register ? '注册' : '登录' }} <ArrowRight :size="16" /></button>
        <div class="auth-links">
          <button type="button" class="link" @click="register = !register; error = ''; session.authNotice = ''">{{ register ? '已有账号，返回登录' : '创建账号' }}</button>
          <a v-if="adminUrl" :href="adminUrl">管理端入口</a>
        </div>
      </form>
    </section>
  </main>
  <main v-else-if="!session.classId" class="loading-screen enrollment">
    <section class="panel">
      <Brand caption="学习工作台" />
      <h1>加入班级</h1>
      <p v-if="classesFailed" class="error" role="alert">{{ error }} <button class="link" @click="reloadClasses">重新载入班级</button></p>
      <JoinClass v-else />
      <button class="link enrollment-logout" type="button" @click="logout">退出登录</button>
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
        <div class="top-actions"><select v-if="session.classes.length > 1 && !minimal" aria-label="当前班级" :value="session.classId" @change="switchClass"><option v-for="item in session.classes" :key="item.id" :value="item.id">{{ item.name }}</option></select><span v-if="!online" class="pill amber"><WifiOff :size="15" /> 离线</span><a href="#review" title="查看复习任务" aria-label="查看复习任务"><CalendarCheck :size="19" /></a><a href="#profile" class="avatar" :aria-label="session.user.name">{{ avatar }}</a><button class="icon-button mobile-only" aria-label="退出登录" @click="logout"><LogOut :size="18" /></button></div>
      </header>
      <main class="content">
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <component :is="active.page" :key="session.classId + path" :route="path" @minimal="minimal = $event" />
      </main>
    </div>
  </div>
</template>


<style scoped>
.enrollment { padding: 1rem; }
.enrollment .panel { width: min(100%, 28rem); }
.enrollment h1 { margin: 1rem 0; }
.enrollment-logout { margin-top: 1rem; }
.top-actions select { max-width: min(10rem, 30vw); }
</style>
