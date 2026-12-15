<script setup lang="ts">
import JoinClass from '../components/JoinClass.vue'
import { computed, onMounted, ref } from 'vue'
import { ArrowRight, BookOpen, CalendarCheck, ChevronRight, Clock3, Layers3, Timer, Users } from 'lucide-vue-next'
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
const todayTasks=computed(()=>schedule.value?.tasks.filter(task=>!task.done).sort((a,b)=>(a.due||'9999').localeCompare(b.due||'9999')).slice(0,5)||[])
const todayReviews=computed(()=>activity.value?.days.at(-1)?.reviews)
const due=computed(()=>tasks.value.filter(item=>item.dueNow))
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
const actions = [
  { title:'知识复述', detail:'用自己的话讲一遍', icon:BookOpen, link:'#recite', tone:'blue' },
  { title:'自习专注', detail:'安排一段专注时间', icon:Timer, link:'#focus', tone:'cyan' },
  { title:'学习计划', detail:'安排任务与截止日期', icon:CalendarCheck, link:'#plan', tone:'blue' },
  { title:'复习中心', detail:'复练薄弱点，回看两次复述', icon:CalendarCheck, link:'#review', tone:'amber' },
  { title:'知识库', detail:'管理课程与学习材料', icon:Layers3, link:'#library', tone:'violet' },
  { title:'学习圈子', detail:'发布成果，交流方法', icon:Users, link:'#circle', tone:'violet' },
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
      <div><strong>薄弱点复习</strong><small>{{ activity ? '共 '+planCount+' 项 · '+activity.pending+' 项待复习' : '正在读取学习进度' }}</small><small class="report-link">查看学习报告 →</small></div>
    </a>
  </section>
  <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
  <section class="home-bottom v3-home-agenda">
    <div class="panel"><div class="section-head"><h2>近期任务</h2><a href="#plan" class="link">打开学习计划 <ChevronRight :size="16" /></a></div>
      <a v-for="task in todayTasks" :key="task.id" :href="'#plan?task='+task.id" class="material-row"><span class="motion-icon blue"><CalendarCheck :size="17" /></span><span><strong>{{ task.title }}</strong><small><b v-if="task.due===schedule?.today" class="pill amber">今天截止</b>{{ task.due }}{{ task.priority==='HIGH'?' · 高优先级':'' }}</small></span><ChevronRight :size="16" /></a>
      <p v-if="!todayTasks.length" class="muted">{{ loading?'正在载入…':'目前没有未完成的学习任务。' }}</p>
    </div>
    <div class="panel goal-panel"><div class="section-head"><h2>每日目标</h2><button class="link" type="button" @click="openGoal">设置目标</button></div>
      <label>确认自习 <span>{{ todayFocus===undefined?'—':(todayFocus/60000).toFixed(1) }} / {{ preferences.focusGoal }} 分钟</span><progress v-if="todayFocus!==undefined" :value="todayFocus/60000" :max="preferences.focusGoal"></progress></label>
      <label>提交复习 <span>{{ todayReviews ?? '—' }} / {{ preferences.reviewGoal }} 项</span><progress v-if="todayReviews!==undefined" :value="todayReviews" :max="preferences.reviewGoal"></progress></label>
      <p v-if="preferences.reminders&&due.length" class="muted">建议先处理 {{ due.length }} 项到期复习。</p>
    </div>
  </section>
  <section class="home-section"><div class="section-head"><h2>学习工具</h2></div>
    <div class="quick-grid home-tools"><a v-for="action in actions" :key="action.title" :href="action.link" class="quick-card">
      <span class="motion-icon" :class="action.tone"><component :is="action.icon" :size="22" /></span>
      <ChevronRight class="quick-arrow" :size="18" />
      <strong>{{ action.title }}</strong><small>{{ action.detail }}</small>
    </a></div>
  </section>
  <section class="home-bottom">
    <div class="panel"><div class="section-head"><h2>最近更新的材料</h2><a class="link" href="#recite">全部材料 <ChevronRight :size="16" /></a></div>
      <div v-if="loading" class="empty">正在载入材料…</div>
      <div v-else-if="!materials.length" class="empty">添加一份材料后，即可开始复述。</div>
      <a v-for="item in materials.slice(0,4)" :key="item.id" :href="'#recite?material=' + item.id" class="material-row"><span class="motion-icon blue"><Layers3 :size="19" /></span><div><strong>{{ item.title }}</strong><small>{{ item.course || '未分类' }} · V{{ item.version }} · {{ item.points.length }} 个知识点</small></div><ChevronRight :size="17" /></a>
    </div>
    <div class="panel"><div class="section-head"><h2>今日复习</h2><a class="link" href="#review">查看计划 <ChevronRight :size="16" /></a></div>
      <a v-for="task in due.slice(0,3)" :key="task.id" class="material-row" :href="'#recite?review='+task.id"><span class="motion-icon amber"><CalendarCheck :size="18" /></span><span><strong>{{ task.point }}</strong><small>{{ task.title }}</small></span><ChevronRight :size="16" /></a>
      <p v-if="!due.length" class="muted">{{ loading ? '正在载入复习计划…' : error && !stats ? '暂未读取到复习计划。' : '当前没有到期任务。' }}</p>
      <div class="progress-row"><Clock3 :size="18" /><span>今日确认自习</span><strong>{{ todayFocus===undefined ? '—' : (todayFocus/60000).toFixed(1) }} 分钟</strong></div>
      <div class="progress-row"><BookOpen :size="18" /><span>累计完成复述</span><strong>{{ stats?.recitations ?? '—' }} 次</strong></div>
    </div>
  </section>
  <LearningTrend v-if="activity" class="home-section" :activity="activity" />
  <section class="home-bottom"><div class="panel"><div class="section-head"><h2>课程进度</h2><a href="#library" class="link">管理知识库</a></div>
    <p v-if="!courses.length" class="muted">添加课程和材料后，完成一次自评即可看到进度。</p>
    <div v-for="course in courses.slice(0,5)" :key="course.id" class="distribution"><div class="section-head"><span>{{ course.title }}</span><strong>{{ course.practicedMaterials??0 }} / {{ course.totalMaterials??0 }} 份</strong></div><progress :value="course.practicedMaterials||0" :max="course.totalMaterials||1"></progress></div>
  </div><div class="panel"><div class="section-head"><h2>班级消息</h2></div>
    <p v-if="!notices.length" class="muted">暂无消息。</p>
    <article v-for="item in notices.slice(0,5)" :key="item.id" class="progress-row"><div><strong>{{ item.title }}</strong><p v-if="item.body" class="muted pre">{{ item.body }}</p><a v-if="item.postId" :href="'#circle?post='+item.postId" class="link">查看讨论</a></div><button v-if="!item.read" class="link" @click="acknowledge(item.id)">标为已读</button></article>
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
.report-link{color:#8ee8f0!important;font-weight:600}
.today-task{border-left:3px solid #e19a45;background:#fffaf3}
.home-tools{grid-template-columns:repeat(3,minmax(0,1fr))}
@media(max-width:720px){.home-tools{grid-template-columns:repeat(2,minmax(0,1fr))}}
.goal-fields label { margin: 0 }
@media (max-width: 480px) {
  .goal-fields { grid-template-columns: 1fr }
}
</style>
