<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ChevronLeft, ChevronRight } from 'lucide-vue-next'
const props=defineProps<{today:string; entries:Record<string,number>; selected?:string}>()
const emit=defineEmits<{pick:[day:string]}>()
const first=(date:string)=>new Date(date.slice(0,7)+'-01T12:00:00Z')
const month=ref(first(props.selected||props.today))
watch(()=>props.selected,value=>{if(value)month.value=first(value)})
function move(delta:number){
  const date=new Date(month.value)
  date.setUTCMonth(date.getUTCMonth()+delta)
  month.value=date
}
const label=computed(()=>month.value.toISOString().slice(0,7))
const offset=computed(()=>(month.value.getUTCDay()+6)%7)
const days=computed(()=>{
  const end=new Date(month.value)
  end.setUTCMonth(end.getUTCMonth()+1);end.setUTCDate(0)
  return Array.from({length:end.getUTCDate()},(_,i)=>label.value+'-'+String(i+1).padStart(2,'0'))
})
</script>
<template>
  <div class="month-calendar">
    <div class="section-head"><button type="button" aria-label="上个月" class="icon-button" @click="move(-1)"><ChevronLeft :size="18" /></button><strong>{{ label }}</strong><button type="button" aria-label="下个月" class="icon-button" @click="move(1)"><ChevronRight :size="18" /></button></div>
    <div class="month-grid">
      <span v-for="day in '一二三四五六日'" :key="day" class="muted">{{ day }}</span>
      <i v-for="n in offset" :key="'pad'+n" aria-hidden="true"></i>
      <button v-for="day in days" :key="day" type="button" :aria-label="day+(entries[day]?'，'+entries[day]+' 项':'')" :aria-pressed="selected===day" :class="{today:day===today,has:entries[day]}" @click="emit('pick',day)">{{ +day.slice(-2) }}</button>
    </div>
  </div>
</template>
