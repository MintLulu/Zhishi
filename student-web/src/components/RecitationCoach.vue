<script setup lang="ts">
import { computed,ref } from 'vue'
import { Lightbulb } from 'lucide-vue-next'

const props=defineProps<{keywords: string[]}>()
const selected = ref('')
const shown=ref(1)
const visible=computed(()=>props.keywords.slice(0,shown.value))
const prompts = [
  { title:'是什么', question:'用一句话给第一次听说它的人解释。' },
  { title:'怎样运作', question:'说说它如何工作，或为什么要这样做。' },
  { title:'举一个例子', question:'想一个具体场景，再说它怎样应用。' },
]
</script>

<template>
  <details class="coach">
    <summary><Lightbulb :size="16" /> 思路脚手架</summary>
    <div v-if="keywords.length" class="tags coach-terms" aria-label="选择要展开的关键词">
      <button v-for="keyword in visible" :key="keyword" type="button" class="pill"
        :class="{blue:selected===keyword}" :aria-pressed="selected===keyword"
        @click="selected=selected===keyword?'':keyword">{{ keyword }}</button>
      <button v-if="shown<keywords.length" type="button" class="link" @click="shown++">下一条关键词</button>
    </div>
    <p v-if="selected" class="muted">试着用自己的话展开「{{ selected }}」。</p>
    <ul>
      <li v-for="prompt in prompts" :key="prompt.title"><strong>{{ prompt.title }}</strong><span>{{ prompt.question }}</span></li>
    </ul>
  </details>
</template>

<style scoped>
.coach{margin:1rem 0;border:1px solid var(--separator);border-radius:var(--radius-card);background:var(--bg-card);padding:.75rem 1rem}
.coach summary{cursor:pointer;color:var(--brand-deep);font-weight:700}
.coach summary svg{vertical-align:middle;margin-right:.2rem}
.coach-terms{margin:.7rem 0}
.coach-terms button{cursor:pointer;font:inherit}
.coach-terms button[aria-pressed=true]{outline:2px solid var(--brand-deep-2);outline-offset:1px}
.coach ul{list-style:none;display:grid;grid-template-columns:repeat(3,minmax(0,1fr));padding:0;gap:.6rem;margin:.8rem 0 .15rem}
.coach li{display:grid;gap:.2rem;background:var(--bg-card);border:1px solid var(--separator);border-radius:10px;padding:.55rem .7rem;color:var(--text-primary);font-size:.875rem}
.coach li span{color:var(--text-secondary)}
@media (max-width:640px){.coach ul{grid-template-columns:1fr}}
</style>
