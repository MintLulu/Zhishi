<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ArrowRight, CalendarCheck, ChevronRight, Clock3, NotebookPen } from 'lucide-vue-next'
import { api, dateLabel, message, session, type Page } from '../api'
import type { Review } from '../types'
import type { Plan } from '../workspace'
import PointRecall from '../components/PointRecall.vue'
import Dialog from '../components/Dialog.vue'
import GrowthTimeline from '../components/GrowthTimeline.vue'
import ReviewCalendar from '../components/ReviewCalendar.vue'
import type { Trajectory } from '../learning/types'
import { calendarDateIso, classifyReviewUrgency } from '../../../packages/web-api/analytics'
const props=defineProps<{route:string}>()
const query=new URLSearchParams(props.route.split('?')[1])
type Priority='LOW'|'NORMAL'|'HIGH'
type ArchiveReview = Review & {classId?:string;note?:string;priority?:Priority;intervals?:number[]}
type WeakPoint = { version:number; pointIndex:number; reviewId?:string; knowledgePointId:string; pointText:string; materialTitle:string; latestResult:string; lastRecitationId:string }
const items = ref<ArchiveReview[]>([])
const plan=ref<Plan>()
type RecallTarget=Pick<Review,'id'|'version'|'title'|'pointIndex'>
const recalling=ref<RecallTarget>()
const recallNotice=ref('')
async function recalled(due:string) {
  recalling.value=undefined
  recallNotice.value='已保存本次练习，下次复习日期为 '+due
  await load()
}
const weak = ref<Page<WeakPoint>>()
const weakError = ref('')
const weakBusy = ref(false)
async function loadWeakPoints(page = 1) {
  weakBusy.value = true
  weakError.value = ''
  try {
    weak.value = await api<Page<WeakPoint>>('/weak-points?' + new URLSearchParams({ ...(session.classId ? {classId:session.classId} : {}), page: String(page), size: '20' }))
  } catch (cause) { weakError.value = message(cause) }
  finally { weakBusy.value = false }
}
onMounted(() => void loadWeakPoints())
const tab = ref(query.get('tab')==='DUE'?'DUE':'PENDING')
const error = ref('')
const loading = ref(true)
const busy = ref(false)
const editing = ref<ArchiveReview>()
const editError = ref('')
const due = ref('')
const state = ref('')
const detail = ref<Review>()
const history = ref<{created:string;action:string;rating:string;due:string;recitationId?:string}[]>([])
type Evolution = {comparable:boolean;structure:{kind:string;status:string}[];
  keywords:{word:string;initial:string;status:string}[]}
type Snapshot = {id:string;text:string;rating:string;version:number;created:string;
  mode:'CHALLENGE'|'HINT';flow?:'F3_V02'|null;supplementBody?:string|null}
type Comparison = {task:Review;previous:Snapshot|null;current:Snapshot|null;challengeDiff:Evolution}
const comparison=ref<Comparison>()
const structureLabels:Record<string,string>={DEFINITION:'概念定义',REASON:'运作或原因',EXAMPLE:'具体举例'}
const evolutionLabels:Record<string,string>={GAINED:'本次新增',KEPT:'两次都有',REGRESSED:'本次未出现',MISSING:'两次均未识别'}
const improvedKeywords=computed(()=>comparison.value?.challengeDiff.keywords.filter(item=>item.status==='IMPROVED')||[])
function isTwoStage(record:Snapshot) { return record.flow==='F3_V02' && record.mode==='CHALLENGE' }
let comparisonRequest=0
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
const planToday = computed(() => plan.value?.today || calendarDateIso())
const planTasks = computed(() => plan.value?.tasks || [])
const planTaskRows = computed(() => planTasks.value.filter((task): task is typeof task & {due:string} => !task.done && !!task.due && task.due <= planToday.value).slice(0, 5))
const showMastered=ref(false)
const filtered = computed(()=>{
  const match=items.value.filter(item=>{
    if(calendarDate.value) return item.state==='PENDING' && item.due===calendarDate.value
    if(tab.value==='EXAM') return item.state==='PENDING' && !!examDate.value && item.due<=examDate.value
    if(tab.value==='MASTERED') return item.state==='MASTERED' || item.rating==='MASTERED'
    if(tab.value==='DUE') return item.dueNow
    return item.state===tab.value
  })
  return tab.value==='EXAM' ? match.sort((a,b)=>ranks[a.priority||'NORMAL']-ranks[b.priority||'NORMAL'] || a.due.localeCompare(b.due)) : match
})
const masteredFolded = computed(()=>items.value.filter(item=>item.state==='PENDING' && item.rating==='MASTERED').length)
const visible = computed(()=>{
  if((tab.value==='PENDING'||tab.value==='DUE') && !calendarDate.value && !showMastered.value)
    return filtered.value.filter(item=>item.rating!=='MASTERED')
  return filtered.value
})
type ReviewGroup={key:string;title:string;items:ArchiveReview[]}
const groups = computed<ReviewGroup[]>(()=>{
  const map=new Map<string,ReviewGroup>()
  for(const item of visible.value){
    const key=item.materialId||item.title
    const group=map.get(key)||{key,title:item.title,items:[]}
    group.items.push(item)
    map.set(key,group)
  }
  return [...map.values()].sort((a,b)=>a.title.localeCompare(b.title,'zh-CN'))
})
const expandedGroups=ref(new Set<string>())
watch(groups,rows=>{
  if(rows.length===1) expandedGroups.value=new Set([rows[0].key])
},{immediate:true})
function toggleGroup(key:string,event:Event) {
  const open=(event.target as HTMLDetailsElement).open
  const next=new Set(expandedGroups.value)
  if(open) next.add(key); else next.delete(key)
  expandedGroups.value=next
}
const continuous = computed(()=>{
  const ids=visible.value.filter(item=>item.available!==false&&item.state==='PENDING'&&(!checked.value.length||checked.value.includes(item.id))).map(item=>item.id).slice(0,50)
  return ids[0]?'#recite?'+new URLSearchParams({review:ids[0],queue:ids.slice(1).join(',')}):''
})
const dueCount = computed(()=>items.value.filter(item=>item.dueNow).length)
const pendingCount = computed(()=>items.value.filter(item=>item.state==='PENDING').length)
const masteredCount = computed(()=>items.value.filter(item=>item.state==='MASTERED').length)
const todayIso = calendarDateIso()
const maxDue = computed(()=>shiftIso(todayIso,15))
const recommendedDue = computed(()=>{
  const item=editing.value
  if(!item) return todayIso
  const days=item.intervals?.length?item.intervals:[1,3,7]
  const stage=Math.min(Math.max(0,item.stage??0),days.length-1)
  const delay=item.rating==='MASTERED'?Math.max(3,days[stage]):item.rating==='UNSURE'?2:1
  const base=item.due>todayIso?item.due:todayIso
  const next=shiftIso(base,delay)
  return next>maxDue.value?maxDue.value:next
})
function shiftIso(iso:string,days:number) {
  const [year,month,day]=iso.split('-').map(Number)
  const value=new Date(year,month-1,day)
  value.setDate(value.getDate()+days)
  const pad=(n:number)=>String(n).padStart(2,'0')
  return value.getFullYear()+'-'+pad(value.getMonth()+1)+'-'+pad(value.getDate())
}
function openAdjust(item:ArchiveReview) {
  editError.value=''
  editing.value=item
  due.value=recommendedDue.value
  state.value=item.state
}
function runMenu(event:Event, action:()=>void) {
  const details=(event.currentTarget as HTMLElement|null)?.closest('details')
  if(details) details.open=false
  action()
}
const emptyTitle=computed(()=>{
  if(tab.value==='EXAM'&&!examDate.value) return '请选择考试日期'
  if(!filtered.value.length) return '没有符合当前条件的复习任务'
  return '当前没有需要复习的遗漏或存疑知识点'
})
const urgency = computed(()=>classifyReviewUrgency(items.value, todayIso))
const actionName:Record<string,string> = { ADJUST:'调整计划',ASSESS:'复述自评',PRACTICE:'再次复述',RECALL:'单点复习' }
const ratingName:Record<string,string> = { UNSURE:'存疑',MISSED:'遗漏',MASTERED:'掌握' }
function viewTab(value:string) { tab.value=value;calendarDate.value='';checked.value=[];showMastered.value=false }
function viewCalendar(value:string) { calendarDate.value=value;checked.value=[] }
function selectExam() {
  try { localStorage.setItem(userExamKey,examDate.value) } catch { /* current exam filter remains usable */ }
  viewTab('EXAM')
}
async function load() {
  error.value='';loading.value=true
  try {
    const reviews=await api<ArchiveReview[]>('/reviews')
    items.value=reviews.filter(item=>!item.classId || item.classId===session.classId)
    plan.value=await api<Plan>('/learning-plan').catch(()=>undefined)
  }
  catch(e){error.value=message(e)}
  finally {loading.value=false}
}
async function update() {
  if(!editing.value)return
  editError.value=''
  if(!due.value) { editError.value='请选择复习日期。'; return }
  if(due.value<todayIso) { editError.value='复习日期不能早于今天，请重新选择。'; return }
  if(due.value>maxDue.value) { editError.value='复习日期最晚为今天起 15 天，请选择更近的日期。'; return }
  busy.value=true; error.value=''
  try {
    const item=await api<ArchiveReview>('/reviews/'+editing.value.id,'PUT',{
      due:due.value,state:state.value,previousDue:editing.value.due,previousState:editing.value.state,
    })
    items.value=items.value.map(row=>row.id===item.id?item:row)
    editing.value=undefined
  } catch(e) { editError.value=message(e) }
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
async function compare(id:string, recordId?:string) {
  const request=++comparisonRequest
  const parameters=new URLSearchParams({firstRounds:'true'})
  if (recordId) parameters.set('recitationId',recordId)
  try {
    const result=await api<Comparison>('/reviews/'+id+'/comparison?'+parameters)
    if (request===comparisonRequest) comparison.value=result
  } catch(e) { if (request===comparisonRequest) error.value=message(e) }
}
onMounted(async()=>{
  try { examDate.value=localStorage.getItem(userExamKey)||'' } catch { /* optional browser preference */ }
  await load()
  const id=query.get('compare')
  if(id) await compare(id,query.get('record') || undefined)
})
function closeMenus(event:MouseEvent) {
  const target=event.target as HTMLElement|null
  document.querySelectorAll<HTMLDetailsElement>('details.row-more[open]').forEach(item=>{
    if(!target || !item.contains(target)) item.open=false
  })
}
onMounted(()=>document.addEventListener('click',closeMenus))
onBeforeUnmount(()=>document.removeEventListener('click',closeMenus))
</script>

<template>
  <div class="page-title"><div><h1>复习中心</h1><p>从卡住的地方继续，用新的复述看看自己讲清了什么。</p></div></div>
  <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
  <p v-if="recallNotice" role="status">{{ recallNotice }}</p>
  <PointRecall v-if="recalling" :key="recalling.id" v-bind="recalling" @close="recalling=undefined" @completed="recalled" />
  <details class="panel weak-points">
    <summary>我的薄弱点<span v-if="weak"> · {{ weak.total }} 项</span></summary>
    <p v-if="weakBusy" role="status" class="muted">正在载入…</p>
    <p v-else-if="weakError" class="error" role="alert">{{ weakError }} <button class="link" @click="loadWeakPoints(weak?.page)">重试</button></p>
    <template v-else-if="weak">
      <p v-if="!weak.total" class="muted">当前班级暂无薄弱点。</p>
      <ul v-else>
        <li v-for="item in weak.items" :key="item.knowledgePointId">
          <a :href="'#recite?record=' + item.lastRecitationId">{{ item.pointText }}</a>
          <span class="muted"> · {{ item.materialTitle }} · V{{ item.version }} · {{ ratingName[item.latestResult] }}</span>
          <button v-if="item.reviewId" type="button" class="link" @click="recalling={id:item.reviewId,title:item.materialTitle,version:item.version,pointIndex:item.pointIndex}">只练这一点</button>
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
  <section v-if="plan" class="panel plan-due" aria-label="学习计划到期">
    <div class="section-head"><h2>学习计划到期</h2><a href="#plan" class="link">打开学习计划 <ArrowRight :size="16" /></a></div>
    <a v-for="task in planTaskRows" :key="task.id" class="material-row" :href="'#plan?task='+task.id">
      <span class="motion-icon" :class="task.due<planToday?'amber':'blue'"><CalendarCheck :size="17" /></span>
      <span><strong>{{ task.title }}</strong><small>{{ task.due<planToday?'已逾期':'今天截止' }} · {{ task.due }}{{ task.priority==='HIGH'?' · 高优先级':'' }}</small></span>
      <ChevronRight :size="16" />
    </a>
    <p v-if="!planTasks.length" class="muted">目前没有到期或逾期的学习计划。</p>
  </section>
  <section class="panel">
    <div class="section-head plan-head"><h2>复习计划</h2><button v-if="masteredFolded && (tab==='PENDING'||tab==='DUE') && !calendarDate" type="button" class="secondary mastered-toggle" :aria-pressed="showMastered" @click="showMastered=!showMastered">{{ showMastered ? '隐藏已掌握' : '显示已掌握（'+masteredFolded+'）' }}</button></div>
    <div class="segments"><button :class="{chosen:tab==='PENDING'&&!calendarDate}" @click="viewTab('PENDING')">待复习</button><button :class="{chosen:tab==='DUE'&&!calendarDate}" @click="viewTab('DUE')">已到期</button><button :class="{chosen:tab==='MASTERED'&&!calendarDate}" @click="viewTab('MASTERED')">已巩固</button><button :class="{chosen:tab==='EXAM'&&!calendarDate}" @click="viewTab('EXAM')">考前复习</button></div>
    <form v-if="tab==='EXAM'" class="exam-row" @submit.prevent="selectExam"><label>考试日期<input v-model="examDate" type="date" required /></label><button class="secondary">查看考前任务</button></form>
    <ReviewCalendar :items="items" :selected="calendarDate" @select="viewCalendar" />
    <div v-if="continuous || checked.length" class="actions compact">
      <a v-if="continuous" class="primary" :href="continuous">连续复习 <ArrowRight :size="16" /></a>
      <button v-if="checked.length" class="secondary" @click="openBatch">批量管理（{{ checked.length }}）</button>
    </div>
    <div v-if="loading" class="empty">正在载入计划…</div>
    <div v-else-if="!visible.length" class="empty"><CalendarCheck :size="31" /><h3>{{ emptyTitle }}</h3><p v-if="filtered.length && !showMastered" class="muted">当前折叠了 {{ filtered.length }} 项已掌握的知识点，可在右上角展开。</p><a href="#recite" class="link">前往知识复述 <ArrowRight :size="16" /></a></div>
    <details v-for="group in groups" :key="group.key" class="review-group" :open="expandedGroups.has(group.key)" @toggle="toggleGroup(group.key,$event)">
      <summary><span class="group-title">{{ group.title }}</span><span class="pill blue">{{ group.items.length }} 项</span></summary>
      <article v-for="item in group.items" :key="item.id" class="review-row">
        <div><div class="tags"><span class="pill" :class="item.dueNow?'amber':'blue'">{{ item.dueNow?'已到期':item.state==='MASTERED'?'已巩固':ratingName[item.rating] }}</span><span v-if="item.priority&&item.priority!=='NORMAL'" class="pill" :class="item.priority==='HIGH'?'amber':''">{{ priorities[item.priority] }}优先级</span><span class="muted">V{{ item.version }}</span></div><h3>{{ item.point }}</h3><small class="muted">复习日期 {{ item.due }}</small><p v-if="item.note" class="muted note-preview">{{ item.note }}</p></div>
        <div class="actions">
          <label class="checkbox"><input type="checkbox" v-model="checked" :value="item.id" :aria-label="'选择 '+item.point" :disabled="checked.length>=50&&!checked.includes(item.id)" />选择</label>
          <details class="row-more">
            <summary class="secondary more-trigger" :aria-label="'更多操作 '+item.point">更多</summary>
            <div class="more-menu">
              <button type="button" @click="runMenu($event,()=>openHistory(item))">查看历史</button>
              <button v-if="item.available!==false" type="button" @click="runMenu($event,()=>openArchive(item))">卡壳档案</button>
              <button type="button" @click="runMenu($event,()=>compare(item.id))">复述对照</button>
              <button v-if="item.available!==false" type="button" @click="runMenu($event,()=>openPreferences(item))">复习设置</button>
              <button type="button" @click="runMenu($event,()=>openAdjust(item))">{{ item.state==='MASTERED'?'重新安排':'调整计划' }}</button>
              <button v-if="item.available!==false&&item.point" type="button" @click="runMenu($event,()=>recalling=item)">只练这一点</button>
            </div>
          </details>
          <span v-if="item.available===false" class="muted">材料不可用 · 仅可回看</span>
          <a v-else-if="item.state==='PENDING'" class="primary" :href="'#recite?review='+item.id">再次复述 <ArrowRight :size="16" /></a>
        </div>
      </article>
    </details>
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
    <form novalidate @submit.prevent="update">
      <label>复习日期<input v-model="due" type="date" :min="todayIso" :max="maxDue" required aria-describedby="due-hint" /></label>
      <p id="due-hint" class="muted">系统推荐：根据你的掌握情况，建议在 {{ recommendedDue }} 复习。可调整为今天起 15 天内的日期。</p>
      <label>复习状态<select v-model="state"><option value="PENDING">待复习</option><option value="MASTERED">已巩固</option></select></label>
      <p v-if="editError" class="error" role="alert">{{ editError }}</p>
      <button class="primary" :disabled="busy">保存计划</button>
    </form>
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
    <section v-if="comparison.challengeDiff.comparable" class="panel">
      <h3>独立首轮对照</h3>
      <p class="muted">只根据两次看词前的原文识别表达线索。知识点掌握情况请结合自评判断。</p>
      <div class="tags"><span v-for="signal in comparison.challengeDiff.structure" :key="signal.kind" class="pill" :class="signal.status==='GAINED'?'cyan':signal.status==='REGRESSED'?'amber':''">{{ structureLabels[signal.kind] }} · {{ evolutionLabels[signal.status] }}</span></div>
      <div v-if="improvedKeywords.length" class="tags"><span v-for="keyword in improvedKeywords" :key="keyword.word" class="pill cyan">{{ keyword.initial==='NOT_FOUND'?'本次提到':'本次展开' }} · {{ keyword.word }}</span></div>
    </section>
    <p v-else class="muted">{{ comparison.previous && comparison.current
      ? '两次记录的挑战条件不同，或有一次没有独立首轮。以下仅供回看。'
      : '尚未有两次可对照的关联复述。已有记录仅供回看。' }}</p>
    <div class="comparison-grid">
      <article v-for="entry in [{label:'前次记录',record:comparison.previous},{label:'本次记录',record:comparison.current}]" :key="entry.label" class="comparison-card">
        <h3>{{ entry.label }}</h3>
        <template v-if="entry.record">
          <div class="tags"><span class="pill" :class="entry.record.rating==='MASTERED'?'cyan':'amber'">当次自评 · {{ ratingName[entry.record.rating] }}</span><small class="muted">V{{ entry.record.version }} · {{ dateLabel(entry.record.created) }}</small></div>
          <template v-if="isTwoStage(entry.record)">
            <h4>独立首轮</h4><p class="pre">{{ entry.record.text || '未填写独立首轮' }}</p>
            <h4>看词后补充</h4><p class="pre">{{ entry.record.supplementBody || '未补充' }}</p>
          </template>
          <template v-else>
            <h4>{{ entry.record.mode==='HINT' ? '提示复述' : '历史复述' }}</h4>
            <p class="pre">{{ entry.record.text }}</p>
          </template>
          <a :href="'#recite?record='+entry.record.id" class="link">打开这次复述 <ArrowRight :size="15" /></a>
        </template>
        <p v-else class="muted">暂无可回看的记录。</p>
      </article>
    </div>
    <a v-if="comparison.task.state==='PENDING'" class="primary" :href="'#recite?review='+comparison.task.id">再次复述 <ArrowRight :size="16" /></a>
  </Dialog>
</template>

<style scoped>
.weak-points{margin-bottom:1rem}
.plan-due{margin-bottom:1rem}
.plan-due .material-row{margin-top:.35rem}
.weak-points li{overflow-wrap:anywhere}
.review-overview{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:.7rem;padding:.75rem;background:var(--paper);border:1px solid var(--line);border-radius:15px;margin-bottom:1rem;box-shadow:var(--card-shadow);color:var(--ink)}
.review-overview div{display:grid;grid-template-columns:auto 1fr;justify-items:start;align-items:center;gap:.25rem .5rem;padding:.55rem .65rem;border-radius:10px;background:var(--soft)}
.review-overview svg{color:var(--accent)}
.review-overview .overview-bar{grid-column:1/-1;display:block;padding:0;height:6px;border-radius:999px;background:var(--line);overflow:hidden}
.review-overview .overview-bar i{display:block;height:100%;border-radius:inherit;background:linear-gradient(90deg,var(--accent),#4bc3f2);transition:width .25s ease}
.review-overview strong{font-size:1.6rem;font-weight:760;letter-spacing:-.035em;color:var(--primary)}
.review-overview span{grid-column:1/-1;font-size:.82rem;color:var(--muted)}
.mastered-toggle{margin-left:auto;min-height:34px;padding:7px 11px;font-size:12px}
.review-group{margin:.6rem 0;padding:0;border:1px solid var(--line);border-radius:12px;background:var(--paper);overflow:hidden}
.review-group>summary{display:flex;flex-wrap:wrap;align-items:center;gap:.5rem;padding:.75rem .85rem;font-weight:650;background:var(--soft);overflow-wrap:anywhere}
.review-group[open]>summary{border-bottom:1px solid var(--line)}
.review-group .review-row{padding:.8rem .85rem;margin:0}
.review-group .review-row:last-child{border-bottom:0}
.group-title{min-width:0}
.row-more{position:relative;margin:0}
.row-more>summary{list-style:none;min-height:38px;padding:8px 12px;font-size:12px}
.row-more>summary::-webkit-details-marker{display:none}
.more-menu{position:absolute;right:0;top:calc(100% + 5px);z-index:30;display:grid;gap:2px;min-width:9.5rem;padding:.35rem;border:1px solid var(--line);border-radius:12px;background:var(--paper);box-shadow:0 12px 32px rgba(15,32,48,.18)}
.more-menu button{display:flex;align-items:center;width:100%;min-height:38px;padding:.5rem .65rem;border:0;border-radius:8px;background:transparent;color:var(--ink);font-size:13px;text-align:left}
.more-menu button:hover{background:var(--soft);color:var(--primary)}
.archive-title small{display:block;margin:.15rem 0}
.archive-title~form{margin:.85rem 0}
.note-preview{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden;max-width:28rem}
.exam-row{display:flex;flex-wrap:wrap;gap:.6rem;align-items:end;margin:.5rem 0}
.exam-row label{margin:0;min-width:11rem}
@media(max-width:480px){
  .review-overview{gap:.4rem;padding:.5rem}
  .review-overview div{padding:.42rem .38rem;gap:.15rem .35rem}
  .review-overview svg{width:14px}
  .review-overview strong{font-size:1.18rem}
  .review-overview span{font-size:.72rem;line-height:1.35}
  .mastered-toggle{width:100%;margin-left:0}
  .plan-head{flex-wrap:wrap;gap:.5rem}
  .plan-head h2{flex:1 1 auto}
  .row-more{width:100%}
  .row-more>summary{width:100%}
  .more-menu{position:static;min-width:0;margin-top:.35rem;box-shadow:none;background:var(--soft)}
  .review-group .review-row .actions{gap:8px}
}
</style>
