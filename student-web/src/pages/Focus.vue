<script setup lang="ts">
import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from 'vue'
import { AlarmClock, BookOpen, CirclePause, Clock3, Focus, Maximize, Play, Square, Timer } from 'lucide-vue-next'
import { api, keepalive, dateLabel, message, newId, session } from '../api'
import type { Material, Study } from '../types'
import { listMaterials } from '../materials'
import Dialog from '../components/Dialog.vue'
import { preferences, studyFloater } from '../workspace'
import { inAndroid, reportFocus } from '../android'
defineOptions({ name: 'StudyFocus' })
const props = defineProps<{route:string}>()
const emit = defineEmits<{minimal:[boolean]}>()
// keep-alive 复用实例时 props.route 可能仍是缓存值，用 hashchange 维护当前页面。
const hashPath = ref(location.hash.slice(1).split('?')[0] || 'home')
function syncHash(){ hashPath.value=location.hash.slice(1).split('?')[0] || 'home' }
const onFocusPage = computed(() => hashPath.value === 'focus')
const stateNames:Record<string,string> = { RUNNING:'进行中', PAUSED:'已暂停', INTERRUPTED:'等待恢复', ENDED:'已结束' }
const eventNames:Record<string,string> = { PAUSE:'主动暂停', RESUME:'继续自习', END:'结束自习', INTERRUPT:'自习中断', INTERRUPT_LEASE:'连接中断', GOAL:'达到目标', BREAK:'开始休息' }
const item = ref<Study>()
const history = ref<Study[]>([])
const ended = ref<Study>()
const mode = ref<'NORMAL'|'FOCUS'>('FOCUS')
const minutes=ref(preferences.focusGoal)
const timerKind=ref<NonNullable<Study['timerKind']>>('COUNTDOWN')
const breaks=ref(5)
const rounds=ref(4)
let query = new URLSearchParams(props.route.split('?')[1])
const course=ref('')
const objective=ref('')
const studyMaterials=ref<Material[]>([])
const linkedMaterialId=ref(query.get('material')||'')
function applyMaterialTarget() {
  const mat=studyMaterials.value.find(m=>m.id===linkedMaterialId.value)
  if(!mat) return
  if(mat.course && mat.course!=='未分类') course.value=mat.course
  objective.value=('攻克《'+mat.title+'》').slice(0,160)
}
const availableRest=ref(0)
const summary = ref('')
const endDialog = ref(false)
const deleteDialog = ref(false)
const busy = ref(false)
const sending = ref(false)
const error = ref('')
const feedback = ref('')
const loading = ref(true)
const display = ref(0)
const localInterrupted = ref(false)
const storageKey = 'zhishi.study.' + session.user?.id + '.' + session.classId
const soundKey=storageKey+'.options'
const ambient=ref('OCEAN')
const bell=ref(false)
const playing=ref(false)
let audio:AudioContext|undefined
let noise:AudioBufferSourceNode|undefined
let animation: ReturnType<typeof setInterval>
let heartbeat: ReturnType<typeof setTimeout>
let latest = 0
let unmounted = false
let queuedInterruption = ''
let admitting = false
let operation: Promise<void> | undefined
let creation: { materialId?:string;id:string;mode:Study['mode'];goal:number;timerKind:string;courseLabel:string;objective:string;breakMinutes:number;rounds:number;taskId:string } | undefined
const running = computed(() => item.value?.state === 'RUNNING' && !localInterrupted.value)
const visibleState = computed(() => localInterrupted.value && item.value?.state === 'RUNNING' ? 'INTERRUPTED' : item.value?.state || '')
const kind=computed(()=>item.value?.timerKind||timerKind.value)
const target=computed(()=>kind.value==='STOPWATCH'?24*60*60_000:(item.value?.goal||minutes.value)*60000*(item.value?.currentRound||1))
const seconds=computed(()=>{
  if(!item.value) return timerKind.value==='STOPWATCH'?0:Math.max(0,Number(minutes.value)||0)*60
  if(item.value.onBreak) return Math.ceil(availableRest.value/1000)
  if(kind.value==='STOPWATCH') return Math.floor(display.value/1000)
  return Math.max(0,(target.value-Math.floor(display.value/1000)*1000)/1000)
})
const clock = computed(() => [Math.floor(seconds.value/60),seconds.value%60].map(n=>String(n).padStart(2,'0')).join(':'))
const progress = computed(()=>item.value && kind.value!=='STOPWATCH' ? Math.min(100,display.value / target.value * 100) : 0)
const stage = computed(()=>item.value && item.value.mode==='FOCUS' && item.value.state!=='ENDED')
const needsFullscreen = () => !inAndroid && !document.fullscreenElement
if (inAndroid) {
  watch(() => !stage.value ? 'idle' : running.value ? 'running' : 'paused', reportFocus)
}
const cadence = computed(()=>Math.max(100,Math.min(2000,Math.floor((item.value?.studyLeaseMs ?? 6000)/3))))

function set(next:Study) {
  const reached=item.value?.state==='RUNNING' && next.state==='PAUSED' &&
    (next.onBreak || next.events?.[0]?.action==='GOAL')
  item.value=next
  display.value=next.confirmedMs
  availableRest.value=next.breakMs||0
  latest=performance.now()
  emit('minimal',!!stage.value)
  if(reached && bell.value) playBell()
}
async function load() {
  loading.value=true; error.value=''
  try {
    history.value=await api('/studies')
    const previous=history.value.find(row=>row.id===query.get('record')) || history.value.find(row=>row.state!=='ENDED')
    if(previous) {
      set(await api<Study>('/studies/'+previous.id))
      summary.value=localStorage.getItem(storageKey+'.'+previous.id) ?? previous.summary
      if (item.value?.state==='RUNNING') await interrupt('重新打开学习页面')
    }
  } catch(e) { error.value=message(e) }
  finally { loading.value=false }
}
async function refreshHistory() {
  try { history.value=await api<Study[]>('/studies') }
  catch { /* keep the last known list; the next page load retries */ }
}
async function act(work:()=>Promise<void>) {
  busy.value=true; error.value=''
  try { await work() }
  catch(e) { error.value=message(e) }
  finally { busy.value=false }
}
watch(()=>props.route,route=>{
  query=new URLSearchParams(route.split('?')[1])
  if(item.value && item.value.state!=='ENDED') {
    if(query.has('task')) feedback.value='已有自习进行中，请先结束后再开始新任务。'
    return
  }
  item.value=undefined
  linkedMaterialId.value=query.get('material')||''
  applyMaterialTarget()
  if(query.has('record')) void load()
})
watch(running,value=>{studyFloater.running=value},{flush:'sync'})
async function start() {
  await act(async()=>{
    if (mode.value === 'FOCUS') await requireFullscreen()
    ended.value=undefined
    feedback.value=''
    const request={materialId:linkedMaterialId.value||undefined,mode:mode.value,goal:minutes.value,timerKind:timerKind.value,courseLabel:course.value,
      objective:objective.value,breakMinutes:breaks.value,rounds:rounds.value,taskId:query.get('task')||''}
    if(creation && Object.entries(request).some(([key,value])=>creation?.[key as keyof typeof request]!==value)) {
      await load()
      if(item.value) {creation=undefined;return}
      if(error.value) throw new Error(error.value)
      creation=undefined
    }
    creation ||= {id:newId(),...request}
    if(bell.value) await openAudio()
    admitting=true
    try {
      const next=await api<Study>('/studies','POST',creation)
      if(unmounted) return
      set(next)
      creation=undefined
      summary.value=''
      localInterrupted.value=!!queuedInterruption || document.hidden || !navigator.onLine || (!!stage.value && needsFullscreen())
    } finally { admitting=false }
    if(localInterrupted.value) {
      const reason=queuedInterruption || '开场时页面不可见或连接中断'
      queuedInterruption=''
      await interrupt(reason)
    }
  })
}
async function send(action:string,reason='') {
  while (operation) await operation
  if (!item.value || unmounted) return
  const id=item.value.id
  const seq=item.value.seq+1
  sending.value=true
  if(action==='RESUME') admitting=true
  const work = (async()=>{
    try {
      const next=await api<Study>('/studies/'+id+'/events','POST',{seq,action,reason,summary:summary.value})
      if (!unmounted) {
        set(next)
        if (action==='RESUME') {
          if(!queuedInterruption && (document.hidden || !navigator.onLine || (stage.value && needsFullscreen()))) queuedInterruption='恢复时专注条件发生变化'
          localInterrupted.value=!!queuedInterruption
        }
        if (next.state==='ENDED') {
          localInterrupted.value=false
          endDialog.value=false
          localStorage.removeItem(storageKey+'.'+id)
          feedback.value='自习记录已保存'
          ended.value=next
          history.value=[next,...history.value.filter(row=>row.id!==next.id)]
          stopNoise()
          leaveFullscreen()
          item.value=undefined
          display.value=0
          emit('minimal',false)
          void refreshHistory()
        }
      }
    } catch(e) {
      error.value=message(e)
      if(item.value?.state==='RUNNING') localInterrupted.value=true
      if(action!=='TICK') throw e
    } finally { sending.value=false; if(action==='RESUME') admitting=false }
  })()
  operation=work
  try { await work }
  finally { if(operation===work) operation=undefined }
  if (queuedInterruption && !unmounted) {
    const next=queuedInterruption
    queuedInterruption=''
    if (item.value?.state==='RUNNING') await send('INTERRUPT',next)
  }
}
async function interrupt(reason:string) {
  if(admitting) { queuedInterruption=reason;localInterrupted.value=true;return }
  if(item.value?.state!=='RUNNING') return
  localInterrupted.value=true
  display.value=item.value.confirmedMs
  if(operation) { queuedInterruption=reason; return }
  try { await send('INTERRUPT',reason) } catch { /* last confirmation remains authoritative */ }
}
function background() {
  if (admitting || running.value) void interrupt('页面切至后台')
}
function visibility() { if(document.hidden) background() }
function fullscreenChange() {
  if (!unmounted && needsFullscreen() && stage.value && running.value) void interrupt('退出全屏')
}
function offline() { void interrupt('网络连接断开') }
function pageHide() {
  const current=item.value
  if(current?.state!=='RUNNING') return
  localInterrupted.value=true
  void keepalive('/studies/'+current.id+'/events','POST',{
    seq:current.seq+1,action:'INTERRUPT',reason:'离开学习页面',
  }).catch(()=>{})
}
async function control(action:string) {
  await act(async()=>{
    if(action==='RESUME' && (document.hidden || !navigator.onLine)) throw new Error('请回到学习页面并连接网络后继续')
    // Request fullscreen while the resume click still has user activation.
    if (action === 'RESUME' && stage.value) await requireFullscreen()
    let interruptedNow = false
    if(localInterrupted.value && item.value) {
      set(await api<Study>('/studies/'+item.value.id))
      if(item.value.state==='RUNNING') {
        await send('INTERRUPT','连接恢复，等待继续')
        interruptedNow = true
      }
    }
    if(action==='RESUME') {
      if (stage.value && needsFullscreen()) throw new Error('请重新进入全屏后继续专注')
      queuedInterruption=''
    }
    if (item.value?.state!=='ENDED' && !(interruptedNow && action==='PAUSE')) await send(action)
    else endDialog.value=false
  })
}
async function requireFullscreen() {
  if (!needsFullscreen()) return
  if (!document.fullscreenEnabled) throw new Error('当前浏览器不支持全屏，请使用普通模式')
  try {
    await document.documentElement.requestFullscreen()
  } catch { throw new Error('未能进入全屏，请允许网页全屏后重试，或使用普通模式') }
}
function leaveFullscreen() {
  if (!inAndroid && document.fullscreenElement) void document.exitFullscreen().catch(()=>{})
}
function fullscreen() {
  if (inAndroid) return
  if (document.fullscreenElement) leaveFullscreen()
  else void act(requireFullscreen)
}
async function openAudio() {
  if(!('AudioContext' in window)) return
  try {audio ||= new AudioContext();await audio.resume()} catch { /* audio is optional */ }
}
function playBell() {
  if(!audio || audio.state!=='running') return
  const oscillator=audio.createOscillator()
  const gain=audio.createGain()
  oscillator.frequency.value=660;gain.gain.value=.08
  oscillator.connect(gain).connect(audio.destination)
  gain.gain.exponentialRampToValueAtTime(.001,audio.currentTime+.65)
  oscillator.start();oscillator.stop(audio.currentTime+.7)
}
function stopNoise(){if(noise){noise.stop();noise.disconnect();noise=undefined};playing.value=false}
async function toggleNoise(){
  if(playing.value){stopNoise();return}
  await openAudio()
  if(!audio||audio.state!=='running'){error.value='此浏览器暂时无法播放环境音';return}
  const buffer=audio.createBuffer(1,audio.sampleRate*2,audio.sampleRate)
  const samples=buffer.getChannelData(0)
  for(let index=0;index<samples.length;index++) samples[index]=(Math.random()*2-1)*.045
  noise=audio.createBufferSource();noise.buffer=buffer;noise.loop=true
  noise.connect(audio.destination);noise.start();playing.value=true
}
watch([ambient,bell],()=>localStorage.setItem(soundKey,JSON.stringify({ambient:ambient.value,bell:bell.value})))
function keepSummary() {
  if(item.value) localStorage.setItem(storageKey+'.'+item.value.id,summary.value)
}
async function saveSummary() {
  await act(async()=>{
    set(await api('/studies/'+item.value?.id+'/summary','PUT',{summary:summary.value}))
    localStorage.removeItem(storageKey+'.'+item.value?.id)
    feedback.value='学习总结已保存'
  })
}
async function reset() {
  item.value=undefined
  ended.value=undefined
  display.value=0
  availableRest.value=0
  localInterrupted.value=false
  feedback.value=''
  summary.value=''
  creation=undefined
  emit('minimal',false)
  history.value=await api<Study[]>('/studies').catch(()=>history.value)
}
function reviewEnded() {
  const record=ended.value
  if(!record) return
  set(record)
  summary.value=record.summary||''
  ended.value=undefined
}
async function openRecord(entry:Study) {
  await act(async()=>{
    ended.value=undefined
    set(await api<Study>('/studies/'+entry.id))
    summary.value=item.value?.summary||''
  })
}
watch([minutes,timerKind],()=>{ if(!item.value) display.value=0 })
function shanghaiDay(iso:string) {
  return new Intl.DateTimeFormat('en-CA',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit'}).format(new Date(iso))
}
function dayTitle(key:string) {
  const today=shanghaiDay(new Date().toISOString())
  const y=new Date(); y.setDate(y.getDate()-1)
  if(key===today) return '今天'
  if(key===shanghaiDay(y.toISOString())) return '昨天'
  const parts=key.split('-')
  return Number(parts[1])+'月'+Number(parts[2])+'日'
}
function formatFocus(ms:number) {
  const mins=Math.floor(ms/60000)
  const secs=Math.floor(ms%60000/1000)
  if(mins>=60) return Math.floor(mins/60)+' 小时 '+(mins%60)+' 分钟'
  if(mins>0) return mins+' 分钟'
  return secs+' 秒'
}
const openDays=ref<Record<string,boolean>>({})
function toggleDay(key:string) {
  openDays.value={...openDays.value,[key]:!openDays.value[key]}
}
const groupedHistory=computed(()=>{
  const groups:{key:string;label:string;totalMs:number;items:Study[]}[]=[]
  const index=new Map<string,number>()
  const rows=[...history.value].sort((a,b)=>
    new Date(b.endedAt||b.updated).getTime()-new Date(a.endedAt||a.updated).getTime())
  for(const row of rows){
    const key=shanghaiDay(row.endedAt||row.updated)
    let slot=index.get(key)
    if(slot===undefined){
      slot=groups.length
      index.set(key,slot)
      groups.push({key,label:dayTitle(key),totalMs:0,items:[]})
    }
    groups[slot].items.push(row)
    groups[slot].totalMs+=row.confirmedMs||0
  }
  groups.sort((a,b)=>b.key.localeCompare(a.key))
  const max=Math.max(1,...groups.map(group=>group.totalMs))
  return groups.map(group=>({...group,bar:Math.round(group.totalMs/max*100)}))
})
const todaySummary=computed(()=>{
  const key=shanghaiDay(new Date().toISOString())
  const rows=history.value.filter(row=>shanghaiDay(row.endedAt||row.updated)===key)
  return {count:rows.length,totalMs:rows.reduce((sum,row)=>sum+(row.confirmedMs||0),0)}
})
function scheduleHeartbeat() {
  clearTimeout(heartbeat)
  if (unmounted || !running.value) return
  heartbeat=setTimeout(async()=>{
    if (running.value && !operation && !document.hidden) await send('TICK').catch(()=>{})
    scheduleHeartbeat()
  },cadence.value)
}
watch([running,cadence],scheduleHeartbeat)
onMounted(()=>{
  void load()
  const scopes = session.classId ? (['PERSONAL', 'CLASS'] as const) : (['PERSONAL'] as const)
  void Promise.all(scopes.map(scope => listMaterials(false, scope))).then(groups=>{
    studyMaterials.value=[...new Map(groups.flat().filter(r=>!r.archived).map(r=>[r.id,r])).values()]
    if(linkedMaterialId.value) applyMaterialTarget()
  }).catch(()=>{})
  try{
    const value=JSON.parse(localStorage.getItem(soundKey)||'{}')
    if(['OCEAN','FOREST','INK'].includes(value.ambient)) ambient.value=value.ambient
    bell.value=value.bell===true
  }catch { /* ignore stale local preferences */ }
  animation=setInterval(()=>{
    if(running.value && item.value) display.value=Math.min(target.value,item.value.confirmedMs+Math.min(cadence.value,performance.now()-latest))
    if(item.value?.onBreak)availableRest.value=Math.max(0,(item.value.breakMs||0)-(performance.now()-latest))
    // keep-alive 缓存后 props.route 不再更新，改用地址栏判断是否已离开专注页。
    const awayFromFocus=hashPath.value!=='focus'
    studyFloater.visible=!!(item.value?.state==='RUNNING' && item.value?.mode==='NORMAL' && awayFromFocus)
    if(studyFloater.visible) studyFloater.clock=clock.value
  },150)
  window.addEventListener('hashchange',syncHash)
  document.addEventListener('visibilitychange',visibility)
  window.addEventListener('offline',offline)
  window.addEventListener('pagehide',pageHide)
  if (inAndroid) window.addEventListener('zhishi:background',background)
  else document.addEventListener('fullscreenchange',fullscreenChange)
})
onBeforeUnmount(()=>{
  studyFloater.running=false; pageHide(); unmounted=true; emit('minimal',false); studyFloater.visible=false
  leaveFullscreen()
  clearTimeout(heartbeat); clearInterval(animation)
  document.removeEventListener('visibilitychange',visibility)
  window.removeEventListener('hashchange',syncHash)
  window.removeEventListener('offline',offline); window.removeEventListener('pagehide',pageHide)
  if (inAndroid) {
    window.removeEventListener('zhishi:background',background)
    reportFocus('idle')
  } else document.removeEventListener('fullscreenchange',fullscreenChange)
  stopNoise()
  if(audio)void audio.close().catch(()=>{})
})
onDeactivated(() => {
  if (item.value?.mode==='FOCUS' && item.value?.state==='RUNNING') void interrupt('离开专注页')
  emit('minimal',false)
  if(item.value?.mode==='FOCUS') studyFloater.visible=false
})
onActivated(() => {
  emit('minimal',!!stage.value)
  studyFloater.visible=false
})
</script>

<template>
  <div class="study-focus-page" v-show="onFocusPage">
  <div class="page-title"><div><h1>自习专注</h1><p>设定学习时间，完成后记录这次收获。</p></div><span v-if="item" class="date-chip"><Timer :size="17" /> {{ item.mode==='FOCUS'?'专注模式':'普通模式' }}</span></div>
  <p v-if="error" class="error" role="alert">{{ error }} <button v-if="!item" class="link" @click="load">重试</button></p>
  <p v-if="feedback" class="notice" role="status">{{ feedback }}</p>
  <div v-if="loading" class="panel empty">正在恢复自习状态…</div>
  <div v-else class="split-layout focus-layout" :class="{single:stage}">
    <section class="panel timer-panel" :data-ambient="ambient">
      <div class="section-head"><h2>{{ item?.state==='ENDED'?'本次自习':stage?'专注计时':'学习计时' }}</h2><span class="pill" :class="running?'cyan':'blue'">{{ item?.onBreak ? '休息阶段' : stateNames[visibleState] || '待开始' }}</span></div>
      <p v-if="item?.objective||item?.courseLabel" class="muted">{{ [item.courseLabel,item.objective].filter(Boolean).join(' · ') }}</p>
      <div class="timer-stage"><div class="timer-ring" :style="{'--progress':progress+'%'}"><div><Clock3 :size="22" /><strong>{{ clock }}</strong><small>{{ item ? '已确认 '+Math.floor(item.confirmedMs/1000)+' 秒' : '学习目标' }}</small><small v-if="item?.timerKind==='POMODORO'">第 {{ item.currentRound }} / {{ item.rounds }} 轮</small></div></div></div>
      <section v-if="!item && ended" class="ended-banner" role="status">
        <div><strong>本次自习已保存</strong><small>{{ ended.mode==='FOCUS'?'专注':'普通' }} · {{ formatFocus(ended.confirmedMs) }}</small></div>
        <div class="actions">
          <button class="secondary" type="button" @click="reviewEnded">查看 / 补写总结</button>
          <a v-if="ended.eligible" class="secondary" :href="'#circle?study='+ended.id">发布学习成果</a>
        </div>
      </section>
      <form v-if="!item" class="focus-setup" @submit.prevent="start">
        <div class="mode-tabs" role="tablist" aria-label="自习模式">
          <button type="button" role="tab" :aria-selected="mode==='NORMAL'" :class="{chosen:mode==='NORMAL'}" @click="mode='NORMAL'"><Timer :size="18" /> 普通模式</button>
          <button type="button" role="tab" :aria-selected="mode==='FOCUS'" :class="{chosen:mode==='FOCUS'}" @click="mode='FOCUS'"><Focus :size="18" /> 专注模式</button>
        </div>
        <p v-if="mode==='FOCUS'" class="muted">{{ inAndroid ? '专注期间只显示计时页，切到后台会暂停计时。' : '开始专注后将进入全屏，离开标签页或退出全屏会暂停计时。' }}</p>
        <p v-else class="muted">普通模式保留学习导航，适合不打断站内浏览。</p>
        <label>计时类型<select v-model="timerKind"><option value="COUNTDOWN">倒计时</option><option value="STOPWATCH">正计时</option><option value="POMODORO">番茄钟</option></select></label>
        <div v-if="timerKind!=='STOPWATCH'" class="preset"><button v-for="n in [15,25,45,60]" :key="n" type="button" class="secondary" :class="{chosen:minutes===n}" @click="minutes=n">{{ n }} 分钟</button></div>
        <label v-if="timerKind!=='STOPWATCH'">自定义时长（分钟）<input v-model.number="minutes" type="number" required min="1" max="240" /></label>
        <label v-if="studyMaterials.length">关联学习材料（可选）<select v-model="linkedMaterialId" @change="applyMaterialTarget"><option value="">自由专注（不绑定材料）</option><option v-for="mat in studyMaterials" :key="mat.id" :value="mat.id">{{ mat.title }}{{ mat.course&&mat.course!=='未分类'?' · '+mat.course:'' }}</option></select></label>
        <details class="timer-options">
          <summary>高级选项</summary>
          <div v-if="timerKind==='POMODORO'" class="field-pair"><label>休息分钟<input v-model.number="breaks" required type="number" min="1" max="60" /></label><label>循环轮次<input v-model.number="rounds" required type="number" min="1" max="8" /></label></div>
          <div class="field-pair"><label>课程标签<input v-model.trim="course" maxlength="80" /></label><label>本次目标<input v-model.trim="objective" maxlength="160" /></label></div>
          <div class="field-pair"><label>计时主题<select v-model="ambient"><option value="OCEAN">潮汐</option><option value="FOREST">森林</option><option value="INK">夜色</option></select></label><label class="checkbox"><input v-model="bell" type="checkbox" @change="bell&&openAudio()" /> 阶段完成铃声</label></div>
          <button type="button" class="secondary" @click="toggleNoise">{{ playing?'关闭白噪声':'播放白噪声' }}</button>
        </details>
        <button class="primary block start-sticky" :disabled="busy"><Play :size="17" /> 开始自习</button>
      </form>
      <template v-else-if="item.state!=='ENDED'">
        <p v-if="visibleState==='INTERRUPTED'" class="muted center">自习已中断，确认继续后重新开始累计。</p>
        <div class="actions center">
          <button v-if="running" class="primary" :disabled="busy" @click="control('PAUSE')"><CirclePause :size="17" /> 暂停</button>
          <button v-else-if="item.onBreak || item.confirmedMs<target" class="primary" :disabled="busy||availableRest>0" @click="control('RESUME')"><Play :size="17" /> {{ item.onBreak?'开始下一轮':'继续自习' }}</button>
          <button class="secondary" @click="endDialog=true"><Square :size="15" /> {{ item.confirmedMs>=target?'结束并总结':'提前结束' }}</button>
          <button v-if="!inAndroid" class="secondary" @click="fullscreen"><Maximize :size="16" /> 切换全屏</button>
        </div>
        <p v-if="stage" class="muted center">{{ inAndroid ? '切到后台会暂停计时，回来后点「继续自习」即可。' : '离开标签页或退出全屏会暂停计时。' }}</p>
        <p v-else class="muted center">普通模式切到后台也会暂停，返回后确认继续；后台时间不计入有效时长。</p>
      </template>
      <template v-else>
        <label>学习总结<textarea v-model="summary" rows="4" maxlength="4000" @input="keepSummary"></textarea></label>
        <div class="actions">
          <button class="primary" :disabled="busy" @click="saveSummary">保存总结</button>
          <a class="secondary" :href="linkedMaterialId?'#recite?material='+linkedMaterialId:'#recite'"><BookOpen :size="15" /> 趁热去复述</a>
          <a v-if="item.eligible" class="secondary" :href="'#circle?study='+item.id">发布学习成果</a>
          <a v-if="item.taskId" class="secondary" :href="'#plan?task='+item.taskId">返回关联学习计划</a>
          <button class="secondary" data-app-back @click="reset">返回计时设置</button>
          <button class="link danger" @click="deleteDialog=true">删除记录</button>
        </div>
        <p v-if="!item.eligible" class="muted">{{ item.eligibilityReason || '满足有效时长规则并填写总结后，才能发布成果。' }}</p>
      </template>
      <details v-if="item" class="timer-options"><summary>声音与沉浸主题</summary><div class="field-pair"><label>计时主题<select v-model="ambient"><option value="OCEAN">潮汐</option><option value="FOREST">森林</option><option value="INK">夜色</option></select></label><label class="checkbox"><input v-model="bell" type="checkbox" @change="bell&&openAudio()" /> 阶段完成铃声</label></div><button class="secondary" @click="toggleNoise">{{ playing?'关闭白噪声':'播放白噪声' }}</button></details>
    </section>
    <section v-if="!stage || item?.events?.length" class="panel">
      <div class="section-head"><h2>{{ item ? '本次自习事件' : '近期自习' }}</h2></div>
      <p v-if="item && !item.events?.length" class="empty">切换状态后，事件会显示在这里。</p>
      <div v-for="evt in item?.events" :key="evt.seq" class="material-row"><span class="motion-icon cyan"><AlarmClock :size="18" /></span><div><strong>{{ eventNames[evt.action] || evt.action }}</strong><small>{{ dateLabel(evt.created) }} {{ evt.reason }}</small></div></div>
      <template v-if="!item">
        <p v-if="!history.length" class="empty">还没有自习记录。</p>
        <div v-else class="today-summary">
          <span>今天累计专注</span><strong>{{ formatFocus(todaySummary.totalMs) }}</strong><small>{{ todaySummary.count }} 场</small>
        </div>
        <div v-for="group in groupedHistory" :key="group.key" class="day-group">
          <button type="button" class="day-head" :aria-expanded="!!openDays[group.key]" @click="toggleDay(group.key)">
            <span><strong>{{ group.label }}</strong><small>当日专注 {{ formatFocus(group.totalMs) }} · {{ group.items.length }} 场</small></span>
            <span class="day-bar" aria-hidden="true"><i :style="{width:group.bar+'%'}"></i></span>
          </button>
          <div v-if="openDays[group.key]" class="day-list">
            <button v-for="entry in group.items" :key="entry.id" class="material-row selectable" @click="openRecord(entry)"><span class="motion-icon blue"><Timer :size="18" /></span><span><strong>{{ entry.mode==='FOCUS'?'专注自习':'普通自习' }}</strong><small>{{ dateLabel(entry.updated) }} · {{ formatFocus(entry.confirmedMs) }} · {{ stateNames[entry.state] }}</small></span></button>
          </div>
        </div>
      </template>
    </section>
  </div>
  <Dialog v-if="endDialog" title="结束并总结" @close="endDialog=false">
    <form @submit.prevent="control('END')"><label>本次收获<textarea v-model="summary" rows="5" maxlength="4000" placeholder="记录完成了什么、还想继续解决什么" @input="keepSummary"></textarea></label><p class="muted">可以先结束，再补写学习总结。</p><p v-if="error" class="error">{{ error }}</p><button class="primary" :disabled="busy">确认结束</button></form>
  </Dialog>
  <Dialog v-if="deleteDialog" title="删除自习记录？" @close="deleteDialog=false"><p>关联的成果分享会一并撤回。</p><button class="danger-button" :disabled="busy" @click="act(async()=>{await api('/studies/'+item?.id,'DELETE');deleteDialog=false;await reset()})">确认删除</button></Dialog>
  </div>
</template>
