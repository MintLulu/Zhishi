<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ArrowLeft, Eye, EyeOff, PenLine, Settings } from 'lucide-vue-next'
import { api, message, session, setUser, signIn, type Session, type UserProfile } from '../api'
import type { Stats } from '../types'
import JoinClass from '../components/JoinClass.vue'
import AiConnectionSettings from '../components/AiConnectionSettings.vue'
import { applyPreferences,avatarLabel,downloadJson,preferences,type Preferences } from '../workspace'
const name=ref(session.user?.name||'')
const passwords=ref({oldPassword:'',newPassword:'',confirmPassword:''})
const pwdVisible=ref({old:false,next:false,confirm:false})
const stats=ref<Stats>()
const loading=ref(true)
const busy=ref(false)
const error=ref('')
const notice=ref('')
const settings=ref<Preferences>({...preferences})
const showSettings=ref(false)
async function load() {
  loading.value=true;error.value=''
  try { stats.value=await api<Stats>('/overview') }
  catch(e) {error.value=message(e)}
  finally{loading.value=false}
}
async function act(work:()=>Promise<void>) {
  busy.value=true;error.value='';notice.value=''
  try {await work()}
  catch(e) {error.value=message(e)}
  finally {busy.value=false}
}
function updateProfile() {return act(async()=>{setUser(await api<UserProfile>('/profile','PUT',{name:name.value}));notice.value='个人信息已保存'})}
const pwdBusy=ref(false)
const pwdError=ref('')
const pwdNotice=ref('')
async function changePassword(){
  pwdError.value='';pwdNotice.value=''
  pwdBusy.value=true
  try {
    const {oldPassword,newPassword,confirmPassword}=passwords.value
    signIn(await api<Session>('/auth/password','PUT',{oldPassword,newPassword,confirmPassword}))
    passwords.value={oldPassword:'',newPassword:'',confirmPassword:''}
    pwdVisible.value={old:false,next:false,confirm:false}
    pwdNotice.value='密码已更新，其他设备的登录已自动退出'
  } catch(e) { pwdError.value=message(e) }
  finally { pwdBusy.value=false }
}
onMounted(load)
onMounted(async()=>{
  try{settings.value=await api<Preferences>('/settings')}
  catch(e){error.value=message(e)}
})
function saveSettings(){return act(async()=>{applyPreferences(await api<Preferences>('/settings','PUT',settings.value));notice.value='学习偏好已保存'})}
function exportData(){return act(async()=>{downloadJson(await api('/settings/export'),'智识有方-个人学习数据.json');notice.value='已准备个人学习数据下载'})}
async function revoke() {
  if(!window.confirm('注销所有其他设备或浏览器上的登录？'))return
  await act(async()=>{await api('/settings/sessions','DELETE');notice.value='其他会话已注销'})
}
</script>

<template>
  <div class="page-title">
    <div>
      <h1>{{ showSettings ? '账号设置' : '个人中心' }}</h1>
      <p>{{ showSettings ? '修改昵称和密码。偏好与 API Key 收在下面。' : '查看学习概览和班级，账号设置单独打开。' }}</p>
    </div>
    <button v-if="showSettings" class="secondary" type="button" @click="showSettings=false"><ArrowLeft :size="16" /> 返回概览</button>
  </div>
  <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重新载入</button></p>
  <p v-if="notice" class="notice" role="status">{{ notice }}</p>

  <template v-if="!showSettings">
    <div class="quick-grid metric-grid">
      <div class="quick-card"><strong>{{ stats?.recitations ?? '—' }}</strong><small>完成复述</small></div>
      <div class="quick-card"><strong>{{ stats ? Math.floor(stats.focusMs/60000) : '—' }}</strong><small>累计自习分钟</small></div>
      <div class="quick-card"><strong>{{ stats?.due ?? '—' }}</strong><small>到期复习</small></div>
      <div class="quick-card"><strong>{{ stats?.posts ?? '—' }}</strong><small>班级可见成果</small></div>
    </div>
    <section class="panel" style="margin-bottom: 1rem">
      <div class="section-head"><h2>我的班级</h2></div>
      <ul><li v-for="item in session.classes" :key="item.id">{{ item.name }} <span v-if="item.id===session.classId" class="pill">当前班级</span></li></ul>
      <details><summary>加入其他班级</summary><JoinClass /></details>
    </section>
    <button class="primary block settings-entry" type="button" @click="showSettings=true"><Settings :size="18" /> 账号设置</button>
  </template>

  <section v-else class="panel settings-panel">
    <div class="section-head"><h2>基本资料</h2><span class="motion-icon blue"><PenLine :size="18" /></span></div>
    <form @submit.prevent="updateProfile"><label>账号<input :value="session.user?.username" readonly /></label><label>昵称<input v-model.trim="name" required maxlength="60" /></label><button class="primary" :disabled="busy">保存信息</button></form>
    <div class="section-head subhead"><h2>修改密码</h2></div>
    <form @submit.prevent="changePassword"><label>原密码<span class="pwd-field"><input v-model="passwords.oldPassword" :type="pwdVisible.old ? 'text' : 'password'" autocomplete="current-password" required /><button type="button" class="pwd-eye" :aria-label="pwdVisible.old ? '隐藏原密码' : '显示原密码'" @click="pwdVisible.old = !pwdVisible.old"><EyeOff v-if="pwdVisible.old" :size="16" /><Eye v-else :size="16" /></button></span></label><label>新密码<span class="pwd-field"><input v-model="passwords.newPassword" :type="pwdVisible.next ? 'text' : 'password'" autocomplete="new-password" maxlength="25" placeholder="8 至 25 位" required /><button type="button" class="pwd-eye" :aria-label="pwdVisible.next ? '隐藏新密码' : '显示新密码'" @click="pwdVisible.next = !pwdVisible.next"><EyeOff v-if="pwdVisible.next" :size="16" /><Eye v-else :size="16" /></button></span></label><label>确认新密码<span class="pwd-field"><input v-model="passwords.confirmPassword" :type="pwdVisible.confirm ? 'text' : 'password'" autocomplete="new-password" required /><button type="button" class="pwd-eye" :aria-label="pwdVisible.confirm ? '隐藏确认密码' : '显示确认密码'" @click="pwdVisible.confirm = !pwdVisible.confirm"><EyeOff v-if="pwdVisible.confirm" :size="16" /><Eye v-else :size="16" /></button></span></label><p v-if="pwdError" class="error" role="alert">{{ pwdError }}</p><p v-if="pwdNotice" class="notice" role="status">{{ pwdNotice }}</p><button class="secondary" :disabled="pwdBusy">修改密码</button></form>
    <details class="timer-options">
      <summary>偏好设置</summary>
      <form @submit.prevent="saveSettings">
        <div class="field-pair"><label>主题<select v-model="settings.theme" aria-label="主题"><option value="SYSTEM">跟随系统</option><option value="LIGHT">浅色</option><option value="DARK">深色</option></select></label>
        <label>字号<select v-model="settings.fontSize"><option value="NORMAL">标准</option><option value="LARGE">大字</option></select></label></div>
        <label>头像样式<select v-model="settings.avatar" aria-label="头像样式"><option v-for="(label,id) in avatarLabel" :key="id" :value="id">{{ label||'昵称首字' }}</option></select></label>
        <div class="field-pair"><label>每日自习目标（分钟）<input v-model.number="settings.focusGoal" type="number" min="1" max="240" required /></label><label>每日复习目标（项）<input v-model.number="settings.reviewGoal" type="number" min="1" max="100" required /></label></div>
        <label class="checkbox"><input v-model="settings.reminders" type="checkbox" /> 首页显示到期复习建议</label>
        <button class="primary" :disabled="busy">保存偏好</button>
      </form>
    </details>
    <details class="timer-options">
      <summary>API Key 配置</summary>
      <AiConnectionSettings :key="session.user?.id" />
    </details>
    <details class="timer-options">
      <summary>隐私与数据</summary>
      <p class="muted">个人资料里的头像只在自己的工作台使用。圈子展示你主动发布的内容及昵称。</p>
      <div class="actions"><button class="secondary" :disabled="busy" @click="exportData">导出学习数据</button><button class="link" :disabled="busy" @click="revoke">注销其他会话</button></div>
    </details>
  </section>
</template>
