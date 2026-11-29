<script setup lang="ts">
import { computed,onMounted,ref } from 'vue'
import { Activity, BookOpen, CalendarCheck, Clock3, ListChecks } from 'lucide-vue-next'
import { api,message } from '../api'
import type { LearningActivity } from '../types'
import type { Plan } from '../workspace'
import { preferences } from '../workspace'
import LearningTrend from '../components/LearningTrend.vue'
const series=ref<LearningActivity>()
const quarter=ref<LearningActivity>()
const plan=ref<Plan>()
const courses=ref<{course:string;count:number}[]>([])
const period=ref(7)
const error=ref('')
const loading=ref(true)
let generation=0
async function load() {
  const token=++generation
  loading.value=true;error.value=''
  try{
    const [trend,heat,planData,distribution]=await Promise.all([
      api<LearningActivity>('/overview/activity?period='+period.value),
      quarter.value?Promise.resolve(quarter.value):api<LearningActivity>('/overview/activity?period=90'),
      api<Plan>('/learning-plan'),api<{course:string;count:number}[]>('/overview/courses'),
    ])
    if(token===generation){series.value=trend;quarter.value=heat;plan.value=planData;courses.value=distribution}
  } catch(e){if(token===generation)error.value=message(e)}
  finally{if(token===generation)loading.value=false}
}
onMounted(load)
const total=(metric:'focusMs'|'recitations'|'reviews')=>series.value?.days.reduce((sum,day)=>sum+day[metric],0)??0
const tasked=computed(()=>plan.value?.tasks.length||0)
const completed=computed(()=>plan.value?.tasks.filter(task=>task.done).length||0)
const courseTotal=computed(()=>courses.value.reduce((sum,course)=>sum+course.count,0))
const heat=computed(()=>quarter.value?.days.map(day=>({...day,size:day.recitations+day.reviews+Math.floor(day.focusMs/300000)+(day.focusMs>0?1:0)}))||[])
const activityDay=ref('')
const activeHeat=computed(()=>heat.value.find(day=>day.day===activityDay.value))
const completedFocus=computed(()=>series.value?.days.filter(day=>day.focusMs>=preferences.focusGoal*60000).length||0)
const completedReview=computed(()=>series.value?.days.filter(day=>day.reviews>=preferences.reviewGoal).length||0)
</script>
<template>
  <div class="page-title"><div><h1>学习报告</h1><p>查看确认学习时间、自评与复习的变化。</p></div><label class="inline-field">统计周期<select v-model.number="period" aria-label="统计周期" @change="load"><option :value="7">最近 7 天</option><option :value="30">最近 30 天</option></select></label></div>
  <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
  <p v-if="loading&&!series" class="panel empty">正在统计学习记录…</p>
  <template v-if="series">
    <div class="quick-grid metric-grid"><div class="quick-card"><Clock3 :size="20" /><strong>{{ Math.floor(total('focusMs')/60000) }}</strong><small>确认自习分钟</small></div>
      <div class="quick-card"><BookOpen :size="20" /><strong>{{ total('recitations') }}</strong><small>完成复述</small></div>
      <div class="quick-card"><CalendarCheck :size="20" /><strong>{{ total('reviews') }}</strong><small>提交复习</small></div>
      <div class="quick-card"><ListChecks :size="20" /><strong>{{ completed }} / {{ tasked }}</strong><small>当前计划已完成</small></div></div>
    <section class="panel heat-panel"><div class="section-head"><h2><Activity :size="18" /> 90 天学习热力图</h2><span class="muted">颜色越深，记录越多</span></div>
      <div class="heat-grid" aria-label="最近 90 天活动"><button v-for="day in heat" :key="day.day" :data-level="Math.min(4,day.size)" :aria-label="day.day+' 学习活动'" :aria-pressed="activityDay===day.day" @click="activityDay=day.day"></button></div>
      <p class="muted" aria-live="polite">{{ activeHeat ? activeHeat.day+' · 复述 '+activeHeat.recitations+' 次 · 复习 '+activeHeat.reviews+' 次 · 确认 '+Math.round(activeHeat.focusMs/1000)+' 秒' : '选择一天查看数据。' }}</p>
    </section>
    <LearningTrend class="home-section" :activity="series" />
    <div class="home-bottom"><section class="panel"><div class="section-head"><h2>课程复述分布</h2></div><p v-if="!courses.length" class="muted">完成课程复述后显示数据。</p>
      <div v-for="course in courses" :key="course.course" class="distribution"><div class="section-head"><span>{{ course.course }}</span><strong>{{ course.count }} 次</strong></div><progress :value="course.count" :max="courseTotal"></progress></div>
    </section><section class="panel"><div class="section-head"><h2>每日目标达成</h2><a href="#profile" class="link">修改目标</a></div>
      <div class="progress-row"><span>自习 {{ preferences.focusGoal }} 分钟</span><strong>{{ completedFocus }} / {{ period }} 天</strong></div>
      <div class="progress-row"><span>复习 {{ preferences.reviewGoal }} 项</span><strong>{{ completedReview }} / {{ period }} 天</strong></div>
    </section></div>
  </template>
</template>
