<script setup lang="ts">
import { computed,ref } from 'vue'
import { ChevronLeft,ChevronRight } from 'lucide-vue-next'

const props=defineProps<{items:{due:string;state:string}[]; selected:string}>()
const emit=defineEmits<{select:[day:string]}>()
const view=ref(new Date())
const weekdays=['一','二','三','四','五','六','日']
const title=computed(()=>view.value.getFullYear()+' 年 '+(view.value.getMonth()+1)+' 月')
const counts=computed(()=>{
  const map=new Map<string,number>()
  for(const item of props.items) if(item.state==='PENDING') map.set(item.due,(map.get(item.due)||0)+1)
  return map
})
const cells=computed(()=>{
  const year=view.value.getFullYear(), month=view.value.getMonth()
  const start=new Date(year,month,1), size=new Date(year,month+1,0).getDate()
  const blanks=Array.from({length:(start.getDay()+6)%7},()=>null)
  return [...blanks,...Array.from({length:size},(_,index)=>{
    const day=index+1,date=[year,month+1,day].map((n,i)=>i?n.toString().padStart(2,'0'):n).join('-')
    return {day,date,count:counts.value.get(date)||0}
  })]
})
function change(offset:number) { view.value=new Date(view.value.getFullYear(),view.value.getMonth()+offset,1) }
</script>

<template>
  <details class="review-calendar">
    <summary>复习日历</summary>
    <div class="section-head"><h3>{{ title }}</h3><div class="actions compact"><button class="secondary" aria-label="上个月" @click="change(-1)"><ChevronLeft :size="17" /></button><button class="secondary" aria-label="下个月" @click="change(1)"><ChevronRight :size="17" /></button></div></div>
    <div class="calendar-grid">
      <span v-for="weekday in weekdays" :key="weekday" class="muted">{{ weekday }}</span>
      <template v-for="(item,index) in cells" :key="index">
        <button v-if="item" class="calendar-day" :class="{active:item.date===selected}" :aria-pressed="item.date===selected" :aria-label="item.date+'，'+item.count+' 项'" @click="emit('select',item.date===selected?'':item.date)">
          {{ item.day }} <small v-if="item.count">{{ item.count }} 项</small>
        </button>
        <span v-else></span>
      </template>
    </div>
    <p v-if="selected" class="muted">显示 {{ selected }} 的待复习任务 <button class="link" @click="emit('select','')">清除日期筛选</button></p>
  </details>
</template>

<style scoped>
.review-calendar {border:1px solid var(--separator);border-radius:12px;padding:.65rem .8rem;margin:.75rem 0;background:var(--bg-card)}
.review-calendar summary {cursor:pointer;font-weight:700;color:var(--text-primary)}
.review-calendar .section-head {margin:.5rem 0}
.review-calendar .section-head h3 {margin:0}
.calendar-grid {display:grid;grid-template-columns:repeat(7,minmax(0,1fr));gap:.25rem;text-align:center}
.calendar-day {min-height:2.6rem;padding:.18rem;border:1px solid var(--separator);border-radius:8px;background:var(--bg-card);color:var(--text-primary)}
.calendar-day small {display:block;color:var(--brand-deep-2);font-size:.72rem}
.calendar-day.active {background:var(--brand-soft);border-color:var(--brand)}
</style>
