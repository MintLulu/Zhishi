<script setup lang="ts">
import { computed, defineAsyncComponent, onMounted, onUnmounted, ref, watch } from 'vue'
import { ArrowLeft, ArrowRight, BarChart3, BookOpen, CalendarCheck, CalendarDays, Eye, EyeOff, LayoutDashboard, LayoutGrid, LibraryBig, LogOut, MessageCircle, Orbit, Timer, Users, UserRound, WifiOff } from 'lucide-vue-next'
import { api, dateLabel, loadClasses, logout as endSession, message, revokeToken, selectClass, session, setUser, signIn, startSessionMonitor, type Session, type UserProfile } from './api'
import { inAndroid, tellAndroid } from './android'
import Home from './pages/Home.vue'
import Recite from './pages/Recite.vue'
import Focus from './pages/Focus.vue'
import Review from './pages/Review.vue'
import Circle from './pages/Circle.vue'
import Profile from './pages/Profile.vue'
import Brand from './components/Brand.vue'
import Dialog from './components/Dialog.vue'
import JoinClass from './components/JoinClass.vue'
import { loadNotices, markNoticeRead, notices, noticesError, noticesLoading, unreadNotices, type ClassNotice } from './notices'
import Plan from './pages/Plan.vue'
import Report from './pages/Report.vue'
import { avatarLabel,loadPreferences,preferences,resetPreferences,studyFloater } from './workspace'
import { invalidNewPassword, passwordHint } from './passwordRules'
const Library = defineAsyncComponent(() => import('./pages/Library.vue'))
// 线上同域部署在 /admin/，本地联调默认指向管理端 dev server；可用 VITE_ADMIN_WEB_URL 覆盖
const adminUrl = inAndroid ? '' : import.meta.env.VITE_ADMIN_WEB_URL ||
  (import.meta.env.DEV ? `${window.location.protocol}//${window.location.hostname}:5174/admin/` : '/admin/')
const studentOnlyMessage = inAndroid ? '智识有方 App 仅支持学生账号登录。' : '教师和管理员请使用管理端登录。'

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
// 手机端底部导航只保留四项高频入口，其余功能从首页的“更多学习功能”进入；桌面端侧边导航保持全部入口。
const mobileNavIds = new Set(['home', 'library', 'recite', 'profile'])
const path = ref(location.hash.slice(1) || 'home')
const active = computed(() => navigation.find(item => item.id === path.value.split('?')[0]) || navigation[0])
// 不在手机底部 4 项里的页面（学习计划/自习专注/复习中心/学习圈子/学习报告）视为二级页：顶栏给返回首页箭头
const isSecondary = computed(() => !mobileNavIds.has(active.value.id))
function goHome() { location.hash = 'home' }
const register = ref(false)
const setup = ref(false)
const busy = ref(false)
const loading = ref(!!session.token)
const classesFailed = ref(false)
const error = ref('')
const online = ref(navigator.onLine)
const minimal = ref(false)
const login = ref({ account: '', password: '', confirm: '', displayName: '', setupToken: '' })
// 首次登录（初始口令）或密码被管理员重置后，登录必须先设置新密码才能进入工作台
const mustChange = computed(() => session.user?.mustChangePassword === true)
const forced = ref({ next: '', confirm: '', busy: false, error: '' })
// 小眼睛：强制改密页逐框独立切换明文/密文
const forcedVisible = ref({ next: false, confirm: false })
// 登录/注册框密码也支持小眼睛切换明文/密文
const loginVisible = ref(false)
watch(()=>session.user?.id,()=>{
  forced.value={next:'',confirm:'',busy:false,error:''}
  forcedVisible.value={next:false,confirm:false}
},{flush:'sync'})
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
    // 强制改密只需两次新密码；后端仅在 must_change_password 状态下允许省略原密码
    await api('/auth/password', 'PUT', {
      newPassword: forced.value.next, confirmPassword: forced.value.confirm,
    })
    error.value = ''
    // 改密成功保留当前会话：刷新用户信息解除强制改密锁定，直接进入工作台
    if (session.user) session.user.mustChangePassword = false
    forced.value = { next: '', confirm: '', busy: false, error: '' }
    if (!navigation.some(item => item.id === path.value.split('?')[0])) location.hash = 'home'
    await reloadClasses()
  } catch (cause) { forced.value.error = message(cause) }
  finally { forced.value.busy = false }
}
watch(()=>session.user?.id,()=>{if(session.user?.role==='STUDENT')void loadPreferences().catch(()=>{});else resetPreferences()},{immediate:true})
const avatar=computed(()=>avatarLabel[preferences.avatar]||session.user?.name?.trim()?.[0]||'学')
// 顶栏「我的消息」：手机端（含 App）把班级消息收敛到顶栏气泡入口，按时间倒序展示，未读高亮+红点，标为已读后恢复普通样式
const messagesOpen = ref(false)
const messagesActionError = ref('')
const messagesBusyId = ref('')
watch(() => [session.user?.id, session.classId], () => { void loadNotices() }, { immediate: true })
async function openMessages() {
  messagesActionError.value = ''
  messagesOpen.value = true
  await loadNotices()
}
async function readNotice(item: ClassNotice) {
  if (item.read || messagesBusyId.value === item.id) return
  messagesActionError.value = ''
  messagesBusyId.value = item.id
  try { await markNoticeRead(item.id) }
  catch (cause) { messagesActionError.value = message(cause) }
  finally { messagesBusyId.value = '' }
}
async function openNoticeDiscussion(item: ClassNotice) {
  if (!item.read) { try { await markNoticeRead(item.id) } catch { /* 标记失败不阻断查看讨论 */ } }
  messagesOpen.value = false
  location.hash = 'circle?post=' + item.postId
}
function changeRoute() {
  if(minimal.value && location.hash.split('?')[0]!=='#focus'){location.replace('#focus');return}
  if(studyFloater.running && location.hash.split('?')[0]==='#circle'){location.replace('#focus');return}
  path.value = location.hash.slice(1) || 'home'
  if (active.value.id !== 'focus') minimal.value = false
  error.value = ''
}
// Tab switches are roots. Keep only the return path for nested hash routes.
const parents: string[] = []
let returning = false
function routeChanged(event: HashChangeEvent) {
  if (!inAndroid) return changeRoute()
  const next = location.hash.slice(1) || 'home'
  const previous = new URL(event.oldURL).hash.slice(1) || 'home'
  tellAndroid('navigated')
  if (!next.includes('?')) parents.length = 0
  else if (!returning && previous !== next) {
    const duplicate = parents.indexOf(next)
    if (duplicate >= 0) parents.length = duplicate
    else parents.push(previous)
  }
  returning = false
  changeRoute()
}
window.addEventListener('hashchange', routeChanged)
watch(() => session.user?.id, () => {
  parents.length = 0
  if (inAndroid) tellAndroid('navigated')
})

function handleAndroidBack(): boolean {
  const dialogs = document.querySelectorAll<HTMLDialogElement>('dialog[open]')
  if (dialogs.length) {
    const dialog = dialogs[dialogs.length - 1]
    if (dialog.dispatchEvent(new Event('cancel', {cancelable: true}))) dialog.close()
    return true
  }
  if (register.value || setup.value) {
    if (!busy.value) setAuthMode(false)
    return true
  }
  if (!session.user || mustChange.value) return false
  const action = Array.from(document.querySelectorAll<HTMLButtonElement>('[data-app-back]'))
    .find(button => button.getClientRects().length > 0)
  if (action) {
    action.click()
    return true
  }
  const current = location.hash.slice(1) || 'home'
  if (minimal.value) return false
  if (current.includes('?')) {
    const fallback = /^profile\?section=(preferences|ai)$/.test(current) ? 'profile?section=settings' : current.split('?')[0]
    returning = true
    location.replace('#' + (parents.pop() || fallback))
    return true
  }
  // 非首页的一级页面（含底部 tab 与二级页）按返回键先回到学习首页
  if (current !== 'home') {
    returning = true
    location.replace('#home')
    return true
  }
  return false
}
if (inAndroid) {
  Object.assign(window, {zhishiBack: handleAndroidBack})
}
onUnmounted(() => {
  window.removeEventListener('hashchange', routeChanged)
  if (inAndroid) Reflect.deleteProperty(window, 'zhishiBack')
})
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
      throw new Error(studentOnlyMessage)
    }
    await reloadClasses()
  } catch (cause) {
    error.value = message(cause)
  } finally {
    loading.value = false
  }
}
onMounted(restore)
let stopSessionMonitor: (() => void) | undefined
onMounted(() => { stopSessionMonitor = startSessionMonitor() })
onUnmounted(() => stopSessionMonitor?.())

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
      throw new Error(studentOnlyMessage)
    }
    signIn(result)
    login.value.password = ''
    if (!navigation.some(item => item.id === path.value.split('?')[0])) location.hash = 'home'
    // 强制改密前业务接口会被 403 拦截，跳过班级加载以免在登录页残留过期报错
    if (!result.user.mustChangePassword) await reloadClasses()
  } catch (cause) {
    error.value = message(cause)
  } finally { busy.value = false }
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
        <h2>{{ register ? '创建学习账号' : '登录学习空间' }}</h2>
        <p v-if="register" class="auth-lead">注册成功后回到登录页，用新密码登录。</p>
        <label v-if="register">昵称<input v-model.trim="login.displayName" name="displayName" required maxlength="80" autocomplete="nickname" placeholder="怎么称呼你" /></label>
        <label>账号<input v-model.trim="login.account" name="account" required maxlength="254" autocomplete="username" placeholder="输入账号" /></label>
        <label>密码<span class="pwd-field"><input v-model="login.password" name="password" required :minlength="register ? 8 : undefined" :type="loginVisible ? 'text' : 'password'" maxlength="72" :autocomplete="register ? 'new-password' : 'current-password'" :aria-describedby="register ? 'password-rule' : undefined" :placeholder="register ? '至少 8 个字符，最多 72 字节' : '输入密码'" /><button type="button" class="pwd-eye" :aria-label="loginVisible ? '隐藏密码' : '显示密码'" @click="loginVisible = !loginVisible"><Eye v-if="loginVisible" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
        <label v-if="register">确认密码<span class="pwd-field"><input v-model="login.confirm" name="confirmPassword" required minlength="8" :type="loginVisible ? 'text' : 'password'" maxlength="72" autocomplete="new-password" :aria-describedby="register ? 'password-rule' : undefined" placeholder="再输入一次密码" /><button type="button" class="pwd-eye" :aria-label="loginVisible ? '隐藏确认密码' : '显示确认密码'" @click="loginVisible = !loginVisible"><Eye v-if="loginVisible" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
        <p v-if="register" id="password-rule" class="password-hint">{{ passwordHint }}</p>
        <p v-if="error || session.authNotice" :class="error ? 'error' : 'notice'" :role="error ? 'alert' : 'status'">{{ error || session.authNotice }}</p>
        <button class="primary auth-button" :disabled="busy">{{ busy ? (register ? '正在注册…' : '正在验证…') : (register ? '注册' : '登录') }} <ArrowRight :size="16" /></button>
        <button class="link auth-mode-switch" type="button" @click="setAuthMode(!register)">{{ register ? '已有账号，去登录' : '没有账号，去注册' }}</button>
        <div v-if="adminUrl" class="auth-links">
          <a :href="adminUrl">管理端入口</a>
        </div>
      </form>
    </section>
  </main>
  <main v-else-if="mustChange" class="loading-screen enrollment">
    <section class="panel">
      <Brand caption="学习工作台" />
      <h1>设置新密码</h1>
      <p>首次登录或密码刚被管理员重置：请直接设置自己的新密码（输入两次新密码即可，无需输入原密码），保存后无需重新登录，可直接继续使用。</p>
      <form class="auth-form" @submit.prevent="forcedChange">
        <label>新密码<span class="pwd-field"><input v-model="forced.next" required :type="forcedVisible.next ? 'text' : 'password'" maxlength="72" autocomplete="new-password" placeholder="至少 8 个字符，最多 72 字节" /><button type="button" class="pwd-eye" :aria-label="forcedVisible.next ? '隐藏新密码' : '显示新密码'" @click="forcedVisible.next = !forcedVisible.next"><Eye v-if="forcedVisible.next" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
        <p class="password-hint">{{ passwordHint }}</p>
        <label>确认新密码<span class="pwd-field"><input v-model="forced.confirm" required :type="forcedVisible.confirm ? 'text' : 'password'" maxlength="72" autocomplete="new-password" /><button type="button" class="pwd-eye" :aria-label="forcedVisible.confirm ? '隐藏确认密码' : '显示确认密码'" @click="forcedVisible.confirm = !forcedVisible.confirm"><Eye v-if="forcedVisible.confirm" :size="16" /><EyeOff v-else :size="16" /></button></span></label>
        <p v-if="forced.error" class="error" role="alert">{{ forced.error }}</p>
        <button class="primary auth-button" :disabled="forced.busy">{{ forced.busy ? '正在保存…' : '保存并继续' }} <ArrowRight :size="16" /></button>
        <button class="link" type="button" @click="logout">退出登录</button>
      </form>
    </section>
  </main>
  <main v-else-if="!session.classId && (classesFailed || active.id==='circle')" class="loading-screen enrollment">
    <section class="panel">
      <Brand caption="学习工作台" />
      <h1>加入班级</h1>
      <p v-if="classesFailed" class="error" role="alert">{{ error }} <button class="link" @click="reloadClasses">重新载入班级</button></p>
      <JoinClass v-else />
      <a v-if="!classesFailed" href="#library" class="secondary">进入个人知识库</a>
      <div class="enrollment-links">
        <a v-if="adminUrl" class="link" :href="adminUrl">教师 / 管理员？前往管理端</a>
        <button class="link" type="button" @click="logout">退出登录</button>
      </div>
    </section>
  </main>
  <div v-else class="workspace" :class="[{minimal}, 'work-area-'+active.id]">
    <aside v-if="!minimal" class="sidebar" @contextmenu.prevent>
      <a href="#home" class="brand-link"><Brand caption="学习工作台" /></a>
      <nav class="main-nav" aria-label="学习导航">
        <a v-for="item in navigation.filter(n=>!studyFloater.running || n.id!=='circle')" :key="item.id" :href="'#' + item.id" :aria-current="active.id===item.id?'page':undefined" :class="{ selected: active.id === item.id, 'mobile-secondary-nav': !mobileNavIds.has(item.id), 'mobile-home-context': isSecondary && item.id === 'home' }">
          <component :is="item.icon" :size="20" /><span>{{ item.name }}</span>
        </a>
      </nav>
      <div class="side-footer">
        <a href="#profile" class="side-user"><span class="avatar">{{ avatar }}</span><span><strong>{{ session.user.name }}</strong><small>学生账号</small></span></a>
        <button class="icon-button" title="退出登录" aria-label="退出登录" @click="logout"><LogOut :size="17" /></button>
      </div>
    </aside>
    <div class="workspace-main">
      <header v-if="!minimal" class="topbar" @contextmenu.prevent>
        <div v-if="isSecondary" class="topbar-title">
          <button type="button" class="topbar-back" aria-label="返回学习首页" title="返回学习首页" @click="goHome"><ArrowLeft :size="19" /></button>
        </div>
        <div class="top-actions"><select v-if="session.classes.length > 1 && !minimal" aria-label="当前班级" :value="session.classId" @change="switchClass"><option v-for="item in session.classes" :key="item.id" :value="item.id">{{ item.name }}</option></select><span v-if="!online" class="pill amber"><WifiOff :size="15" /> 离线</span><a v-if="adminUrl" class="topbar-admin-link" :href="adminUrl" title="前往管理端（教师 / 管理员入口）" aria-label="前往管理端"><LayoutDashboard :size="19" /></a><button class="icon-button mobile-only topbar-messages" type="button" aria-label="我的消息" title="我的消息" @click="openMessages"><MessageCircle :size="19" /><span v-if="unreadNotices.length" class="topbar-badge">{{ unreadNotices.length }}</span></button><a href="#profile" class="topbar-user" :aria-label="session.user.name" :title="session.user.name"><span class="avatar">{{ avatar }}</span></a><button class="icon-button mobile-only topbar-logout" aria-label="退出登录" title="退出登录" @click="logout"><LogOut :size="18" /></button></div>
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

  <Dialog v-if="messagesOpen" title="我的消息" @close="messagesOpen = false">
    <p v-if="noticesLoading && !notices.length" class="muted">正在载入消息…</p>
    <p v-else-if="noticesError" class="error" role="alert">{{ noticesError }}</p>
    <template v-else>
      <p v-if="!notices.length" class="empty">暂无消息。</p>
      <template v-else>
        <p class="muted message-summary">共 {{ notices.length }} 条消息<template v-if="unreadNotices.length">，其中 {{ unreadNotices.length }} 条未读</template></p>
        <article v-for="item in notices" :key="item.id" class="message-row" :class="{ 'message-row-unread': !item.read, 'message-row-read': item.read }">
          <span v-if="!item.read" class="message-dot" aria-hidden="true"></span>
          <div class="message-body">
            <div class="message-head">
              <strong>{{ item.title }}</strong>
              <span v-if="item.read" class="pill">已读</span>
              <time v-if="item.created" class="message-time">{{ dateLabel(item.created) }}</time>
            </div>
            <p v-if="item.body" class="muted pre">{{ item.body }}</p>
            <a v-if="item.postId" class="link" href="#circle" @click.prevent="openNoticeDiscussion(item)">查看讨论</a>
          </div>
          <button v-if="!item.read" class="link message-read" type="button" :disabled="messagesBusyId === item.id" @click="readNotice(item)">标为已读</button>
        </article>
      </template>
      <p v-if="messagesActionError" class="error" role="alert">{{ messagesActionError }}</p>
    </template>
  </Dialog>
</template>


<style scoped>
.enrollment { padding: 1rem; }
.enrollment .panel { width: min(100%, 28rem); }
.enrollment h1 { margin: 1rem 0; }
.enrollment-logout { margin-top: 1rem; }
.enrollment-links { display: flex; justify-content: center; flex-wrap: wrap; gap: 6px 18px; margin-top: 1rem; }
.top-actions select { max-width: min(10rem, 30vw); }
.auth-form .password-hint { margin: -2px 0 2px; color: var(--muted); font-size: 12px; line-height: 1.6; }
.auth-form > p.notice { color: var(--success-text); }
/* 顶栏消息气泡与「我的消息」列表 */
.topbar-messages { position: relative; }
.topbar-badge { position: absolute; top: 1px; right: 1px; min-width: 16px; height: 16px; padding: 0 4px; border-radius: 999px; background: var(--danger); color: #fff; font-size: 10px; font-weight: 700; line-height: 16px; text-align: center; pointer-events: none; }
.message-summary { margin: 0 0 8px; font-size: 12.5px; }
.message-row { display: flex; align-items: flex-start; justify-content: space-between; gap: 10px; padding: 10px 12px; border-bottom: 1px solid var(--separator); border-radius: 10px; }
.message-row:last-of-type { border-bottom: 0; }
.message-row-unread { background: var(--brand-soft); border-bottom-color: transparent; margin-bottom: 6px; }
.message-row-read { background: transparent; }
.message-dot { flex: none; width: 8px; height: 8px; margin-top: 6px; border-radius: 50%; background: var(--danger); }
.message-body { min-width: 0; flex: 1; }
.message-head { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 8px; }
.message-body strong { display: inline-block; font-size: 13.5px; overflow-wrap: anywhere; }
.message-row-unread .message-body strong { font-weight: 700; color: var(--text-primary); }
.message-row-read .message-body strong { font-weight: 500; color: var(--text-secondary); }
.message-body .pill { background: var(--bg-page); color: var(--text-secondary); font-weight: 600; }
.message-time { margin-left: auto; color: var(--text-tertiary); font-size: 11.5px; white-space: nowrap; }
.message-body p { margin: 4px 0 0; font-size: 12.5px; overflow-wrap: anywhere; }
.message-body .link { margin-top: 4px; padding-left: 0; }
.message-read { flex: none; white-space: nowrap; }
.messages-all-btn { width: 100%; margin-top: 10px; justify-content: center; }
</style>
