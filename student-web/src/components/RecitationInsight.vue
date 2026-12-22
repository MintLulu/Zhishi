<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { Activity, Check, CircleDashed } from 'lucide-vue-next'
import { api, message } from '../api'
import type { ExpressionInsight, KeywordUse, Signal } from '../learning/types'

const props=defineProps<{recordId:string;showKeywords:boolean}>()
const report=ref<ExpressionInsight>()
const loading=ref(false)
const error=ref('')
const signals:Record<Signal,{title:string;prompt:string}> = {
  DEFINITION:{title:'概念定义',prompt:'试着先用一句话定义核心概念。'},
  REASON:{title:'运作或原因',prompt:'说说它怎样工作，或为什么这样做。'},
  EXAMPLE:{title:'具体举例',prompt:'从见过的题目或实际场景举个例子。'},
}
const cues:Record<KeywordUse,string> = {EXPANSION_CUE:'有展开线索',MENTIONED:'仅检测到提及',NOT_FOUND:'未定位到'}
async function load() {
  loading.value=true
  error.value=''
  try { report.value=await api<ExpressionInsight>('/recitations/'+props.recordId+'/insight') }
  catch(e) { error.value=message(e) }
  finally { loading.value=false }
}
onMounted(load)
</script>

<template>
  <section class="insight">
    <div class="section-head"><h3><Activity :size="19" /> 复述体检</h3><span class="pill cyan">表达参考</span></div>
    <p class="muted">根据常见措辞识别表达线索，可能漏判。知识掌握情况由你的自评决定。</p>
    <p v-if="loading" class="muted" role="status">正在检查表达结构…</p>
    <p v-else-if="error" class="error" role="alert">体检暂不可用。<button class="link" @click="load">重试体检</button></p>
    <template v-else-if="report">
      <div class="insight-grid">
        <article v-for="signal in report.structure" :key="signal.kind">
          <strong>{{ signals[signal.kind].title }}</strong>
          <span class="pill" :class="signal.detected?'cyan':'amber'">
            <component :is="signal.detected?Check:CircleDashed" :size="13" />
            {{ signal.detected?'识别到线索':'未识别线索' }}
          </span>
          <small v-if="!signal.detected" class="muted">{{ signals[signal.kind].prompt }}</small>
        </article>
      </div>
      <div v-if="showKeywords && report.keywords.length" class="keyword-report">
        <strong>关键词展开提示</strong>
        <ul class="tags">
          <li v-for="keyword in report.keywords" :key="keyword.word" class="pill" :class="keyword.use==='EXPANSION_CUE'?'cyan':keyword.use==='MENTIONED'?'amber':''">
            <strong>{{ keyword.word }}</strong> <span>· {{ cues[keyword.use] }}</span>
          </li>
        </ul>
      </div>
    </template>
  </section>
</template>

<style scoped>
.insight{border:1px solid var(--separator);background:var(--bg-card);border-radius:var(--radius-card);padding:1rem;margin:1.15rem 0}
.insight h3{display:flex;align-items:center;gap:.45rem;color:var(--text-primary);margin:0}
.insight > .muted{color:var(--text-secondary)}
.insight p{margin:.45rem 0}
.insight-grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:.55rem;margin:.75rem 0}
.insight-grid article{display:flex;align-items:flex-start;flex-direction:column;gap:.5rem;border:1px solid var(--separator);background:var(--bg-subtle);padding:.75rem;border-radius:11px}
.insight-grid span svg{vertical-align:middle}
.keyword-report{border-top:1px solid var(--separator);padding-top:.65rem;color:var(--text-secondary)}
.keyword-report ul{margin:.4rem 0 0;padding:0;list-style:none}
.keyword-report li span{font-weight:500}
.keyword-report li{color:var(--text-primary)}
@media(max-width:640px){.insight-grid{grid-template-columns:1fr}.insight-grid article{display:grid;grid-template-columns:1fr auto}.insight-grid small{grid-column:1/-1}}
</style>
