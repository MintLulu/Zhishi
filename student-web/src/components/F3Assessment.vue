<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { api, message, RequestError } from '../api'
import { knowledgePoints, type KnowledgePoint } from '../materials'
import { usedSourceLabel, type UsedAiSource } from '../types'
import { hasQuotedPassage } from '../learning/evidence'
import type { AiPointComment, AiPointSuggestion, Recitation, SavedPreassessment } from '../types'

type AssessmentRecord = Pick<Recitation, 'id' | 'versionId' | 'revision'> & {
  aiResult?: {preassessment?: SavedPreassessment; chats?:SavedChat[]} | null
  reviewId?: string | null
  mode?: string
  body?: string
  text?: string
  supplementBody?: string | null
}
type RecordDetail = Recitation & {
  assessmentItems?:AssessmentItem[]
  flow?: string | null
  body?: string
  stage?: 'DRAFT' | 'SUPPLEMENT' | 'ASSESS' | 'COMPLETE'
  supplementBody?: string | null
}
const props = defineProps<{ record: AssessmentRecord }>()
const emit = defineEmits<{ completed: [record: RecordDetail]; assessed: []; locate: [item:AiPointSuggestion] }>()

const ratingOptions = [
  { value: 'MASTERED', label: '已掌握' },
  { value: 'UNSURE', label: '存疑' },
  { value: 'MISSED', label: '遗漏' },
] as const
type Rating = (typeof ratingOptions)[number]['value']
type Choices = Partial<Record<string, Rating>>
type AssessmentItem = { knowledgePointId: string; result: Rating }
type AssessmentSnapshot = { items: AssessmentItem[]; revision: number }
type Suggestion = AiPointSuggestion
type Preassessment = { comments?:AiPointComment[]; usedSource?:UsedAiSource; feedback?: string; refreshAiSource?: boolean; available: boolean; revision: number; message?: string; items?: Suggestion[] }
type SavedChat = {question:string; message:string; usedSource?:UsedAiSource}
type ChatReply = { usedSource?:UsedAiSource; refreshAiSource?: boolean; available: boolean; revision: number; kind?: string; message?: string; knowledgePointId?: string; result?: Rating }
type Undo = { pointId: string; previous?: Rating }

const sourceLabels: Partial<Record<string, string>> = {
  INDEPENDENT: '独立首轮',
  SUPPLEMENT: '看词后的补充',
  HINT: '提示复述',
  NOT_FOUND: '未找到对应内容',
}
type Source = {source: 'PERSONAL' | 'CLASS'; enabled: boolean; provider?: string; classId?: string; className?: string; classConsent?: string}
const sources = ref<Source[]>([])
const sourceKey = ref('')
const feedback = ref('')
const preassessmentSource = ref('')
const chatHistory = ref<SavedChat[]>([])
const pendingChoice = ref<{id:string; result:Rating}>()
function keyOf(source: Source) { return source.source === 'PERSONAL' ? 'PERSONAL' : 'CLASS:' + source.classId }
const chosenSource = computed(() => sources.value.find(s => keyOf(s) === sourceKey.value))
function sourceName(s: Source) { return [s.source === 'PERSONAL' ? '个人配置' : '班级 · ' + (s.className || s.classId), s.provider].filter(Boolean).join(' · ') }
async function loadSources(initial = false) {
  try {
    const data = await api<Partial<Source> & {options?: Source[]}>(recordPath + '/ai-source')
    if (!active) return
    const enabled = (data.options ?? []).filter(s => s.enabled && (s.source === 'PERSONAL' || (s.classId && s.classConsent)))
    sources.value = enabled
    const preferred = enabled.find(s => s.source === data.source && (s.source === 'PERSONAL' || s.classId === data.classId))
    sourceKey.value = initial && preferred ? keyOf(preferred) : ''
  } catch { if (active) { sources.value = []; sourceKey.value = '' } }
}
function sourceFields() {
  const s = chosenSource.value
  if (!s) return
  return s.source === 'CLASS' ? {source:s.source, classId:s.classId, classConsent:s.classConsent} : {source:s.source}
}
const points = ref<KnowledgePoint[]>([])
const selected = ref<Choices>({})
const persisted = ref<Choices>({})
const suggestions = ref<Partial<Record<string, Suggestion>>>({})
const preserved = ref<Choices>({})
const comments = ref<Record<string,string>>({})
const revision = ref(props.record.revision)
const loading = ref(true)
const busy = ref(false)
const conflict = ref(false)
const preassessing = ref(false)
const chatting = ref(false)
const error = ref('')
const status = ref('')
const preassessmentNotice = ref('')
const chatNotice = ref('')
const target = ref('')
const chatInput = ref('')
const chatReply = ref<{ message: string; change?: string }>()
const undo = ref<Undo>()

const recordPath = '/recitations/' + props.record.id
const edits = new Map<string, number>()
let edit = 0
let epoch = 0
let active = true
let autoTriggered = false

const allSelected = computed(() => points.value.length > 0 && points.value.every(point => selected.value[point.id]))
const selectedCount = computed(() => points.value.filter(point => selected.value[point.id]).length)
const previousChoices = computed(() => points.value.filter(point => preserved.value[point.id]))
const changed = computed(() => points.value.some(point => selected.value[point.id] !== persisted.value[point.id]))

function isRating(value: unknown): value is Rating {
  return ratingOptions.some(option => option.value === value)
}
function ratingLabel(value: Rating | undefined) {
  return ratingOptions.find(option => option.value === value)?.label ?? '待评'
}
function choices(items: AssessmentItem[]): Choices {
  const knownPoints = new Set(points.value.map(point => point.id))
  return Object.fromEntries(items
    .filter(item => knownPoints.has(item.knowledgePointId) && isRating(item.result))
    .map(item => [item.knowledgePointId, item.result]))
}
function selections(): AssessmentItem[] {
  return points.value.flatMap(point => {
    const result = selected.value[point.id]
    return result ? [{knowledgePointId: point.id, result}] : []
  })
}
function setChoice(pointId: string, result?: Rating) {
  if (pendingChoice.value?.id === pointId) pendingChoice.value = undefined
  edits.set(pointId, ++edit)
  if (undo.value?.pointId === pointId) undo.value = undefined
  if (result === undefined) delete selected.value[pointId]
  else selected.value[pointId] = result
  delete preserved.value[pointId]
}
function markConflict(detail = '自评已在其他设备更新。当前选择已保留，请重新加载后核对。') {
  conflict.value = true
  error.value = detail
}
function handleError(reason: unknown, aiFallback?: (notice: string) => void) {
  if (reason instanceof RequestError && reason.status === 409) markConflict()
  else if (aiFallback) aiFallback(manualNotice(message(reason)))
  else error.value = message(reason)
}
function manualNotice(detail?: string) {
  const notice = detail?.trim()
  if (!notice) return 'AI 暂不可用，可继续手选。'
  return /手选|手评/.test(notice) ? notice : notice.replace(/[。．]$/, '') + '，可继续手选。'
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const [knownPoints, snapshot] = await Promise.all([
      knowledgePoints(props.record.versionId),
      api<AssessmentSnapshot>(recordPath + '/assessments'),
    ])
    if (!active) return
    points.value = knownPoints
    persisted.value = choices(snapshot.items)
    selected.value = {...persisted.value}
    if (snapshot.revision !== props.record.revision) {
      markConflict()
      return
    }
    revision.value = snapshot.revision
    const prior = props.record.aiResult?.preassessment
    feedback.value = prior?.feedback || ''
    preassessmentSource.value = prior ? usedSourceLabel(prior.usedSource) : ''
    chatHistory.value = [...(props.record.aiResult?.chats ?? [])]
    let accepted: Suggestion[] = []
    if (prior) {
      accepted = displayAssessment(prior)
      for (const item of accepted) {
        const id = item.knowledgePointId
        if (!selected.value[id] && (edits.get(id) ?? 0) === 0) setChoice(id, item.result)
      }
    }
    await loadSources(true)
    if (!autoTriggered && !accepted.length && chosenSource.value) {
      autoTriggered = true
      void preassess()
    }
  } catch (reason) {
    if (active) handleError(reason)
  } finally {
    if (active) loading.value = false
  }
}

function usableSuggestion(item: Suggestion) {
  if (typeof item.quote !== 'string') return false
  if (item.result === 'MISSED') return item.source === 'NOT_FOUND' && item.quote === ''
  return hasQuotedPassage(props.record,item)
}
function displayAssessment(assessment:SavedPreassessment) {
  const latest:Record<string,Suggestion> = {}
  const notes:Record<string,string> = {}
  const known = new Set(points.value.map(point=>point.id))
  for (const item of assessment.comments ?? []) {
    if (item && known.has(item.knowledgePointId) && typeof item.reason === 'string' && item.reason.trim()) notes[item.knowledgePointId]=item.reason
  }
  for (const item of assessment.items ?? []) {
    if (!item || !known.has(item.knowledgePointId) || !isRating(item.result) || typeof item.reason !== 'string' || !item.reason.trim()) continue
    if (usableSuggestion(item)) latest[item.knowledgePointId]=item
    else notes[item.knowledgePointId]=item.reason
  }
  suggestions.value=latest
  comments.value=notes
  return Object.values(latest)
}

function isCurrent(requested: number, token: number) {
  return active && !busy.value && !conflict.value && requested === revision.value && token === epoch
}
async function preassess() {
  if (preassessing.value || busy.value || conflict.value || !points.value.length) return
  const source = sourceFields()
  if (!source) return
  const requested = revision.value
  const token = epoch
  const atEdit = edit
  preassessing.value = true
  preassessmentNotice.value = ''
  try {
    const reply = await api<Preassessment>(recordPath + '/preassessment', 'POST', {revision: requested, ...source})
    if (!isCurrent(requested, token)) return
    if (reply.revision !== requested) return markConflict()
    if (!reply.available) {
      if (reply.refreshAiSource) void loadSources()
      preassessmentNotice.value = manualNotice(reply.message)
      return
    }
    feedback.value = reply.feedback || ''
    preassessmentSource.value = usedSourceLabel(reply.usedSource)
    emit('assessed')
    const accepted=displayAssessment(reply)
    for (const item of accepted) {
      const id=item.knowledgePointId
      if (!selected.value[id] && (edits.get(id) ?? 0) <= atEdit) setChoice(id,item.result)
    }
    if (!accepted.length) preassessmentNotice.value = '暂无可用的逐点评级，请手动选择。'
  } catch (reason) {
    if (isCurrent(requested, token)) handleError(reason, notice => { preassessmentNotice.value = notice })
  } finally {
    if (active) preassessing.value = false
  }
}

async function sendChat() {
  const input = chatInput.value.trim()
  if (!input || chatting.value || busy.value || conflict.value) return
  const requested = revision.value
  const token = epoch
  const atEdit = edit
  const source = sourceFields()
  if (!source || !target.value) return
  const pointId = target.value
  pendingChoice.value = undefined
  chatting.value = true
  chatNotice.value = ''
  try {
    const reply = await api<ChatReply>(recordPath + '/assessment-chat', 'POST', {
      revision: requested,
      message: input, ...source,
      selections: selections(),
      ...(pointId ? {targetKnowledgePointId: pointId} : {}),
    })
    if (!isCurrent(requested, token)) return
    if (reply.revision !== requested) return markConflict()
    if (target.value !== pointId) return
    if (!reply.available) {
      if (reply.refreshAiSource) void loadSources()
      chatNotice.value = manualNotice(reply.message)
      return
    }
    if (!reply.message?.trim() || !['EXPLAIN', 'CLARIFY', 'KEEP', 'CHANGE'].includes(reply.kind ?? '')) {
      chatNotice.value = manualNotice('AI 的回复无法使用')
      return
    }
    chatHistory.value.push({question:input,message:reply.message,usedSource:reply.usedSource})
    let change: string | undefined
    if (reply.kind === 'CHANGE') {
      const point = points.value.find(item => item.id === reply.knowledgePointId)
      if (!point || !isRating(reply.result) || (pointId && point.id !== pointId)) {
        chatNotice.value = manualNotice('AI 的改评与目标不符')
        return
      }
      if ((edits.get(point.id) ?? 0) > atEdit) {
        chatNotice.value = '这项已有新选择，已保留当前选择。'
        return
      }
      const previous = selected.value[point.id]
      change = point.pointText + '：' + ratingLabel(previous) + ' → ' + ratingLabel(reply.result)
      if (previous !== reply.result) {
        pendingChoice.value = {id:point.id, result:reply.result}
      }
    }
    chatReply.value = {message: reply.message, change}
    if (chatInput.value.trim() === input) chatInput.value = ''
  } catch (reason) {
    if (isCurrent(requested, token)) handleError(reason, notice => { chatNotice.value = notice })
  } finally {
    if (active) chatting.value = false
  }
}

watch(target, () => { pendingChoice.value = undefined; chatReply.value = undefined; chatNotice.value = ''; epoch++ })
watch(sourceKey, () => { pendingChoice.value = undefined; chatReply.value = undefined; epoch++ })
function acceptChat() {
  const choice = pendingChoice.value
  if (!choice || choice.id !== target.value || busy.value || conflict.value) return
  const previous = selected.value[choice.id]
  setChoice(choice.id, choice.result)
  undo.value = {pointId:choice.id, previous}
}
function undoChat() {
  const previous = undo.value
  if (!previous || busy.value || conflict.value) return
  setChoice(previous.pointId, previous.previous)
  undo.value = undefined
  status.value = '已撤销这次改评。'
}

function isComplete(record: RecordDetail) {
  return record.stage === 'COMPLETE' || record.state === 'COMPLETE' || record.state === 'COMPLETED'
}
async function finish() {
  try {
    const record = await api<RecordDetail>(recordPath + '/complete', 'POST', {
      revision: revision.value, items:selections(),
    })
    if (!active) return
    if (isComplete(record)) emit('completed', record)
    else markConflict('暂时无法确认是否完成。请重新加载自评核对。')
  } catch (reason) {
    if (!(reason instanceof RequestError) || (reason.status !== 0 && reason.status < 500)) throw reason
    try {
      const record = await api<RecordDetail>(recordPath)
      if (!active) return
      if (isComplete(record)) {
        const stored = choices(record.assessmentItems ?? [])
        if (selections().some(item => stored[item.knowledgePointId] !== item.result)) {
          return markConflict('这次复述已按另一组评分完成，请重新加载查看。')
        }
        emit('completed', record)
        return
      }
      if (record.revision !== revision.value || record.stage !== 'ASSESS') return markConflict()
    } catch {
      if (active) markConflict('暂时无法确认是否完成。请重新加载自评核对。')
      return
    }
    throw reason
  }
}
async function save(complete = false) {
  if (busy.value || conflict.value || (complete ? !allSelected.value : !changed.value)) return
  const requested = revision.value
  ++epoch
  busy.value = true
  error.value = ''
  status.value = ''
  try {
    if (complete) return await finish()
    const snapshot = await api<AssessmentSnapshot>(recordPath + '/assessments', 'PUT', {
      revision: requested, items: selections(),
    })
    if (!active) return
    if (snapshot.revision !== requested + 1) return markConflict()
    revision.value = snapshot.revision
    persisted.value = choices(snapshot.items)
    status.value = '自评已保存。确认完成后才更新薄弱点。'
  } catch (reason) {
    if (active) handleError(reason)
  } finally {
    if (active) busy.value = false
  }
}

async function reload() {
  if (busy.value) return
  ++epoch
  busy.value = true
  error.value = ''
  status.value = ''
  try {
    const record = await api<RecordDetail>(recordPath)
    if (!active) return
    if (isComplete(record)) {
      emit('completed', record)
      return
    }
    const snapshot = await api<AssessmentSnapshot>(recordPath + '/assessments')
    if (!active) return
    if (record.stage !== 'ASSESS' || record.revision !== snapshot.revision) return markConflict()
    const remote = choices(snapshot.items)
    const merged = {...remote}
    const displaced: Choices = {}
    for (const point of points.value) {
      const id = point.id
      const local = selected.value[id]
      if (local === undefined || local === persisted.value[id] || local === remote[id]) continue
      if (remote[id] === undefined) merged[id] = local
      else displaced[id] = local
    }
    selected.value = merged
    persisted.value = remote
    preserved.value = {...preserved.value, ...displaced}
    revision.value = snapshot.revision
    conflict.value = false
    undo.value = undefined
    status.value = '已加载服务端自评。请核对选择后继续。'
  } catch (reason) {
    if (active) handleError(reason)
  } finally {
    if (active) busy.value = false
  }
}

onMounted(() => void load())
onBeforeUnmount(() => { active = false })
</script>

<template>
  <section class="f3-assessment" aria-label="新版知识点自评">
    <div class="section-head">
      <h2>知识点自评</h2>
      <span v-if="points.length" class="pill blue">已评 {{ selectedCount }} / {{ points.length }}</span>
    </div>
    <p class="muted">可以逐项选择或核对 AI 建议。确认完成后，系统才会更新薄弱点。</p>
    <p v-if="loading" class="muted" role="status">正在加载知识点和自评…</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <div v-if="conflict" class="actions">
      <button type="button" class="secondary" :disabled="busy" @click="reload">重新加载自评</button>
    </div>
    <div v-else-if="!loading && !points.length">
      <p v-if="!error" class="muted">该版本缺少可评知识点。</p>
      <button type="button" class="secondary" :disabled="busy" @click="load">重新加载知识点</button>
    </div>
    <template v-if="points.length">
      <div v-if="previousChoices.length" class="prior-choices">
        <strong>冲突前的未保存选择</strong>
        <ul>
          <li v-for="point in previousChoices" :key="point.id">
            {{ point.pointText }}：{{ ratingLabel(preserved[point.id]) }}
          </li>
        </ul>
      </div>
      <label v-if="sources.length">本次 AI 来源
        <select v-model="sourceKey" :disabled="busy || chatting || preassessing">
          <option value="">请选择来源</option>
          <option v-for="s in sources" :key="keyOf(s)" :value="keyOf(s)">{{ sourceName(s) }}</option>
        </select>
      </label>
      <p v-if="chosenSource" class="muted">复述结束后会自动评估，也可以重新获取；发送后本次复述和知识点会通过 Dify 发给所选服务。</p>
      <p v-else class="muted">可直接手动评估全部知识点。</p>
      <p v-if="preassessmentSource" class="muted">本次预评使用：{{ preassessmentSource }}</p>
      <p v-if="feedback" class="pre">{{ feedback }}</p>
      <div class="actions">
        <button type="button" class="secondary" :disabled="!chosenSource || preassessing || busy || conflict" @click="preassess">
          {{ preassessing ? '正在获取逐点预评…' : '获取 AI 逐点评估' }}
        </button>
      </div>
      <p v-if="preassessmentNotice" class="muted" role="status">{{ preassessmentNotice }}</p>
      <fieldset v-for="point in points" :key="point.id" class="point-rating">
        <legend>{{ point.pointText }}</legend>
        <div v-if="suggestions[point.id]" class="ai-evidence">
          <p>AI 建议：{{ ratingLabel(suggestions[point.id]?.result) }} · {{ sourceLabels[suggestions[point.id]?.source ?? ''] }}</p>
          <p>{{ suggestions[point.id]?.reason }}</p>
          <blockquote v-if="suggestions[point.id]?.quote">{{ suggestions[point.id]?.quote }}</blockquote>
          <button v-if="hasQuotedPassage(record,suggestions[point.id]!)" type="button" class="link" @click="emit('locate',suggestions[point.id]!)">定位原句</button>
        </div>
        <div v-else-if="comments[point.id]" class="ai-evidence"><p>{{ comments[point.id] }}</p><small>文字反馈 · 请手动评级</small></div>
        <div class="actions">
          <button v-for="option in ratingOptions" :key="option.value" type="button" class="secondary"
            :aria-pressed="selected[point.id] === option.value" :disabled="busy"
            @click="setChoice(point.id, option.value)">{{ option.label }}</button>
        </div>
      </fieldset>
      <details v-if="chatHistory.length"><summary>已保存的讨论及来源（{{ chatHistory.length }}）</summary>
        <div v-for="(entry,index) in chatHistory" :key="index"><p>{{ entry.question }}</p><p>{{ entry.message }}</p><small>{{ usedSourceLabel(entry.usedSource) }}</small></div>
      </details>
      <form class="chat" @submit.prevent="sendChat">
        <label>改评目标
          <select v-model="target" :disabled="busy || conflict">
            <option value="">请选择要讨论的知识点</option>
            <option v-for="point in points" :key="point.id" :value="point.id">{{ point.pointText }}</option>
          </select>
        </label>
        <label>给 AI 的文字
          <textarea v-model="chatInput" rows="2" maxlength="2000" :disabled="busy || conflict"
            placeholder="例如：请把第一个知识点改为存疑"></textarea>
        </label>
        <div class="actions">
          <button type="submit" class="secondary" :disabled="busy || conflict || chatting || !chatInput.trim() || !target || !chosenSource">
            {{ chatting ? '正在改评…' : '发送改评' }}
          </button>
          <button v-if="undo" type="button" class="secondary" :disabled="busy || conflict" @click="undoChat">撤销改评</button>
        </div>
        <p v-if="chatNotice" class="muted" role="status">{{ chatNotice }}</p>
        <div v-if="chatReply" class="ai-evidence" aria-live="polite">
          <p>{{ chatReply.message }}</p>
          <small>本次讨论使用：{{ usedSourceLabel(chatHistory.at(-1)?.usedSource) }}</small>
          <p v-if="chatReply.change">{{ chatReply.change }}</p>
          <button v-if="pendingChoice" type="button" class="secondary" :disabled="busy || conflict" @click="acceptChat">采纳这项建议</button>
        </div>
      </form>
      <p v-if="record.reviewId" class="muted">已掌握的知识点也会安排后续巩固。</p>
      <div class="actions">
        <button type="button" class="secondary" :disabled="busy || conflict || !changed" @click="save()">保存自评</button>
        <button type="button" class="primary" :disabled="busy || conflict || !allSelected" @click="save(true)">确认并完成</button>
      </div>
      <p v-if="status" role="status" class="muted">{{ status }}</p>
    </template>
  </section>
</template>

<style scoped>
.f3-assessment, .chat {
  display: grid;
  gap: 0.75rem;
}
.f3-assessment { margin-block: 1rem; }
.f3-assessment p { margin-block: 0.25rem; }
.point-rating, .chat, .prior-choices {
  min-inline-size: 0;
  margin: 0;
  padding: 0.75rem;
  border: 1px solid var(--line);
  border-radius: 0.7rem;
}
.point-rating legend {
  max-inline-size: 100%;
  padding-inline: 0.3rem;
  overflow-wrap: anywhere;
  font-weight: 700;
}
.point-rating button[aria-pressed='true'] {
  border-color: var(--accent);
  box-shadow: inset 0 0 0 1px var(--accent);
  font-weight: 700;
}
.ai-evidence { overflow-wrap: anywhere; margin-block: 0.25rem; }
.ai-evidence blockquote {
  border-inline-start: 0.2rem solid var(--accent);
  margin: 0.25rem 0 0.5rem;
  padding-inline-start: 0.65rem;
}
</style>
