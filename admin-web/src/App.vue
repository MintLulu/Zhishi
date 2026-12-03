<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { GraduationCap, LogOut } from 'lucide-vue-next'
import Admin from './pages/Admin.vue'
import { api, loadClasses, logout as endSession, message, revokeToken, selectClass, session, setUser, signIn, type Session, type UserProfile } from './api/client'

const account = ref('')
const password = ref('')
const loading = ref(!!session.token)
const error = ref('')
const busy = ref(false)

async function restore() {
  if (!session.token) return
  loading.value = true
  try {
    const user = setUser(await api<UserProfile>('/users/me'))
    if (user.role === 'STUDENT') {
      await endSession()
      throw new Error('此管理端仅供教师和管理员使用。')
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
    await loadClasses(true)
  } catch (cause) { error.value = message(cause) }
  finally { busy.value = false }
}

async function logout() {
  error.value = ''
  try { await endSession() }
  catch (cause) { error.value = message(cause) }
}

function changeClass(event: Event) {
  selectClass((event.target as HTMLSelectElement).value)
}
onMounted(restore)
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
          <button class="icon-button" title="退出登录" aria-label="退出登录" @click="logout"><LogOut :size="18" /></button>
        </template>
      </div>
    </header>
    <main v-if="!session.user" class="login-page">
      <form class="panel auth-form" @submit.prevent="login">
        <div class="motion-icon"><GraduationCap :size="22" /></div>
        <h1>管理后台登录</h1>
        <label>账号<input v-model.trim="account" required maxlength="254" autocomplete="username" /></label>
        <label>密码<input v-model="password" required type="password" autocomplete="current-password" /></label>
        <p v-if="error || session.authNotice" class="error" role="alert">{{ error || session.authNotice }}</p>
        <button class="primary" :disabled="busy">{{ busy ? '正在登录…' : '登录' }}</button>
      </form>
    </main>
    <Admin v-else-if="session.classId" :key="session.classId" :error="error" />
    <main v-else class="login-page">
      <section class="panel">
        <h1>选择班级</h1>
        <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="restore">重新载入班级</button></p>
        <p v-else>当前账号暂无可管理的班级。</p>
      </section>
    </main>
  </div>
</template>
