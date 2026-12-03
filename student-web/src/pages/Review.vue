<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ArrowRight, CalendarCheck, Clock3, NotebookPen } from 'lucide-vue-next'
import { api, dateLabel, message, session, type Page } from '../api'
import type { Review } from '../types'
import Dialog from '../components/Dialog.vue'
import GrowthTimeline from '../components/GrowthTimeline.vue'
import ReviewCalendar from '../components/ReviewCalendar.vue'
import type { Trajectory } from '../learning/types'
import { highlightKeywords } from '../learning/highlights'
import { classifyReviewUrgency } from '../../../packages/web-api/analytics'
const props=defineProps<{route:string}>()
const query=new URLSearchParams(props.route.split('?')[1])
type Priority='LOW'|'NORMAL'|'HIGH'
type ArchiveReview = Review & {note?:string;priority?:Priority;intervals?:number[]}
type WeakPoint = { knowledgePointId:string; pointText:string; materialTitle:string; latestResult:string; lastRecitationId:string }
const items = ref<ArchiveReview[]>([])
const weak = ref<Page<WeakPoint>>()
const weakError = ref('')
const weakBusy = ref(false)
async function loadWeakPoints(page = 1) {
  weakBusy.value = true
  weakError.value = ''
  try {
    weak.value = await api<Page<WeakPoint>>('/weak-points?' + new URLSearchParams({ classId: session.classId, page: String(page), size: '20' }))
  } catch (cause) { weakError.value = message(cause) }
  finally { weakBusy.value = false }
}
onMounted(() => void loadWeakPoints())
const tab = ref(query.get('tab')==='DUE'?'DUE':'PENDING')
const error = ref('')
const loading = ref(true)
const busy = ref(false)
const editing = ref<Review>()
const due = ref('')
const state = ref('')
const detail = ref<Review>()
const history = ref<{created:string;action:string;rating:string;due:string;recitationId?:string}[]>([])
type Analysis = {structure:{kind:string;detected:boolean}[];keywords:{word:string;use:string}[]}
type Evolution = {comparable:boolean;structure:{kind:string;initial:boolean;latest:boolean;status:string}[];
  keywords:{word:string;initial:string;latest:string;status:string}[]}
type Snapshot = {id:string;text:string;rating:string;version:number;created:string;analysis?:Analysis}
const comparison=ref<{task:Review;initial:Snapshot|null;latest:Snapshot|null;diff?:Evolution}>()
const structureLabels:Record<string,string>={DEFINITION:'概念定义',REASON:'运作或原因',EXAMPLE:'具体举例'}
const evolutionLabels:Record<string,string>={GAINED:'新补全',KEPT:'已保留',REGRESSED:'本次缺失',MISSING:'待补充'}
const improvedKeywords=computed(()=>comparison.value?.diff?.keywords.filter(item=>item.status==='IMPROVED')||[])
const highlightedLatest=computed(()=>highlightKeywords(comparison.value?.latest?.text||'',
  improvedKeywords.value.map(item=>item.word)))
const archive=ref<ArchiveReview>()
const archiveData=ref<Trajectory>()
const loadingArchive=ref(false)
const archiveNote=ref('')
const archiveError=ref('')
const archiveStatus=ref('')
const userExamKey='zhishi.exam-date.'+session.user?.id+'.'+session.classId
const examDate=ref('')
const calendarDate=ref('')
const checked=ref<string[]>([])
const preferences=ref<ArchiveReview>()
const intervalField=ref('')
const priority=ref<Priority>('NORMAL')
const batch=ref(false)
const batchDue=ref('')
const batchPriority=ref<Priority|''>('')
const operationError=ref('')
const priorities:Record<Priority,string>={LOW:'低',NORMAL:'普通',HIGH:'高'}
const ranks:Record<Priority,number>={HIGH:0,NORMAL:1,LOW:2}
const filtered = computed(()=>{
  const match=items.value.filter(item=>{
    if(calendarDate.value) return item.state==='PENDING' && item.due===calendarDate.value
    if(tab.value==='EXAM') return item.state==='PENDING' && !!examDate.value && item.due<=examDate.value
    return tab.value==='DUE'?item.dueNow:item.state===tab.value
  })
  return tab.value==='EXAM' ? match.sort((a,b)=>ranks[a.priority||'NORMAL']-ranks[b.priority||'NORMAL'] || a.due.localeCompare(b.due)) : match
})
const continuous = computed(()=>{
  const ids=filtered.value.filter(item=>item.state==='PENDING'&&(!checked.value.length||checked.value.includes(item.id))).map(item=>item.id).slice(0,50)
  return ids[0]?'#recite?'+new URLSearchParams({review:ids[0],queue:ids.slice(1).join(',')}):''
})
const dueCount = computed(()=>items.value.filter(item=>item.dueNow).length)
const pendingCount = computed(()=>items.value.filter(item=>item.state==='PENDING').length)
const masteredCount = computed(()=>items.value.filter(item=>item.state==='MASTERED').length)
const todayIso = new Date().toISOString().slice(0, 10)
const urgency = computed(()=>classifyReviewUrgency(items.value, todayIso))
const diffDeltaChars = computed(()=>{
  const initLen = comparison.value?.initial?.text.length ?? 0
  const latestLen = comparison.value?.latest?.text.length ?? 0
  return latestLen - initLen
})
const gainedSignalsCount = computed(()=>comparison.value?.diff?.structure.filter(s=>s.status==='GAINED').length || 0)
const actionName:Record<string,string> = { ADJUST:'调整计划',ASSESS:'复述自评',PRACTICE:'再次复述' }
const ratingName:Record<string,string> = { UNSURE:'存疑',MISSED:'遗漏',MASTERED:'掌握' }
function viewTab(value:string) { tab.value=value;calendarDate.value='';checked.value=[] }
function viewCalendar(value:string) { calendarDate.value=value;checked.value=[] }
function selectExam() {
  try { localStorage.setItem(userExamKey,examDate.value) } catch { /* current exam filter remains usable */ }
  viewTab('EXAM')
}
async function load() {
  error.value='';loading.value=true
  try { items.value=await api('/reviews') }
  catch(e){error.value=message(e)}
  finally {loading.value=false}
}
async function update() {
  if(!editing.value)return
  busy.value=true; error.value=''
  try {
    const item=await api<ArchiveReview>('/reviews/'+editing.value.id,'PUT',{
      due:due.value,state:state.value,previousDue:editing.value.due,previousState:editing.value.state,
    })
    items.value=items.value.map(row=>row.id===item.id?item:row)
    editing.value=undefined
  } catch(e) { error.value=message(e) }
  finally { busy.value=false }
}
function openPreferences(item:ArchiveReview) {
  operationError.value=''
  preferences.value=item
  priority.value=item.priority||'NORMAL'
  intervalField.value=(item.intervals||[1,3,7]).join(', ')
}
async function savePreferences() {
  if(!preferences.value)return
  busy.value=true
  operationError.value=''
  try {
    const item=await api<ArchiveReview>('/reviews/'+preferences.value.id+'/preferences','PUT',{
      priority:priority.value,intervals:intervalField.value.trim().split(/[,，\s]+/).filter(Boolean).map(Number),
    })
    items.value=items.value.map(row=>row.id===item.id?item:row)
    preferences.value=undefined
  } catch(e) { operationError.value=message(e) }
  finally { busy.value=false }
}
function openBatch() {
  operationError.value=''
  batchDue.value=''
  batchPriority.value=''
  batch.value=true
}
async function saveBatch() {
  busy.value=true
  operationError.value=''
  try {
    const changed=await api<ArchiveReview[]>('/reviews/batch','PUT',{ids:checked.value,due:batchDue.value||undefined,priority:batchPriority.value||undefined})
    const changes=new Map(changed.map(item=>[item.id,item]))
    items.value=items.value.map(item=>changes.get(item.id)||item)
    batch.value=false
    checked.value=[]
  } catch(e) { operationError.value=message(e) }
  finally { busy.value=false }
}
async function openHistory(item:Review) {
  try { history.value=await api('/reviews/'+item.id+'/history');detail.value=item }
  catch(e){error.value=message(e)}
}
async function openArchive(item:ArchiveReview) {
  archive.value=item
  archiveNote.value=item.note||''
  archiveData.value=undefined
  archiveError.value=''
  archiveStatus.value=''
  loadingArchive.value=true
  try {
    const trajectory=await api<Trajectory>('/reviews/'+item.id+'/trajectory')
    if(archive.value?.id!==item.id) return
    archiveData.value=trajectory
    archiveNote.value=trajectory.note
  } catch(e) { if(archive.value?.id===item.id) archiveError.value=message(e) }
  finally { if(archive.value?.id===item.id) loadingArchive.value=false }
}
async function saveNote() {
  if(!archive.value)return
  const current=archive.value.id
  busy.value=true
  archiveError.value=''
  archiveStatus.value=''
  try {
    const result=await api<{note:string}>('/reviews/'+current+'/note','PUT',{text:archiveNote.value})
    items.value=items.value.map(row=>row.id===current?{...row,note:result.note}:row)
    if(archive.value?.id===current) {
      archiveNote.value=result.note
      archiveStatus.value='卡壳笔记已保存'
    }
  } catch(e) { if(archive.value?.id===current) archiveError.value=message(e) }
  finally { busy.value=false }
}
async function compare(id:string) {
  try { comparison.value=await api('/reviews/'+id+'/comparison') }
  catch(e) {error.value=message(e)}
}
onMounted(async()=>{
  try { examDate.value=localStorage.getItem(userExamKey)||'' } catch { /* optional browser preference */ }
  await load()
  const id=query.get('compare')
  if(id) await compare(id)
})
</script>

<template>
  <div class="page-title"><div><h1>复习中心</h1><p>从卡住的地方继续，用新的复述看看自己讲清了什么。</p></div></div>
  <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
  <details class="panel weak-points">
    <summary>我的薄弱点<span v-if="weak"> · {{ weak.total }} 项</span></summary>
    <p v-if="weakBusy" role="status" class="muted">正在载入…</p>
    <p v-else-if="weakError" class="error" role="alert">{{ weakError }} <button class="link" @click="loadWeakPoints(weak?.page)">重试</button></p>
    <template v-else-if="weak">
      <p v-if="!weak.total" class="muted">当前班级暂无薄弱点。</p>
      <ul v-else>
        <li v-for="item in weak.items" :key="item.knowledgePointId">
          <a :href="'#recite?record=' + item.lastRecitationId">{{ item.pointText }}</a>
          <span class="muted"> · {{ item.materialTitle }} · {{ ratingName[item.latestResult] }}</span>
        </li>
      </ul>
      <div v-if="weak.total > weak.size" class="actions">
        <button class="secondary" :disabled="weak.page <= 1" @click="loadWeakPoints(weak.page - 1)">上一页</button>
        <button class="secondary" :disabled="weak.page * weak.size >= weak.total" @click="loadWeakPoints(weak.page + 1)">下一页</button>
      </div>
    </template>
  </details>
  <section v-if="!loading && !error" class="review-overview" aria-label="复习进度">
    <div><Clock3 :size="18" /><strong>{{ dueCount }}</strong><span>到期任务<template v-if="urgency.overdue">（逾期 {{ urgency.overdue }}）</template></span></div>
    <div><NotebookPen :size="18" /><strong>{{ pendingCount }}</strong><span>待复习（后续 {{ urgency.upcoming }}）</span></div>
    <div><CalendarCheck :size="18" /><strong>{{ masteredCount }}</strong><span>已巩固（{{ urgency.masteryRate }}%）</span></div>
    <div v-if="urgency.total" class="overview-bar" aria-hidden="true"><i :style="{ width: urgency.masteryRate + '%' }"></i></div>
  </section>
  <section class="panel">
    <div class="section-head"><h2>复习计划</h2></div>
    <div class="segments"><button :class="{chosen:tab==='PENDING'&&!calendarDate}" @click="viewTab('PENDING')">待复习</button><button :class="{chosen:tab==='DUE'&&!calendarDate}" @click="viewTab('DUE')">已到期</button><button :class="{chosen:tab==='MASTERED'&&!calendarDate}" @click="viewTab('MASTERED')">已巩固</button><button :class="{chosen:tab==='EXAM'&&!calendarDate}" @click="viewTab('EXAM')">考前复习</button></div>
    <form v-if="tab==='EXAM'" class="exam-row" @submit.prevent="selectExam"><label>考试日期<input v-model="examDate" type="date" required /></label><button class="secondary">查看考前任务</button></form>
    <ReviewCalendar :items="items" :selected="calendarDate" @select="viewCalendar" />
    <div v-if="continuous || checked.length" class="actions compact">
      <a v-if="continuous" class="primary" :href="continuous">连续复习 <ArrowRight :size="16" /></a>
      <button v-if="checked.length" class="secondary" @click="openBatch">批量管理（{{ checked.length }}）</button>
    </div>
    <div v-if="loading" class="empty">正在载入计划…</div>
    <div v-else-if="!filtered.length" class="empty"><CalendarCheck :size="31" /><h3>{{ tab==='EXAM'&&!examDate?'请选择考试日期':'没有符合当前条件的复习任务' }}</h3><a href="#recite" class="link">前往知识复述 <ArrowRight :size="16" /></a></div>
    <article v-for="item in filtered" :key="item.id" class="review-row">
      <div><div class="tags"><span class="pill" :class="item.dueNow?'amber':'blue'">{{ item.dueNow?'已到期':item.state==='MASTERED'?'已巩固':ratingName[item.rating] }}</span><span v-if="item.priority&&item.priority!=='NORMAL'" class="pill" :class="item.priority==='HIGH'?'amber':''">{{ priorities[item.priority] }}优先级</span><span class="muted">{{ item.title }} · V{{ item.version }}</span></div><h3>{{ item.point }}</h3><small class="muted">复习日期 {{ item.due }}</small><p v-if="item.note" class="muted note-preview">{{ item.note }}</p></div>
      <div class="actions">
        <label class="checkbox"><input type="checkbox" v-model="checked" :value="item.id" :aria-label="'选择 '+item.point" :disabled="checked.length>=50&&!checked.includes(item.id)" />选择</label>
        <button class="link" @click="openHistory(item)">查看历史</button><button class="secondary" @click="openArchive(item)">卡壳档案</button><button class="secondary" @click="compare(item.id)">复述对照</button>
        <button class="secondary" @click="openPreferences(item)">复习设置</button><button class="secondary" @click="editing=item;due=item.due;state=item.state">{{ item.state==='MASTERED'?'重新安排':'调整计划' }}</button>
        <a v-if="item.state==='PENDING'" class="primary" :href="'#recite?review='+item.id">再次复述 <ArrowRight :size="16" /></a>
      </div>
    </article>
  </section>
  <Dialog v-if="preferences" title="复习设置" @close="preferences=undefined">
    <form @submit.prevent="savePreferences">
      <label>优先级<select v-model="priority"><option v-for="(label,key) in priorities" :key="key" :value="key">{{ label }}</option></select></label>
      <label>复习周期（天）<input v-model="intervalField" required placeholder="1, 3, 7" aria-describedby="interval-help" /></label>
      <p id="interval-help" class="muted">用逗号分隔。每轮完成后按周期安排新的日期，当前日期可以单独调整。</p>
      <p v-if="operationError" class="error" role="alert">{{ operationError }}</p>
      <button class="primary" :disabled="busy">保存复习设置</button>
    </form>
  </Dialog>
  <Dialog v-if="batch" title="批量管理" @close="batch=false">
    <form @submit.prevent="saveBatch">
      <p class="muted">将修改选中的 {{ checked.length }} 项，至少选择一种操作。</p>
      <label>统一日期<input v-model="batchDue" type="date" /></label>
      <label>统一优先级<select v-model="batchPriority"><option value="">保留原优先级</option><option v-for="(label,key) in priorities" :key="key" :value="key">{{ label }}</option></select></label>
      <p v-if="operationError" class="error" role="alert">{{ operationError }}</p>
      <button class="primary" :disabled="busy||(!batchDue&&!batchPriority)">保存批量修改</button>
    </form>
  </Dialog>
  <Dialog v-if="editing" title="调整复习计划" @close="editing=undefined">
    <form @submit.prevent="update"><label>复习日期<input v-model="due" type="date" required min="2000-01-01" max="2100-12-31" /></label><label>复习状态<select v-model="state"><option value="PENDING">待复习</option><option value="MASTERED">已巩固</option></select></label><p v-if="error" class="error">{{ error }}</p><button class="primary" :disabled="busy">保存计划</button></form>
  </Dialog>
  <Dialog v-if="detail" :title="detail.point" @close="detail=undefined">
    <div v-if="!history.length" class="empty">暂无历史</div><div v-for="(entry,index) in history" :key="index" class="material-row"><CalendarCheck :size="19" /><div><strong>{{ actionName[entry.action] }}{{ entry.action==='ADJUST'?'':' · '+ratingName[entry.rating] }}</strong><small>{{ dateLabel(entry.created) }} · 计划 {{ entry.due }}</small></div><a v-if="entry.recitationId" :href="'#recite?record='+entry.recitationId" class="link">查看复述</a></div>
  </Dialog>
  <Dialog v-if="archive" title="卡壳档案" @close="archive=undefined">
    <p class="archive-title"><strong>{{ archive.point }}</strong><small class="muted">{{ archive.title }} · V{{ archive.version }}</small></p>
    <p v-if="loadingArchive" class="muted" role="status">正在载入档案…</p>
    <p v-if="archiveError" class="error" role="alert">{{ archiveError }} <button v-if="!archiveData" class="link" @click="openArchive(archive)">重新载入</button></p>
    <template v-if="archiveData">
      <form @submit.prevent="saveNote">
        <label>卡壳笔记<textarea v-model="archiveNote" :disabled="busy" maxlength="400" rows="2" placeholder="上次讲到哪里卡住了？下次想补什么？"></textarea></label>
        <div class="actions compact"><button class="secondary" :disabled="busy">保存笔记</button><small class="muted" role="status">{{ archiveStatus }}</small></div>
      </form>
      <GrowthTimeline :entries="archiveData.entries" :total="archiveData.total" />
      <a class="link" :href="'#plan?review='+archive.id">加入学习计划</a>
    </template>
  </Dialog>
  <Dialog v-if="comparison" title="薄弱点复述对照" @close="comparison=undefined">
    <p class="muted">{{ comparison.task.title }} · {{ comparison.task.point }}</p>
    <section v-if="comparison.diff" class="panel" aria-label="认知进化对比条">
      <h3>认知进化 Diff 仪</h3>
      <p class="muted">表达线索供复述训练参考，知识点掌握情况请结合自评判断。</p>
      <template v-if="comparison.diff.comparable">
        <div class="diff-kpis">
          <span class="pill blue">篇幅变化 {{ diffDeltaChars >= 0 ? '+' + diffDeltaChars : diffDeltaChars }} 字</span>
          <span class="pill cyan">新补全表达维度 {{ gainedSignalsCount }} 项</span>
          <span class="pill">新展开关键词 {{ improvedKeywords.length }} 个</span>
        </div>
        <div class="tags"><span v-for="signal in comparison.diff.structure" :key="signal.kind" class="pill" :class="signal.status==='GAINED'?'cyan':signal.status==='REGRESSED'?'amber':''">{{ structureLabels[signal.kind] }} · {{ evolutionLabels[signal.status] }}</span></div>
        <div v-if="improvedKeywords.length" class="tags"><span v-for="keyword in improvedKeywords" :key="keyword.word" class="pill cyan">{{ keyword.initial==='NOT_FOUND'?'新补全':'新展开' }} · {{ keyword.word }}</span></div>
        <p v-else class="muted">本次暂未识别到新的关键词展开线索。</p>
      </template>
      <p v-else class="muted">首次记录和最近复习均有记录后，即可查看进化对比。</p>
    </section>
    <div class="comparison-grid">
      <article v-for="entry in [{label:'首次记录',record:comparison.initial},{label:'最近一次复习',record:comparison.latest}]" :key="entry.label" class="comparison-card">
        <h3>{{ entry.label }}</h3>
        <template v-if="entry.record">
          <div class="tags"><span class="pill" :class="entry.record.rating==='MASTERED'?'cyan':'amber'">{{ ratingName[entry.record.rating] }}</span><small class="muted">V{{ entry.record.version }} · {{ dateLabel(entry.record.created) }}</small></div>
          <p v-if="entry.label==='最近一次复习'" class="pre"><template v-for="(part,index) in highlightedLatest" :key="index"><mark v-if="part.highlight">{{ part.text }}</mark><span v-else>{{ part.text }}</span></template></p>
          <p v-else class="pre">{{ entry.record.text }}</p>
          <a :href="'#recite?record='+entry.record.id" class="link">打开这次复述 <ArrowRight :size="15" /></a>
        </template>
        <p v-else class="muted">{{ entry.label==='首次记录'?'原记录已删除。':'完成一次关联复习后，这里会显示你的复述。' }}</p>
      </article>
    </div>
    <a v-if="comparison.task.state==='PENDING'" class="primary" :href="'#recite?review='+comparison.task.id">再次复述 <ArrowRight :size="16" /></a>
  </Dialog>
</template>

<style scoped>
.weak-points{margin-bottom:1rem}
.weak-points li{overflow-wrap:anywhere}
.review-overview{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:.7rem;padding:.75rem;background:linear-gradient(125deg,#123346,#184c56);color:#f1fbff;border-radius:15px;margin-bottom:1rem}
.review-overview div{display:grid;grid-template-columns:auto 1fr;justify-items:start;align-items:center;gap:.25rem .5rem;padding:.48rem .62rem;border-radius:10px;background:#ffffff14}
.review-overview .overview-bar{grid-column:1/-1;display:block;padding:0;height:6px;border-radius:999px;background:#ffffff24;overflow:hidden}
.review-overview .overview-bar i{display:block;height:100%;border-radius:inherit;background:linear-gradient(90deg,#6ce8cf,#4bc3f2);transition:width .25s ease}
.diff-kpis{display:flex;flex-wrap:wrap;gap:6px;margin:8px 0}
.review-overview strong{font-size:1.32rem}
.review-overview span{grid-column:1/-1;font-size:.82rem}
.archive-title small{display:block;margin:.15rem 0}
.archive-title~form{margin:.85rem 0}
.note-preview{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden;max-width:28rem}
.exam-row{display:flex;flex-wrap:wrap;gap:.6rem;align-items:end;margin:.5rem 0}
.exam-row label{margin:0;min-width:11rem}
@media(max-width:480px){.review-overview{gap:.4rem;padding:.5rem}.review-overview div{padding:.4rem}.review-overview svg{width:14px}.review-overview strong{font-size:1.12rem}}
</style>
