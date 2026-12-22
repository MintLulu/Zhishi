<script setup lang="ts">
import { ArrowUpRight, BookOpen } from 'lucide-vue-next'
import { dateLabel } from '../api'
import type { GrowthEntry } from '../learning/types'

defineProps<{entries:GrowthEntry[];total:number}>()
const label:Record<string,string>={MASTERED:'已掌握',MISSED:'遗漏',UNSURE:'存疑'}
</script>

<template>
  <section class="growth">
    <div class="section-head"><h3>知识点成长轨迹</h3><span class="pill">{{ total }} 次自评</span></div>
    <p v-if="!entries.length" class="muted">这个材料版本暂无保留的自评记录。</p>
    <ol v-else aria-label="历次自评">
      <li v-for="entry in entries" :key="entry.recitationId">
        <span class="motion-icon" :class="entry.rating==='MASTERED'?'cyan':'blue'"><BookOpen :size="16" /></span>
        <div>
          <strong>{{ entry.linkedPractice?'针对薄弱点复述':'知识复述' }}</strong>
          <small class="muted">{{ dateLabel(entry.created) }}</small>
        </div>
        <span class="pill" :class="entry.rating==='MASTERED'?'cyan':'amber'">{{ label[entry.rating] }}</span>
        <a class="link" :href="'#recite?record='+entry.recitationId" aria-label="查看这次复述"><ArrowUpRight :size="18" /></a>
      </li>
    </ol>
    <p v-if="total>entries.length" class="muted">显示最近 {{ entries.length }} 次自评。</p>
  </section>
</template>

<style scoped>
.growth h3{margin:0;color:var(--text-primary)}
ol{list-style:none;padding:0;margin:.6rem 0;border:1px solid var(--separator);max-height:18rem;overflow:auto;border-radius:12px}
li{display:grid;grid-template-columns:auto minmax(0,1fr) auto auto;gap:.5rem;align-items:center;min-height:3.3rem;padding:.4rem .55rem;border-bottom:1px solid var(--separator)}
li:last-child{border-bottom:0}
li strong,li small{display:block}
li strong{font-size:.875rem}
li a{display:grid;place-items:center;min-width:32px;padding:.3rem}
</style>
