<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Activity } from 'lucide-vue-next'
type Metric = { key:string; label:string; unit:string; values:number[] }
const props = defineProps<{ title:string; days:string[]; metrics:Metric[] }>()
const selection = ref(props.metrics[0]?.key)
const metric = computed(() => props.metrics.find(item=>item.key===selection.value) || props.metrics[0])
const max = computed(() => Math.max(1,...(metric.value?.values || [])))
const total = computed(() => metric.value?.values.reduce((sum,value)=>sum+value,0) || 0)
watch(() => props.metrics, list => {
  if(!list.some(item=>item.key===selection.value)) selection.value=list[0]?.key
})
const format = (value:number) => new Intl.NumberFormat('zh-CN',{maximumFractionDigits:1}).format(value)
const short = (value:string) => value.slice(5).replace('-', '/')
</script>

<template>
  <section class="activity-panel panel">
    <div class="section-head">
      <div><h2>{{ title }}</h2><p v-if="metric && days.length" class="muted">{{ days.length }} 天内 · {{ format(total) }} {{ metric.unit }}</p></div>
      <div v-if="metrics.length>1" class="segments chart-toggle" aria-label="活动指标">
        <button v-for="item in metrics" :key="item.key" :aria-pressed="item.key===metric?.key"
          :class="{chosen:item.key===metric?.key}" @click="selection=item.key">{{ item.label }}</button>
      </div>
    </div>
    <p v-if="!days.length" class="empty"><Activity :size="23" /> 暂无活动数据</p>
    <ol v-else-if="metric" class="chart-bars" :aria-label="title + ' · ' + metric.label">
      <li v-for="(day,index) in days" :key="day" :class="{today:index===days.length-1}">
        <span class="chart-track"><span v-if="metric.values[index]" class="chart-fill" :style="{height:(metric.values[index]/max*100)+'%'}"></span></span>
        <strong>{{ format(metric.values[index] ?? 0) }}<span class="sr-only"> {{ metric.unit }}</span></strong>
        <time :datetime="day">{{ short(day) }}</time>
      </li>
    </ol>
  </section>
</template>
