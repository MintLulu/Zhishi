<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Check, ChevronLeft, ChevronRight, MessageSquarePlus, Sparkles } from 'lucide-vue-next'
import { api, message } from '../api'

type FollowUp = { key: string; question: string; answer: string; reason?: string }

const props = defineProps<{ recordId: string }>()
const prompts = ref<FollowUp[]>()
const active = ref('')
const answer = ref('')
const busy = ref(false)
const error = ref('')
const notice = ref('')

const activeIndex = computed(() => Math.max(0, (prompts.value || []).findIndex(item => item.key === active.value)))
const currentPrompt = computed(() => prompts.value?.[activeIndex.value])
const answeredCount = computed(() => (prompts.value || []).filter(item => item.answer.trim().length > 0).length)

async function fetchPrompts() {
  busy.value = true
  error.value = ''
  try {
    prompts.value = await api<FollowUp[]>('/recitations/' + props.recordId + '/follow-up')
    if (prompts.value[0]) choose(prompts.value[0])
  } catch (e) {
    error.value = message(e)
  } finally {
    busy.value = false
  }
}

function choose(prompt: FollowUp) {
  active.value = prompt.key
  answer.value = prompt.answer
  notice.value = ''
  error.value = ''
}

function step(delta: -1 | 1) {
  const list = prompts.value || []
  const target = list[activeIndex.value + delta]
  if (target) choose(target)
}

async function save() {
  if (!active.value) return
  busy.value = true
  notice.value = ''
  error.value = ''
  try {
    const saved = await api<FollowUp>('/recitations/' + props.recordId + '/follow-up/' + active.value, 'PUT', { answer: answer.value })
    prompts.value = prompts.value?.map(item => item.key === saved.key ? saved : item)
    answer.value = saved.answer
    notice.value = '追问答案已保存'
  } catch (e) {
    error.value = message(e)
  } finally {
    busy.value = false
  }
}

onMounted(fetchPrompts)
</script>

<template>
  <section v-if="!prompts || prompts.length || error" class="follow-up-deck">
    <div class="section-head">
      <h3><MessageSquarePlus :size="18" /> <span>追问训练</span></h3>
      <span v-if="prompts?.length" class="pill" :class="answeredCount === prompts.length ? 'cyan' : 'blue'">
        已答 {{ answeredCount }} / {{ prompts.length }} 问
      </span>
    </div>
    <p class="muted deck-lead">基于你的复述表达针对性发问，用自己的话补全推理细节（仅保存在个人复述档案）。</p>

    <p v-if="busy && !prompts" class="muted" role="status">正在读取追问…</p>
    <p v-else-if="error && !prompts" class="error" role="alert">{{ error }} <button type="button" class="link" @click="fetchPrompts">重试</button></p>

    <template v-else-if="prompts?.length && currentPrompt">
      <div class="step-strip" role="tablist" aria-label="选择追问卡片">
        <button
          v-for="(prompt, idx) in prompts"
          :key="prompt.key"
          type="button"
          role="tab"
          class="step-chip"
          :class="{ active: prompt.key === active, done: !!prompt.answer.trim() }"
          :aria-selected="prompt.key === active"
          :disabled="busy"
          @click="choose(prompt)"
        >
          <Check v-if="prompt.answer.trim()" :size="13" />
          <span>第 {{ idx + 1 }} 问</span>
        </button>
      </div>

      <div class="prompt-card">
        <div class="prompt-meta">
          <span class="prompt-order">问题 {{ activeIndex + 1 }} / {{ prompts.length }}</span>
          <span v-if="currentPrompt.reason" class="reason-tag"><Sparkles :size="12" /> {{ currentPrompt.reason }}</span>
        </div>
        <p class="prompt-question">{{ currentPrompt.question }}</p>
      </div>

      <form class="prompt-form" @submit.prevent="save">
        <label>
          我的追问答案
          <textarea
            v-model="answer"
            maxlength="4000"
            rows="3"
            :readonly="busy"
            placeholder="试着用通俗的语言、因果逻辑或一个具体例子回答这道追问…"
          ></textarea>
        </label>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <div class="prompt-footer">
          <div class="actions compact">
            <button class="primary" :disabled="busy">保存追问答案</button>
            <small v-if="notice" class="notice-inline" role="status">{{ notice }}</small>
          </div>
          <div v-if="prompts.length > 1" class="actions compact">
            <button type="button" class="secondary nav-btn" :disabled="busy || activeIndex === 0" @click="step(-1)">
              <ChevronLeft :size="15" /> 上一问
            </button>
            <button type="button" class="secondary nav-btn" :disabled="busy || activeIndex >= prompts.length - 1" @click="step(1)">
              下一问 <ChevronRight :size="15" />
            </button>
          </div>
        </div>
      </form>
    </template>
  </section>
</template>

<style scoped>
.follow-up-deck {
  padding: 1rem 1.1rem;
  margin: 1rem 0;
  border: 1px solid var(--separator);
  border-radius: var(--radius-card);
  background: var(--bg-card);
}
.follow-up-deck h3 { display: flex; align-items: center; gap: .45rem; margin: 0; color: var(--text-primary); font-size: 16px; }
.deck-lead { margin: .4rem 0 .75rem; font-size: 13px; }
.step-strip { display: flex; flex-wrap: wrap; gap: .4rem; margin-bottom: .75rem; }
.step-chip {
  display: inline-flex; align-items: center; gap: .3rem;
  padding: .35rem .7rem; border: 1px solid var(--separator); border-radius: 999px;
  background: var(--bg-card); color: var(--text-secondary); font-size: 12.5px; font-weight: 600; cursor: pointer;
}
.step-chip.done { border-color: var(--brand); background: var(--brand-soft); color: var(--brand-deep); }
.step-chip.active { border-color: var(--brand); background: var(--brand); color: var(--btn-primary-text); box-shadow: none; }
.prompt-card {
  padding: .85rem 1rem; border-radius: 12px; border: 1px solid var(--separator);
  background: var(--brand-soft); margin-bottom: .75rem;
}
.prompt-meta { display: flex; flex-wrap: wrap; align-items: center; gap: .5rem; margin-bottom: .4rem; }
.prompt-order { font-size: 11.5px; font-weight: 700; color: var(--brand-deep-2); letter-spacing: .02em; }
.reason-tag {
  display: inline-flex; align-items: center; gap: .25rem;
  font-size: 11.5px; font-weight: 650; padding: 2px 8px; border-radius: 999px;
  background: var(--bg-card); color: var(--brand-deep);
}
.prompt-question { margin: 0; font-size: 14.5px; font-weight: 650; color: var(--text-primary); line-height: 1.55; }
.prompt-form label { margin-top: 0; }
.prompt-footer { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: .6rem; margin-top: .65rem; }
.notice-inline { color: var(--success-text); font-weight: 600; font-size: 13px; }
.nav-btn { min-height: 34px; padding: 0 11px; font-size: 12.5px; }
</style>
