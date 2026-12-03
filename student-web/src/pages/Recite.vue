<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ArrowLeft, ArrowRight, BookOpen, Check, Eye, EyeOff, Layers3, Plus, Save } from 'lucide-vue-next'
import { api, dateLabel, message, newId, session } from '../api'
import type { Material, Recitation, Review } from '../types'
import { knowledgePoints, listMaterials, type KnowledgePoint } from '../materials'
import Dialog from '../components/Dialog.vue'
import { parseCourseware } from '../courseware'
import RecitationCoach from '../components/RecitationCoach.vue'
import RecitationInsight from '../components/RecitationInsight.vue'
import RecitationTools from '../components/RecitationTools.vue'
import FollowUpTraining from '../components/FollowUpTraining.vue'

const props = defineProps<{route:string}>()
const materialList = ref<Material[]>([])
const history = ref<Recitation[]>([])
const selected = ref<Material>()
const mode = ref('HINT')
const words = ref<string[]>([])
const course = ref('')
const category = ref('')
const archiveView = ref(false)
const materialFilter = ref('')
const record = ref<RecitationDetail>()
const text = ref('')
const pointList = ref<KnowledgePoint[]>([])
const ratings = ref<Record<string, string>>({})
type RecitationDetail = Recitation & { flow?: string | null; supplementBody?: string | null }
type ApiRecitation = RecitationDetail & { body?: string; stage?: 'DRAFT' | 'SUPPLEMENT' | 'ASSESS' | 'COMPLETE' }
type Assessment = { knowledgePointId: string; result: string }
const keepReview = ref(false)
const saved = ref('')
const error = ref('')
const busy = ref(false)
const syncing = ref(false)
const loading = ref(true)
const checkingDraft = ref(false)
const enhancedRecord = computed(() => record.value?.flow === 'F3_V02')
const editableDraft = computed(() => record.value?.state === 'DRAFT' && !enhancedRecord.value && !checkingDraft.value)
const editMaterial = ref<Material | null>()
const coursewareBusy=ref(false)
const coursewareSummary=ref('')
const coursewareWarning=ref('')
let coursewareRequest=0
function resetCourseware() {
  ++coursewareRequest
  coursewareBusy.value=false
  coursewareSummary.value=''
  coursewareWarning.value=''
  if(editMaterial.value===undefined)error.value=''
}
watch(editMaterial,resetCourseware,{flush:'sync'})
onBeforeUnmount(resetCourseware)
const editingPoints = ref(false)
const confirmPointsField = ref('')
const showVersions = ref<Material[]>()
const reading = ref(false)
const editingWords = ref(false)
const currentWords = ref<string[]>([])
const titleField = ref('')
const contentField = ref('')
const pointsField = ref('')
const parseMode = ref('MANUAL')
const removeRecord = ref(false)
const aiEnabled = ref(false)
const aiText = ref('')
const aiBusy = ref(false)
const query = new URLSearchParams(props.route.split('?')[1])
const queue=(query.get('queue')||'').split(',').filter(id=>/^[0-9a-f-]{36}$/.test(id)).slice(0,49)
const nextReview=queue[0]?'#recite?'+new URLSearchParams({review:queue[0],queue:queue.slice(1).join(',')}):''
const planLink=computed(()=>{
  const id=query.get('task')||record.value?.taskId
  return id?'#plan?'+new URLSearchParams({task:id}):''
})
const exporting=ref(false)
const classId = session.classId
const recitationsPath = '/recitations?classId=' + encodeURIComponent(classId)
const legacyStorage = 'zhishi.recite.' + session.user?.id
const storage = legacyStorage + '.' + classId
type LocalDraft = { id:string; materialId:string; versionId:string; mode:string; text:string; revision?:number; reviewId?:string; taskId?:string; title:string; version:number }
let timer: ReturnType<typeof setTimeout> | undefined
let pending: Promise<RecitationDetail> | undefined
const materialArchive = computed(() => selected.value?.ownerId === session.user?.id)
const needsPoints = (item?: Material) => !!item && (!item.points.length || item.parseStatus !== 'READY')
const historicalVersion = computed(() => selected.value?.versionId !== materialList.value.find(item => item.id === selected.value?.id)?.versionId)
const categories = computed(() => [...new Set(materialList.value.map(item=>item.course || '未分类'))]
  .sort((a,b)=>a.localeCompare(b,'zh-CN')))
const visibleMaterials = computed(() => {
  const term=materialFilter.value.trim().toLocaleLowerCase()
  return materialList.value.filter(item=>(!category.value || (item.course || '未分类')===category.value) &&
    item.title.toLocaleLowerCase().includes(term))
})
const options = [{value:'MASTERED',label:'已掌握'},{value:'MISSED',label:'遗漏'},{value:'UNSURE',label:'存疑'}]

function localDraft(key: string): LocalDraft | undefined {
  try {
    const reviewId = query.get('review')
    const id = query.get('record') || localStorage.getItem(reviewId ? key+'.review.'+reviewId : key)
    if (!id) return undefined
    const draft: LocalDraft | null = JSON.parse(localStorage.getItem(key+'.draft.'+id) || 'null')
    if (draft?.id === id && (!reviewId || reviewId === draft.reviewId)
        && (!query.get('task') || query.get('task') === draft.taskId)
        && (!query.get('material') || query.get('material') === draft.materialId)) return draft
  }
  catch { return undefined }
}
async function verifyLegacyDraft(draft: LocalDraft): Promise<{ remote?: ApiRecitation } | undefined> {
  if (history.value.some(item => item.id === draft.id && item.versionId === draft.versionId)) return {}
  // The class history is capped, so an older draft can still be verified by its material version.
  try {
    const remote = await api<ApiRecitation>('/recitations/' + draft.id)
    if (remote.versionId !== draft.versionId || remote.materialId !== draft.materialId) return undefined
    const material = await api<{classId: string}>('/material-versions/' + remote.versionId)
    if (material.classId === classId) return { remote }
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
    if (!localStorage.getItem(storage) && localStorage.getItem(legacyStorage) === draft.id) {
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
  record.value = { ...draft, state:'DRAFT', revision:draft.revision || 0, updated:'' }
  text.value = draft.text
  saved.value = '已恢复本地草稿'
}
function keepLocal() {
  const item = record.value
  if (!item || !editableDraft.value) return
  try {
    localStorage.setItem(storage+'.draft.'+item.id, JSON.stringify({ id:item.id, materialId:item.materialId, versionId:item.versionId,
      mode:item.mode, text:text.value, revision:item.revision || undefined, reviewId:item.reviewId, taskId:item.taskId||undefined, title:item.title, version:item.version }))
    localStorage.setItem(storage,item.id)
    if(item.reviewId) localStorage.setItem(storage+'.review.'+item.reviewId,item.id)
  }
  catch { saved.value = '浏览器存储空间不足，请手动同步' }
}
function clearLocal() {
  const item=record.value
  if(!item) return
  clearStoredDraft(storage, item.id, item.reviewId)
  localStorage.removeItem('zhishi.timer.'+session.user?.id+'.'+classId+'.'+item.id)
}

async function load() {
  loading.value = true
  error.value = ''
  let local = localDraft(storage)
  const legacy = local ? undefined : localDraft(legacyStorage)
  if (local) restoreDraft(local)
  try {
    [materialList.value, history.value] = await Promise.all([listMaterials(archiveView.value),api(recitationsPath)])
    const verified = legacy && await verifyLegacyDraft(legacy)
    if (legacy && verified) {
      local = legacy
      restoreDraft(legacy)
    }
    if (local && record.value?.id === local.id) {
      try {
        const remote = normalize(verified?.remote ?? await api<ApiRecitation>('/recitations/' + local.id))
        if (remote.flow === 'F3_V02' || remote.state !== 'DRAFT') {
          await openRecord(remote)
          if (verified) clearStoredDraft(legacyStorage, local.id, local.reviewId)
        } else {
          if (verified) migrateLegacyDraft(local)
          checkingDraft.value = false
          if (remote.revision === local.revision || remote.text === local.text.trim()) {
            record.value = remote
            text.value = local.text
          }
          else error.value = '服务端草稿已在其他页面更新。可复制此处文字，或打开服务端记录。'
        }
      } catch (e) {
        if (!(e instanceof Error && 'status' in e && e.status === 404)) throw e
        error.value = '未找到服务端草稿。已保留本地文字。'
      }
    } else if (query.get('record')) await openRecord(await api('/recitations/' + query.get('record')))
    else if (query.get('review')) {
      const linkedId=query.get('review')
      const existing=await api<{id?:string}>('/reviews/'+linkedId+'/practice-draft')
      if(existing.id) {
        await openRecord(await api('/recitations/'+existing.id))
        return
      }
      const reviews = await api<Review[]>('/reviews')
      const task = reviews.find(row => row.id === linkedId && row.state === 'PENDING')
      if (task) {
        await openRecord(await api<ApiRecitation>('/recitations', 'POST', {
          id: newId(), versionId: task.versionId, mode: 'CHALLENGE', body: '', reviewId: task.id,
          taskId: query.get('task') || undefined,
        }))
        keepLocal()
      }
      else throw new Error('此任务已更新，请从复习中心重新打开')
    } else {
      const match = materialList.value.find(item => item.id === query.get('material'))
      if (match) await choose(match)
    }
  } catch(e) { error.value = message(e) }
  finally {
    loading.value = false
    api<{enabled:boolean}>('/ai').then(result => aiEnabled.value=result.enabled).catch(() => {})
  }
}
function normalize(item: ApiRecitation): RecitationDetail {
  return { ...item, text: item.body ?? item.text, state: item.stage ?? (item.state === 'COMPLETED' ? 'COMPLETE' : item.state) }
}
async function openRecord(data: ApiRecitation) {
  const item = normalize(data)
  const showAssessments = item.state === 'COMPLETE' || (item.state === 'ASSESS' && item.flow !== 'F3_V02')
  const [points, items] = showAssessments ? await Promise.all([
    knowledgePoints(item.versionId),
    api<{items: Assessment[]}>('/recitations/' + item.id + '/assessments').then(result => result.items),
  ]) : [[], []]
  if (showAssessments && !points.length) throw new Error('该版本缺少可评知识点。')
  clearTimeout(timer)
  checkingDraft.value = false
  pointList.value = points
  ratings.value = Object.fromEntries(items.map(entry => [entry.knowledgePointId, entry.result]))
  record.value = item
  text.value = item.text
  keepReview.value = false
  saved.value = ''
  aiText.value = ''
  if (item.state !== 'DRAFT' || item.flow === 'F3_V02') clearLocal()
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
  selected.value = item
  await loadKeywords(item)
}
watch(mode, () => {
  if (selected.value && !record.value) void loadKeywords(selected.value)
})
async function saveKeywords() {
  const item = selected.value
  if (!item || mode.value !== 'HINT') return
  await act(async () => {
    const result = await api<{terms:string[]}>('/material-versions/' + item.versionId + '/my-keywords', 'PUT', {
      terms: currentWords.value.map(term => term.trim()).filter(Boolean),
    })
    words.value = result.terms
    editingWords.value = false
  })
}
async function toggleArchive() {
  archiveView.value=!archiveView.value
  category.value=''
  materialFilter.value=''
  selected.value=undefined
  loading.value=true
  error.value=''
  try { materialList.value=await listMaterials(archiveView.value) }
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
  if (!material) return
  await act(async () => {
    await openRecord(await api<ApiRecitation>('/recitations', 'POST', {
      id: newId(), versionId: material.versionId, mode: mode.value, body: '', taskId: query.get('task') || undefined,
    }))
    keepLocal()
  })
}
async function sync() {
  while (pending) await pending
  const item = record.value
  if (!item || !editableDraft.value) return
  const submitted = text.value
  syncing.value = true
  const operation = api<ApiRecitation>('/recitations/' + item.id, 'PATCH', { revision: item.revision, body: submitted }).then(normalize)
  pending = operation
  try {
    const next = await operation
    if (record.value?.id !== item.id) return
    if (next.state !== 'DRAFT' || next.flow === 'F3_V02') { await openRecord(next); return }
    record.value = next
    keepLocal()
    saved.value = submitted===text.value ? '已同步' : '待同步'
  } finally { syncing.value = false; if (pending === operation) pending = undefined }
}
async function autosave() {
  if (!editableDraft.value) return
  try { await sync(); error.value='' }
  catch(e) { saved.value = '草稿已保存在本机'; error.value = message(e) }
}
function editText() {
  if (!editableDraft.value) return
  keepLocal()
  saved.value = '待同步'
  clearTimeout(timer)
  timer = setTimeout(autosave,900)
}
function appendVoice(transcript:string) {
  text.value=(text.value+(text.value?' ':'')+transcript).slice(0,16000)
  editText()
}
async function exportRecitation() {
  const item=record.value
  if (!item || item.state !== 'COMPLETE' || enhancedRecord.value) return
  exporting.value=true
  error.value=''
  try {
    const followups=await api<{question:string;answer:string}[]>('/recitations/'+item.id+'/follow-up')
    const assessed=pointList.value.map(point=>'- '+point.pointText+'：'+(options.find(option=>option.value===ratings.value[point.id])?.label||''))
    const answered=followups.filter(prompt=>prompt.answer).map(prompt=>'### '+prompt.question+'\n\n'+prompt.answer)
    const markdown=['# '+item.title,'材料版本：'+item.version,'## 我的复述',item.text,'## 知识点自评',assessed.join('\n'),
      ...(answered.length?['## 追问训练',answered.join('\n\n')]:[])].join('\n\n')
    const url=URL.createObjectURL(new Blob([markdown],{type:'text/markdown;charset=utf-8'}))
    const link=document.createElement('a')
    link.href=url;link.download=item.title.replace(/[\\/:*?"<>|]/g,'_')+'-复述.md'
    link.click()
    setTimeout(()=>URL.revokeObjectURL(url),1000)
  } catch(e) { error.value=message(e) }
  finally { exporting.value=false }
}
watch(() => record.value?.state, state => { if (state && state !== 'DRAFT') clearTimeout(timer) })
async function evaluate() {
  if (!editableDraft.value) return
  await act(async () => {
    clearTimeout(timer)
    await sync()
    if (!editableDraft.value) return
    await openRecord(await api('/recitations/' + record.value?.id + '/evaluate','POST',{revision:record.value?.revision}))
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
async function feedback() {
  if (!window.confirm('将本次复述和评价知识点发送给配置的 AI 服务，继续吗？')) return
  aiBusy.value = true
  try {
    const result = await api<{available:boolean;suggestion?:string;message?:string}>('/ai/recitations/' + record.value?.id,'POST',{})
    aiText.value = result.suggestion || result.message || ''
  } catch(e) { aiText.value = message(e) }
  finally { aiBusy.value = false }
}
function materialForm(item: Material | null) {
  resetCourseware()
  error.value=''
  editMaterial.value = item
  titleField.value = item?.title || ''
  course.value = item?.course && item.course!=='未分类' ? item.course : ''
  contentField.value = item?.content || ''
  pointsField.value = item?.points.join('\n') || ''
  parseMode.value = 'MANUAL'
}
async function readCourseware(event:Event) {
  const input=event.target as HTMLInputElement
  const file=input.files?.[0]
  input.value=''
  if(!file)return
  const request=++coursewareRequest
  coursewareBusy.value=true
  coursewareSummary.value='';coursewareWarning.value='';error.value=''
  try {
    const result=await parseCourseware(file)
    if(request!==coursewareRequest||editMaterial.value===undefined)return
    contentField.value=result.content
    if(!titleField.value)titleField.value=result.title.slice(0,160)
    if(/\.(pdf|docx|pptx)$/i.test(file.name)&&!pointsField.value.trim())parseMode.value='AUTO'
    coursewareSummary.value=result.summary
    coursewareWarning.value=result.warning
  } catch(cause) {
    if(request===coursewareRequest)error.value=message(cause)
  } finally {
    if(request===coursewareRequest)coursewareBusy.value=false
  }
}
async function saveMaterial() {
  if(coursewareBusy.value)return
  await act(async () => {
    const editing = editMaterial.value
    const points = parseMode.value === 'AUTO' ? [] : pointsField.value.split('\n').map(x => x.trim()).filter(Boolean)
    if (parseMode.value === 'MANUAL' && !points.length) throw new Error('请至少填写一条有效知识点（每行一条）。')
    const data = await api<Material>(editing ? '/materials/' + editing.id + '/versions' : '/materials', 'POST', {
      ...(editing ? {} : { classId: session.classId, sourceType: 'STUDENT_PERSONAL', visibility: 'OWNER_AND_TEACHERS' }),
      parseMode: parseMode.value,
      title:titleField.value,course:course.value,content:contentField.value,points,
      expectedVersionId:editing?.versionId,
    })
    const item = editing ? await api<Material>('/materials/' + editing.id) : data
    if(archiveView.value) await toggleArchive()
    category.value=''
    materialFilter.value=''
    materialList.value = [item,...materialList.value.filter(existing=>existing.id!==item.id)]
    editMaterial.value = undefined
    await choose(item)
  })
}
function openPointsEditor() {
  const item = selected.value
  if (!item) return
  error.value = ''
  confirmPointsField.value = item.points.join('\n')
  editingPoints.value = true
}
async function saveConfirmedPoints() {
  const item = selected.value
  if (!item) return
  await act(async () => {
    const lines = [...new Set(confirmPointsField.value.split('\n').map(x => x.trim()).filter(Boolean))]
    if (!lines.length) throw new Error('请至少填写一条有效知识点（每行一条）。')
    const existing = await knowledgePoints(item.versionId)
    const existingIds = new Map(existing.map(point => [point.pointText, point.id]))
    await api('/material-versions/' + item.versionId + '/knowledge-points', 'PUT', {
      items: lines.map((pointText, index) => ({
        ...(existingIds.has(pointText) ? { id: existingIds.get(pointText) } : {}),
        pointText, positionNo: index + 1,
      })),
    })
    const refreshed = await api<Material>('/materials/' + item.id)
    const updated = refreshed.versionId === item.versionId
      ? refreshed
      : { ...item, ...(await api<Material>('/material-versions/' + item.versionId)), id: item.id }
    materialList.value = materialList.value.map(row => row.id === refreshed.id ? refreshed : row)
    editingPoints.value = false
    await choose(updated)
  })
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
  if (editableDraft.value) {
    keepLocal()
    await autosave()
  }
  record.value=undefined
  checkingDraft.value=false
  error.value=''
  history.value=await api<Recitation[]>(recitationsPath).catch(()=>history.value)
  if (query.has('record') || query.has('review')) location.hash='recite'
}
function reconnect() { if (editableDraft.value) void autosave() }
onMounted(()=>{ void load(); window.addEventListener('online',reconnect) })
onBeforeUnmount(()=>{ clearTimeout(timer); keepLocal(); window.removeEventListener('online',reconnect) })
</script>

<template>
  <div class="page-title"><div><h1>知识复述</h1><p>用自己的话讲一遍，再按知识点自评。</p></div>
    <div class="actions compact"><a v-if="planLink" class="secondary" :href="planLink">返回学习计划</a><a v-if="!loading&&!record&&nextReview" class="secondary" :href="nextReview">继续下一个知识点</a><button v-if="!record" class="primary" @click="materialForm(null)"><Plus :size="18" /> 添加材料</button></div>
  </div>
  <p v-if="error" class="error" role="alert">{{ error }} <button v-if="!record" class="link" @click="load">重试</button></p>
  <div v-if="loading && !record" class="panel empty">正在载入…</div>
  <div v-else-if="!record" class="split-layout">
    <section class="panel">
      <div class="section-head"><h2>{{ archiveView?'归档材料':'课程材料' }}</h2><button class="link" :disabled="busy || loading" @click="toggleArchive">{{ archiveView?'返回在用材料':'查看归档' }}</button></div>
      <div class="material-filters">
        <label>搜索材料<input v-model="materialFilter" type="search" placeholder="输入材料标题" /></label>
        <label>课程分类<select v-model="category"><option value="">全部课程</option><option v-for="item in categories" :key="item" :value="item">{{ item }}</option></select></label>
      </div>
      <p v-if="!visibleMaterials.length" class="empty">{{ archiveView?'没有符合条件的归档材料。':materialList.length?'没有符合条件的材料。':'还没有材料，添加一份课程笔记开始练习。' }}</p>
      <button v-for="item in visibleMaterials" :key="item.id" class="material-row selectable" :class="{chosen:selected?.id===item.id}" @click="choose(item)">
        <span class="motion-icon blue"><Layers3 :size="19" /></span><span><strong>{{ item.title }}</strong><small>{{ item.course || '未分类' }} · 版本 {{ item.version }} · {{ item.points.length }} 个知识点</small></span><ArrowRight :size="17" />
      </button>
      <div class="section-head subhead"><h2>复述记录</h2></div>
      <p v-if="!history.length" class="empty">完成首次复述后，记录会保存在这里。</p>
      <button v-for="item in history" :key="item.id" class="material-row selectable" @click="act(async()=>openRecord(await api('/recitations/'+item.id)))">
        <span class="motion-icon cyan"><BookOpen :size="18" /></span><span><strong>{{ item.title }}</strong><small>{{ dateLabel(item.updated) }} · {{ item.state==='COMPLETE'?'已完成':item.state==='ASSESS'?'待自评':'草稿' }}</small></span><ArrowRight :size="17" />
      </button>
    </section>
    <section v-if="selected" class="panel">
      <div class="section-head"><h2>{{ selected.title }}</h2><span class="pill">V{{ selected.version }}</span></div>
      <div class="actions compact">
        <button class="secondary" @click="reading=true">阅读材料</button>
        <button class="secondary" @click="act(async()=>{showVersions=await api('/materials/'+selected?.id+'/versions')})">版本历史</button>
        <button v-if="materialArchive && !selected.archived" class="secondary" @click="openPointsEditor">维护知识点</button>
        <button v-if="materialArchive && !selected.archived && !historicalVersion" class="secondary" @click="materialForm(selected)">编辑材料</button>
        <button v-if="materialArchive" class="link" @click="archiveMaterial">{{ selected.archived?'恢复材料':'归档' }}</button>
      </div>
      <p v-if="needsPoints(selected)" class="muted" role="status">
        {{ selected.parseStatus === 'PROCESSING_FAILED' ? '该版本自动提取知识点失败，请手动补充并确认知识点后再开始复述。' : '该版本尚未确认知识点，请先维护知识点。' }}
      </p>
      <template v-if="!selected.archived">
      <template v-if="mode === 'HINT'">
      <div class="section-head subhead"><h2>提示关键词</h2><button class="link" @click="currentWords=[...words];editingWords=true">编辑关键词</button></div>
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
    <div class="section-head"><button class="link" :disabled="checkingDraft && loading" @click="back"><ArrowLeft :size="17" /> 返回材料</button><span class="pill blue">{{ record.mode==='CHALLENGE'?'挑战模式':'提示模式' }}</span></div>
    <h2>{{ record.title }} <small class="muted">V{{ record.version }}</small></h2>
    <div v-if="checkingDraft">
      <p v-if="loading" class="muted" role="status">正在确认服务端草稿…</p>
      <template v-else>
        <p class="pre">{{ text }}</p>
        <button class="secondary" @click="load">重新确认草稿</button>
      </template>
    </div>
    <p v-else-if="enhancedRecord && record.state !== 'COMPLETE'" class="muted" role="status">请在 Flutter 学生端继续这次复述。</p>
    <template v-else-if="record.state==='DRAFT'">
      <p v-if="record.mode==='CHALLENGE'" class="muted">挑战进行中，请独立完成复述。</p>
      <RecitationCoach v-if="record.mode==='HINT'" :key="record.id" :keywords="record.keywords||[]" />
      <RecitationTools :key="record.id" :record-id="record.id" :disabled="busy" @append="appendVoice" />
      <label>我的复述<textarea v-model="text" rows="9" maxlength="16000" :readonly="busy" placeholder="合上材料，从你记得的概念讲起…" @input="editText"></textarea></label>
      <div class="section-head footer-line"><small class="muted" aria-live="polite">{{ syncing ? '正在同步…' : saved || '草稿仅自己可见' }} · {{ text.length }} / 16000</small>
        <div class="actions"><button class="secondary" :disabled="busy || syncing" @click="autosave"><Save :size="17" /> 保存草稿</button>
          <button class="primary" :disabled="busy || !text.trim()" @click="evaluate">结束复述并自评 <ArrowRight :size="18" /></button></div>
      </div>
    </template>
    <template v-else>
      <details>
        <summary>查看本次复述和材料快照</summary>
        <template v-if="enhancedRecord && record.mode==='CHALLENGE'">
          <h3>独立复述</h3><p class="pre">{{ text || '未填写' }}</p>
          <h3>看词后的补充</h3><p class="pre">{{ record.supplementBody || '未补充' }}</p>
        </template>
        <template v-else>
          <h3 v-if="enhancedRecord">提示复述</h3>
          <h3 v-else-if="record.mode==='CHALLENGE' && record.state==='COMPLETE'">历史复述</h3>
          <p class="pre">{{ text }}</p>
        </template>
        <hr /><p class="pre">{{ record.content }}</p>
      </details>
      <RecitationInsight v-if="!enhancedRecord" :key="record.id" :record-id="record.id" :show-keywords="record.mode==='HINT'" />
      <FollowUpTraining v-if="!enhancedRecord" :key="record.id" :record-id="record.id" />
      <div class="section-head subhead"><h2>知识点自评</h2><span v-if="record.state==='COMPLETE'" class="pill cyan"><Check :size="16" /> 已完成</span></div>
      <p class="muted">遗漏和存疑会进入复习中心。</p>
      <div v-for="point in pointList" :key="point.id" class="assessment"><strong>{{ point.pointText }}</strong>
        <div class="segments"><button v-for="option in options" :key="option.value" :disabled="record.state==='COMPLETE'" :class="{chosen:ratings[point.id]===option.value}" @click="ratings[point.id]=option.value">{{ option.label }}</button></div>
      </div>
      <label v-if="record.reviewId && record.state!=='COMPLETE'" class="checkbox"><input v-model="keepReview" type="checkbox" /> 掌握后仍安排下一次复习</label>
      <div v-if="aiEnabled && !enhancedRecord" class="actions"><button class="secondary" :disabled="aiBusy" @click="feedback">{{ aiBusy?'正在获取建议…':'获取 AI 建议' }}</button></div><p v-if="aiText" class="pre">{{ aiText }}</p>
      <div class="actions subhead">
        <button v-if="record.state!=='COMPLETE'" class="primary" :disabled="busy || !pointList.length || pointList.some(point=>!ratings[point.id])" @click="complete">提交自评</button>
        <template v-else>
          <a v-if="nextReview" class="primary" :href="nextReview">继续下一个知识点</a>
          <a :class="nextReview?'secondary':'primary'" href="#review">查看复习计划</a>
          <template v-if="!enhancedRecord">
            <a v-if="record.reviewId" class="secondary" :href="'#review?compare='+record.reviewId">复述对照</a>
            <a class="secondary" :href="'#circle?recitation='+record.id">发布学习成果</a>
            <button class="secondary" :disabled="exporting" @click="exportRecitation">{{ exporting?'正在导出…':'导出复述' }}</button>
          </template>
        </template>
      </div>
    </template>
    <button v-if="!enhancedRecord && !checkingDraft" class="link danger subhead" :disabled="busy" @click="removeRecord=true">删除记录</button>
  </section>
  <Dialog v-if="editMaterial!==undefined" :title="editMaterial?'发布材料新版本':'添加课程材料'" @close="editMaterial=undefined">
    <form @submit.prevent="saveMaterial"><label>课件文件<input type="file" accept=".txt,.md,.markdown,.pdf,.docx,.pptx" :disabled="busy" @change="readCourseware" /></label><p v-if="coursewareBusy" class="muted" role="status">正在解析课件，请稍候…</p><p v-if="coursewareSummary" class="notice" role="status">{{ coursewareSummary }}</p><p v-if="coursewareWarning" class="muted" role="status">{{ coursewareWarning }}</p><label>材料标题<input v-model.trim="titleField" required maxlength="160" /></label><label>课程分类<input v-model.trim="course" maxlength="80" placeholder="可选，如：数据结构" /></label><label>材料正文<textarea v-model.trim="contentField" rows="5" required maxlength="16000"></textarea></label><label>知识点提取方式<select v-model="parseMode" @change="parseMode==='AUTO' && (pointsField='')"><option value="MANUAL">MANUAL · 手动填写</option><option value="AUTO">AUTO · 本地提取，确认后使用</option></select></label><label v-if="parseMode==='MANUAL'">评价知识点（每行一条）<textarea v-model="pointsField" rows="4" required></textarea></label><p v-else class="muted">保存后将由服务端自动提取知识点建议，确认后即可开始复述。</p><p v-if="error" class="error">{{ error }}</p><button class="primary" :disabled="busy || coursewareBusy">保存材料</button></form>
  </Dialog>
  <Dialog v-if="editingPoints && selected" title="维护本版本知识点" @close="editingPoints=false">
    <form @submit.prevent="saveConfirmedPoints">
      <p class="muted">每行一条知识点；若该版本已有复述记录，请改为“编辑材料”发布新版本。</p>
      <label>知识点列表（每行一条）<textarea v-model="confirmPointsField" rows="5" required></textarea></label>
      <p v-if="error" class="error">{{ error }}</p>
      <button class="primary" :disabled="busy">确认并保存知识点</button>
    </form>
  </Dialog>
  <Dialog v-if="reading && selected" :title="selected.title" @close="reading=false"><p class="pre">{{ selected.content }}</p></Dialog>
  <Dialog v-if="showVersions" title="材料版本历史" @close="showVersions=undefined"><details v-for="version in showVersions" :key="version.versionId"><summary>V{{ version.version }} · {{ version.title }}</summary><p class="pre">{{ version.content }}</p><ul><li v-for="(point, index) in version.points" :key="index">{{ point }}</li></ul><button type="button" class="secondary" :disabled="busy" @click="chooseVersion(version)">选择这个版本</button></details></Dialog>
  <Dialog v-if="editingWords" title="编辑提示关键词" @close="editingWords=false">
    <form @submit.prevent="saveKeywords">
      <p class="muted">已开始的复述保留原关键词。</p><div v-for="(_,index) in currentWords" :key="index" class="field-row"><input v-model="currentWords[index]" :aria-label="'关键词 '+(index+1)" maxlength="120" /><button type="button" class="secondary" @click="currentWords.splice(index,1)">删除</button></div>
      <p v-if="error" class="error">{{ error }}</p><div class="actions"><button type="button" class="secondary" :disabled="currentWords.length>=30" @click="currentWords.push('')"><Plus :size="16" /> 添加关键词</button><button class="primary" :disabled="busy">保存关键词</button></div>
    </form>
  </Dialog>
  <Dialog v-if="removeRecord" title="删除这条复述？" @close="removeRecord=false"><p>如果已发布关联成果，删除时将一并撤回分享。</p><p v-if="error" class="error">{{ error }}</p><button class="danger-button" :disabled="busy" @click="remove">确认删除</button></Dialog>
</template>

<style scoped>
.material-filters{display:grid;grid-template-columns:1fr minmax(110px,.7fr);gap:.55rem;margin:.65rem 0}
.material-filters label{margin:0}
.material-filters input,.material-filters select{min-width:0}
@media(max-width:370px){.material-filters{grid-template-columns:1fr}}
</style>
