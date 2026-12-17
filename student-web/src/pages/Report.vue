<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Activity, AlertCircle, ArrowRight, Award, BookOpen, CalendarCheck, Clock3, Flame, ListChecks } from 'lucide-vue-next'
import { dateLabel, api, message, session, type Page } from '../api'
import type { LearningActivity, Review } from '../types'
import type { Plan } from '../workspace'
import { preferences } from '../workspace'
import { computeStreaks, summarizeMaterialMastery } from '../../../packages/web-api/analytics'
import LearningTrend from '../components/LearningTrend.vue'

type WeakPoint = { knowledgePointId: string; pointText: string; materialTitle: string; latestResult: string; lastRecitationId: string }

const historyRows=ref<{id:string;kind:'recitation'|'study'|'review'|'post';label:string;happened:string}[]>([])
const historyPage=ref(0)
const historyBusy=ref(false)
const historyError=ref('')
const labels={recitation:'复述',study:'自习',review:'复习',post:'本班分享'}
const results:Record<string,string>={HINT:'提示模式',CHALLENGE:'挑战模式',MASTERED:'掌握',UNSURE:'存疑',MISSED:'遗漏'}
async function historyPageLoad(page:number) {
  historyBusy.value=true
  historyError.value=''
  try {
    historyRows.value=await api('/settings/history?page='+page)
    historyPage.value=page
  } catch(e){historyError.value=message(e)}
  finally{historyBusy.value=false}
}
const series = ref<LearningActivity>()
const quarter = ref<LearningActivity>()
const plan = ref<Plan>()
const courses = ref<{ course: string; count: number }[]>([])
const reviews = ref<Review[]>([])
const weakPoints = ref<WeakPoint[]>([])
const period = ref(7)
const error = ref('')
const loading = ref(true)
let generation = 0

async function load() {
  const token = ++generation
  loading.value = true
  error.value = ''
  try {
    const [trend, heat, planData, distribution] = await Promise.all([
      api<LearningActivity>('/overview/activity?period=' + period.value),
      quarter.value ? Promise.resolve(quarter.value) : api<LearningActivity>('/overview/activity?period=90'),
      api<Plan>('/learning-plan'),
      api<{ course: string; count: number }[]>('/overview/courses'),
    ])
    if (token !== generation) return
    series.value = trend
    quarter.value = heat
    plan.value = planData
    courses.value = distribution

    const [reviewRes, weakRes] = await Promise.allSettled([
      api<Review[]>('/reviews'),
      api<Page<WeakPoint>>('/weak-points?' + new URLSearchParams({ ...(session.classId ? {classId:session.classId} : {}), page: '1', size: '8' })),
    ])
    if (token !== generation) return
    if (reviewRes.status === 'fulfilled') reviews.value = reviewRes.value
    if (weakRes.status === 'fulfilled') weakPoints.value = weakRes.value.items
  } catch (e) {
    if (token === generation) error.value = message(e)
  } finally {
    if (token === generation) loading.value = false
  }
}

onMounted(load)

const total = (metric: 'focusMs' | 'recitations' | 'reviews') => series.value?.days.reduce((sum, day) => sum + day[metric], 0) ?? 0
const tasked = computed(() => plan.value?.tasks.length || 0)
const completed = computed(() => plan.value?.tasks.filter(task => task.done).length || 0)
const courseTotal = computed(() => courses.value.reduce((sum, course) => sum + course.count, 0))
const heat = computed(() => quarter.value?.days.map(day => ({ ...day, size: day.recitations + day.reviews + Math.floor(day.focusMs / 300000) + (day.focusMs > 0 ? 1 : 0) })) || [])
const streaks = computed(() => computeStreaks(quarter.value?.days || []))
const materialMastery = computed(() => summarizeMaterialMastery(reviews.value))
const overallMastered = computed(() => reviews.value.filter(item => item.rating === 'MASTERED').length)
const overallRate = computed(() => reviews.value.length ? Math.round((overallMastered.value / reviews.value.length) * 100) : 0)
const activityDay = ref('')
const activeHeat = computed(() => heat.value.find(day => day.day === activityDay.value))
const completedFocus = computed(() => series.value?.days.filter(day => day.focusMs >= preferences.focusGoal * 60000).length || 0)
const completedReview = computed(() => series.value?.days.filter(day => day.reviews >= preferences.reviewGoal).length || 0)
const ratingNames: Record<string, string> = { MISSED: '遗漏', UNSURE: '存疑', MASTERED: '掌握' }
</script>

<template>
  <div class="page-title">
    <div><h1>学习报告</h1><p>查看确认学习时间、连续打卡、知识点掌握度与顽固薄弱项。</p></div>
    <label class="inline-field">统计周期<select v-model.number="period" aria-label="统计周期" @change="load"><option :value="7">最近 7 天</option><option :value="30">最近 30 天</option></select></label>
  </div>
  <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
  <p v-if="loading && !series" class="panel empty">正在统计学习记录…</p>
  <template v-if="series">
    <section class="panel history-panel">
      <div class="section-head"><h2>学习历史</h2><button class="link" :disabled="historyBusy" @click="historyPageLoad(1)">{{historyBusy?'正在加载…':historyPage?'刷新':'查看记录'}}</button></div>
      <p v-if="historyError" class="error">{{historyError}}</p>
      <p v-if="historyPage && !historyRows.length" class="muted">还没有学习记录</p>
      <a v-for="row in historyRows.slice(0,20)" :key="row.kind+row.id" class="progress-row"
         :href="({recitation:'#recite?record='+row.id,study:'#focus?record='+row.id,review:'#review',post:'#circle?post='+row.id})[row.kind]">
        <span>{{labels[row.kind]}} · {{results[row.label]||row.label}}</span><small>{{dateLabel(row.happened)}}</small>
      </a>
      <button v-if="historyPage>1" class="link" :disabled="historyBusy" @click="historyPageLoad(historyPage-1)">上一页</button>
      <button v-if="historyRows.length>20" class="link" :disabled="historyBusy" @click="historyPageLoad(historyPage+1)">下一页</button>
    </section>
    <div class="quick-grid metric-grid">
      <div class="quick-card"><Clock3 :size="20" /><strong>{{ Math.floor(total('focusMs') / 60000) }}</strong><small>确认自习分钟</small></div>
      <div class="quick-card"><BookOpen :size="20" /><strong>{{ total('recitations') }}</strong><small>完成复述</small></div>
      <div class="quick-card"><CalendarCheck :size="20" /><strong>{{ total('reviews') }}</strong><small>提交复习</small></div>
      <div class="quick-card"><ListChecks :size="20" /><strong>{{ completed }} / {{ tasked }}</strong><small>当前计划已完成</small></div>
    </div>

    <div class="insight-banner">
      <section class="panel streak-card">
        <div class="section-head"><h2><Flame :size="18" /> 连续学习轨迹</h2><span class="pill cyan">近 90 天活跃 {{ streaks.activeDays }} 天</span></div>
        <div class="streak-metrics">
          <div><strong>{{ streaks.current }}</strong><small>当前连续天数</small></div>
          <div><strong>{{ streaks.longest }}</strong><small>历史最长连击</small></div>
          <div><strong>{{ overallRate }}%</strong><small>最近评估掌握率</small></div>
        </div>
      </section>
      <section class="panel mastery-ring-card">
        <div class="mastery-ring" :style="{ '--rate': overallRate + '%' }">
          <div><strong>{{ overallRate }}%</strong><small>已掌握</small></div>
        </div>
        <div class="mastery-copy">
          <h3>知识点掌握健康度</h3>
          <p class="muted">已跟踪 {{ reviews.length }} 个复习知识点，其中 {{ overallMastered }} 个已掌握，{{ reviews.length - overallMastered }} 个待继续强化。</p>
          <a href="#review" class="link">前往复习中心 <ArrowRight :size="15" /></a>
        </div>
      </section>
    </div>

    <section class="panel heat-panel">
      <div class="section-head"><h2><Activity :size="18" /> 90 天学习热力图</h2><span class="muted">颜色越深，记录越多</span></div>
      <div class="heat-grid" aria-label="最近 90 天活动"><button v-for="day in heat" :key="day.day" :data-level="Math.min(4, day.size)" :aria-label="day.day + ' 学习活动'" :aria-pressed="activityDay === day.day" @click="activityDay = day.day"></button></div>
      <p class="muted" aria-live="polite">{{ activeHeat ? activeHeat.day + ' · 复述 ' + activeHeat.recitations + ' 次 · 复习 ' + activeHeat.reviews + ' 次 · 确认 ' + Math.round(activeHeat.focusMs / 1000) + ' 秒' : '选择一天查看数据。' }}</p>
    </section>

    <LearningTrend class="home-section" :activity="series" />

    <div class="home-bottom">
      <section class="panel">
        <div class="section-head"><h2><Award :size="18" /> 材料掌握率排行</h2><a href="#review" class="link">全部复习</a></div>
        <p v-if="!materialMastery.length" class="muted">完成复述自评后，这里会按材料汇总掌握率与到期项。</p>
        <div v-for="row in materialMastery.slice(0, 6)" :key="row.materialId" class="mastery-row">
          <div class="section-head">
            <a :href="'#recite?material=' + row.materialId" class="row-title">{{ row.title }}</a>
            <span class="pill" :class="row.rate >= 80 ? 'cyan' : row.rate >= 50 ? 'blue' : 'amber'">{{ row.rate }}%</span>
          </div>
          <div class="mastery-bar" aria-hidden="true"><i :style="{ width: row.rate + '%' }"></i></div>
          <small class="muted">已掌握 {{ row.mastered }} / {{ row.total }}<template v-if="row.dueNow"> · 到期 {{ row.dueNow }} 项</template></small>
        </div>
      </section>

      <section class="panel">
        <div class="section-head"><h2><AlertCircle :size="18" /> 顽固薄弱知识点</h2><a href="#review?tab=DUE" class="link">去集中攻坚</a></div>
        <p v-if="!weakPoints.length" class="muted">太棒了，当前班级暂无待攻克的薄弱知识点。</p>
        <div v-for="item in weakPoints" :key="item.knowledgePointId" class="weak-row">
          <div class="weak-info">
            <strong>{{ item.pointText }}</strong>
            <small class="muted">{{ item.materialTitle }} · 最新自评：{{ ratingNames[item.latestResult] || item.latestResult }}</small>
          </div>
          <a :href="'#recite?record=' + item.lastRecitationId" class="link">回看复述 <ArrowRight :size="14" /></a>
        </div>
      </section>
    </div>

    <div class="home-bottom">
      <section class="panel">
        <div class="section-head"><h2>课程复述分布</h2></div>
        <p v-if="!courses.length" class="muted">完成课程复述后显示数据。</p>
        <div v-for="course in courses" :key="course.course" class="distribution"><div class="section-head"><span>{{ course.course }}</span><strong>{{ course.count }} 次</strong></div><progress :value="course.count" :max="courseTotal"></progress></div>
      </section>
      <section class="panel">
        <div class="section-head"><h2>每日目标达成</h2><a href="#profile" class="link">修改目标</a></div>
        <div class="progress-row"><span>自习 {{ preferences.focusGoal }} 分钟</span><strong>{{ completedFocus }} / {{ period }} 天</strong></div>
        <div class="progress-row"><span>复习 {{ preferences.reviewGoal }} 项</span><strong>{{ completedReview }} / {{ period }} 天</strong></div>
      </section>
    </div>
  </template>
</template>

<style scoped>
/* 学习历史与下方统计卡片之间留出与其余区块一致的间距，避免两块直接贴在一起 */
.history-panel { margin-bottom: 14px; }
.insight-banner { display: grid; grid-template-columns: 1.15fr 1fr; gap: 14px; margin-bottom: 14px; }
.streak-card h2, .mastery-row .section-head, .panel h2 { display: flex; align-items: center; gap: 6px; }
.streak-metrics { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; margin-top: 12px; }
.streak-metrics div { padding: 12px; border-radius: 12px; background: var(--soft); border: 1px solid var(--line); }
.streak-metrics strong { display: block; font-size: 24px; font-variant-numeric: tabular-nums; color: var(--ink); }
.streak-metrics small { color: var(--muted); }
.mastery-ring-card { display: flex; align-items: center; gap: 16px; }
.mastery-ring {
  --rate: 0%;
  flex: none;
  width: 88px; height: 88px; padding: 7px; border-radius: 50%;
  background: conic-gradient(var(--accent) var(--rate), var(--soft) 0);
  display: grid; place-items: center;
}
.mastery-ring > div {
  width: 100%; height: 100%; border-radius: 50%; background: var(--paper);
  display: grid; place-content: center; text-align: center;
}
.mastery-ring strong { font-size: 20px; font-variant-numeric: tabular-nums; }
.mastery-ring small { font-size: 10px; color: var(--muted); }
.mastery-copy { min-width: 0; display: grid; gap: 5px; }
.mastery-row { padding: 10px 0; border-bottom: 1px solid var(--line); display: grid; gap: 5px; }
.mastery-row:last-child { border-bottom: 0; }
.row-title { font-weight: 650; color: var(--ink); overflow-wrap: anywhere; }
.row-title:hover { color: var(--primary); }
.mastery-bar { height: 7px; border-radius: 999px; background: var(--soft); overflow: hidden; }
.mastery-bar i { display: block; height: 100%; border-radius: inherit; background: linear-gradient(90deg, var(--primary), #18a596); transition: width .25s ease; }
.weak-row { display: flex; align-items: center; justify-content: space-between; gap: 10px; padding: 10px 0; border-bottom: 1px solid var(--line); }
.weak-row:last-child { border-bottom: 0; }
.weak-info { min-width: 0; }
.weak-info strong { display: block; font-size: 13.5px; overflow-wrap: anywhere; }
.weak-info small { display: block; margin-top: 2px; }
/* 网页端底部两组面板左右对应等高，内容长短不一时也不出现高低错位 */
.home-bottom { align-items: stretch; }
@media (max-width: 760px) {
  .insight-banner { grid-template-columns: 1fr; }
  .streak-metrics { gap: 6px; }
  .streak-metrics div { padding: 9px; }
  .streak-metrics strong { font-size: 19px; }
  .mastery-ring-card { flex-direction: column; align-items: center; text-align: center; gap: 12px; }
  .mastery-copy { justify-items: center; }
}
</style>
