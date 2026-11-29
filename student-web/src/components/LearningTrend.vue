<script setup lang="ts">
import { computed } from 'vue'
import type { LearningActivity } from '../types'
import ActivityChart from './ActivityChart.vue'
const props=defineProps<{activity:LearningActivity}>()
const metrics=computed(()=>[
  {key:'focus',label:'自习',unit:'分钟',values:props.activity.days.map(day=>day.focusMs/60000)},
  {key:'recitation',label:'复述',unit:'次',values:props.activity.days.map(day=>day.recitations)},
  {key:'review',label:'复习',unit:'次',values:props.activity.days.map(day=>day.reviews)},
])
</script>
<template><ActivityChart title="学习活动" :days="activity.days.map(day=>day.day)" :metrics="metrics" /></template>
