<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { api, dateLabel, message, newId, session, type Page } from '../api/client'
import Dialog from './Dialog.vue'
import type { Material } from '../types'

type Member = { id: string; account: string; displayName: string; role: string; status: string; joinedAt: string; createdAt?: string }
type Progress = { knowledgePointId: string; pointText: string; mastered: number; missed: number; unsure: number; assessed: number }
type MaterialVersion = { versionId: string; version: number; title: string }
const roleNames: Record<string, string> = { STUDENT: '学生', TEACHER: '教师', ADMIN: '管理员' }
const canManageStudents = computed(() => session.user?.role === 'ADMIN' || session.user?.role === 'TEACHER')

const props = defineProps<{ view: 'members' | 'progress' }>()
const path = '/admin/classes/' + session.classId
const loading = ref(false)
const error = ref('')
const materials = ref<Material[]>([])
const members = ref<Member[]>([])
const progress = ref<Progress[]>([])
const versions = ref<MaterialVersion[]>([])
const materialId = ref('')
const versionId = ref('')
const weakLeaders=computed(()=>progress.value.filter(point=>point.assessed>0&&point.missed+point.unsure>0)
  .slice().sort((a,b)=>(b.missed+b.unsure)/b.assessed-(a.missed+a.unsure)/a.assessed
    || (b.missed+b.unsure)-(a.missed+a.unsure)
    || a.knowledgePointId.localeCompare(b.knowledgePointId)).slice(0,3))
const archivedMaterial=computed(()=>!!materials.value.find(item=>item.id===materialId.value)?.archived)
const remedy=ref<{id:string;title:string;notes:string;due:string;materialId:string}>()
const publishing=ref(false)
const publishError=ref('')
const publishNotice=ref('')
const weakRate=(point:Progress)=>Math.round((point.missed+point.unsure)/point.assessed*100)
const masteryRate=(point:Progress)=>point.assessed?Math.round(point.mastered/point.assessed*100):0
const cockpitStats=computed(()=>{
  const totalAssessed=progress.value.reduce((s,p)=>s+p.assessed,0)
  const totalMastered=progress.value.reduce((s,p)=>s+p.mastered,0)
  const weakPointsCount=progress.value.filter(p=>p.assessed>0&&p.missed+p.unsure>0).length
  const avgMastery=totalAssessed?Math.round((totalMastered/totalAssessed)*100):0
  return { totalAssessed, totalMastered, weakPointsCount, avgMastery }
})
function prepareRemedy() {
  if(!weakLeaders.value.length||!materialId.value||archivedMaterial.value)return
  const title=versions.value.find(item=>item.versionId===versionId.value)?.title
    || materials.value.find(item=>item.id===materialId.value)?.title||'班级材料'
  const due=new Date()
  due.setDate(due.getDate()+3)
  const date=[due.getFullYear(),String(due.getMonth()+1).padStart(2,'0'),String(due.getDate()).padStart(2,'0')].join('-')
  remedy.value={id:newId(),title:('定向巩固 · '+title).slice(0,140),
    notes:weakLeaders.value.map((point,index)=>(index+1)+'. '+point.pointText.slice(0,220)
      +'（薄弱 '+(point.missed+point.unsure)+' 人 / 已评 '+point.assessed+' 人，薄弱率 '+weakRate(point)+'%）').join('\n').slice(0,1000),
    due:date,materialId:materialId.value}
  publishError.value='';publishNotice.value=''
}
async function publishRemedy() {
  if(!remedy.value||publishing.value)return
  publishing.value=true;publishError.value=''
  try {
    await api('/admin/assignments','POST',remedy.value)
    remedy.value=undefined
    publishNotice.value='定向巩固任务已发布，学生可在学习计划中加入任务。'
  } catch(cause) {publishError.value=message(cause)}
  finally {publishing.value=false}
}
let requestVersion = 0

async function run(work: (request: number) => Promise<void>) {
  const request = ++requestVersion
  loading.value = true
  error.value = ''
  try { await work(request) }
  catch (cause) { if (request === requestVersion) error.value = message(cause) }
  finally { if (request === requestVersion) loading.value = false }
}

function selectVersion() {
  progress.value = []
  publishNotice.value = ''
  if (!versionId.value) {
    requestVersion++
    loading.value = false
    return
  }
  void run(async request => {
    const result = await api<{items: Progress[]}>(path + '/knowledge-point-progress?versionId=' + encodeURIComponent(versionId.value))
    if (request === requestVersion) progress.value = result.items
  })
}

function selectMaterial() {
  versions.value = []
  versionId.value = ''
  progress.value = []
  publishNotice.value = ''
  if (!materialId.value) {
    requestVersion++
    loading.value = false
    return
  }
  void run(async request => {
    const result = await api<MaterialVersion[]>('/materials/' + materialId.value + '/versions')
    if (request !== requestVersion) return
    versions.value = result
    versionId.value = result[0]?.versionId || ''
    selectVersion()
  })
}

function load() {
  void run(async request => {
    if (props.view === 'members') {
      const result = await api<Member[] | Page<Member>>(path + '/members')
      if (request === requestVersion) members.value = Array.isArray(result) ? result : result.items
    } else {
      const result = await api<Material[] | Page<Material>>(path + '/materials')
      if (request !== requestVersion) return
      materials.value = Array.isArray(result) ? result : result.items
      materialId.value = materials.value[0]?.id || ''
      selectMaterial()
    }
  })
}
onMounted(load)
async function resetMember(member: Member) {
  if (member.role !== 'STUDENT') return
  if (!window.confirm('重置 '+member.account+'（'+member.displayName+'）的密码？会影响该学生全部班级，旧登录立即失效。')) return
  try {
    await api('/admin/users/'+member.id+'/password','PUT')
    window.alert('已重置为 12345678，请通知该学生登录后改密。')
    load()
  } catch (cause) { error.value = message(cause) }
}
async function toggleMember(member: Member) {
  if (member.role !== 'STUDENT') return
  const disable = member.status==='ACTIVE'
  if (disable && !window.confirm('停用 '+member.account+'（'+member.displayName+'）会影响该学生全部班级的登录。继续？')) return
  try {
    await api('/admin/users/'+member.id,'PUT',{enabled:!disable,reason:disable?'停用本班学生账号':'恢复本班学生账号'})
    load()
  } catch (cause) { error.value = message(cause) }
}
</script>

<template>
  <section class="panel table-panel class-records">
    <div v-if="view==='progress'" class="actions">
      <label>班级材料<select aria-label="班级材料" v-model="materialId" @change="selectMaterial"><option value="">请选择材料</option><option v-for="item in materials" :key="item.id" :value="item.id">{{ item.title }}</option></select></label>
      <label>材料版本<select aria-label="材料版本" v-model="versionId" :disabled="!versions.length" @change="selectVersion"><option value="">请选择版本</option><option v-for="item in versions" :key="item.versionId" :value="item.versionId">V{{ item.version }} · {{ item.title }}</option></select></label>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
    <p v-else-if="loading" role="status" class="empty">正在加载…</p>
    <template v-else-if="view==='members'">
      <p v-if="!members.length" class="empty">暂无班级成员</p>
      <table v-else>
        <thead><tr><th scope="col">账号</th><th scope="col">昵称</th><th scope="col">角色</th><th scope="col">状态</th><th scope="col">加入时间</th><th scope="col">注册时间</th><th v-if="canManageStudents" scope="col">操作</th></tr></thead>
        <tbody><tr v-for="member in members" :key="member.id"><td>{{ member.account }}</td><td>{{ member.displayName }}</td><td>{{ roleNames[member.role] || member.role }}</td><td>{{ member.status==='ACTIVE' ? '已启用' : '已停用' }}</td><td>{{ dateLabel(member.joinedAt) }}</td><td>{{ member.createdAt ? dateLabel(member.createdAt) : '—' }}</td><td v-if="canManageStudents"><template v-if="member.role==='STUDENT'"><button class="link" type="button" @click="toggleMember(member)">{{ member.status==='ACTIVE'?'停用':'启用' }}</button><button v-if="member.status==='ACTIVE'" class="link" type="button" @click="resetMember(member)">重置密码</button></template></td></tr></tbody>
      </table>
    </template>
    <template v-else>
      <section v-if="progress.length" class="cockpit-kpis" aria-label="班级掌握概览">
        <div class="kpi-tile">
          <small>全班平均掌握率</small>
          <strong>{{ cockpitStats.avgMastery }}%</strong>
          <div class="kpi-bar" aria-hidden="true"><i :style="{ width: cockpitStats.avgMastery + '%' }"></i></div>
        </div>
        <div class="kpi-tile">
          <small>薄弱风险知识点</small>
          <strong>{{ cockpitStats.weakPointsCount }} / {{ progress.length }}</strong>
          <span class="muted">存在遗漏或存疑项</span>
        </div>
        <div class="kpi-tile">
          <small>累计自评人次</small>
          <strong>{{ cockpitStats.totalAssessed }}</strong>
          <span class="muted">仅聚合统计，保护学生隐私</span>
        </div>
      </section>
      <section v-if="weakLeaders.length" class="panel weak-leaders-box" aria-label="全班高频卡壳 Top 3">
        <div class="section-head"><h2>全班高频卡壳 Top 3</h2><button class="primary" :disabled="archivedMaterial" @click="prepareRemedy">一键发布定向巩固任务</button></div>
        <p v-if="archivedMaterial" class="muted">此材料已归档，恢复材料后可发布定向巩固任务。</p>
        <div v-for="point in weakLeaders" :key="point.knowledgePointId" class="progress-row">
          <span>{{ point.pointText }}</span><strong>{{ weakRate(point) }}%</strong>
          <small class="muted">薄弱 {{ point.missed+point.unsure }} 人 / 已评 {{ point.assessed }} 人</small>
        </div>
      </section>
      <section v-if="progress.length" class="cockpit-bars" aria-label="知识点掌握度堆叠分布">
        <div class="section-head">
          <h3>掌握度分布热力条</h3>
          <div class="bar-legend">
            <span><i class="dot-mastered"></i> 已掌握</span>
            <span><i class="dot-unsure"></i> 存疑</span>
            <span><i class="dot-missed"></i> 遗漏</span>
          </div>
        </div>
        <div v-for="point in progress" :key="'bar-' + point.knowledgePointId" class="stacked-item">
          <div class="stacked-head">
            <span class="stacked-name">{{ point.pointText }}</span>
            <small class="muted">{{ point.assessed ? masteryRate(point) + '% 掌握 · ' + point.assessed + ' 人已评' : '暂无自评' }}</small>
          </div>
          <div class="stacked-track" aria-hidden="true">
            <i class="seg-m" :style="{ width: (point.assessed ? point.mastered / point.assessed * 100 : 0) + '%' }"></i>
            <i class="seg-u" :style="{ width: (point.assessed ? point.unsure / point.assessed * 100 : 0) + '%' }"></i>
            <i class="seg-x" :style="{ width: (point.assessed ? point.missed / point.assessed * 100 : 0) + '%' }"></i>
          </div>
        </div>
      </section>
      <p v-if="publishNotice" class="notice" role="status">{{ publishNotice }}</p>
      <p v-if="!progress.length" class="empty">{{ versionId ? '该版本暂无知识点自评数据' : '请选择要查看的材料版本' }}</p>
      <table v-else>
        <thead><tr><th scope="col">知识点</th><th scope="col">已掌握</th><th scope="col">遗漏</th><th scope="col">存疑</th><th scope="col">已评人数</th></tr></thead>
        <tbody><tr v-for="point in progress" :key="point.knowledgePointId"><th scope="row">{{ point.pointText }}</th><td>{{ point.mastered }}</td><td>{{ point.missed }}</td><td>{{ point.unsure }}</td><td>{{ point.assessed }}</td></tr></tbody>
      </table>
    </template>
  </section>
  <Dialog v-if="remedy" title="发布定向巩固任务" @close="!publishing && (remedy=undefined)">
    <form @submit.prevent="publishRemedy">
      <label>任务标题<input v-model.trim="remedy.title" maxlength="140" required :disabled="publishing" /></label>
      <label>巩固说明<textarea v-model.trim="remedy.notes" maxlength="1000" rows="5" :disabled="publishing"></textarea></label>
      <label>截止日期<input v-model="remedy.due" type="date" required min="2000-01-01" max="2100-12-31" :disabled="publishing" /></label>
      <p v-if="publishError" class="error" role="alert">{{ publishError }}</p>
      <button class="primary" :disabled="publishing">{{ publishing?'发布中…':'确认发布任务' }}</button>
    </form>
  </Dialog>
</template>

<style scoped>
.class-records { overflow-x:auto; }
.actions label { flex:1; min-width:min(100%, 13rem); }
.cockpit-kpis { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:12px; margin:14px 0; }
.kpi-tile { padding:14px 16px; border:1px solid var(--line); border-radius:14px; background:linear-gradient(160deg,#ffffff,#f5f9fc); display:grid; gap:6px; }
.kpi-tile small { color:var(--muted); font-weight:600; }
.kpi-tile strong { font-size:26px; font-variant-numeric:tabular-nums; color:var(--ink,#152a38); }
.kpi-bar { height:6px; border-radius:999px; background:#e7eff6; overflow:hidden; }
.kpi-bar i { display:block; height:100%; border-radius:inherit; background:linear-gradient(90deg,#0b706a,#21a49a); }
.weak-leaders-box { margin:12px 0; }
.cockpit-bars { margin:12px 0 18px; padding:14px 16px; border:1px solid var(--line); border-radius:14px; background:#fbfdff; display:grid; gap:10px; }
.cockpit-bars h3 { margin:0; font-size:15px; }
.bar-legend { display:flex; flex-wrap:wrap; gap:10px; font-size:12px; color:var(--muted); }
.bar-legend span { display:inline-flex; align-items:center; gap:5px; }
.bar-legend i { display:inline-block; width:9px; height:9px; border-radius:50%; }
.dot-mastered,.seg-m { background:#129c85; }
.dot-unsure,.seg-u { background:#e59d2c; }
.dot-missed,.seg-x { background:#d94a63; }
.stacked-item { display:grid; gap:5px; }
.stacked-head { display:flex; flex-wrap:wrap; justify-content:space-between; gap:6px; font-size:13px; }
.stacked-name { font-weight:600; overflow-wrap:anywhere; }
.stacked-track { display:flex; height:9px; border-radius:999px; background:#e9f0f6; overflow:hidden; }
.stacked-track i { display:block; height:100%; transition:width .25s ease; }
table { width:100%; border-collapse:collapse; text-align:left; }
th,td { padding:.65rem; border-bottom:1px solid var(--line); overflow-wrap:anywhere; }
thead th { white-space:nowrap; }
@media (max-width:700px) { .cockpit-kpis { grid-template-columns:1fr; } }
</style>
