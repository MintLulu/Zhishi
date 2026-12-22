<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ArrowLeft, ArrowRight, BookOpen, Check, Columns2, Eye, EyeOff, Layers, Layers3, Plus, Save, Sparkles } from 'lucide-vue-next'
import { api, dateLabel, message, newId, RequestError, selectClass, session } from '../api'
import EvidencePassage from '../components/EvidencePassage.vue'
import { hasQuotedPassage } from '../learning/evidence'
import { usedSourceLabel, type AiPointSuggestion, type UsedAiSource } from '../types'
import type { Material, Recitation, Review, SavedPreassessment } from '../types'
import { knowledgePoints, listMaterials, type KnowledgePoint } from '../materials'
import { highlightKeywords } from '../learning/highlights'
import Dialog from '../components/Dialog.vue'
import KnowledgePointEditor, { type EditablePoint } from '../components/KnowledgePointEditor.vue'
import MarkdownView from '../components/MarkdownView.vue'
import RecitationCoach from '../components/RecitationCoach.vue'
import F3Assessment from '../components/F3Assessment.vue'
import RecitationInsight from '../components/RecitationInsight.vue'
import RecitationTools from '../components/RecitationTools.vue'
import FollowUpTraining from '../components/FollowUpTraining.vue'
import ExamPrep from '../components/ExamPrep.vue'

const props = defineProps<{route:string}>()
const materialList = ref<Material[]>([])
const history = ref<(Recitation & {classId?:string|null})[]>([])
const selected = ref<Material>()
const mode = ref('HINT')
const materialScope = ref<'PERSONAL'|'CLASS'>(session.classId ? 'CLASS' : 'PERSONAL')
let materialRequest = 0
const words = ref<string[]>([])
const keywordEditorVersionId = ref('')
const category = ref('')
const archiveView = ref(false)
const materialFilter = ref('')
const record = ref<RecitationDetail>()
const followupVersion = ref(0)
const shareTargets = ref<{id:string; name:string}[]>([])
const destination = ref('')
const shareError = ref('')
watch(() => record.value?.id + '/' + record.value?.state, async () => {
  const initial = record.value
  destination.value = ''
  shareTargets.value = []
  shareError.value = ''
  if (!initial || initial.state !== 'COMPLETE') return
  try {
    const targets = await api<{id:string; name:string}[]>('/recitations/'+initial.id+'/share-targets')
    if (record.value === initial && Array.isArray(targets)) shareTargets.value = targets
  } catch (cause) { if (record.value === initial) shareError.value = message(cause) }
})
function publishResult() {
  if (!record.value || !shareTargets.value.some(c => c.id === destination.value)) return
  const target = destination.value
  const id = record.value.id
  selectClass(target)
  location.hash = 'circle?'+new URLSearchParams({recitation:id,classId:target})
}
const text = ref('')
const evidence = ref<AiPointSuggestion>()
const frozenPane = ref<HTMLElement>()
watch(() => record.value?.id, () => { evidence.value = undefined })
async function locateEvidence(item:AiPointSuggestion) {
  if (!record.value || !hasQuotedPassage(record.value,item)) return
  evidence.value = item
  await nextTick()
  const mark = frozenPane.value?.querySelector<HTMLElement>('mark.evidence-match')
  mark?.focus({preventScroll:true})
  mark?.scrollIntoView({block:'center'})
}
const pointList = ref<KnowledgePoint[]>([])
const ratings = ref<Record<string, string>>({})
type SavedChat = {usedSource?:UsedAiSource;question:string; message:string; knowledgePointId?:string; result?:string}
type RecitationDetail = Recitation & { materialAccessible?:boolean; assessmentItems?:Assessment[];
  aiResult?:{ preassessment?:SavedPreassessment;chats?:SavedChat[] } | null;
  classId?: string | null; flow?: string | null; supplementBody?: string | null }
type ApiRecitation = RecitationDetail & { body?: string; stage?: 'DRAFT' | 'SUPPLEMENT' | 'ASSESS' | 'COMPLETE' }
type Assessment = { knowledgePointId: string; result: string }
const keepReview = ref(false)
const saved = ref('')
const error = ref('')
const busy = ref(false)
const syncing = ref(false)
const loading = ref(true)
const checkingDraft = ref(false)
const f3Flow = 'F3_V02'
const enhancedRecord = computed(() => record.value?.flow === f3Flow)
const comparisonLink = computed(() => {
  const item = record.value
  if (item?.reviewId) return '#review?' + new URLSearchParams({compare:item.reviewId,record:item.id}).toString()
})
const firstRound = computed(() => enhancedRecord.value && record.value?.mode === 'CHALLENGE' && record.value.state === 'DRAFT')
const supplementing = computed(() => enhancedRecord.value && record.value?.state === 'SUPPLEMENT')
const editableDraft = computed(() => !checkingDraft.value && (record.value?.state === 'DRAFT' || supplementing.value))
const draftConflict = ref<string>()
const challengeWords = ref<string[]>([])
const challengeWordsError = ref('')
const loadingChallengeWords = ref(false)
const editingPoints = ref(false)
const editablePoints = ref<EditablePoint[]>([])
const loadingPoints = ref(false)
let pointsRequest = 0
const showSourcePane = ref(true)
const showVersions = ref<Material[]>()
const reading = ref(false)
const editingWords = ref(false)
const currentWords = ref<string[]>([])
const removeRecord = ref(false)
type AiSource = { enabled:boolean; source?:'PERSONAL'|'CLASS'|'NONE'; provider?:'OPENAI'|'ANTHROPIC'|'DEEPSEEK'; classConsent?:string }
const aiSource = ref<AiSource>()
const providers = { OPENAI:'OpenAI', ANTHROPIC:'Anthropic', DEEPSEEK:'DeepSeek' }
const aiProvider = computed(() => aiSource.value?.provider && providers[aiSource.value.provider])
const aiSourceLabel = computed(() => {
  switch (aiSource.value?.source) {
    case 'PERSONAL': return '个人配置'
    case 'CLASS': return '班级提供' + (aiProvider.value ? ' · ' + aiProvider.value : '')
    default: return '未配置'
  }
})
const canRequestAi = computed(() => aiSource.value?.enabled && (aiSource.value.source !== 'CLASS' ||
  !!(aiProvider.value && aiSource.value.classConsent)))
let aiSourceRequest = 0
const aiText = ref('')
const aiBusy = ref(false)

type LibraryCourse = { id: string; title: string; archived: boolean }
type LibraryChapter = { id: string; title: string; archived: boolean }
type WeakCardDraft = { pointId: string; included: boolean; question: string; answer: string; id?: string }
type WeakCardBatch = {
  courseId: string; chapterId: string
  course?: { id: string; title: string; description: string }
  chapter?: { id: string; title: string }
  cards: { id: string; question: string; answer: string; saved: boolean }[]
}
const flashcardModal = ref(false)
const flashcardLoading = ref(false)
const flashcardChapterLoading = ref(false)
const flashcardBusy = ref(false)
const flashcardError = ref('')
const flashcardDone = ref<{ count: number; courseId: string }>()
const libraryCourses = ref<LibraryCourse[]>([])
const libraryChapters = ref<LibraryChapter[]>([])
const targetCourseId = ref('')
const targetChapterId = ref('')
const weakCardDrafts = ref<WeakCardDraft[]>([])
const weakCardBatch = ref<WeakCardBatch>()
let flashcardSession = 0
let chapterRequest = 0
let weakCourseCreateId = ''
let weakChapterCreateId = ''
function invalidateWeakCards() {
  ++flashcardSession
  ++chapterRequest
  flashcardBusy.value = false
  flashcardLoading.value = false
  flashcardChapterLoading.value = false
}
watch(flashcardModal, open => { if (!open) invalidateWeakCards() }, { flush: 'sync' })
onBeforeUnmount(()=>{invalidateWeakCards();clearTimeout(timer)})
const query = new URLSearchParams(props.route.split('?')[1])
// 迭代三：#recite?exam=1 为课程备考首页，#recite?exam=<会话ID> 打开具体备考会话。
const examMode = query.has('exam')
const examSession = /^[0-9a-f-]{36}$/.test(query.get('exam') || '') ? query.get('exam')! : undefined
function openExam(id: string | null) { location.hash = 'recite?exam=' + (id ?? '1') }
const modeLabel = (mode?: string) => mode === 'CHALLENGE' ? '挑战' : mode === 'HINT' ? '提示' : ''
/** R8：完成后的自评卡片上对照 AI 预评建议和最终自评。 */
function aiSuggestion(pointId: string) { return record.value?.aiResult?.preassessment?.items?.find(item => item.knowledgePointId === pointId) }
const queue=(query.get('queue')||'').split(',').filter(id=>/^[0-9a-f-]{36}$/.test(id)).slice(0,49)
const nextReview=queue[0]?'#recite?'+new URLSearchParams({review:queue[0],queue:queue.slice(1).join(',')}):''
const planLink=computed(()=>{
  const id=query.get('task')||record.value?.taskId
  return id?'#plan?'+new URLSearchParams({task:id}):''
})
const exporting=ref(false)
const classId = session.classId
const recitationsPath = '/recitations'
const legacyStorage = 'zhishi.recite.' + session.user?.id
const storage = legacyStorage + '.' + classId
type LocalDraft = { id:string; materialId:string; versionId:string; mode:string; text:string; revision?:number; reviewId?:string; taskId?:string; title:string; version:number; stage?:string; flow?:string|null }
const pendingIds = new Map<string, string>()
let timer: ReturnType<typeof setTimeout> | undefined
let pending: Promise<RecitationDetail> | undefined
const materialArchive = computed(() => selected.value?.ownerId === session.user?.id)
const needsPoints = (item?: Material) => !!item && (!item.points.length || item.parseStatus !== 'READY')
const categories = computed(() => [...new Set(materialList.value.map(item=>item.course || '未分类'))]
  .sort((a,b)=>a.localeCompare(b,'zh-CN')))
const visibleMaterials = computed(() => {
  const term=materialFilter.value.trim().toLocaleLowerCase()
  return materialList.value.filter(item=>(!category.value || (item.course || '未分类')===category.value) &&
    item.title.toLocaleLowerCase().includes(term))
})
const options = [{value:'MASTERED',label:'已掌握'},{value:'MISSED',label:'遗漏'},{value:'UNSURE',label:'存疑'}]
const recitationSegments = computed(() => {
  const item = record.value
  const keywords = item?.mode === 'HINT' ? (item.keywords || []) : []
  return highlightKeywords(text.value || '', keywords)
})
const assessmentStats = computed(() => {
  const total = pointList.value.length
  let mastered = 0, unsure = 0, missed = 0
  for (const point of pointList.value) {
    const val = ratings.value[point.id]
    if (val === 'MASTERED') mastered++
    else if (val === 'UNSURE') unsure++
    else if (val === 'MISSED') missed++
  }
  const rated = mastered + unsure + missed
  return { total, rated, mastered, unsure, missed }
})
const weakPoints = computed(() =>
  pointList.value.filter(point => ratings.value[point.id] === 'MISSED' || ratings.value[point.id] === 'UNSURE'),
)

function localDraft(key: string, boundId?: string): LocalDraft | undefined {
  try {
    const reviewId = query.get('review')
    const recordId = query.get('record')
    const id = boundId || recordId || localStorage.getItem(reviewId ? key+'.review.'+reviewId : key)
    if (!id) return
    const draft: LocalDraft | null = JSON.parse(localStorage.getItem(key+'.draft.'+id) || 'null')
    if (draft?.id !== id || (reviewId && reviewId !== draft.reviewId)
        || (!reviewId && !recordId && draft.reviewId)
        || (query.get('task') && query.get('task') !== draft.taskId)
        || (query.get('material') && query.get('material') !== draft.materialId)) return
    return draft
  } catch { return undefined }
}
async function verifyLegacyDraft(draft: LocalDraft): Promise<{ remote?: ApiRecitation } | undefined> {
  const summary = history.value.find(item => item.id === draft.id && item.versionId === draft.versionId)
  if (summary && summary.classId !== undefined) return !summary.classId || summary.classId === classId ? {} : undefined
  // The class history is capped, so an older draft can still be verified by its material version.
  try {
    const remote = await api<ApiRecitation>('/recitations/' + draft.id)
    if (remote.versionId !== draft.versionId || remote.materialId !== draft.materialId) return undefined
    const material = await api<{classId: string | null}>('/material-versions/' + remote.versionId)
    if (!material.classId || material.classId === classId) return { remote }
  } catch { /* Keep the old draft until its class can be verified. */ }
}
function clearStoredDraft(key: string, id: string, reviewId?: string) {
  localStorage.removeItem(key+'.draft.'+id)
  if (localStorage.getItem(key) === id) localStorage.removeItem(key)
  if (reviewId) {
    const pointer = key+'.review.'+reviewId
    if (localStorage.getItem(pointer) === id) localStorage.removeItem(pointer)
  }
}
function migrateLegacyDraft(draft: LocalDraft) {
  try {
    const key = storage+'.draft.'+draft.id
    if (localStorage.getItem(key) !== null) return
    localStorage.setItem(key, JSON.stringify(draft))
    if (!draft.reviewId && !localStorage.getItem(storage) && localStorage.getItem(legacyStorage) === draft.id) {
      localStorage.setItem(storage, draft.id)
    }
    if (draft.reviewId) {
      const pointer = '.review.'+draft.reviewId
      if (!localStorage.getItem(storage+pointer) && localStorage.getItem(legacyStorage+pointer) === draft.id) {
        localStorage.setItem(storage+pointer, draft.id)
      }
    }
    clearStoredDraft(legacyStorage, draft.id, draft.reviewId)
  } catch { /* The original copy remains available if the new copy could not be saved. */ }
}
function restoreDraft(draft:LocalDraft) {
  checkingDraft.value = true
  record.value = { ...draft, state:draft.stage || 'DRAFT', revision:draft.revision || 0, updated:'' }
  text.value = draft.text
  saved.value = '已恢复本地草稿'
}
let localSaved=false
function keepLocal() {
  localSaved=false
  const item = record.value
  if (!item || !editableDraft.value || draftConflict.value !== undefined) return
  try {
    localStorage.setItem(storage+'.draft.'+item.id, JSON.stringify({ id:item.id, materialId:item.materialId, versionId:item.versionId,
      mode:item.mode, text:text.value, revision:item.revision || undefined, reviewId:item.reviewId, taskId:item.taskId||undefined,
      title:item.title, version:item.version, stage:item.state, flow:item.flow }))
    localStorage.setItem(item.reviewId ? storage+'.review.'+item.reviewId : storage,item.id)
    localSaved=true
  } catch { saved.value = '浏览器存储空间不足，请手动同步' }
}
function clearLocal() {
  const item=record.value
  if(!item) return
  clearStoredDraft(storage, item.id, item.reviewId)
  localStorage.removeItem('zhishi.timer.'+session.user?.id+'.'+classId+'.'+item.id)
}
async function assertCurrentClass(versionId:string, knownClass?:string|null) {
  const actual = knownClass === undefined ? (await api<{classId:string|null}>('/material-versions/'+versionId)).classId : knownClass
  if ((actual && actual !== classId) || classId !== session.classId) throw new Error('这条记录不属于当前班级。')
}
async function createRecord(versionId:string, mode:string, reviewId?:string) {
  const taskId = query.get('task') || undefined
  const key = [versionId, mode, reviewId, taskId].join('/')
  const id = pendingIds.get(key) ?? newId()
  pendingIds.set(key,id)
  const item = await api<ApiRecitation>('/recitations', 'POST', {
    id, versionId, mode, body:'', taskId, ...(reviewId ? {reviewId} : {}),
    flow:f3Flow,
  })
  await openRecord(item, reviewId)
  keepLocal()
  pendingIds.delete(key)
}

async function restoreFromServer(item:ApiRecitation, local?:LocalDraft, legacy=false, reviewId?:string) {
  const matchesLocal = local && item.id === local.id && (item.reviewId || undefined) === (local.reviewId || undefined)
  await openRecord(item, reviewId, !matchesLocal)
  if (!matchesLocal) return
  if (legacy) migrateLegacyDraft(local)
  if (editableDraft.value && record.value?.state === (local.stage || 'DRAFT')
      && (item.revision === local.revision || text.value === local.text.trim())) {
    text.value = local.text
    saved.value = '已恢复本地草稿'
    keepLocal()
  } else if (text.value.trim() !== local.text.trim() && local.text) {
    draftConflict.value = local.text
    try {
      localStorage.setItem(storage+'.draft.'+item.id,JSON.stringify(local))
      localStorage.setItem(item.reviewId ? storage+'.review.'+item.reviewId : storage,item.id)
    } catch { /* The unsynced text is still available on the page. */ }
  }
  if (!editableDraft.value && draftConflict.value === undefined) {
    clearLocal()
    if (legacy) clearStoredDraft(legacyStorage,local.id,local.reviewId)
  }
}

async function load() {
  loading.value = true
  error.value = ''
  const reviewId = query.get('review') || undefined
  const recordId = query.get('record') || undefined
  let attemptedLocal:LocalDraft|undefined
  try {
    let local = localDraft(storage)
    const legacy = local ? undefined : localDraft(legacyStorage)
    if (local && !reviewId) { attemptedLocal=local; restoreDraft(local) }
    [materialList.value, history.value] = await Promise.all([listMaterials(archiveView.value,materialScope.value),api(recitationsPath)])
    if (reviewId && !recordId) {
      const existing=await api<{id?:string}>('/reviews/'+reviewId+'/practice-draft')
      if (existing.id) {
        const item=await api<ApiRecitation>('/recitations/'+existing.id)
        local=localDraft(storage,existing.id)
        const old=local ? undefined : localDraft(legacyStorage,existing.id)
        await restoreFromServer(item,local ?? old,!!old,reviewId)
        return
      }
      const task=(await api<Array<Review & {classId?:string}>>('/reviews'))
        .find(row => row.id === reviewId && row.state === 'PENDING')
      if (!task) throw new Error('此任务已更新，请从复习中心重新打开')
      await assertCurrentClass(task.versionId,task.classId)
      await createRecord(task.versionId,'CHALLENGE',task.id)
      return
    }
    const verified = legacy && await verifyLegacyDraft(legacy)
    if (legacy && verified) {
      local = legacy
      attemptedLocal=legacy
      restoreDraft(legacy)
    }
    if (local) {
      const remote=verified?.remote ?? await api<ApiRecitation>('/recitations/'+local.id)
      if ((!reviewId && !recordId && remote.reviewId)
          || (reviewId && remote.reviewId !== reviewId)) {
        record.value=undefined
        checkingDraft.value=false
      } else {
        await restoreFromServer(remote,local,!!verified,reviewId)
        return
      }
    }
    if (recordId) await openRecord(await api('/recitations/'+recordId),reviewId)
    else if (query.get('material')) {
      const match = materialList.value.find(item => item.id === query.get('material'))
      if (match) await choose(match)
      else {
        const item = await api<Material>('/materials/' + encodeURIComponent(query.get('material')!))
        if (item.ownerId === session.user?.id) {
          materialScope.value = 'PERSONAL'
          await changeMaterialScope()
        }
        await choose(item)
      }
    }
  } catch(e) {
    if (attemptedLocal && e instanceof RequestError && e.status === 404) error.value='未找到服务端草稿。已保留本地文字。'
    else error.value = message(e)
  } finally {
    loading.value = false
  }
}
function normalize(item: ApiRecitation): RecitationDetail {
  return { ...item, text: item.body ?? item.text, state: item.stage ?? (item.state === 'COMPLETED' ? 'COMPLETE' : item.state) }
}
function editValue(item:RecitationDetail) {
  return item.state === 'SUPPLEMENT' ? item.supplementBody ?? '' : item.text
}
async function loadChallengeWords(item:RecitationDetail) {
  if (item.flow !== f3Flow || item.state !== 'SUPPLEMENT') return
  loadingChallengeWords.value=true
  challengeWordsError.value=''
  try {
    const result=await api<{terms:string[]}>('/recitations/'+item.id+'/challenge-keywords')
    if(record.value?.id===item.id && record.value.state==='SUPPLEMENT') challengeWords.value=result.terms
  } catch(e) {
    if(record.value?.id===item.id && record.value.state==='SUPPLEMENT') challengeWordsError.value=message(e)
  } finally {
    if(record.value?.id===item.id) loadingChallengeWords.value=false
  }
}
function rememberRecord(id:string) {
  if(query.get('record')===id) return
  query.set('record',id)
  window.history.replaceState(window.history.state,'','#recite?'+query.toString())
}
async function openRecord(data: ApiRecitation, reviewId?:string, discardLocal=true) {
  const item = normalize(data)
  if(reviewId && item.reviewId !== reviewId) throw new Error('这份复述未关联当前复习任务。')
  if (item.state !== 'COMPLETE' && (item.materialAccessible === false || (item.materialAccessible === undefined && item.classId && !session.classes.some(c => c.id === item.classId)))) {
    throw new Error('当前无法继续使用这份班级材料。')
  }
  const showAssessments = item.state === 'COMPLETE' || (item.state === 'ASSESS' && item.flow !== f3Flow)
  const historyItems = item.assessmentItems ?? []
  const privatePoints = historyItems.map((entry,i) => ({id:entry.knowledgePointId,pointText:'知识点 '+(i+1),positionNo:i+1,origin:'MANUAL' as const}))
  const [points, items] = showAssessments && item.materialAccessible === false ? [privatePoints,historyItems] : showAssessments ? await Promise.all([
    knowledgePoints(item.versionId),
    api<{items: Assessment[]}>('/recitations/' + item.id + '/assessments').then(result => result.items),
  ]) : [[], []]
  if (showAssessments && item.materialAccessible !== false && !points.length) throw new Error('该版本缺少可评知识点。')
  clearTimeout(timer)
  checkingDraft.value = false
  draftConflict.value=undefined
  challengeWords.value=[]
  challengeWordsError.value=''
  loadingChallengeWords.value=false
  pointList.value = points
  ratings.value = Object.fromEntries(items.map(entry => [entry.knowledgePointId, entry.result]))
  record.value = item
  text.value = editValue(item)
  keepReview.value = false
  saved.value = ''
  aiText.value = ''
  if (!editableDraft.value && discardLocal) clearLocal()
  if (item.flow === f3Flow) rememberRecord(item.id)
  void loadChallengeWords(item)
}
function closeKeywordEditor() {
  editingWords.value = false
  currentWords.value = []
  keywordEditorVersionId.value = ''
}
function openKeywordEditor() {
  const versionId = selected.value?.versionId
  if (!versionId || mode.value !== 'HINT') return
  currentWords.value = [...words.value]
  keywordEditorVersionId.value = versionId
  editingWords.value = true
}
async function loadKeywords(item: Material) {
  words.value = []
  if(item.archived || mode.value === 'CHALLENGE') return
  try {
    const result=await api<{terms:string[]}>('/material-versions/' + item.versionId + '/my-keywords')
    if(selected.value?.versionId===item.versionId && mode.value=== 'HINT') words.value=result.terms
  }
  catch(e) { error.value = message(e) }
}
async function choose(item: Material) {
  closeKeywordEditor()
  selected.value = item
  await loadKeywords(item)
}
watch(mode, () => {
  closeKeywordEditor()
  if (selected.value && !record.value) void loadKeywords(selected.value)
})
async function saveKeywords() {
  const item = selected.value
  const versionId = keywordEditorVersionId.value
  if (!item || mode.value !== 'HINT' || !versionId || item.versionId !== versionId) return
  await act(async () => {
    const result = await api<{terms:string[]}>('/material-versions/' + versionId + '/my-keywords', 'PUT', {
      terms: currentWords.value.map(term => term.trim()).filter(Boolean),
    })
    if (selected.value?.versionId !== versionId || mode.value !== 'HINT') return
    words.value = result.terms
    closeKeywordEditor()
  })
}
async function changeMaterialScope() {
  const request = ++materialRequest
  selected.value = undefined
  materialList.value = []
  category.value = ''
  error.value = ''
  try {
    const rows = await listMaterials(archiveView.value,materialScope.value)
    if (request === materialRequest) materialList.value = rows
  } catch (cause) { if (request === materialRequest) error.value = message(cause) }
}
async function toggleArchive() {
  archiveView.value=!archiveView.value
  category.value=''
  materialFilter.value=''
  selected.value=undefined
  loading.value=true
  error.value=''
  try { await changeMaterialScope() }
  catch(e) { error.value=message(e); archiveView.value=!archiveView.value }
  finally { loading.value=false }
}
async function act(work:()=>Promise<void>) {
  busy.value = true
  error.value = ''
  try { await work() }
  catch (e) { error.value = message(e) }
  finally { busy.value = false }
}
async function start() {
  const material = selected.value
  if (material) await act(() => createRecord(material.versionId,mode.value))
}
function preserveConflict(error:unknown) {
  if (!(error instanceof RequestError) || error.status !== 409 || !enhancedRecord.value) return
  keepLocal()
  draftConflict.value=text.value
}
async function reloadDraft() {
  const item=record.value
  if (!item || !window.confirm('用服务器版本替换本机未同步文字？可以先复制文字。')) return
  await act(async()=>{
    await openRecord(await api('/recitations/'+item.id),query.get('review') || undefined)
    keepLocal()
  })
}
async function sync() {
  while (pending) await pending
  const item = record.value
  if (!item || !editableDraft.value || draftConflict.value !== undefined) return
  const submitted = text.value
  if (enhancedRecord.value && submitted === editValue(item)) return
  const fields = item.state === 'SUPPLEMENT' ? {supplementBody:submitted} : {body:submitted}
  syncing.value = true
  const operation = api<ApiRecitation>('/recitations/' + item.id, 'PATCH', {
    revision:item.revision,...fields,...(item.flow === f3Flow ? {flow:f3Flow} : {}),
  }).then(normalize)
  pending = operation
  try {
    const next = await operation
    if (record.value?.id !== item.id) return
    if (next.state !== item.state || next.flow !== item.flow) { await openRecord(next); return }
    record.value = next
    keepLocal()
    saved.value = submitted===text.value ? '已同步' : '待同步'
  } finally { syncing.value = false; if (pending === operation) pending = undefined }
}
async function autosave() {
  if (!editableDraft.value || busy.value || draftConflict.value !== undefined) return
  try { await sync(); error.value='' }
  catch(e) {
    preserveConflict(e)
    saved.value = localSaved ? '草稿已保存在本机' : '草稿未保存，请复制文字备份后重试'
    error.value = message(e)
  }
}
function editText() {
  if (!editableDraft.value || draftConflict.value !== undefined) return
  keepLocal()
  if(localSaved) saved.value = '待同步'
  clearTimeout(timer)
  timer = setTimeout(autosave,900)
}
function appendVoice(transcript:string) {
  text.value=(text.value+(text.value?' ':'')+transcript).slice(0,16000)
  editText()
}
async function exportRecitation() {
  const selected = record.value
  if (!selected || selected.state !== 'COMPLETE') return
  exporting.value=true
  error.value=''
  try {
    const snapshot = await api<ApiRecitation & {followups?:{question:string;answer?:string|null}[]}>('/recitations/'+selected.id+'/export')
    if (record.value?.id !== selected.id) return
    const item = normalize(snapshot)
    const entries = item.assessmentItems ?? []
    const pointName = (i:number) => item.points?.[i] || '知识点 '+(i+1)
    const ratingName = (value:string) => options.find(option=>option.value === value)?.label || value
    const assessed = entries.map((entry,i) => '- '+pointName(i)+'：'+ratingName(entry.result))
    const suggestions = (item.aiResult?.preassessment?.items ?? []).flatMap(s => {
      const index = entries.findIndex(entry => entry.knowledgePointId === s.knowledgePointId)
      return index < 0 ? [] : ['- '+pointName(index)+'：'+ratingName(s.result)+' · '+s.reason]
    })
    const prompts = (snapshot.followups ?? []).map(q => '### '+q.question+'\n\n'+(q.answer || '未作答'))
    const chats = (item.aiResult?.chats ?? []).map(c => '提问：'+c.question+'\n\n回复：'+c.message)
    const markdown = ['# '+item.title,'材料版本：'+item.version,'## 我的复述',item.text,
      ...(item.supplementBody ? ['## 看词后的补充',item.supplementBody] : []),
      ...(item.aiResult?.preassessment?.feedback ? ['## AI 检验结果',item.aiResult.preassessment.feedback] : []),
      ...(suggestions.length ? ['## AI 逐点建议',suggestions.join('\n')] : []),
      ...(chats.length ? ['## 单点讨论',chats.join('\n\n')] : []),
      '## 最终自评',assessed.join('\n'),...(prompts.length ? ['## 追问训练',prompts.join('\n\n')] : [])].join('\n\n')
    const url=URL.createObjectURL(new Blob([markdown],{type:'text/markdown;charset=utf-8'}))
    const link=document.createElement('a')
    link.href=url;link.download=item.title.replace(/[\\/:*?"<>|]/g,'_')+'-复述.md'
    link.click()
    setTimeout(()=>URL.revokeObjectURL(url),1000)
  } catch(e) { error.value=message(e) }
  finally { exporting.value=false }
}
watch(() => record.value?.state, state => { if (state && state !== 'DRAFT') clearTimeout(timer) })
async function sealFirst(skipFirst:boolean) {
  if (!firstRound.value || draftConflict.value !== undefined || skipFirst !== !text.value.trim()) return
  await act(async () => {
    clearTimeout(timer)
    try {
      while (pending) await pending
      const item=record.value
      if (!item || !firstRound.value) return
      await openRecord(await api('/recitations/'+item.id+'/seal-first','POST',{
        body:skipFirst?'':text.value, revision:item.revision, skipFirst,
      }))
      keepLocal()
    } catch(e) { preserveConflict(e); throw e }
  })
}
const canEvaluate = computed(() => !!(editableDraft.value && !firstRound.value &&
  (text.value.trim() || (supplementing.value && record.value?.text.trim()))))
async function evaluate() {
  if (!canEvaluate.value || draftConflict.value !== undefined) return
  await act(async () => {
    clearTimeout(timer)
    try {
      await sync()
      const item=record.value
      if (!item || !canEvaluate.value) return
      await openRecord(await api('/recitations/' + item.id + '/evaluate','POST',{
        revision:item.revision,...(item.flow===f3Flow?{flow:f3Flow}:{}),
      }))
    } catch(e) { preserveConflict(e); throw e }
  })
}
async function complete() {
  if (enhancedRecord.value) return
  await act(async () => {
    const item = record.value
    if (!item || !pointList.value.length || pointList.value.some(point => !ratings.value[point.id])) return
    const path = '/recitations/' + item.id
    await api(path + '/assessments', 'PUT', {
      items: pointList.value.map(point => ({ knowledgePointId: point.id, result: ratings.value[point.id] })),
    })
    await openRecord(await api(path + '/complete', 'POST', keepReview.value ? { keepReview: true } : undefined))
  })
}
async function loadAiSource() {
  const request = ++aiSourceRequest
  aiSource.value = undefined
  const item = record.value
  if (!item || item.flow === 'F3_V02' || (item.state !== 'ASSESS' && item.state !== 'COMPLETE')) return
  try {
    const result = await api<AiSource>('/ai?recitationId=' + encodeURIComponent(item.id))
    if (request === aiSourceRequest) aiSource.value = {
      ...result, source:result.source ?? (result.enabled ? 'PERSONAL' : 'NONE'),
    }
  } catch {
    if (request === aiSourceRequest) aiSource.value = {enabled:false, source:'NONE'}
  }
}
watch(() => [record.value?.id, record.value?.state, record.value?.flow], () => {
  aiBusy.value = false
  aiText.value = ''
  void loadAiSource()
}, {flush:'sync'})
onBeforeUnmount(() => { aiSourceRequest++ })

async function feedback() {
  const item = record.value
  const source = aiSource.value
  if (!item || !source || !canRequestAi.value || aiBusy.value) return
  const classConsent = source.source === 'CLASS' ? source.classConsent : undefined
  const confirmation = classConsent
    ? '将本次复述和评价知识点发送给 Dify Cloud 和班级提供的 ' + aiProvider.value + '，继续吗？'
    : '将本次复述和评价知识点发送给 Dify Cloud 和个人 AI 服务，继续吗？'
  if (!window.confirm(confirmation)) return
  const request = aiSourceRequest
  aiBusy.value = true
  try {
    const result = await api<{available:boolean;suggestion?:string;message?:string;refreshAiSource?:boolean}>(
      '/ai/recitations/' + encodeURIComponent(item.id), 'POST', classConsent ? {classConsent} : {},
    )
    if (request !== aiSourceRequest) return
    aiText.value = result.suggestion || result.message || ''
    if (result.refreshAiSource) {
      aiBusy.value = false
      void loadAiSource()
    }
  } catch (cause) {
    if (request === aiSourceRequest) aiText.value = message(cause)
  } finally {
    if (request === aiSourceRequest) aiBusy.value = false
  }
}
async function openPointsEditor() {
  const item = selected.value
  if (!item) return
  const request = ++pointsRequest
  error.value = ''
  editablePoints.value = item.points.map(pointText => ({ pointText, origin: 'MANUAL' }))
  editingPoints.value = true
  loadingPoints.value = true
  try {
    const list = await knowledgePoints(item.versionId)
    if (request !== pointsRequest || !editingPoints.value) return
    editablePoints.value = list.map(point => ({ id: point.id, pointText: point.pointText, origin: point.origin }))
  } catch (e) {
    if (request === pointsRequest) error.value = message(e)
  } finally {
    if (request === pointsRequest) loadingPoints.value = false
  }
}
function closePointsEditor() {
  ++pointsRequest
  loadingPoints.value = false
  editingPoints.value = false
}
async function saveConfirmedPoints(items: { id?: string; pointText: string }[]) {
  const item = selected.value
  if (!item) return
  await act(async () => {
    await api('/material-versions/' + item.versionId + '/knowledge-points', 'PUT', {
      items: items.map((entry, index) => ({
        ...(entry.id ? { id: entry.id } : {}),
        pointText: entry.pointText, positionNo: index + 1,
      })),
    })
    const refreshed = await api<Material>('/materials/' + item.id)
    const updated = refreshed.versionId === item.versionId
      ? refreshed
      : { ...item, ...(await api<Material>('/material-versions/' + item.versionId)), id: item.id }
    materialList.value = materialList.value.map(row => row.id === refreshed.id ? refreshed : row)
    closePointsEditor()
    await choose(updated)
  })
}
async function loadChaptersForCourse(courseId: string) {
  const request = ++chapterRequest, generation = flashcardSession
  libraryChapters.value = []
  targetChapterId.value = ''
  flashcardChapterLoading.value = false
  if (!courseId) return
  flashcardChapterLoading.value = true
  flashcardError.value = ''
  const current = () => flashcardModal.value && generation === flashcardSession && request === chapterRequest && courseId === targetCourseId.value
  try {
    const detail = await api<{ chapters: LibraryChapter[] }>('/library/courses/' + courseId)
    if (!current()) return
    libraryChapters.value = detail.chapters.filter(item => !item.archived)
    targetChapterId.value = libraryChapters.value[0]?.id || ''
  } catch (e) {
    if (current()) flashcardError.value = message(e)
  } finally {
    if (current()) flashcardChapterLoading.value = false
  }
}
async function openWeakCardsModal() {
  const item = record.value
  if (!item || !weakPoints.value.length) return
  const generation = ++flashcardSession
  ++chapterRequest
  flashcardModal.value = true
  flashcardBusy.value = false
  flashcardChapterLoading.value = false
  weakCardBatch.value = undefined
  weakCourseCreateId = newId()
  weakChapterCreateId = newId()
  targetCourseId.value = ''
  targetChapterId.value = ''
  libraryCourses.value = []
  libraryChapters.value = []
  flashcardError.value = ''
  flashcardDone.value = undefined
  flashcardLoading.value = true
  weakCardDrafts.value = weakPoints.value.map(point => ({
    id: newId(),
    pointId: point.id,
    included: true,
    question: ('用自己的话解释：' + point.pointText).slice(0, 400),
    answer: ('出处：《' + item.title + '》V' + item.version + '。请结合概念定义、因果原理与具体案例说明「' + point.pointText + '」。').slice(0, 4000),
  }))
  try {
    const list = await api<LibraryCourse[]>('/library/courses?archived=false')
    if (!flashcardModal.value || generation !== flashcardSession) return
    libraryCourses.value = list
    targetCourseId.value = list[0]?.id || ''
    if (targetCourseId.value) await loadChaptersForCourse(targetCourseId.value)
  } catch (e) {
    if (generation === flashcardSession) flashcardError.value = message(e)
  } finally {
    if (generation === flashcardSession) flashcardLoading.value = false
  }
}
async function saveWeakCards() {
  if (!flashcardModal.value || flashcardBusy.value || flashcardLoading.value || flashcardChapterLoading.value || flashcardDone.value) return
  const chosen = weakCardDrafts.value.filter(item => item.included && item.question.trim() && item.answer.trim())
  if (!weakCardBatch.value && !chosen.length) {
    flashcardError.value = '请至少勾选一条包含完整问题与答案的卡片。'
    return
  }
  flashcardBusy.value = true
  flashcardError.value = ''
  const generation = flashcardSession
  const current = () => flashcardModal.value && generation === flashcardSession
  if (!weakCardBatch.value) {
    weakCardBatch.value = {
      courseId: targetCourseId.value,
      chapterId: targetChapterId.value,
      course: targetCourseId.value ? undefined : { id: weakCourseCreateId, title: '费曼薄弱点集', description: '由知识复述自评薄弱知识点一键生成的闪卡集合。' },
      chapter: targetChapterId.value ? undefined : { id: weakChapterCreateId, title: (record.value?.title || '薄弱点卡片').slice(0, 120) },
      cards: chosen.map(card => ({ id: card.id || newId(), question: card.question.trim().slice(0, 400), answer: card.answer.trim().slice(0, 4000), saved: false })),
    }
  }
  const batch = weakCardBatch.value
  try {
    if (!batch.courseId && batch.course) {
      const createdCourse = await api<LibraryCourse>('/library/courses', 'POST', batch.course)
      if (!current()) return
      batch.courseId = createdCourse.id
    }
    if (!batch.chapterId && batch.chapter) {
      const createdChapter = await api<LibraryChapter>('/library/courses/' + batch.courseId + '/chapters', 'POST', batch.chapter)
      if (!current()) return
      batch.chapterId = createdChapter.id
    }
    for (const card of batch.cards) {
      if (card.saved) continue
      await api('/library/chapters/' + batch.chapterId + '/cards', 'POST', { id: card.id, question: card.question, answer: card.answer })
      if (!current()) return
      card.saved = true
    }
    flashcardDone.value = { count: batch.cards.length, courseId: batch.courseId }
  } catch (e) {
    if (current()) flashcardError.value = message(e)
  } finally {
    if (current()) flashcardBusy.value = false
  }
}
async function chooseVersion(version: Material) {
  const item = selected.value
  if (!item) return
  await act(async () => {
    const detail = await api<Material>('/material-versions/' + version.versionId)
    showVersions.value = undefined
    await choose({ ...item, ...detail, id: item.id })
  })
}
async function archiveMaterial() {
  const item=selected.value
  if (!item || (!item.archived && !window.confirm('归档这份材料？既往复述仍可查看。'))) return
  await act(async()=>{
    await api('/materials/'+item.id+'/archive','PUT',{archived:!item.archived})
    materialList.value=materialList.value.filter(row=>row.id!==item.id)
    if(category.value && !categories.value.includes(category.value)) category.value=''
    selected.value=undefined
    closeKeywordEditor()
  })
}
async function remove() {
  if (enhancedRecord.value || checkingDraft.value) return
  await act(async () => {
    await api('/recitations/' + record.value?.id,'DELETE')
    clearLocal(); removeRecord.value=false; record.value=undefined
    history.value = await api(recitationsPath)
    location.hash='recite'
  })
}
async function back() {
  const item=record.value
  if (editableDraft.value) {
    keepLocal()
    await autosave()
  }
  if (item?.flow===f3Flow && localStorage.getItem(storage)===item.id) localStorage.removeItem(storage)
  record.value=undefined
  draftConflict.value=undefined
  checkingDraft.value=false
  error.value=''
  history.value=await api<Recitation[]>(recitationsPath).catch(()=>history.value)
  if (query.has('record') || query.has('review')) {
    for(const key of [...query.keys()]) query.delete(key)
    window.history.replaceState(window.history.state,'','#recite')
  }
}
function reconnect() { if (editableDraft.value) void autosave() }
onMounted(()=>{ if (examMode) return; void load(); window.addEventListener('online',reconnect) })
onBeforeUnmount(()=>{ clearTimeout(timer); keepLocal(); window.removeEventListener('online',reconnect) })
</script>

<template>
  <ExamPrep v-if="examMode" :session-id="examSession" @open="openExam" />
  <template v-else>
  <div class="page-title"><div><h1>知识复述</h1><p>用自己的话讲一遍，再按知识点自评。</p></div>
    <div class="actions compact"><a v-if="planLink" class="secondary" :href="planLink">返回学习计划</a><a v-if="!loading&&!record&&nextReview" class="secondary" :href="nextReview">继续下一个知识点</a><a v-if="!record" class="secondary" href="#recite?exam=1">课程备考</a><a v-if="!record" class="secondary" href="#library">前往知识库管理材料</a></div>
  </div>
  <p v-if="error" class="error" role="alert">{{ error }} <button v-if="!record" class="link" @click="load">重试</button></p>
  <div v-if="loading && !record" class="panel empty">正在载入…</div>
  <div v-else-if="!record" class="split-layout">
    <section class="panel">
      <div class="section-head"><h2>{{ archiveView?'归档材料':'课程材料' }}</h2><button class="link" :disabled="busy || loading" :data-app-back="archiveView ? true : undefined" @click="toggleArchive">{{ archiveView?'返回在用材料':'查看归档' }}</button></div>
      <label v-if="session.classId">材料来源<select v-model="materialScope" @change="changeMaterialScope"><option value="CLASS">当前班级材料</option><option value="PERSONAL">我的个人材料</option></select></label>
      <div class="material-filters">
        <label>搜索材料<input v-model="materialFilter" type="search" placeholder="输入材料标题" /></label>
        <label>课程分类<select v-model="category"><option value="">全部课程</option><option v-for="item in categories" :key="item" :value="item">{{ item }}</option></select></label>
      </div>
      <p v-if="!visibleMaterials.length" class="empty">{{ archiveView?'没有符合条件的归档材料。':materialList.length?'没有符合条件的材料。':'还没有材料，可在知识库添加后回来练习。' }}</p>
      <button v-for="item in visibleMaterials" :key="item.id" class="material-row selectable" :class="{chosen:selected?.id===item.id}" @click="choose(item)">
        <span class="motion-icon blue"><Layers3 :size="19" /></span><span><strong>{{ item.title }}</strong><small>{{ item.course || '未分类' }} · 版本 {{ item.version }} · {{ item.points.length }} 个知识点</small></span><ArrowRight :size="17" />
      </button>
      <div class="section-head subhead"><h2>复述记录</h2></div>
      <p v-if="!history.length" class="empty">完成首次复述后，记录会保存在这里。</p>
      <button v-for="item in history" :key="item.id" class="material-row selectable" @click="act(async()=>openRecord(await api('/recitations/'+item.id)))">
        <span class="motion-icon cyan"><BookOpen :size="18" /></span><span><strong>{{ item.title }}</strong><small>{{ dateLabel(item.updated) }}<template v-if="modeLabel(item.mode)"> · {{ modeLabel(item.mode) }}模式</template> · {{ item.state==='COMPLETE'?'已完成':item.state==='ASSESS'?'待自评':'草稿' }}</small></span><ArrowRight :size="17" />
      </button>
    </section>
    <section v-if="selected" class="panel">
      <div class="section-head"><h2>{{ selected.title }}</h2><span class="pill">V{{ selected.version }}</span></div>
      <div class="actions compact">
        <button class="secondary" @click="reading=true">阅读材料</button>
        <button class="secondary" @click="act(async()=>{showVersions=await api('/materials/'+selected?.id+'/versions')})">版本历史</button>
        <button v-if="materialArchive && !selected.archived" class="secondary" @click="openPointsEditor">维护知识点</button>
        <button v-if="materialArchive" class="link" @click="archiveMaterial">{{ selected.archived?'恢复材料':'归档' }}</button>
      </div>
      <p v-if="needsPoints(selected)" class="warn-banner" role="status">
        {{ selected.parseStatus === 'PROCESSING_FAILED' ? '该版本自动提取知识点失败，请手动补充并确认知识点后再开始复述。' : '该版本尚未确认知识点，请先维护知识点。' }}
      </p>
      <div v-if="selected.points.length" class="points-preview">
        <div class="points-preview-head"><small class="muted">本版本评价知识点（{{ selected.points.length }} 条）</small></div>
        <ol class="points-chip-list">
          <li v-for="(pt, idx) in selected.points.slice(0, 6)" :key="idx"><span>{{ String(idx + 1).padStart(2, '0') }}</span>{{ pt }}</li>
        </ol>
        <small v-if="selected.points.length > 6" class="muted">另有 {{ selected.points.length - 6 }} 条知识点，点击“维护知识点”可查看全部。</small>
      </div>
      <template v-if="!selected.archived">
      <template v-if="mode === 'HINT'">
      <div class="section-head subhead"><h2>提示关键词</h2><button class="link" @click="openKeywordEditor">编辑关键词</button></div>
      <div v-if="words.length" class="tags"><span v-for="word in words" :key="word" class="pill blue">{{ word }}</span></div>
      <p v-else class="muted">你还没有为此版本设置关键词。</p>
      </template>
      <div class="section-head subhead"><h2>选择模式</h2></div>
      <div class="option-grid">
        <button class="option" :class="{chosen:mode==='HINT'}" @click="mode='HINT'"><Eye :size="20" /><strong>提示模式</strong><small>复述时显示关键词</small></button>
        <button class="option" :class="{chosen:mode==='CHALLENGE'}" @click="mode='CHALLENGE'"><EyeOff :size="20" /><strong>挑战模式</strong><small>独立回忆后按知识点自评</small></button>
      </div>
      <button class="primary block" :disabled="busy || needsPoints(selected)" @click="start">开始复述 <ArrowRight :size="18" /></button>
      </template>
    </section>
    <section v-else class="panel empty"><BookOpen :size="32" /><h3>选择一份课程材料</h3><p>你可以阅读正文、设置关键词并选择复述模式。</p></section>
  </div>
  <section v-else class="panel editor">
    <div class="section-head"><button class="link" :disabled="busy || (checkingDraft && loading)" data-app-back @click="back"><ArrowLeft :size="17" /> 返回材料</button><span class="pill blue">{{ record.mode==='CHALLENGE'?'挑战模式':'提示模式' }}</span></div>
    <h2>{{ record.title }} <small class="muted">V{{ record.version }}</small></h2>
    <div v-if="checkingDraft">
      <p v-if="loading" class="muted" role="status">正在确认服务端草稿…</p>
      <template v-else>
        <p class="muted">服务器暂时无法确认归属。本机草稿仍保留，连接后可重试。</p>
        <button class="secondary" @click="load">重新确认草稿</button>
      </template>
    </div>
    <div v-else-if="draftConflict !== undefined">
      <p class="pre">{{ draftConflict }}</p>
      <button class="secondary" :disabled="busy" @click="reloadDraft">重新加载服务器草稿</button>
    </div>
    <template v-else-if="editableDraft">
      <section v-if="supplementing" class="subhead">
        <h3>独立复述（已封存）</h3>
        <p class="pre">{{ record.text || '已跳过首轮' }}</p>
        <h3>本次提示词</h3>
        <p v-if="loadingChallengeWords" class="muted" role="status">正在加载提示词…</p>
        <template v-else-if="challengeWordsError">
          <p class="muted">{{ challengeWordsError }}</p>
          <button class="secondary" @click="loadChallengeWords(record)">重新加载提示词</button>
        </template>
        <ul v-else-if="challengeWords.length">
          <li v-for="word in challengeWords" :key="word">{{ word }}</li>
        </ul>
        <p v-else class="muted">本次没有设置提示词，你可以直接继续。</p>
      </section>
      <p v-else-if="record.mode==='CHALLENGE'" class="muted">挑战进行中，请独立完成复述。</p>
      <div class="feynman-guide" aria-label="费曼表达引导">
        <span><Sparkles :size="14" /> 费曼三步法：</span>
        <span class="guide-step">① 一句话讲清定义</span>
        <span class="guide-step">② 解释原理或原因</span>
        <span class="guide-step">③ 举一个真实案例</span>
      </div>
      <RecitationCoach v-if="record.mode==='HINT'" :key="record.id" :keywords="record.keywords||[]" />
      <RecitationTools :key="record.id + (record.state || '')" :record-id="record.id" :disabled="busy" @append="appendVoice" />
      <label>{{ firstRound ? '独立复述' : supplementing ? '补充复述' : '我的复述' }}<textarea v-model="text" rows="9" maxlength="16000" :readonly="busy" placeholder="合上材料，像给零基础同学讲课一样，从你记得的概念讲起…" @input="editText"></textarea></label>
      <div class="section-head footer-line"><small class="muted" aria-live="polite">{{ syncing ? '正在同步…' : saved || '草稿仅自己可见' }} · {{ text.length }} / 16000</small>
        <div class="actions"><button class="secondary" :disabled="busy || syncing" @click="autosave"><Save :size="17" /> 保存草稿</button>
          <template v-if="firstRound">
            <button v-if="!text.trim()" class="secondary" :disabled="busy || syncing" @click="sealFirst(true)">暂时想不起来</button>
            <button class="primary" :disabled="busy || syncing || !text.trim()" @click="sealFirst(false)">封存首轮并看词 <ArrowRight :size="18" /></button>
          </template>
          <button v-else class="primary" :disabled="busy || syncing || !canEvaluate" @click="evaluate">结束复述并自评 <ArrowRight :size="18" /></button></div>
      </div>
    </template>
    <template v-else>
      <div class="workbench-bar">
        <div class="workbench-title"><Columns2 :size="17" /> <strong>双栏对照工作台</strong><small class="muted">查看本次复述和材料快照</small></div>
        <button type="button" class="link" @click="showSourcePane=!showSourcePane">{{ showSourcePane ? '收起原文对照' : '展开原文对照' }}</button>
      </div>
      <div class="workbench-split" :class="{ single: !showSourcePane }">
        <article ref="frozenPane" class="workbench-pane">
          <div class="pane-head">
            <strong>我的复述（已冻结）</strong>
            <span class="pill blue">{{ text.length }} 字</span>
          </div>
          <div class="pane-body">
            <template v-if="enhancedRecord && record.mode==='CHALLENGE'">
              <h3 class="pane-subhead">独立复述</h3>
              <EvidencePassage :text="text || '未填写'" :quote="evidence?.source==='INDEPENDENT' ? evidence.quote : undefined" />
              <h3 class="pane-subhead">看词后的补充</h3>
              <EvidencePassage :text="record.supplementBody || '未补充'" :quote="evidence?.source==='SUPPLEMENT' ? evidence.quote : undefined" />
            </template>
            <template v-else>
              <h3 v-if="enhancedRecord" class="pane-subhead">提示复述</h3>
              <h3 v-else-if="record.mode==='CHALLENGE' && record.state==='COMPLETE'" class="pane-subhead">历史复述</h3>
              <EvidencePassage :text="text" :quote="evidence?.source==='HINT' ? evidence.quote : undefined"><template v-for="(seg, idx) in recitationSegments" :key="idx"><mark v-if="seg.highlight" class="kw-mark">{{ seg.text }}</mark><template v-else>{{ seg.text }}</template></template></EvidencePassage>
            </template>
          </div>
        </article>
        <article v-if="showSourcePane" class="workbench-pane source-pane">
          <div class="pane-head">
            <strong>材料原文对照</strong>
            <span class="pill">V{{ record.version }}</span>
          </div>
          <div class="pane-body">
            <MarkdownView :content="record.content || '暂无原文快照。'" compact />
          </div>
        </article>
      </div>
      <RecitationInsight v-if="record.materialAccessible !== false" :key="record.id" :record-id="record.id" :show-keywords="record.mode==='HINT'" />
      <p v-if="record.state==='COMPLETE' && record.aiResult?.preassessment?.feedback" class="pre"><strong>AI 检验结果</strong><br>{{ record.aiResult.preassessment.feedback }}</p>
      <details v-if="record.state==='COMPLETE' && record.aiResult && record.materialAccessible !== false">
        <summary>查看 AI 建议和讨论记录</summary>
        <p v-if="record.aiResult.preassessment">本次预评使用：{{ usedSourceLabel(record.aiResult.preassessment.usedSource) }}</p>
        <p v-for="s in record.aiResult.preassessment?.items ?? []" :key="s.knowledgePointId">{{ pointList.find(p=>p.id===s.knowledgePointId)?.pointText }} · {{ options.find(o=>o.value===s.result)?.label }} · {{ s.reason }} <button v-if="hasQuotedPassage(record,s)" type="button" class="link" @click="locateEvidence(s)">定位原句</button></p>
        <p v-for="comment in record.aiResult.preassessment?.comments ?? []" :key="comment.knowledgePointId">{{ pointList.find(p=>p.id===comment.knowledgePointId)?.pointText }} · {{ comment.reason }}</p>
        <div v-for="(entry,i) in record.aiResult.chats ?? []" :key="i"><p>{{ entry.question }}</p><p>{{ entry.message }}</p><small>{{ usedSourceLabel(entry.usedSource) }}</small></div>
      </details>
      <FollowUpTraining :key="record.id + ':' + followupVersion" :record-id="record.id" />
      <F3Assessment v-if="enhancedRecord && record.state==='ASSESS'" :key="record.id" :record="record" @locate="locateEvidence" @assessed="followupVersion++" @completed="item => act(() => openRecord(item))" />
      <template v-else>
      <div class="section-head subhead"><h2>知识点自评</h2><span v-if="record.state==='COMPLETE'" class="pill cyan"><Check :size="16" /> 已完成</span><span v-else class="pill blue">已评 {{ assessmentStats.rated }} / {{ assessmentStats.total }}</span></div>
      <div v-if="assessmentStats.total" class="assess-summary">
        <div class="assess-track" aria-hidden="true">
          <i class="seg-mastered" :style="{ width: (assessmentStats.mastered / assessmentStats.total * 100) + '%' }"></i>
          <i class="seg-unsure" :style="{ width: (assessmentStats.unsure / assessmentStats.total * 100) + '%' }"></i>
          <i class="seg-missed" :style="{ width: (assessmentStats.missed / assessmentStats.total * 100) + '%' }"></i>
        </div>
        <div class="assess-legend">
          <small class="muted">遗漏和存疑会进入复习中心。</small>
          <span class="legend-counts">
            <b class="c-mastered">已掌握 {{ assessmentStats.mastered }}</b>
            <b class="c-unsure">存疑 {{ assessmentStats.unsure }}</b>
            <b class="c-missed">遗漏 {{ assessmentStats.missed }}</b>
          </span>
        </div>
      </div>
      <div v-for="(point, idx) in pointList" :key="point.id" class="assessment assessment-card" :class="ratings[point.id] ? 'rated-' + ratings[point.id].toLowerCase() : ''">
        <div class="assessment-label"><span class="point-no">{{ String(idx + 1).padStart(2, '0') }}</span><strong>{{ point.pointText }}</strong></div>
        <div class="segments"><button v-for="option in options" :key="option.value" :disabled="record.state==='COMPLETE'" :class="[{chosen:ratings[point.id]===option.value}, 'rate-' + option.value.toLowerCase()]" @click="ratings[point.id]=option.value">{{ option.label }}</button></div>
        <p v-if="record.state==='COMPLETE' && aiSuggestion(point.id)" class="muted ai-compare">
          AI 建议：<b :class="'c-' + aiSuggestion(point.id)!.result.toLowerCase()">{{ options.find(o=>o.value===aiSuggestion(point.id)!.result)?.label }}</b>
          → 最终自评：<b :class="'c-' + (ratings[point.id] || '').toLowerCase()">{{ options.find(o=>o.value===ratings[point.id])?.label || '—' }}</b>
          <small v-if="ratings[point.id] && ratings[point.id] !== aiSuggestion(point.id)!.result" class="pill">已改判</small>
          <span v-if="aiSuggestion(point.id)!.reason"> · {{ aiSuggestion(point.id)!.reason }}</span>
        </p>
      </div>
      <label v-if="record.reviewId && record.state!=='COMPLETE'" class="checkbox"><input v-model="keepReview" type="checkbox" /> 掌握后仍安排下一次复习</label>
      <template v-if="!enhancedRecord">
        <p v-if="aiSource" class="muted">AI 来源：{{ aiSourceLabel }}</p>
        <p v-if="aiSource?.source === 'CLASS' && aiProvider" class="muted">
          选择获取建议后，本次复述与评价知识点会发送给 Dify Cloud 和 {{ aiProvider }}。你也可以手选自评。
        </p>
        <div v-if="canRequestAi" class="actions"><button class="secondary" :disabled="aiBusy" @click="feedback">{{ aiBusy?'正在获取建议…':'获取 AI 建议' }}</button></div>
        <p v-else-if="aiSource" class="muted">AI 目前不可用，可以继续手选自评。</p>
      </template>
      <p v-if="aiText" class="pre">{{ aiText }}</p>
      <div class="actions subhead">
        <button v-if="record.state!=='COMPLETE'" class="primary" :disabled="busy || !pointList.length || pointList.some(point=>!ratings[point.id])" @click="complete">提交自评</button>
        <template v-else>
          <a v-if="nextReview" class="primary" :href="nextReview">继续下一个知识点</a>
          <a :class="nextReview?'secondary':'primary'" href="#review">查看复习计划</a>
          <a v-if="comparisonLink" class="secondary" :href="comparisonLink">复述对照</a>
            <button v-if="weakPoints.length && record.materialAccessible !== false" type="button" class="secondary weak-card-cta" @click="openWeakCardsModal"><Layers :size="15" /> 将 {{ weakPoints.length }} 个薄弱点转成闪卡</button>
            <label v-if="shareTargets.length">发布到班级<select v-model="destination"><option value="">请选择班级</option><option v-for="c in shareTargets" :key="c.id" :value="c.id">{{ c.name }}</option></select></label>
            <button v-if="shareTargets.length" type="button" class="secondary" :disabled="!destination" @click="publishResult">发布学习成果</button>
            <p v-if="shareError" class="muted" role="status">{{ shareError }}</p>
            <button class="secondary" :disabled="exporting" @click="exportRecitation">{{ exporting?'正在导出…':'导出复述' }}</button>
        </template>
      </div>
      </template>
    </template>
    <button v-if="!enhancedRecord && !checkingDraft" class="link danger subhead" :disabled="busy" @click="removeRecord=true">删除记录</button>
  </section>
  <Dialog v-if="editingPoints && selected" title="维护本版本知识点" @close="closePointsEditor">
    <KnowledgePointEditor
      :points="editablePoints"
      :loading="loadingPoints"
      :busy="busy"
      :error="error"
      hint="确认自动提取的建议或逐条增删排序；若该版本已有复述记录，请到知识库发布新版本。"
      @save="saveConfirmedPoints"
    />
  </Dialog>
  <Dialog v-if="reading && selected" :title="selected.title" @close="reading=false"><MarkdownView :content="selected.content" /></Dialog>
  <Dialog v-if="showVersions" title="材料版本历史" @close="showVersions=undefined"><details v-for="version in showVersions" :key="version.versionId"><summary>V{{ version.version }} · {{ version.title }}</summary><MarkdownView :content="version.content" compact /><ul><li v-for="(point, index) in version.points" :key="index">{{ point }}</li></ul><button type="button" class="secondary" :disabled="busy" @click="chooseVersion(version)">选择这个版本</button></details></Dialog>
  <Dialog v-if="editingWords" title="编辑提示关键词" @close="closeKeywordEditor">
    <form @submit.prevent="saveKeywords">
      <p class="muted">已开始的复述保留原关键词。</p><div v-for="(_,index) in currentWords" :key="index" class="field-row"><input v-model="currentWords[index]" :aria-label="'关键词 '+(index+1)" maxlength="120" /><button type="button" class="secondary" @click="currentWords.splice(index,1)">删除</button></div>
      <p v-if="error" class="error">{{ error }}</p><div class="actions"><button type="button" class="secondary" :disabled="currentWords.length>=30" @click="currentWords.push('')"><Plus :size="16" /> 添加关键词</button><button class="primary" :disabled="busy">保存关键词</button></div>
    </form>
  </Dialog>
  <Dialog v-if="flashcardModal" title="将薄弱知识点转成知识卡片" @close="flashcardModal=false">
    <div v-if="flashcardDone" class="weak-done">
      <p class="notice" role="status">已将 {{ flashcardDone.count }} 张闪卡存入知识库！</p>
      <div class="actions compact">
        <a class="primary" :href="'#library?course=' + flashcardDone.courseId + '&tab=cards'" @click="flashcardModal=false">前往知识库刷闪卡 <ArrowRight :size="16" /></a>
        <button type="button" class="secondary" @click="flashcardModal=false">留在当前页</button>
      </div>
    </div>
    <form v-else class="weak-form" @submit.prevent="saveWeakCards">
      <p class="muted">把本次“遗漏”或“存疑”的知识点一键转为问答闪卡，随时进入翻转刷题模式巩固。</p>
      <p v-if="flashcardLoading" class="muted">正在读取知识库课程…</p>
      <template v-else>
        <div class="weak-targets">
          <label>存入课程
            <select v-model="targetCourseId" :disabled="flashcardBusy || !!weakCardBatch" @change="loadChaptersForCourse(targetCourseId)">
              <option value="">自动新建“费曼薄弱点集”</option>
              <option v-for="c in libraryCourses" :key="c.id" :value="c.id">{{ c.title }}</option>
            </select>
          </label>
          <label v-if="targetCourseId">存入章节
            <select v-model="targetChapterId" :disabled="flashcardChapterLoading || flashcardBusy || !!weakCardBatch">
              <option value="">自动新建章节（以材料命名）</option>
              <option v-for="ch in libraryChapters" :key="ch.id" :value="ch.id">{{ ch.title }}</option>
            </select>
          </label>
        </div>
        <p v-if="flashcardChapterLoading" class="muted">正在读取章节…</p>
        <p v-if="weakCardBatch && !flashcardBusy" class="muted">本批内容已锁定。重试将继续保存原内容，并跳过已保存的卡片；如需编辑，请先完成本批，再到知识库修改。</p>
        <div class="weak-draft-list">
          <div v-for="(draft, idx) in weakCardDrafts" :key="draft.pointId" class="weak-draft-card">
            <label class="checkbox"><input v-model="draft.included" type="checkbox" :disabled="flashcardBusy || !!weakCardBatch" /> <strong>卡片 {{ idx + 1 }}</strong></label>
            <label>问题<input v-model="draft.question" maxlength="400" :disabled="!draft.included || flashcardBusy || !!weakCardBatch" /></label>
            <label>参考答案<textarea v-model="draft.answer" rows="2" maxlength="4000" :disabled="!draft.included || flashcardBusy || !!weakCardBatch"></textarea></label>
          </div>
        </div>
        <p v-if="flashcardError" class="error" role="alert">{{ flashcardError }}</p>
        <div class="actions compact">
          <button class="primary" :disabled="flashcardBusy || flashcardLoading || flashcardChapterLoading">{{ flashcardBusy ? '正在生成闪卡…' : weakCardBatch ? '继续保存本批闪卡' : '一键存入知识库' }}</button>
        </div>
      </template>
    </form>
  </Dialog>
  <Dialog v-if="removeRecord" title="删除这条复述？" @close="removeRecord=false"><p>如果已发布关联成果，删除时将一并撤回分享。</p><p v-if="error" class="error">{{ error }}</p><button class="danger-button" :disabled="busy" @click="remove">确认删除</button></Dialog>
  </template>
</template>

<style scoped>
.material-filters{display:grid;grid-template-columns:1fr minmax(110px,.7fr);gap:.55rem;margin:.65rem 0}
.material-filters label{margin:0}
.material-filters input,.material-filters select{min-width:0}
.warn-banner{margin:.75rem 0;padding:.65rem .85rem;border-radius:10px;border:1px solid rgba(255,149,0,.35);background:var(--warning-bg);color:var(--warning-text);font-size:13px;font-weight:600}
.points-preview{margin:.8rem 0;padding:.75rem .9rem;border:1px solid var(--separator);border-radius:12px;background:var(--bg-subtle)}
.points-preview-head{margin-bottom:.45rem}
.points-chip-list{list-style:none;padding:0;margin:0;display:grid;gap:.35rem}
.points-chip-list li{display:flex;align-items:baseline;gap:.45rem;font-size:13px;color:var(--text-primary);line-height:1.45}
.points-chip-list li span{font-size:11px;font-weight:700;color:var(--brand-deep);background:var(--brand-soft);padding:1px 6px;border-radius:999px;font-variant-numeric:tabular-nums}
.feynman-guide{display:flex;flex-wrap:wrap;align-items:center;gap:.45rem;margin:.7rem 0 .85rem;padding:.55rem .8rem;border-radius:11px;border:1px solid var(--separator);background:var(--brand-soft);font-size:12.5px;color:var(--brand-deep);font-weight:600}
.feynman-guide svg{vertical-align:text-bottom}
.guide-step{padding:2px 8px;border-radius:999px;background:var(--bg-card);border:1px solid var(--separator);color:var(--brand-deep-2);font-weight:500}
.workbench-bar{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:.5rem;margin:.85rem 0 .55rem}
.workbench-title{display:flex;flex-wrap:wrap;align-items:center;gap:.45rem;color:var(--text-primary)}
.workbench-split{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:.85rem;margin-bottom:1rem}
.workbench-split.single{grid-template-columns:1fr}
.workbench-pane{display:flex;flex-direction:column;border:1px solid var(--separator);border-radius:var(--radius-card);background:var(--bg-card);overflow:hidden;min-width:0}
.source-pane{background:var(--bg-subtle);border-color:var(--separator)}
.pane-head{display:flex;align-items:center;justify-content:space-between;gap:.5rem;padding:.65rem .9rem;border-bottom:1px solid var(--separator);background:var(--bg-subtle);font-size:13px;color:var(--text-sidebar)}
.source-pane .pane-head{background:var(--brand-soft);border-bottom-color:var(--separator);color:var(--brand-deep)}
.pane-body{padding:.85rem .95rem;max-height:340px;overflow-y:auto;font-size:13.5px;line-height:1.7}
.pane-subhead{margin:.5rem 0 .25rem;font-size:13.5px;color:var(--brand-deep-2)}
.pane-subhead:first-child{margin-top:0}
.kw-mark{background:var(--warning-bg);color:var(--warning-text);padding:0 3px;border-radius:4px;font-weight:600}
.assess-summary{margin:.55rem 0 .8rem;padding:.75rem .9rem;border:1px solid var(--separator);border-radius:12px;background:var(--bg-subtle)}
.assess-track{display:flex;height:8px;border-radius:999px;background:var(--ring-track);overflow:hidden;margin-bottom:.5rem}
.assess-track i{display:block;height:100%;transition:width .25s ease}
.seg-mastered{background:var(--success)}
.seg-unsure{background:var(--warning)}
.seg-missed{background:var(--danger)}
.assess-legend{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:.5rem;font-size:12.5px}
.legend-counts{display:flex;flex-wrap:wrap;gap:.75rem;font-variant-numeric:tabular-nums}
.c-mastered{color:var(--success-text)}
.c-unsure{color:var(--warning-text)}
.c-missed{color:var(--danger-text)}
.assessment-card{padding:12px 14px;margin:.45rem 0;border:1px solid var(--separator);border-radius:12px;background:var(--bg-card);transition:border-color .15s,background .15s}
.assessment-card.rated-mastered{border-color:rgba(52,199,89,.35);background:var(--success-bg)}
.assessment-card.rated-unsure{border-color:rgba(255,149,0,.35);background:var(--warning-bg)}
.assessment-card.rated-missed{border-color:rgba(255,59,48,.30);background:var(--danger-bg)}
.assessment-label{display:flex;align-items:baseline;gap:.5rem;min-width:0;flex:1 1 220px}
.point-no{font-size:11px;font-weight:700;color:var(--text-secondary);background:var(--bg-page);padding:2px 7px;border-radius:999px;font-variant-numeric:tabular-nums}
.segments button.rate-mastered.chosen{background:var(--success-text);color:var(--bg-card)}
.segments button.rate-unsure.chosen{background:var(--warning-text);color:var(--bg-card)}
.segments button.rate-missed.chosen{background:var(--danger-text);color:var(--bg-card)}
.weak-card-cta{border-color:var(--brand);background:var(--brand-soft);color:var(--brand-deep)}
.weak-targets{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:.6rem;margin:.5rem 0}
.weak-targets label{margin:0}
.weak-draft-list{display:grid;gap:.65rem;max-height:280px;overflow-y:auto;margin:.6rem 0}
.weak-draft-card{padding:.65rem .8rem;border:1px solid var(--separator);border-radius:10px;background:var(--bg-subtle);display:grid;gap:.4rem}
.weak-draft-card label{margin:0}
.weak-done{display:grid;gap:.85rem}
@media(max-width:820px){.workbench-split{grid-template-columns:1fr}.weak-targets{grid-template-columns:1fr}}
@media(max-width:370px){.material-filters{grid-template-columns:1fr}}
</style>
