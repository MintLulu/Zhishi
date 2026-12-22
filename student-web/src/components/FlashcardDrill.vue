<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Award, CheckCircle2, RotateCcw, Shuffle, Sparkles, Undo2, X } from 'lucide-vue-next'
import {
  createDrillSession,
  currentCard,
  drillSummary,
  flipCard,
  rateCurrentCard,
  shuffleRemaining,
  undoRating,
  type DrillRating,
  type FlashcardItem,
} from '../../../packages/web-api/flashcards'
import MarkdownView from './MarkdownView.vue'

const props = defineProps<{
  title: string
  cards: FlashcardItem[]
}>()

const emit = defineEmits<{ close: [] }>()

const dialog = ref<HTMLDialogElement>()
const state = ref(createDrillSession(props.cards))

watch(() => props.cards, next => {
  state.value = createDrillSession(next)
})

const card = computed(() => currentCard(state.value))
const summary = computed(() => drillSummary(state.value))

function flip() {
  if (!card.value) return
  state.value = flipCard(state.value)
}

function rate(rating: DrillRating) {
  if (!card.value || !state.value.flipped) return
  state.value = rateCurrentCard(state.value, rating)
}

function undo() {
  state.value = undoRating(state.value)
}

function shuffle() {
  state.value = shuffleRemaining(state.value)
}

function restart(cards: FlashcardItem[]) {
  state.value = createDrillSession(cards)
}

function onKeydown(event: KeyboardEvent) {
  if (event.metaKey || event.ctrlKey || event.altKey) return
  const target = event.target as HTMLElement | null
  if (target && (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.tagName === 'SELECT')) return

  if (event.key === 'z' || event.key === 'Z') {
    if (state.value.history.length) {
      event.preventDefault()
      undo()
    }
    return
  }

  if (summary.value.completed || !card.value) return

  if (event.code === 'Space' || event.key === 'Enter') {
    event.preventDefault()
    flip()
  } else if (state.value.flipped) {
    if (event.key === '1' || event.key === 'ArrowLeft') {
      event.preventDefault()
      rate('AGAIN')
    } else if (event.key === '2' || event.key === 'ArrowDown') {
      event.preventDefault()
      rate('FUZZY')
    } else if (event.key === '3' || event.key === 'ArrowRight') {
      event.preventDefault()
      rate('KNOWN')
    }
  }
}

onMounted(() => {
  dialog.value?.showModal()
  window.addEventListener('keydown', onKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
})
</script>

<template>
  <dialog ref="dialog" class="dialog drill-dialog" aria-label="闪卡刷题" @cancel.prevent="emit('close')">
    <header class="drill-head">
      <div class="drill-title">
        <span class="pill blue">闪卡刷题</span>
        <h2>{{ title }}</h2>
      </div>
      <div class="drill-tools">
        <button v-if="!summary.completed" type="button" class="tool-btn" title="打乱剩余顺序" aria-label="打乱剩余顺序" :disabled="summary.remaining <= 1" @click="shuffle">
          <Shuffle :size="16" />
        </button>
        <button type="button" class="tool-btn" title="撤销上一张 (Z)" aria-label="撤销上一张" :disabled="!state.history.length" @click="undo">
          <Undo2 :size="16" />
        </button>
        <button type="button" class="icon-button" aria-label="关闭" @click="emit('close')">
          <X :size="20" />
        </button>
      </div>
    </header>

    <div class="drill-progress-wrap">
      <div class="drill-progress-track" aria-hidden="true">
        <i :style="{ width: summary.progress + '%' }"></i>
      </div>
      <div class="drill-counters">
        <span>已通关 <strong>{{ summary.cleared }}</strong> / {{ summary.total }}</span>
        <span>队列剩余 <strong>{{ summary.remaining }}</strong></span>
        <span v-if="summary.weakCards.length" class="weak-count">待巩固 <strong>{{ summary.weakCards.length }}</strong></span>
      </div>
    </div>

    <div v-if="summary.completed" class="drill-summary">
      <div class="accuracy-ring" :style="{ '--acc': summary.accuracy + '%' }">
        <div>
          <strong>{{ summary.accuracy }}%</strong>
          <small>首刷掌握率</small>
        </div>
      </div>
      <h3><Award :size="20" /> 本轮 {{ summary.total }} 张闪卡已全部通关！</h3>
      <p class="muted">
        首刷即掌握 {{ summary.firstKnown }} 张 · 秒会 {{ state.counts.known }} 次 · 模糊 {{ state.counts.fuzzy }} 次 · 重来 {{ state.counts.again }} 次
      </p>
      <div class="summary-actions">
        <button v-if="summary.weakCards.length" type="button" class="primary" @click="restart(summary.weakCards)">
          <Sparkles :size="16" /> 只刷薄弱卡（{{ summary.weakCards.length }} 张）
        </button>
        <button type="button" :class="summary.weakCards.length ? 'secondary' : 'primary'" @click="restart(cards)">
          <RotateCcw :size="16" /> 再练一遍全部卡片
        </button>
        <button type="button" class="secondary" @click="emit('close')">完成退出</button>
      </div>
    </div>

    <template v-else-if="card">
      <div class="card-stage">
        <div
          class="flip-card"
          :class="{ flipped: state.flipped }"
          role="button"
          tabindex="0"
          :aria-label="state.flipped ? '点击翻回问题面' : '点击翻面查看答案'"
          @click="flip"
          @keydown.enter.stop.prevent="flip"
        >
          <section class="card-face card-front" :aria-hidden="state.flipped">
            <div class="face-meta">
              <span class="pill blue">问题</span>
              <span v-if="card.chapterTitle" class="pill">{{ card.chapterTitle }}</span>
            </div>
            <div class="face-content front-body">
              <MarkdownView :content="card.question" />
            </div>
            <p class="face-tip">点击卡片或按 <kbd>Space</kbd> 翻面查看答案</p>
          </section>

          <section class="card-face card-back" :aria-hidden="!state.flipped">
            <div class="face-meta">
              <span class="pill cyan"><CheckCircle2 :size="13" /> 参考答案</span>
              <span v-if="card.chapterTitle" class="pill">{{ card.chapterTitle }}</span>
            </div>
            <div class="back-question">
              <small>原问题</small>
              <strong>{{ card.question }}</strong>
            </div>
            <div class="face-content back-body">
              <MarkdownView :content="card.answer" />
            </div>
          </section>
        </div>
      </div>

      <footer class="drill-footer">
        <button v-if="!state.flipped" type="button" class="primary flip-cta" @click="flip">
          显示答案 <kbd>Space</kbd>
        </button>
        <div v-else class="rating-bar" role="group" aria-label="自评本张卡片">
          <button type="button" class="rate-btn again" @click="rate('AGAIN')">
            <strong>重来</strong>
            <small>2 张后复测 · <kbd>1</kbd></small>
          </button>
          <button type="button" class="rate-btn fuzzy" @click="rate('FUZZY')">
            <strong>模糊</strong>
            <small>队尾复检 · <kbd>2</kbd></small>
          </button>
          <button type="button" class="rate-btn known" @click="rate('KNOWN')">
            <strong>秒会</strong>
            <small>本轮通关 · <kbd>3</kbd></small>
          </button>
        </div>
        <p class="hotkey-bar">快捷键：<kbd>Space</kbd> 翻面 · <kbd>1</kbd>/<kbd>2</kbd>/<kbd>3</kbd> 评分 · <kbd>Z</kbd> 撤销 · <kbd>Esc</kbd> 退出</p>
      </footer>
    </template>
  </dialog>
</template>

<style scoped>
.drill-dialog {
  width: min(720px, calc(100% - 24px));
  max-height: 92dvh;
  padding: 20px 22px 18px;
  display: grid;
  gap: 14px;
}
.drill-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.drill-title { display: flex; align-items: center; gap: 8px; min-width: 0; }
.drill-title h2 { margin: 0; font-size: 18px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.drill-tools { display: flex; align-items: center; gap: 6px; flex: none; }
.tool-btn {
  display: grid; place-items: center; width: 34px; height: 34px; padding: 0;
  border: 1px solid var(--separator); border-radius: 9px; background: var(--bg-card); color: var(--text-secondary); cursor: pointer;
}
.tool-btn:hover:not(:disabled) { border-color: var(--brand); color: var(--brand-deep); background: var(--brand-soft); }
.tool-btn:disabled { opacity: .35; cursor: not-allowed; }
.drill-progress-wrap { display: grid; gap: 6px; }
.drill-progress-track { height: 7px; border-radius: 999px; background: var(--ring-track); overflow: hidden; }
.drill-progress-track i { display: block; height: 100%; background: var(--ring-fill); border-radius: inherit; transition: width .28s ease; }
.drill-counters { display: flex; flex-wrap: wrap; gap: 14px; font-size: 12.5px; color: var(--text-secondary); font-variant-numeric: tabular-nums; }
.drill-counters strong { color: var(--text-primary); }
.weak-count strong { color: var(--warning-text); }
.card-stage { perspective: 1200px; }
.flip-card {
  position: relative;
  min-height: 300px;
  transform-style: preserve-3d;
  transition: transform .45s cubic-bezier(.22, .68, .2, 1.02);
  cursor: pointer;
}
.flip-card.flipped { transform: rotateY(180deg); }
.card-face {
  position: absolute;
  inset: 0;
  backface-visibility: hidden;
  -webkit-backface-visibility: hidden;
  display: flex;
  flex-direction: column;
  padding: 20px 22px;
  border-radius: var(--radius-card);
  border: 1px solid var(--separator);
  background: var(--bg-card);
  box-shadow: var(--shadow-card);
  overflow-y: auto;
}
.card-back {
  transform: rotateY(180deg);
  border-color: var(--separator);
  background: var(--bg-card);
}
.face-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; margin-bottom: 12px; }
.face-content { flex: 1; }
.front-body { display: grid; place-items: center; text-align: center; font-size: 17px; padding: 10px 6px; }
.front-body :deep(.md-view) { font-size: 17px; color: var(--text-primary); font-weight: 600; }
.face-tip { margin: 12px 0 0; text-align: center; font-size: 12.5px; color: var(--text-secondary); }
.back-question {
  padding: 8px 11px; margin-bottom: 12px; border-radius: 10px;
  background: var(--bg-subtle); border: 1px solid var(--separator);
}
.back-question small { display: block; font-size: 11px; color: var(--text-secondary); margin-bottom: 2px; }
.back-question strong { font-size: 13.5px; color: var(--text-primary); line-height: 1.45; }
.back-body { overflow-y: auto; }
.drill-footer { display: grid; gap: 10px; }
.flip-cta { width: 100%; justify-content: center; gap: 8px; min-height: 46px; font-size: 15px; }
.rating-bar { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; }
.rate-btn {
  display: grid; gap: 3px; justify-items: center; padding: 11px 8px;
  border-radius: 12px; border: 1px solid transparent; cursor: pointer;
  transition: transform .12s, box-shadow .12s;
}
.rate-btn:hover { transform: translateY(-1px); box-shadow: 0 5px 14px rgba(0, 0, 0, 0.08); }
.rate-btn strong { font-size: 15px; }
.rate-btn small { font-size: 11.5px; opacity: .88; }
.rate-btn.again { background: var(--danger-bg); border-color: rgba(255, 59, 48, 0.28); color: var(--danger-text); }
.rate-btn.fuzzy { background: var(--warning-bg); border-color: rgba(255, 149, 0, 0.32); color: var(--warning-text); }
.rate-btn.known { background: var(--success-bg); border-color: rgba(52, 199, 89, 0.32); color: var(--success-text); }
.hotkey-bar { margin: 0; text-align: center; font-size: 11.5px; color: var(--text-secondary); }
kbd {
  display: inline-block; padding: 1px 5px; font-size: 11px; font-family: inherit;
  border-radius: 5px; border: 1px solid var(--separator); background: var(--bg-card); color: var(--text-secondary);
}
.flip-cta kbd { background: rgba(13, 74, 62, .08); border-color: rgba(13, 74, 62, .25); color: inherit; }
.drill-summary { display: grid; justify-items: center; text-align: center; gap: 12px; padding: 16px 8px; }
.drill-summary h3 { display: inline-flex; align-items: center; gap: 6px; margin: 0; color: var(--text-primary); }
.accuracy-ring {
  --acc: 0%;
  width: 112px; height: 112px; padding: 8px; border-radius: 50%;
  background: conic-gradient(var(--ring-fill) var(--acc), var(--ring-track) 0);
  display: grid; place-items: center;
}
.accuracy-ring > div {
  width: 100%; height: 100%; border-radius: 50%; background: var(--bg-card);
  display: grid; place-content: center;
}
.accuracy-ring strong { font-size: 24px; color: var(--brand-deep); font-variant-numeric: tabular-nums; }
.accuracy-ring small { font-size: 11px; color: var(--text-secondary); }
.summary-actions { display: flex; flex-wrap: wrap; justify-content: center; gap: 8px; margin-top: 6px; }
@media (max-width: 560px) {
  .drill-dialog { padding: 14px; }
  .flip-card { min-height: 270px; }
  .rating-bar { gap: 6px; }
  .hotkey-bar { display: none; }
}
@media (prefers-reduced-motion: reduce) {
  .flip-card { transition: none; }
}
</style>
