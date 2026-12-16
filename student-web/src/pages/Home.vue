<script setup lang="ts">
import JoinClass from '../components/JoinClass.vue'
import { computed, onMounted, ref } from 'vue'
import { ArrowRight, BarChart3, CalendarCheck, CalendarDays, ChevronRight, Layers3, Timer, Users } from 'lucide-vue-next'
import { api, createRequestGeneration, message, session } from '../api'
import { listMaterials } from '../materials'
import type { LearningActivity, Material, Recitation, Review, Stats } from '../types'
import LearningTrend from '../components/LearningTrend.vue'
import Dialog from '../components/Dialog.vue'
import { applyPreferences, preferences, type CourseItem, type Preferences, type Plan } from '../workspace'
const loadGeneration = createRequestGeneration()
const stats = ref<Stats>()
const activity=ref<LearningActivity>()
const materials = ref<Material[]>([])
const tasks=ref<Review[]>([])
const draft=ref<Recitation>()
const loading=ref(true)
const error = ref('')
const schedule=ref<Plan>()
const courses=ref<CourseItem[]>([])
type Notice={id:string;title:string;body:string|null;postId:string|null;read:boolean}
const notices=ref<Notice[]>([])
const openTasks=computed(()=>schedule.value?.tasks.filter(task=>!task.done).sort((a,b)=>(a.due||'9999').localeCompare(b.due||'9999'))||[])
const todayTasks=computed(()=>openTasks.value.slice(0,2))
const todayReviews=computed(()=>activity.value?.days.at(-1)?.reviews)
const due=computed(()=>tasks.value.filter(item=>item.dueNow))
const shownDue=computed(()=>due.value.slice(0,2))
const todayFocus=computed(()=>activity.value?.days.at(-1)?.focusMs)
const planCount=computed(()=>(activity.value?.mastered||0)+(activity.value?.pending||0))
const planPercent=computed(()=>planCount.value ? (activity.value?.mastered||0)/planCount.value*100 : 0)
const next=computed(()=>due.value.length
  ? {label:'处理到期复习',href:'#review?tab=DUE'}
  : draft.value ? {label:'继续复述',href:'#recite?record='+draft.value.id}
  : {label:'开始复述',href:'#recite'})
async function load() {
  const generation = loadGeneration.next()
  loading.value=true
  error.value = ''
  const apply = <T>(update: (value: T) => void) => (value: T) => {
    if (loadGeneration.isCurrent(generation)) update(value)
  }
  const results=await Promise.allSettled([
    api<Stats>('/overview').then(value=>stats.value=value),
    listMaterials().then(value=>materials.value=value),
    api<LearningActivity>('/overview/activity').then(value=>activity.value=value),
    api<Review[]>('/reviews').then(value=>tasks.value=value.filter(t=>!t.classId || t.classId===session.classId)),
    api<Recitation[]>('/recitations?classId=' + encodeURIComponent(session.classId)).then(value=>draft.value=value.find(item=>item.state==='DRAFT'||item.state==='ASSESS')),
    api<Plan>('/learning-plan').then(value=>schedule.value=value),
    api<CourseItem[]>('/library/courses').then(value=>courses.value=value),
    session.classId && api<Notice[]>('/notices').then(value=>notices.value=value).catch(()=>{}),
  ])
  if (!loadGeneration.isCurrent(generation)) return
  const labels = ['学习概览', '材料', '学习活动', '复习任务', '复述草稿', '学习计划', '课程', '班级消息']
  const failed = results.flatMap((result, index) => result.status === 'rejected' ? [labels[index]] : [])
  if (failed.length) error.value = `部分内容加载失败：${failed.join('、')}。点击重试可再次读取。`
  loading.value=false
}
async function acknowledge(id:string) {
  try{await api('/notices/'+id+'/read','PUT');notices.value=notices.value.map(item=>item.id===id?{...item,read:true}:item)}
  catch(e){error.value=message(e)}
}
onMounted(load)
// 手机端底部导航只保留四项，学习计划/自习专注/复习中心/学习圈子/学习报告从首页进入；桌面端侧边栏已有全部入口，首页不显示该区块。
const mobileTools = [
  { id:'plan', name:'学习计划', desc:'任务与截止日期', icon:CalendarDays },
  { id:'focus', name:'自习专注', desc:'专注计时与自习记录', icon:Timer },
  { id:'review', name:'复习中心', desc:'到期复习与薄弱点', icon:CalendarCheck },
  { id:'circle', name:'学习圈子', desc:'班级讨论与分享', icon:Users },
  { id:'report', name:'学习报告', desc:'学习趋势与热力图', icon:BarChart3 },
]
const goal=ref(false)
const goalSaving=ref(false)
const goalError=ref('')
const goalFocus=ref(preferences.focusGoal)
const goalReviews=ref(preferences.reviewGoal)
function openGoal() {
  goalError.value=''
  goalFocus.value=preferences.focusGoal
  goalReviews.value=preferences.reviewGoal
  goal.value=true
}
async function saveGoal() {
  goalSaving.value=true
  goalError.value=''
  try {
    const value=await api<Preferences>('/settings','PUT',{...preferences,focusGoal:goalFocus.value,reviewGoal:goalReviews.value})
    applyPreferences(value)
    goal.value=false
  } catch(e) { goalError.value=message(e) }
  finally { goalSaving.value=false }
}
</script>

<template>
  <section v-if="!session.classId" class="panel"><h2>加入班级</h2><JoinClass /></section>
  <div class="page-title home-title"><div><h1>{{ session.user?.name }}，开始学习吧</h1><p>从一次复述开始，把学过的知识留下来。</p></div><div class="date-chip"><CalendarCheck :size="17" /> {{ stats?.today || new Date().toLocaleDateString('zh-CN') }}</div></div>
  <section class="hero home-hero">
    <div class="hero-content">
      <h2>{{ due.length ? '用复述巩固薄弱点' : draft ? '接着上一次复述' : '把所学讲清楚。' }}</h2>
      <p>{{ due.length ? '逐项再讲一遍，并回看前后两次的表达。' : draft ? draft.title+'还有一次未完成的复述。' : '选择一份课程材料，用自己的话讲一遍，再用自评找到需要巩固的知识点。' }}</p>
      <div class="actions"><a :href="next.href" class="primary">{{ next.label }} <ArrowRight :size="18" /></a><a href="#focus" class="hero-secondary">开始自习</a></div>
    </div>
    <a class="hero-progress" href="#report" aria-label="查看学习报告">
      <div class="plan-ring" :style="{'--plan':planPercent+'%'}"><div><strong>{{ activity ? activity.mastered : '—' }}</strong><small>已巩固</small></div></div>
      <div><strong>薄弱点复习</strong><small>{{ activity ? '共 '+planCount+' 项 · '+activity.pending+' 项待复习' : '正在读取学习进度' }}</small></div>
    </a>
  </section>
  <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
  <section class="mobile-tools" aria-label="更多学习功能" @contextmenu.prevent>
    <div class="section-head"><h2>更多学习功能</h2></div>
    <div class="mobile-tool-grid">
      <a v-for="tool in mobileTools" :key="tool.id" :href="'#' + tool.id" class="mobile-tool">
        <span class="motion-icon blue"><component :is="tool.icon" :size="18" /></span>
        <strong>{{ tool.name }}</strong>
      </a>
    </div>
  </section>
  <section class="home-bottom v3-home-agenda home-row home-row-agenda">
    <div class="panel home-fixed-panel todo-panel"><div class="section-head"><h2>今日待办</h2><div class="todo-links"><a href="#plan" class="link">全部计划 <ChevronRight :size="16" /></a><a href="#review" class="link">全部复习 <ChevronRight :size="16" /></a></div></div>
      <div class="home-panel-body">
        <p class="todo-subhead">学习任务 <small>{{ openTasks.length }} 项待完成</small></p>
        <a v-for="task in todayTasks" :key="task.id" :href="'#plan?task='+task.id" class="material-row"><span class="motion-icon blue"><CalendarCheck :size="17" /></span><span><strong>{{ task.title }}</strong><small><b v-if="task.due===schedule?.today" class="pill amber">今天截止</b>{{ task.due }}{{ task.priority==='HIGH'?' · 高优先级':'' }}</small></span><ChevronRight :size="16" /></a>
        <p v-if="!todayTasks.length" class="muted todo-empty">{{ loading?'正在载入…':'目前没有未完成的学习任务。' }}</p>
        <p class="todo-subhead">到期复习 <small>{{ due.length }} 项待复习</small></p>
        <a v-for="task in shownDue" :key="task.id" class="material-row" :href="'#recite?review='+task.id"><span class="motion-icon amber"><CalendarCheck :size="18" /></span><span><strong>{{ task.point }}</strong><small>{{ task.title }}</small></span><ChevronRight :size="16" /></a>
        <p v-if="!shownDue.length" class="muted todo-empty">{{ loading ? '正在载入复习计划…' : error && !stats ? '暂未读取到复习计划。' : '当前没有到期任务。' }}</p>
      </div>
    </div>
    <div class="panel goal-panel home-fixed-panel"><div class="section-head"><h2>每日目标</h2><button class="link" type="button" @click="openGoal">设置目标</button></div>
      <label>确认自习 <span>{{ todayFocus===undefined?'—':(todayFocus/60000).toFixed(1) }} / {{ preferences.focusGoal }} 分钟</span><progress v-if="todayFocus!==undefined" :value="todayFocus/60000" :max="preferences.focusGoal"></progress></label>
      <label>提交复习 <span>{{ todayReviews ?? '—' }} / {{ preferences.reviewGoal }} 项</span><progress v-if="todayReviews!==undefined" :value="todayReviews" :max="preferences.reviewGoal"></progress></label>
      <p class="muted goal-hint">{{ preferences.reminders&&due.length ? '建议先处理 '+due.length+' 项到期复习。' : '' }}</p>
    </div>
  </section>
  <section class="home-bottom home-row home-row-materials">
    <div class="panel home-fixed-panel"><div class="section-head"><h2>最近更新的材料</h2><a class="link" href="#recite">全部材料 <ChevronRight :size="16" /></a></div>
      <div class="home-panel-body">
        <div v-if="loading" class="empty">正在载入材料…</div>
        <div v-else-if="!materials.length" class="empty">添加一份材料后，即可开始复述。</div>
        <a v-for="item in materials.slice(0,4)" :key="item.id" :href="'#recite?material=' + item.id" class="material-row"><span class="motion-icon blue"><Layers3 :size="19" /></span><div><strong>{{ item.title }}</strong><small>{{ item.course || '未分类' }} · V{{ item.version }} · {{ item.points.length }} 个知识点</small></div><ChevronRight :size="17" /></a>
      </div>
    </div>
    <div class="panel home-fixed-panel progress-panel"><div class="section-head"><h2>课程进度</h2><a class="link" href="#library">知识库 <ChevronRight :size="16" /></a></div>
      <div class="home-panel-body">
        <p v-if="!courses.length" class="muted">添加课程和材料后，完成一次自评即可看到进度。</p>
        <div v-for="course in courses.slice(0,4)" :key="course.id" class="distribution"><div class="section-head"><span>{{ course.title }}</span><strong>{{ course.practicedMaterials??0 }} / {{ course.totalMaterials??0 }} 份</strong></div><progress :value="course.practicedMaterials||0" :max="course.totalMaterials||1"></progress></div>
      </div>
    </div>
  </section>
  <LearningTrend v-if="activity" class="home-section" :activity="activity" />
  <section class="home-bottom class-news-row"><div class="panel class-news-panel"><div class="section-head"><h2>班级消息</h2><span v-if="notices.length" class="pill">{{ notices.length }} 条</span></div>
    <div class="class-news-body">
      <p v-if="!notices.length" class="muted">暂无消息。</p>
      <article v-for="item in notices.slice(0,3)" :key="item.id" class="progress-row"><div><strong>{{ item.title }}</strong><p v-if="item.body" class="muted pre">{{ item.body }}</p><a v-if="item.postId" :href="'#circle?post='+item.postId" class="link">查看讨论</a></div><button v-if="!item.read" class="link" @click="acknowledge(item.id)">标为已读</button></article>
    </div>
  </div></section>
  <Dialog v-if="goal" title="设置每日目标" @close="goal=false">
    <form @submit.prevent="saveGoal">
      <div class="field-pair goal-fields">
        <label>确认自习时长（分钟）<input v-model.number="goalFocus" type="number" min="1" max="240" required /></label>
        <label>提交复习次数（项）<input v-model.number="goalReviews" type="number" min="1" max="100" required /></label>
      </div>
      <p class="muted">目标用于首页进度显示，保存后立即刷新。</p>
      <p v-if="goalError" class="error" role="alert">{{ goalError }}</p>
      <button class="primary" :disabled="goalSaving">{{ goalSaving ? '保存中…' : '保存目标' }}</button>
    </form>
  </Dialog>
</template>

<style scoped>
a.hero-progress{color:inherit;text-decoration:none;transition:border-color .16s,transform .16s}
a.hero-progress:hover{border-color:#9be8f0;transform:translateY(-1px)}
.today-task{border-left:3px solid #e19a45;background:#fffaf3}
/* 桌面端：每行卡片左右等高，列表超出时在卡片内部滚动 */
.home-row { align-items: stretch; }
.home-row-agenda { --home-row-h: 326px; }
.home-row-materials { --home-row-h: 330px; }
.home-fixed-panel { height: var(--home-row-h); display: flex; flex-direction: column; }
.home-panel-body { flex: 1; min-height: 0; overflow-y: auto; scrollbar-width: thin; }
.home-panel-body::-webkit-scrollbar { width: 5px; }
.home-panel-body::-webkit-scrollbar-thumb { background: rgba(18, 38, 56, .16); border-radius: 99px; }
.goal-hint { min-height: 22px; margin-top: auto; }
.todo-links { display: flex; align-items: center; gap: 2px; flex: none; }
.todo-links .link { padding: 5px 4px; min-height: 0; font-size: 12.5px; }
.todo-subhead { display: flex; align-items: baseline; gap: 6px; margin: 2px 2px 4px; color: var(--ink); font-size: 12px; font-weight: 700; letter-spacing: .02em; }
.todo-subhead + .material-row { margin-top: 0; }
.home-panel-body > .todo-subhead:not(:first-child) { margin-top: 10px; padding-top: 10px; border-top: 1px dashed var(--line); }
.todo-subhead small { color: var(--muted); font-weight: 500; }
.todo-empty { margin: 0 2px 4px; font-size: 12.5px; }
.class-news-row { display: block; margin-top: 15px; }
.class-news-panel .class-news-body { max-height: 300px; overflow-y: auto; }
.mobile-tools { display: none; }
.goal-fields label { margin: 0 }
@media (max-width: 760px) {
  .mobile-tools { display: block; margin-top: 14px; }
  .mobile-tool-grid { display: grid; grid-template-columns: repeat(5, minmax(0, 1fr)); gap: 6px; }
  .mobile-tool { display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 6px; min-width: 0; padding: 10px 2px; border: 0.5px solid var(--line); border-radius: 14px; background: var(--paper); color: var(--ink); box-shadow: 0 1px 2px rgba(0, 0, 0, 0.03); text-align: center; }
  .mobile-tool strong { display: block; font-size: 11px; font-weight: 650; white-space: nowrap; }
  .mobile-tool .motion-icon { width: 32px; height: 32px; border-radius: 9px; }
  .home-row { align-items: start; }
  .home-fixed-panel { height: auto; display: block; }
  .home-panel-body { overflow: visible; }
  .class-news-panel .class-news-body { max-height: none; overflow: visible; }
  .goal-hint { margin-top: 0; }
}
@media (max-width: 480px) {
  .goal-fields { grid-template-columns: 1fr }
}
</style>
