<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ArrowDown, ArrowUp, FileText, LayoutList, Plus, Sparkles, Trash2 } from 'lucide-vue-next'

export type EditablePoint = {
  id?: string
  pointText: string
  origin?: 'AUTO' | 'MANUAL'
}

const props = defineProps<{
  points: EditablePoint[]
  loading?: boolean
  busy?: boolean
  error?: string
  hint?: string
}>()

const emit = defineEmits<{
  save: [items: { id?: string; pointText: string }[]]
}>()

type DraftRow = { uid: number; id?: string; pointText: string; origin: 'AUTO' | 'MANUAL' }
let nextUid = 1
const rows = ref<DraftRow[]>([])
const newPoint = ref('')
const bulkMode = ref(false)
const bulkText = ref('')
const localError = ref('')

function hydrate(source: EditablePoint[]) {
  rows.value = source.map(item => ({
    uid: nextUid++,
    id: item.id,
    pointText: item.pointText,
    origin: item.origin === 'AUTO' ? 'AUTO' : 'MANUAL',
  }))
  bulkText.value = rows.value.map(item => item.pointText).join('\n')
  localError.value = ''
}

watch(() => props.points, hydrate, { immediate: true })

const autoCount = computed(() => rows.value.filter(item => item.origin === 'AUTO' && item.pointText.trim()).length)
const validCount = computed(() => {
  if (bulkMode.value) return new Set(bulkText.value.split('\n').map(x => x.trim()).filter(Boolean)).size
  return new Set(rows.value.map(item => item.pointText.trim()).filter(Boolean)).size
})

function switchMode(toBulk: boolean) {
  if (toBulk === bulkMode.value) return
  localError.value = ''
  if (toBulk) {
    bulkText.value = rows.value.map(item => item.pointText.trim()).filter(Boolean).join('\n')
    bulkMode.value = true
    return
  }
  const existingByText = new Map<string, DraftRow>()
  for (const row of rows.value) {
    const key = row.pointText.trim()
    if (key && !existingByText.has(key)) existingByText.set(key, row)
  }
  const parsed = bulkText.value.split('\n').map(x => x.trim()).filter(Boolean)
  rows.value = parsed.map(text => {
    const matched = existingByText.get(text)
    if (matched) {
      existingByText.delete(text)
      return matched
    }
    return { uid: nextUid++, pointText: text, origin: 'MANUAL' }
  })
  bulkMode.value = false
}

function addPoint() {
  const value = newPoint.value.trim()
  if (!value) return
  if (rows.value.some(item => item.pointText.trim() === value)) {
    localError.value = '该知识点已存在，无需重复添加。'
    return
  }
  rows.value.push({ uid: nextUid++, pointText: value, origin: 'MANUAL' })
  newPoint.value = ''
  localError.value = ''
}

function move(index: number, delta: -1 | 1) {
  const target = index + delta
  if (target < 0 || target >= rows.value.length) return
  const copy = [...rows.value]
  const [moved] = copy.splice(index, 1)
  copy.splice(target, 0, moved!)
  rows.value = copy
}

function removeRow(index: number) {
  rows.value.splice(index, 1)
}

function submit() {
  localError.value = ''
  if (bulkMode.value) switchMode(false)
  if (newPoint.value.trim()) addPoint()

  const seen = new Set<string>()
  const cleaned: { id?: string; pointText: string }[] = []
  for (const row of rows.value) {
    const text = row.pointText.trim()
    if (!text || seen.has(text)) continue
    seen.add(text)
    cleaned.push(row.id ? { id: row.id, pointText: text } : { pointText: text })
  }
  if (!cleaned.length) {
    localError.value = '请至少保留或填写一条有效知识点。'
    return
  }
  emit('save', cleaned)
}
</script>

<template>
  <form class="kp-editor" @submit.prevent="submit">
    <p v-if="hint" class="muted">{{ hint }}</p>
    <div class="kp-toolbar">
      <div class="kp-stats">
        <span class="pill blue">共 {{ validCount }} 条知识点</span>
        <span v-if="autoCount" class="pill cyan"><Sparkles :size="12" /> 自动提取 {{ autoCount }}</span>
      </div>
      <div class="segments kp-mode" role="group" aria-label="编辑模式">
        <button type="button" :class="{ chosen: !bulkMode }" @click="switchMode(false)"><LayoutList :size="14" /> 卡片模式</button>
        <button type="button" :class="{ chosen: bulkMode }" @click="switchMode(true)"><FileText :size="14" /> 批量文本</button>
      </div>
    </div>

    <p v-if="loading" class="muted" role="status">正在载入知识点列表…</p>

    <template v-else-if="!bulkMode">
      <div v-if="rows.length" class="kp-list">
        <div v-for="(row, index) in rows" :key="row.uid" class="kp-card">
          <span class="kp-index">{{ String(index + 1).padStart(2, '0') }}</span>
          <span class="kp-origin" :class="row.origin === 'AUTO' ? 'auto' : 'manual'">
            {{ row.origin === 'AUTO' ? '自动' : '手动' }}
          </span>
          <input
            v-model="row.pointText"
            class="kp-input"
            maxlength="200"
            :aria-label="'知识点 ' + (index + 1)"
            placeholder="输入知识点内容"
            :disabled="busy"
          />
          <div class="kp-actions">
            <button type="button" class="kp-btn" :disabled="busy || index === 0" aria-label="上移" title="上移" @click="move(index, -1)">
              <ArrowUp :size="14" />
            </button>
            <button type="button" class="kp-btn" :disabled="busy || index === rows.length - 1" aria-label="下移" title="下移" @click="move(index, 1)">
              <ArrowDown :size="14" />
            </button>
            <button type="button" class="kp-btn danger" :disabled="busy" aria-label="删除" title="删除" @click="removeRow(index)">
              <Trash2 :size="14" />
            </button>
          </div>
        </div>
      </div>
      <p v-else class="kp-empty">当前还没有知识点，在下方输入后回车即可添加，或切换到“批量文本”粘贴多条。</p>

      <div class="kp-add-row">
        <input
          v-model="newPoint"
          maxlength="200"
          placeholder="新增一条知识点（按回车快速加入）…"
          aria-label="新增知识点"
          :disabled="busy"
          @keydown.enter.prevent="addPoint"
        />
        <button type="button" class="secondary" :disabled="busy || !newPoint.trim()" @click="addPoint">
          <Plus :size="15" /> 添加
        </button>
      </div>
    </template>

    <label v-else class="kp-bulk">
      知识点列表（每行一条）
      <textarea v-model="bulkText" rows="6" :disabled="busy" placeholder="每行一条知识点，切回卡片模式可逐条调整顺序。"></textarea>
    </label>

    <p v-if="localError || error" class="error" role="alert">{{ localError || error }}</p>

    <div class="kp-footer">
      <small class="muted">确认后将锁定为当前版本的自评项（保留原有知识点编号）。</small>
      <button class="primary" :disabled="busy || loading">确认并保存知识点</button>
    </div>
  </form>
</template>

<style scoped>
.kp-editor { display: grid; gap: .75rem; }
.kp-toolbar { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: .5rem; }
.kp-stats { display: flex; flex-wrap: wrap; align-items: center; gap: .4rem; }
.kp-mode button { display: inline-flex; align-items: center; gap: .3rem; font-size: 12px; padding: 5px 9px; }
.kp-list { display: grid; gap: .45rem; max-height: 300px; overflow-y: auto; padding-right: 2px; }
.kp-card {
  display: grid;
  grid-template-columns: auto auto minmax(0, 1fr) auto;
  align-items: center;
  gap: .45rem;
  padding: .45rem .55rem;
  border: 1px solid var(--separator);
  border-radius: 10px;
  background: var(--bg-subtle);
}
.kp-index { font-size: 11px; font-weight: 700; color: var(--text-secondary); font-variant-numeric: tabular-nums; min-width: 1.4rem; text-align: center; }
.kp-origin { font-size: 11px; font-weight: 700; padding: 2px 7px; border-radius: 999px; white-space: nowrap; }
.kp-origin.auto { background: var(--brand-soft); color: var(--brand-deep); }
.kp-origin.manual { background: var(--bg-page); color: var(--text-secondary); }
.kp-input { min-width: 0; border: 1px solid transparent; background: var(--bg-card); color: var(--text-primary); padding: .42rem .55rem; border-radius: 7px; font-size: 13px; }
.kp-input:focus { border-color: var(--brand-deep-2); outline: none; box-shadow: 0 0 0 3px rgba(170, 223, 204, 0.35); }
.kp-actions { display: inline-flex; gap: 3px; }
.kp-btn {
  display: grid; place-items: center; width: 28px; height: 28px; padding: 0;
  border: 1px solid var(--separator); border-radius: 7px; background: var(--bg-card); color: var(--text-secondary); cursor: pointer;
}
.kp-btn:hover:not(:disabled) { border-color: var(--brand); color: var(--brand-deep); background: var(--brand-soft); }
.kp-btn.danger:hover:not(:disabled) { border-color: rgba(255, 59, 48, 0.35); color: var(--danger-text); background: var(--danger-bg); }
.kp-btn:disabled { opacity: .35; cursor: not-allowed; }
.kp-add-row { display: flex; gap: .45rem; align-items: center; }
.kp-add-row input { flex: 1 1 auto; min-width: 0; }
.kp-empty { margin: 0; padding: 1rem; border: 1px dashed var(--border-strong); border-radius: 10px; text-align: center; color: var(--text-secondary); font-size: 13px; background: var(--bg-subtle); }
.kp-bulk { margin: 0; }
.kp-footer { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: .6rem; padding-top: .35rem; border-top: 1px solid var(--separator); }
@media (max-width: 520px) {
  .kp-card { grid-template-columns: auto minmax(0, 1fr); }
  .kp-origin { justify-self: start; }
  .kp-input { grid-column: 1 / -1; }
  .kp-actions { grid-column: 1 / -1; justify-content: flex-end; }
}
</style>
