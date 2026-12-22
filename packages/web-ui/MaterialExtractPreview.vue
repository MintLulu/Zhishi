<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ExtractRunner, isAbort, joinBlocks, EXTRACT_ACCEPT } from '../web-api/extract'
import type { ExtractBatch, ExtractBlock, ExtractMode } from '../web-api/extract'

const props = defineProps<{
  disabled?: boolean
  extract: (file: File, mode: ExtractMode, offset: number, signal: AbortSignal) => Promise<ExtractBatch>
}>()
const content = defineModel<string>('content', { required: true })
const title = defineModel<string>('title', { required: true })
const mode = defineModel<ExtractMode>('mode', { default: 'AUTO' })
const busy = defineModel<boolean>('busy', { default: false })
const emit = defineEmits<{ 'auto-parse': [file: File]; source: [name: string] }>()

const inputRef = ref<HTMLInputElement>()
const fileName = ref('')
const blocks = ref<ExtractBlock[]>([])
const warnings = ref<string[]>([])
const error = ref('')
const parsing = ref(false)
const applied = ref(false)
const confirming = ref(false)
let fileRef: File | undefined
let runner: ExtractRunner | undefined
let controller: AbortController | undefined
let generation = 0

const modeOptions: { value: ExtractMode; label: string }[] = [
  { value: 'AUTO', label: 'AUTO · 自动（正文 + 图片）' },
  { value: 'HANDWRITING', label: 'HANDWRITING · 手写' },
  { value: 'BOARD', label: 'BOARD · 板书' },
]

const previewBlocks = computed(() => blocks.value)
const hasBlocks = computed(() => blocks.value.some(block => block.text.length > 0))
// 旧版服务端（Java/OCR 未升级）不返回 continuation，标记为 true 时提示预览仅为近似结果。
const legacyContinuation = computed(() =>
  blocks.value.some(block => block.text.length > 0 && (block.continuation === undefined || block.continuation === null)),
)
const tooLong = computed(() => content.value.length > 160000)

function pick() {
  if (!props.disabled && inputRef.value) {
    inputRef.value.value = ''
    inputRef.value.click()
  }
}

function abort() {
  generation++
  controller?.abort()
  controller = undefined
}

function resetPreview() {
  abort()
  runner = undefined
  fileRef = undefined
  fileName.value = ''
  blocks.value = []
  warnings.value = []
  error.value = ''
  parsing.value = false
  busy.value = false
  applied.value = false
}

function deriveTitle(file: File, list: ExtractBlock[]): string {
  const heading = /^#{1,6}[ \t]+(.+)$/m.exec(list[0]?.text || '')
  return (heading?.[1] || file.name.replace(/\.[^.]*$/, '')).trim().slice(0, 160)
}

async function run() {
  if (!fileRef) return
  const file = fileRef
  const request = ++generation
  controller = new AbortController()
  if (!runner) runner = new ExtractRunner(file, mode.value, props.extract)
  parsing.value = true
  busy.value = true
  error.value = ''
  try {
    await runner.run(controller.signal, (state) => {
      if (request === generation) {
        blocks.value = state.blocks
        warnings.value = state.warnings
      }
    })
    if (request !== generation) return
    blocks.value = runner.blocks
    warnings.value = runner.warnings
    if (!hasBlocks.value) {
      error.value = '未提取到正文，请检查文件内容或换用更清晰的扫描件。'
      return
    }
    applied.value = false
    if (!title.value.trim()) title.value = deriveTitle(file, blocks.value)
    emit('source', file.name.slice(0, 120))
    if (/\.(pdf|docx|pptx)$/i.test(file.name)) emit('auto-parse', file)
  } catch (cause) {
    if (request !== generation) return
    if (cause instanceof Error && cause.name === 'ExtractCancelled') return
    if (isAbort(cause)) return
    // 失败保留已取得的块与警告，允许从失败 offset 重试；不覆盖用户已校对正文。
    if (runner) {
      blocks.value = runner.blocks
      warnings.value = runner.warnings
    }
    error.value = runner?.error || (cause instanceof Error ? cause.message : '解析失败，请稍后重试。')
  } finally {
    if (request === generation) {
      parsing.value = false
      busy.value = false
    }
  }
}

function retry() {
  if (parsing.value || !fileRef) return
  if (runner?.done) runner = undefined
  void run()
}

function cancel() {
  abort()
  parsing.value = false
  busy.value = false
}

function clearFile() {
  resetPreview()
}

function applyContent() {
  if (!hasBlocks.value || parsing.value) return
  const next = joinBlocks(blocks.value)
  // 已有正文且内容与解析结果不同时，先确认覆盖，避免丢失手工编辑。
  if (content.value && content.value !== next) {
    confirming.value = true
    return
  }
  doApply()
}

function doApply() {
  content.value = joinBlocks(blocks.value)
  applied.value = true
  confirming.value = false
}

function cancelApply() {
  confirming.value = false
}

async function onFile(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  resetPreview()
  fileRef = file
  fileName.value = file.name
  await run()
}

// 切换解析模式视为新一次解析：同一文件 + 新模式从头开始（不覆盖已校对正文，中止旧请求）。
watch(mode, () => {
  if (fileRef) {
    abort()
    runner = undefined
    void run()
  }
})

onBeforeUnmount(() => {
  generation++
  controller?.abort()
  parsing.value = false
  busy.value = false
})
</script>

<template>
  <div class="extract-preview">
    <div class="file-row">
      <button type="button" class="secondary" :disabled="disabled" @click="pick">选择文件</button>
      <span class="file-name" :class="{ muted: !fileName }" role="status">{{ fileName || '未选择文件' }}</span>
      <button v-if="parsing" type="button" class="link" @click="cancel">取消解析</button>
      <button v-else-if="fileName" type="button" class="link" :disabled="disabled" @click="clearFile">清除</button>
    </div>
    <input ref="inputRef" class="sr-only" type="file" tabindex="-1" :accept="EXTRACT_ACCEPT" :disabled="disabled" aria-label="课件文件" @change="onFile" />

    <label class="mode-field">解析模式
      <select v-model="mode" :disabled="disabled || !fileName" aria-label="解析模式">
        <option v-for="option in modeOptions" :key="option.value" :value="option.value">{{ option.label }}</option>
      </select>
    </label>

    <p v-if="parsing" class="muted" role="status">正在解析课件，请稍候（可随时取消或重新选择文件）…</p>

    <p v-if="!parsing && hasBlocks && (warnings.length || blocks.some(block => block.reviewLines?.length))" class="hint" role="status">
      已提取正文，部分内容需要人工校对。请检查下方标注和提示，应用后可在正文中修改。
    </p>
    <div v-if="previewBlocks.length" class="preview-list">
      <article v-for="(block, index) in previewBlocks" :key="index" class="block">
        <div class="block-head">
          <strong>{{ block.source || block.kind }}</strong>
          <span class="badge">{{ block.kind }}</span>
          <span v-if="block.confidence != null" class="muted">置信度 {{ Math.round(block.confidence * 100) }}%</span>
        </div>
        <p class="block-text">{{ block.text }}</p>
        <p v-if="block.reviewLines?.length" class="hint">建议校对第 {{ block.reviewLines.join('、') }} 行</p>
      </article>
    </div>

    <ul v-if="warnings.length" class="warnings">
      <li v-for="(warning, index) in warnings" :key="index" class="muted" role="status">{{ warning }}</li>
    </ul>

    <p v-if="legacyContinuation" class="hint" role="status">当前服务端未返回续段标记，跨批长文可能被额外换行。请同步升级服务端并重新解析以获得精确结果。</p>

    <div class="apply-row">
      <button type="button" class="secondary" :disabled="!hasBlocks || parsing" @click="applyContent">
        {{ applied ? '已应用到正文' : '应用识别文本到正文' }}
      </button>
      <template v-if="confirming">
        <span class="muted">正文已有内容，应用将覆盖，确认覆盖？</span>
        <button type="button" class="danger" @click="doApply">确认覆盖</button>
        <button type="button" class="link" @click="cancelApply">取消</button>
      </template>
    </div>

    <p v-if="tooLong" class="hint" role="status">正文已超过 160000 字符，请拆分后分次导入，否则无法保存。</p>

    <p v-if="error" class="error" role="alert">
      {{ error }}
      <button v-if="fileRef" type="button" class="link" :disabled="parsing" @click="retry">重试</button>
    </p>
  </div>
</template>

<style scoped>
.extract-preview { display: grid; gap: .55rem; margin: 14px 0; font-size: 13px; }
.file-row { display: flex; flex-wrap: wrap; align-items: center; gap: .5rem; }
.file-name { min-width: 0; overflow-wrap: anywhere; font-weight: 500; color: var(--ui-ink); }
.file-name.muted { font-weight: 500; }
.sr-only { position: absolute; width: 1px; height: 1px; padding: 0; margin: -1px; overflow: hidden; clip: rect(0,0,0,0); white-space: nowrap; border: 0; }
.mode-field { display: grid; gap: .25rem; }
.preview-list { display: grid; gap: .5rem; max-height: 260px; overflow: auto; border: 1px solid var(--ui-line); border-radius: var(--ui-radius-sm); padding: .55rem; background: var(--ui-surface-subtle); }
.block { border-bottom: 1px dashed var(--ui-line); padding-bottom: .45rem; }
.block:last-child { border-bottom: 0; padding-bottom: 0; }
.block-head { display: flex; flex-wrap: wrap; align-items: center; gap: .4rem; }
.badge { font-size: 11px; padding: 1px 7px; border-radius: 999px; background: var(--ui-primary-soft); color: var(--ui-primary-strong); }
.block-text { margin: .3rem 0 0; white-space: pre-wrap; overflow-wrap: anywhere; color: var(--ui-ink); }
.hint { color: #a16207; }
.warnings { margin: 0; padding-left: 1.1rem; }
.apply-row { display: flex; flex-wrap: wrap; align-items: center; gap: .5rem; }
.danger { background: #b3261e; color: #fff; border: 0; border-radius: var(--ui-radius-sm); padding: .45rem .8rem; cursor: pointer; }
.error { margin: 0; }
</style>
