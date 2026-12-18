<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { ArrowLeft, Check, HelpCircle, Lightbulb, MessageCircle, SkipForward, Sparkles, Square, Trash2 } from 'lucide-vue-next'
import { api, dateLabel, message, newId, RequestError } from '../api'
import { usedSourceLabel, type UsedAiSource } from '../types'

type Rating = 'MASTERED' | 'UNSURE' | 'MISSED'
type Course = { id: string; title: string; archived?: boolean }
type ScopeMaterial = { chapterTitle: string; materialId: string; versionId: string; title: string; version: number; pointCount: number }
type Scope = { course: Course; materials: ScopeMaterial[]; unavailable: number; pointCount: number; totalPoints: number; truncated: boolean; ready: boolean }
type SessionItem = { id: string; courseId: string; courseTitle: string; state: string; pointCount: number; done: number; updated: string }
type Point = {
  seq: number; state: 'PENDING' | 'ASKED' | 'ANSWERED' | 'SKIPPED'; materialTitle: string; pointText?: string
  aiResult: Rating | null; aiReason: string | null; aiConfidence: 'HIGH' | 'MEDIUM' | 'LOW' | null; aiEvidence: number[]; finalResult: Rating | null
}
type Detail = SessionItem & { revision: number; currentSeq: number | null; truncated: boolean; aiSource: UsedAiSource | null; failure: string | null; points: Point[]; notice?: string }
type Message = { seq: number; role: 'TUTOR' | 'STUDENT' | 'SYSTEM'; kind: string; pointSeq: number | null; content: string; ai: boolean; created: string }
type Action = 'ANSWER' | 'CLARIFY' | 'HINT' | 'SKIP'

const props = defineProps<{ sessionId?: string }>()
const emit = defineEmits<{ open: [id: string | null] }>()

const ratingLabel: Record<Rating, string> = { MASTERED: '已掌握', UNSURE: '存疑', MISSED: '遗漏' }
const ratingOptions = (['MASTERED', 'UNSURE', 'MISSED'] as Rating[]).map(value => ({ value, label: ratingLabel[value] }))
const confidenceLabel = { HIGH: '高', MEDIUM: '中', LOW: '低' } as const
const stateLabel: Record<string, string> = { IN_PROGRESS: '进行中', ENDED: '已结束', EVALUATING: '待核对', COMPLETED: '已完成', FAILED: '评估未完成' }
const pointStateLabel = { PENDING: '未问', ASKED: '当前', ANSWERED: '已答', SKIPPED: '已跳过' } as const

const courses = ref<Course[]>([])
const courseId = ref('')
const scope = ref<Scope | null>(null)
const history = ref<SessionItem[]>([])
const detail = ref<Detail | null>(null)
const messages = ref<Message[]>([])
const draft = ref('')
const choices = ref<Record<number, Rating>>({})
const busy = ref(false)
const error = ref('')
const notice = ref('')
const chat = ref<HTMLElement | null>(null)
let pending: { requestId: string; action: Action; content: string; seq: number | null } | null = null
let startRequest: { courseId: string; requestId: string } | null = null

const evaluable = computed(() => detail.value?.points.filter(p => p.state === 'ANSWERED' || p.state === 'SKIPPED') ?? [])
const assessing = computed(() => detail.value && ['EVALUATING', 'FAILED'].includes(detail.value.state))
const current = computed(() => detail.value?.points.find(p => p.seq === detail.value?.currentSeq))
const allChosen = computed(() => evaluable.value.length > 0 && evaluable.value.every(p => choices.value[p.seq]))
const changedCount = computed(() => evaluable.value.filter(p => p.aiResult && (p.finalResult ?? choices.value[p.seq]) !== p.aiResult).length)

const autoEvaluated = new Set<string>()
async function maybeAutoEvaluate() {
  const item = detail.value
  if (!item || item.state !== 'ENDED' || busy.value) return
  if (!evaluable.value.length) return
  if (item.points.some(p => (p.state === 'ANSWERED' || p.state === 'SKIPPED') && (p.aiResult || p.finalResult))) return
  if (autoEvaluated.has(item.id)) return
  autoEvaluated.add(item.id)
  await evaluate()
}

async function run(task: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try { await task() } catch (e) {
    error.value = e instanceof RequestError && e.status === 409 ? message(e) + '（已刷新为最新状态）' : message(e)
    if (e instanceof RequestError && e.status === 409 && detail.value) await reload(detail.value.id)
  } finally {
    busy.value = false
    if (detail.value?.state === 'ENDED') setTimeout(() => { void maybeAutoEvaluate() }, 0)
  }
}

async function loadHome() {
  courses.value = (await api<Course[]>('/library/courses?archived=false')).filter(c => !c.archived)
  history.value = (await api<{ items: SessionItem[] }>('/exam-sessions')).items
}

async function pickCourse() {
  scope.value = null
  if (!courseId.value) return
  await run(async () => { scope.value = await api<Scope>('/exam-sessions/scope?courseId=' + encodeURIComponent(courseId.value)) })
}

function start() {
  return run(async () => {
    // 同一课程的重试复用 requestId，避免网络重发生成两个会话。
    if (!startRequest || startRequest.courseId !== courseId.value) startRequest = { courseId: courseId.value, requestId: newId() }
    const created = await api<Detail>('/exam-sessions', 'POST', startRequest)
    startRequest = null
    emit('open', created.id)
  })
}

async function reload(id: string) {
  const loaded = await api<Detail>('/exam-sessions/' + id)
  detail.value = loaded
  choices.value = Object.fromEntries(loaded.points.filter(p => p.finalResult || p.aiResult)
    .map(p => [p.seq, (p.finalResult ?? p.aiResult) as Rating]))
  const all: Message[] = []
  for (let after = 0, more = true; more;) {
    const page = await api<{ items: Message[]; hasMore: boolean }>(`/exam-sessions/${id}/messages?after=${after}&limit=100`)
    all.push(...page.items)
    more = page.hasMore && page.items.length > 0
    after = page.items.at(-1)?.seq ?? after
  }
  messages.value = all
  scrollChat()
}

function scrollChat() {
  nextTick(() => { if (chat.value) chat.value.scrollTop = chat.value.scrollHeight })
}

function send(action: Action) {
  const content = draft.value.trim()
  if (action === 'ANSWER' && !content) { error.value = '请先写下你的回答'; return }
  return run(async () => {
    const seq = detail.value!.currentSeq
    if (!pending || pending.action !== action || pending.content !== content || pending.seq !== seq) pending = { requestId: newId(), action, content, seq }
    const reply = await api<{ messages: Message[]; session: Detail }>(`/exam-sessions/${detail.value!.id}/turns`, 'POST', pending)
    pending = null
    draft.value = ''
    messages.value.push(...reply.messages.filter(m => !messages.value.some(old => old.seq === m.seq)))
    detail.value = reply.session
    scrollChat()
  })
}

function end() {
  return run(async () => { detail.value = await api<Detail>(`/exam-sessions/${detail.value!.id}/end`, 'POST') ; await reload(detail.value.id) })
}

function evaluate() {
  return run(async () => {
    const result = await api<Detail>(`/exam-sessions/${detail.value!.id}/evaluate`, 'POST', {})
    notice.value = result.notice ?? ''
    await reload(result.id)
  })
}

const items = () => evaluable.value.filter(p => choices.value[p.seq]).map(p => ({ seq: p.seq, result: choices.value[p.seq] }))

function saveDraft() {
  return run(async () => {
    detail.value = await api<Detail>(`/exam-sessions/${detail.value!.id}/assessment`, 'PUT', { revision: detail.value!.revision, items: items() })
    notice.value = '已保存修正，可稍后再确认。'
  })
}

function confirm() {
  return run(async () => {
    detail.value = await api<Detail>(`/exam-sessions/${detail.value!.id}/confirm`, 'POST', { revision: detail.value!.revision, items: items() })
    notice.value = '已确认。最终结果已写入复习计划和薄弱点。'
  })
}

function remove() {
  if (!detail.value || !window.confirm('删除这次备考记录？已确认的复习安排会保留。')) return
  return run(async () => { await api(`/exam-sessions/${detail.value!.id}`, 'DELETE'); emit('open', null) })
}

function locate(seq: number) {
  const target = document.getElementById('exam-msg-' + seq)
  target?.scrollIntoView({ block: 'center', behavior: 'smooth' })
  target?.classList.add('flash')
  setTimeout(() => target?.classList.remove('flash'), 1600)
}

onMounted(() => run(async () => {
  if (props.sessionId) await reload(props.sessionId)
  else await loadHome()
}))
</script>

<template>
  <div class="page-title">
    <div><h1>课程备考</h1><p>AI 按课程逐个知识点提问，答完后给出掌握建议，由你核对确认。</p></div>
    <div class="actions compact">
      <button v-if="detail" class="secondary" @click="emit('open', null)"><ArrowLeft :size="16" /> 备考列表</button>
      <a class="secondary" href="#recite">返回知识复述</a>
    </div>
  </div>
  <p v-if="error" class="error" role="alert">{{ error }}</p>
  <p v-if="notice" class="notice" role="status">{{ notice }}</p>

  <div v-if="!detail" class="split-layout">
    <section class="panel">
      <div class="section-head"><h2>选择课程</h2></div>
      <label>知识库课程
        <select v-model="courseId" :disabled="busy" @change="pickCourse">
          <option value="">请选择课程</option>
          <option v-for="course in courses" :key="course.id" :value="course.id">{{ course.title }}</option>
        </select>
      </label>
      <p v-if="!courses.length" class="empty">知识库里还没有课程，可先到<a href="#library">知识库</a>建立课程并挂上材料。</p>
      <template v-if="scope">
        <p class="muted">共 {{ scope.materials.length }} 份材料、{{ scope.totalPoints }} 个知识点（逐字相同的已合并）<template v-if="scope.truncated">，本次只考前 {{ scope.pointCount }} 个</template>。</p>
        <p v-if="scope.unavailable" class="muted">{{ scope.unavailable }} 份材料已不可访问，不计入本次备考。</p>
        <ul class="exam-materials">
          <li v-for="item in scope.materials" :key="item.versionId"><strong>{{ item.title }}</strong><small>{{ item.chapterTitle }} · V{{ item.version }} · {{ item.pointCount }} 个知识点</small></li>
        </ul>
        <p v-if="!scope.ready" class="empty">这门课程的材料还没有知识点，暂时不能开始备考。</p>
        <button class="primary" :disabled="busy || !scope.ready" @click="start"><Sparkles :size="16" /> 开始备考</button>
      </template>
    </section>
    <section class="panel">
      <div class="section-head"><h2>备考记录</h2></div>
      <p v-if="!history.length" class="empty">还没有备考记录。</p>
      <button v-for="item in history" :key="item.id" class="material-row selectable" @click="emit('open', item.id)">
        <span class="motion-icon cyan"><MessageCircle :size="18" /></span>
        <span><strong>{{ item.courseTitle }}</strong><small>{{ dateLabel(item.updated) }} · {{ stateLabel[item.state] }} · 已答 {{ item.done }} / {{ item.pointCount }}</small></span>
      </button>
    </section>
  </div>

  <div v-else class="exam-layout">
    <section class="panel exam-chat-panel">
      <div class="section-head">
        <h2>{{ detail.courseTitle }}</h2>
        <span class="pill" :class="detail.state === 'COMPLETED' ? 'cyan' : 'blue'">{{ stateLabel[detail.state] }}</span>
      </div>
      <p class="muted">进度 {{ detail.done }} / {{ detail.pointCount }}<template v-if="detail.aiSource"> · AI 来源：{{ usedSourceLabel(detail.aiSource) }}</template><template v-else> · 未使用 AI（内置模板）</template></p>
      <div ref="chat" class="exam-chat" aria-live="polite">
        <div v-for="item in messages" :id="'exam-msg-' + item.seq" :key="item.seq" class="bubble" :class="item.role.toLowerCase()">
          <small>#{{ item.seq }} · {{ item.role === 'STUDENT' ? '我' : item.role === 'TUTOR' ? (item.ai ? 'AI 导师' : '导师（模板）') : '系统' }}<template v-if="item.pointSeq"> · 第 {{ item.pointSeq }} 题</template></small>
          <p>{{ item.content }}</p>
        </div>
      </div>
      <template v-if="detail.state === 'IN_PROGRESS'">
        <p v-if="current" class="muted">当前第 {{ current.seq }} 题 · 来自《{{ current.materialTitle }}》</p>
        <textarea v-model="draft" rows="4" maxlength="4000" placeholder="用自己的话回答；也可以先追问题目意思" :disabled="busy"></textarea>
        <div class="actions compact">
          <button class="primary" :disabled="busy || !draft.trim()" @click="send('ANSWER')"><Check :size="16" /> 作答</button>
          <button class="secondary" :disabled="busy || !draft.trim()" @click="send('CLARIFY')"><HelpCircle :size="16" /> 追问</button>
          <button class="secondary" :disabled="busy" @click="send('HINT')"><Lightbulb :size="16" /> 要提示</button>
          <button class="secondary" :disabled="busy" @click="send('SKIP')"><SkipForward :size="16" /> 跳过</button>
          <button class="link" :disabled="busy" @click="end"><Square :size="14" /> 结束备考</button>
        </div>
      </template>
      <template v-else-if="detail.state === 'ENDED'">
        <p v-if="!evaluable.length" class="muted">本次没有可评估知识点，可直接删除记录。</p>
        <div v-else class="actions compact">
          <button class="primary" :disabled="busy" @click="evaluate"><Sparkles :size="16" /> {{ busy ? '评估中…' : 'AI 掌握评估' }}</button>
        </div>
      </template>
    </section>

    <section class="panel">
      <div class="section-head">
        <h2>{{ assessing || detail.state === 'COMPLETED' ? '掌握评估' : '知识点' }}</h2>
        <button class="link danger" :disabled="busy" @click="remove"><Trash2 :size="14" /> 删除</button>
      </div>
      <p v-if="detail.failure && detail.state === 'FAILED'" class="error">{{ detail.failure }}</p>
      <p v-if="assessing" class="muted">AI 建议仅供参考，可逐点改判；确认后最终结果才会进入复习计划。<template v-if="changedCount"> 已改判 {{ changedCount }} 处。</template></p>
      <div v-for="point in detail.points" :key="point.seq" class="assessment assessment-card"
           :class="choices[point.seq] ? 'rated-' + choices[point.seq].toLowerCase() : ''">
        <div class="assessment-label">
          <span class="point-no">{{ String(point.seq).padStart(2, '0') }}</span>
          <strong>{{ point.pointText ?? '（答完后显示原文）' }}</strong>
          <small class="pill">{{ pointStateLabel[point.state] }}</small>
        </div>
        <template v-if="(assessing || detail.state === 'COMPLETED') && (point.state === 'ANSWERED' || point.state === 'SKIPPED')">
          <p v-if="point.aiResult" class="exam-suggestion">
            AI 建议：<b :class="'c-' + point.aiResult.toLowerCase()">{{ ratingLabel[point.aiResult] }}</b>
            <small v-if="point.aiConfidence">（置信度{{ confidenceLabel[point.aiConfidence] }}）</small>
            {{ point.aiReason }}
            <button v-for="seq in point.aiEvidence" :key="seq" class="link evidence" @click="locate(seq)">#{{ seq }}</button>
          </p>
          <p v-else class="exam-suggestion muted">暂无 AI 建议，请手动评定。</p>
          <p v-if="detail.state === 'COMPLETED'" class="exam-final">
            <template v-if="point.aiResult">{{ ratingLabel[point.aiResult] }} → </template>最终：<b :class="'c-' + (point.finalResult ?? '').toLowerCase()">{{ point.finalResult ? ratingLabel[point.finalResult] : '—' }}</b>
            <small v-if="point.aiResult && point.finalResult !== point.aiResult" class="pill">已改判</small>
          </p>
          <div v-else class="segments">
            <button v-for="option in ratingOptions" :key="option.value" :disabled="busy"
                    :class="[{ chosen: choices[point.seq] === option.value }, 'rate-' + option.value.toLowerCase()]"
                    @click="choices[point.seq] = option.value">{{ option.label }}</button>
          </div>
        </template>
      </div>
      <div v-if="assessing" class="actions compact">
        <button v-if="detail.state === 'FAILED'" class="secondary" :disabled="busy" @click="evaluate">重试 AI 评估</button>
        <button class="secondary" :disabled="busy" @click="saveDraft">保存修正</button>
        <button class="primary" :disabled="busy || !allChosen" @click="confirm"><Check :size="16" /> 确认最终结果</button>
      </div>
      <p v-if="detail.state === 'COMPLETED'" class="muted">已确认，遗漏和存疑的知识点已进入<a href="#review">复习中心</a>。</p>
    </section>
  </div>
</template>

<style scoped>
.exam-layout { display: grid; grid-template-columns: minmax(0, 3fr) minmax(0, 2fr); gap: 16px; align-items: stretch; }
@media (max-width: 900px) { .exam-layout { grid-template-columns: 1fr; } }
.exam-chat { max-height: 52vh; overflow-y: auto; display: flex; flex-direction: column; gap: 10px; padding: 8px 2px; margin-bottom: 12px; }
.bubble { max-width: 86%; padding: 8px 12px; border-radius: 12px; background: var(--surface-2, #f3f5f9); }
.bubble p { margin: 4px 0 0; white-space: pre-wrap; }
.bubble small { color: var(--muted, #6b7280); }
.bubble.student { align-self: flex-end; background: var(--accent-soft, #e7f0ff); }
.bubble.system { align-self: center; background: transparent; border: 1px dashed var(--line, #d0d5dd); }
.bubble.flash { outline: 2px solid var(--accent, #2563eb); }
.exam-materials { list-style: none; padding: 0; margin: 8px 0 12px; display: grid; gap: 6px; }
.exam-materials li { display: flex; flex-direction: column; }
.exam-suggestion, .exam-final { margin: 6px 0; font-size: 0.92em; }
.evidence { margin-left: 4px; }
.notice { color: var(--success, #047857); }
textarea { width: 100%; }
.assessment-label { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.point-no { font-size: 0.8em; font-weight: 700; padding: 1px 7px; border-radius: 8px; background: var(--surface-2, #eef2f7); color: var(--muted, #6b7280); }
</style>
