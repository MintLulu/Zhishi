<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Archive, BookOpen, FileText, Layers, Play, Plus, ScanText, StickyNote, Upload } from 'lucide-vue-next'
import { api, message, newId, session } from '../api'
import { listMaterials } from '../materials'
import { parseCourseware } from '../courseware'
import type { FlashcardItem } from '../../../packages/web-api/flashcards'
import Dialog from '../components/Dialog.vue'
import FlashcardDrill from '../components/FlashcardDrill.vue'
import MarkdownView from '../components/MarkdownView.vue'
import type { Material } from '../types'

type Course = {id:string;title:string;description:string;archived:boolean}
type Note = {id:string;title:string;body:string}
type Card = {id:string;question:string;answer:string}
type ChapterMaterial = {id:string;available?:boolean;title?:string;version?:number;source?:string}
type Chapter = {id:string;title:string;archived:boolean;notes:Note[];cards:Card[];materials:ChapterMaterial[]}
type CourseDetail = Course & {chapters:Chapter[]}
type Edit = {kind:'course'|'chapter'|'import'|'version'|'note'|'card'|'attach';id?:string}
const props=defineProps<{route?:string}>()
const courses=ref<Course[]>([])
const selected=ref<CourseDetail>()
const activeChapter=ref('')
const archiveView=ref(false)
const category=ref<'materials'|'notes'|'cards'>('materials')
const chapter=computed(()=>selected.value?.chapters.find(item=>item.id===activeChapter.value))
const courseCards=computed<FlashcardItem[]>(()=>(selected.value?.chapters||[])
  .filter(item=>!item.archived)
  .flatMap(ch=>ch.cards.map(card=>({id:card.id,question:card.question,answer:card.answer,chapterTitle:ch.title}))))
const drillDeck=ref<{title:string;cards:FlashcardItem[]}>()
function startChapterDrill() {
  if(!chapter.value?.cards.length) return
  drillDeck.value={
    title:chapter.value.title,
    cards:chapter.value.cards.map(card=>({id:card.id,question:card.question,answer:card.answer})),
  }
}
function startCourseDrill() {
  if(!selected.value || !courseCards.value.length) return
  drillDeck.value={
    title:selected.value.title+'（整门课）',
    cards:courseCards.value,
  }
}
async function listLibraryMaterials() {
  const scopes = session.classId ? (['PERSONAL', 'CLASS'] as const) : (['PERSONAL'] as const)
  const groups = await Promise.all(scopes.map(scope => listMaterials(false, scope)))
  return [...new Map(groups.flat().map(item => [item.id, item])).values()]
}
const materials=ref<Material[]>([])
const courseFilter=ref('')
watch(courseFilter,()=>{form.value.materialId=''})
const classCourses=computed(()=>new Map(materials.value.filter(m=>m.sourceType==='TEACHER_CLASS').map(m=>[m.courseNo,m.course])))
const available=computed(()=>materials.value.filter(item=>(!courseFilter.value||(item.sourceType==="TEACHER_CLASS"&&item.courseNo===courseFilter.value))&&!chapter.value?.materials.some(link=>link.id===item.id)))
const edit=ref<Edit>()
const coursewareBusy=ref(false)
const coursewareSummary=ref('')
const coursewareWarning=ref('')
let coursewareRequest=0
const selectedFile=ref('')
const fileInput=ref<HTMLInputElement>()
function resetCourseware() {
  ++coursewareRequest
  coursewareBusy.value=false
  coursewareSummary.value=''
  coursewareWarning.value=''
  selectedFile.value=''
}
watch(edit,resetCourseware,{flush:'sync'})
onBeforeUnmount(resetCourseware)
const parseMode=ref('MANUAL')
const form=ref({title:'',description:'',body:'',question:'',answer:'',points:'',source:'',materialId:'',requestId:''})
const loading=ref(false)
const busy=ref(false)
const error=ref('')
const dialogError=ref('')
const notice=ref('')
let selection=0
const titles={
  course:'课程',chapter:'章节',import:'导入材料',version:'更新材料版本',note:'笔记',card:'知识卡片',attach:'关联已有材料',
}
const modalTitle=computed(()=>edit.value ? edit.value.kind==='version' ? titles.version : ['import','attach'].includes(edit.value.kind)
  ? titles[edit.value.kind] : (edit.value.id?'编辑':'新建')+titles[edit.value.kind] : '')
const sections=[
  {id:'materials',label:'学习材料',icon:FileText},{id:'notes',label:'章节笔记',icon:StickyNote},
  {id:'cards',label:'知识卡片',icon:Layers},
] as const

async function load(preferred?:string) {
  const revision=++selection
  error.value=''
  loading.value=true
  try {
    const [list,materialRows]=await Promise.all([
      api<Course[]>('/library/courses?archived='+archiveView.value),listLibraryMaterials(),
    ])
    if(revision!==selection)return
    courses.value=list
    materials.value=materialRows
    const id=list.find(item=>item.id===(preferred||selected.value?.id))?.id||list[0]?.id
    if(id) await openCourse(id)
    else selected.value=undefined
  } catch(e) { if(revision===selection)error.value=message(e) }
  finally { if(revision===selection) loading.value=false }
}
async function openCourse(id:string, preferredChapter?:string) {
  const revision=++selection
  error.value=''
  loading.value=true
  try {
    const result=await api<CourseDetail>('/library/courses/'+id)
    if(revision!==selection)return
    const previous=selected.value?.id===id?activeChapter.value:''
    selected.value=result
    activeChapter.value=result.chapters.find(item=>item.id===(preferredChapter||previous))?.id
      ||result.chapters.find(item=>!item.archived)?.id||result.chapters[0]?.id||''
  } catch(e) { if(revision===selection)error.value=message(e) }
  finally { if(revision===selection) loading.value=false }
}
async function openVersion(link:{id:string}) {
  const item=materials.value.find(row=>row.id===link.id)
  if(!item || item.ownerId!==session.user?.id) return
  try {
    const detail=await api<Material>('/materials/'+item.id)
    resetCourseware()
    edit.value={kind:'version',id:detail.id}
    parseMode.value=detail.parseStatus==='READY'?'MANUAL':'AUTO'
    form.value={title:detail.title,description:'',body:detail.content,question:'',answer:'',points:detail.points.join('\n'),source:'',materialId:'',requestId:newId()}
    dialogError.value=''
  } catch(e) { error.value=message(e) }
}
function open(kind:Edit['kind'], item?:{id:string;title?:string;description?:string;body?:string;question?:string;answer?:string}) {
  resetCourseware()
  dialogError.value=''
  parseMode.value='MANUAL'
  edit.value={kind,id:item?.id}
  form.value={title:item?.title||'',description:item?.description||'',body:item?.body||'',question:item?.question||'',
    answer:item?.answer||'',points:'',source:'',materialId:'',requestId:newId()}
  if(kind==='attach') {
    materials.value=[]
    busy.value=true
    listLibraryMaterials().then(rows=>materials.value=rows).catch(e=>dialogError.value=message(e)).finally(()=>busy.value=false)
  }
}
function pickFile() {
  if(fileInput.value) fileInput.value.value=''
  fileInput.value?.click()
}
function clearFile() {
  if(fileInput.value) fileInput.value.value=''
  selectedFile.value=''
}
async function readFile(event:Event) {
  const input=event.target as HTMLInputElement
  const file=input.files?.[0]
  if(!file)return
  selectedFile.value=file.name
  const request=++coursewareRequest
  coursewareBusy.value=true
  coursewareSummary.value='';coursewareWarning.value='';dialogError.value=''
  try {
    const result=await parseCourseware(file)
    if(request!==coursewareRequest||!['import','version'].includes(edit.value?.kind||''))return
    form.value.body=result.content
    form.value.source=result.source.slice(0,120)
    if(!form.value.title)form.value.title=result.title.slice(0,120)
    if(/\.(pdf|docx|pptx)$/i.test(file.name)&&!form.value.points.trim())parseMode.value='AUTO'
    coursewareSummary.value=result.summary
    coursewareWarning.value=result.warning
  } catch(cause) {
    if(request===coursewareRequest)dialogError.value=message(cause)
  } finally {
    if(request===coursewareRequest)coursewareBusy.value=false
  }
}
async function save() {
  if(coursewareBusy.value)return
  const operation=edit.value
  if(!operation)return
  const courseId=selected.value?.id
  const chapterId=chapter.value?.id
  const value=form.value
  const method=operation.id?'PUT':'POST'
  busy.value=true
  dialogError.value=''
  try {
    switch(operation.kind) {
      case 'course': {
        const result=await api<Course>('/library/courses'+(operation.id?'/'+operation.id:''),method,
          {title:value.title,description:value.description})
        if(!operation.id) archiveView.value=false
        await load(result.id)
        break
      }
      case 'chapter': {
        const result=await api<Chapter>(operation.id?'/library/chapters/'+operation.id:'/library/courses/'+courseId+'/chapters',method,{title:value.title})
        await openCourse(courseId!,result.id)
        break
      }
      case 'import': {
        const points=parseMode.value==='AUTO' ? [] : value.points.split('\n').map(item=>item.trim()).filter(Boolean)
        if(parseMode.value==='MANUAL' && !points.length) throw new Error('请至少填写一条有效知识点（每行一条）。')
        await api('/library/chapters/'+chapterId+'/import','POST',{title:value.title,content:value.body,points,parseMode:parseMode.value,
          source:value.source,requestId:value.requestId})
        break
      }
      case 'version': {
        const current=materials.value.find(item=>item.id===operation.id)
        if(!current) throw new Error('未找到这份个人材料，请刷新后重试。')
        const points=parseMode.value==='AUTO' ? [] : value.points.split('\n').map(item=>item.trim()).filter(Boolean)
        if(parseMode.value==='MANUAL' && !points.length) throw new Error('请至少填写一条有效知识点（每行一条）。')
        await api('/materials/'+operation.id+'/versions','POST',{
          title:value.title,content:value.body,points,parseMode:parseMode.value,expectedVersionId:current.versionId,
        })
        break
      }
      case 'note':
        await api('/library/chapters/'+chapterId+'/notes'+(operation.id?'/'+operation.id:''),method,{title:value.title,body:value.body})
        break
      case 'card':
        await api('/library/chapters/'+chapterId+'/cards'+(operation.id?'/'+operation.id:''),method,{question:value.question,answer:value.answer})
        break
      case 'attach':
        await api('/library/chapters/'+chapterId+'/materials/'+value.materialId,'PUT')
        break
    }
    if(!['course','chapter'].includes(operation.kind) && courseId) {
      await openCourse(courseId)
      materials.value=await listLibraryMaterials()
    }
    edit.value=undefined
    notice.value=operation.kind==='import'?'材料已导入并加入复述材料列表。':operation.kind==='version'?'材料已更新为新版本，旧复述记录仍保留原版本。':'已保存。'
  } catch(e) { dialogError.value=message(e) }
  finally { busy.value=false }
}
async function deleteCourse(course:Course) {
  if(!course.archived || !window.confirm('永久删除课程、章节、笔记、卡片及本课程独有的自建材料？已关联的其他材料与历史记录会保留。')) return
  busy.value=true
  try {
    await api('/library/courses/'+course.id,'DELETE')
    selected.value=undefined
    await load()
    notice.value='课程已删除'
  } catch(e){error.value=message(e)} finally {busy.value=false}
}
async function setArchive(kind:'course'|'chapter',item:{id:string;archived:boolean}) {
  if(!item.archived && !window.confirm('归档'+(kind==='course'?'这门课程':'这个章节')+'？可以稍后恢复其中的内容。'))return
  error.value=''
  try {
    await api('/library/'+(kind==='course'?'courses':'chapters')+'/'+item.id+'/archive','PUT',{archived:!item.archived})
    if(kind==='course') await load()
    else if(selected.value) await openCourse(selected.value.id,item.id)
    notice.value=item.archived?'已恢复。':'已归档。'
  } catch(e) { error.value=message(e) }
}
async function remove(kind:'notes'|'cards'|'materials',id:string) {
  if(!selected.value || !chapter.value || !window.confirm(kind==='materials'?'从此章节移除材料关联？原材料和复述记录会保留。':'删除这条内容？'))return
  error.value=''
  try { await api('/library/chapters/'+chapter.value.id+'/'+kind+'/'+id,'DELETE'); await openCourse(selected.value.id) }
  catch(e) { error.value=message(e) }
}
onMounted(()=>{
  const params=new URLSearchParams(props.route?.split('?')[1])
  const tab=params.get('tab')
  if(tab==='materials'||tab==='notes'||tab==='cards') category.value=tab
  void load(params.get('course')||undefined)
})
</script>

<template>
  <div class="page-title">
    <div><h1>知识库</h1><p>按课程和章节收纳材料、笔记和知识卡片。</p></div>
    <button class="primary" @click="open('course')"><Plus :size="17" /> 新建课程</button>
  </div>
  <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load()">重试</button></p>
  <p v-if="notice" class="muted" role="status">{{ notice }}</p>
  <div class="library-layout">
    <section class="panel course-nav">
      <div class="section-head"><h2>{{ archiveView?'归档课程':'我的课程' }}</h2><button class="link" :data-app-back="archiveView ? true : undefined" @click="archiveView=!archiveView;load()"><Archive :size="15" /> {{ archiveView?'返回':'归档' }}</button></div>
      <p v-if="!courses.length && !loading" class="muted">{{ archiveView?'尚无归档课程。':'建一门课程开始整理。' }}</p>
      <button v-for="course in courses" :key="course.id" class="material-row selectable" :class="{chosen:selected?.id===course.id}" @click="openCourse(course.id)">
        <span class="motion-icon blue"><BookOpen :size="16" /></span><strong>{{ course.title }}</strong>
      </button>
    </section>
    <section v-if="selected" class="library-content">
      <div class="panel course-head">
        <div><h2>{{ selected.title }}</h2><p v-if="selected.description" class="muted">{{ selected.description }}</p></div>
        <div class="actions compact">
          <button v-if="!selected.archived" class="secondary" @click="open('course',selected)">编辑课程</button>
          <button class="link" @click="setArchive('course',selected)">{{ selected.archived?'恢复课程':'归档课程' }}</button>
        <button v-if="selected.archived" class="link danger" :disabled="busy" @click="deleteCourse(selected)">删除课程</button>
        </div>
      </div>
      <div class="panel">
        <div class="section-head"><h2>章节</h2><button v-if="!selected.archived" class="secondary" @click="open('chapter')"><Plus :size="16" /> 新建章节</button></div>
        <div v-if="!selected.chapters.length && !loading" class="empty"><Layers :size="28" /><p>创建章节后可以组织材料、笔记和知识卡片。</p></div>
        <template v-else>
          <div class="segments chapter-picker" aria-label="选择章节">
            <button v-for="item in selected.chapters" :key="item.id" :class="{chosen:item.id===activeChapter}" @click="activeChapter=item.id">
              {{ item.title }}<small v-if="item.archived"> · 已归档</small>
            </button>
          </div>
          <template v-if="chapter">
            <div class="section-head chapter-heading">
              <h3>{{ chapter.title }}</h3>
              <div v-if="!selected.archived" class="actions compact">
                <button v-if="!chapter.archived" class="link" @click="open('chapter',chapter)">编辑章节</button>
                <button class="link" @click="setArchive('chapter',chapter)">{{ chapter.archived?'恢复章节':'归档章节' }}</button>
              </div>
            </div>
            <div class="segments" aria-label="章节内容">
              <button v-for="section in sections" :key="section.id" :class="{chosen:category===section.id}" @click="category=section.id">
                <component :is="section.icon" :size="15" /> {{ section.label }}
              </button>
            </div>
            <section v-if="category==='materials'" class="tab-panel">
              <div v-if="!chapter.archived && !selected.archived" class="actions compact">
                <button class="secondary" @click="open('import')"><Upload :size="15" /> 导入材料</button>
                <button class="link" @click="open('attach')">关联已有材料</button>
              </div>
              <p v-if="!chapter.materials.length" class="muted">章节里还没有材料。</p>
              <article v-for="item in chapter.materials" :key="item.id" class="material-row">
                <FileText :size="18" />
                <template v-if="item.available!==false">
                  <a class="resource-title" :href="'#recite?material='+item.id"><strong>{{ item.title }}</strong><small>版本 {{ item.version }}{{ item.source?' · '+item.source:'' }}</small></a>
                  <div class="actions compact"><a :href="'#recite?material='+item.id" class="link">关键词与知识点</a><button v-if="materials.some(row=>row.id===item.id && row.ownerId===session.user?.id) && !chapter.archived && !selected.archived" class="link" @click="openVersion(item)">更新版本</button><button v-if="!chapter.archived && !selected.archived" class="link" @click="remove('materials',item.id)">移除</button></div>
                </template>
                <template v-else>
                  <strong class="resource-title">材料不可用</strong>
                  <div class="actions compact"><button v-if="!chapter.archived && !selected.archived" class="link" @click="remove('materials',item.id)">移除</button></div>
                </template>
              </article>
            </section>
            <section v-else-if="category==='notes'" class="tab-panel">
              <button v-if="!chapter.archived && !selected.archived" class="secondary" @click="open('note')"><Plus :size="15" /> 新建笔记</button>
              <p v-if="!chapter.notes.length" class="muted">还没有章节笔记。</p>
              <article v-for="item in chapter.notes" :key="item.id" class="entry">
                <div class="section-head"><h3>{{ item.title }}</h3><div v-if="!chapter.archived && !selected.archived" class="actions compact"><button class="link" @click="open('note',item)">编辑笔记</button><button class="link" @click="remove('notes',item.id)">删除</button></div></div>
                <MarkdownView :content="item.body" compact />
              </article>
            </section>
            <section v-else class="tab-panel">
              <div class="actions compact">
                <button v-if="chapter.cards.length" class="primary" @click="startChapterDrill"><Play :size="15" /> 开始闪卡刷题（{{ chapter.cards.length }} 张）</button>
                <button v-if="courseCards.length > chapter.cards.length" class="secondary" @click="startCourseDrill"><Layers :size="15" /> 刷整门课闪卡（{{ courseCards.length }} 张）</button>
                <button v-if="!chapter.archived && !selected.archived" class="secondary" @click="open('card')"><Plus :size="15" /> 新建知识卡片</button>
              </div>
              <p v-if="!chapter.cards.length" class="muted">为难记的知识点创建问答卡片，支持 3D 翻转与键盘快捷键刷题。</p>
              <div class="card-grid">
                <article v-for="item in chapter.cards" :key="item.id" class="entry flashcard-tile">
                  <h3>{{ item.question }}</h3>
                  <details><summary>查看答案</summary><MarkdownView :content="item.answer" compact /></details>
                  <div v-if="!chapter.archived && !selected.archived" class="actions compact"><button class="link" @click="open('card',item)">编辑卡片</button><button class="link" @click="remove('cards',item.id)">删除</button></div>
                </article>
              </div>
            </section>
          </template>
        </template>
      </div>
    </section>
    <div v-else class="panel empty"><ScanText :size="34" /><h2>{{ loading?'正在载入知识库…':'从一门课程开始' }}</h2></div>
  </div>
  <FlashcardDrill v-if="drillDeck" :title="drillDeck.title" :cards="drillDeck.cards" @close="drillDeck=undefined" />
  <Dialog v-if="edit" :title="modalTitle" @close="edit=undefined">
    <form @submit.prevent="save">
      <label v-if="edit.kind==='attach' && classCourses.size">当前班级课程<select v-model="courseFilter"><option value="">个人及当前班级全部材料</option><option v-for="[no,name] in classCourses" :key="no" :value="no">{{name}} · {{no}}</option></select></label>
      <label v-if="edit.kind==='attach'">可关联材料<select v-model="form.materialId" required><option value="">{{ busy?'正在载入…':'选择一份材料' }}</option><option v-for="item in available" :key="item.id" :value="item.id">{{ item.title }}</option></select></label>
      <template v-else-if="edit.kind==='card'">
        <label>问题<input v-model.trim="form.question" maxlength="400" required /></label>
        <label>答案<textarea v-model.trim="form.answer" maxlength="4000" required rows="4"></textarea></label>
      </template>
      <template v-else>
        <div v-if="edit.kind==='import' || edit.kind==='version'" class="file-field">
          <span class="file-label">文件（TXT / MD / PDF / DOCX / PPTX）</span>
          <div class="file-picker">
            <button type="button" class="secondary" :disabled="busy" @click="pickFile">选择文件</button>
            <span class="file-name" :class="{muted:!selectedFile}" role="status">{{ selectedFile || '未选择文件' }}</span>
            <button v-if="selectedFile" type="button" class="link" @click="clearFile">清除</button>
          </div>
          <input ref="fileInput" class="sr-only" type="file" tabindex="-1" accept=".txt,.md,.markdown,.pdf,.docx,.pptx" :disabled="busy" aria-label="材料文件" @change="readFile" />
        </div>
        <label>标题<input v-model.trim="form.title" :maxlength="edit.kind==='course'?80:120" required /></label>
        <label v-if="edit.kind==='course'">课程简介<textarea v-model.trim="form.description" maxlength="400" rows="2"></textarea></label>
        <label v-if="edit.kind==='note' || edit.kind==='import' || edit.kind==='version'">{{ edit.kind==='note'?'笔记正文':'材料正文' }}<textarea v-model="form.body" :maxlength="edit.kind==='note'?12000:16000" required rows="6"></textarea></label>
        <label v-if="edit.kind==='import' || edit.kind==='version'">知识点提取方式<select v-model="parseMode" @change="parseMode==='AUTO' && (form.points='')"><option value="MANUAL">MANUAL · 手动填写</option><option value="AUTO">AUTO · 本地提取，确认后使用</option></select></label><label v-if="(edit.kind==='import' || edit.kind==='version') && parseMode==='MANUAL'">评价知识点（每行一条）<textarea v-model="form.points" rows="3" required></textarea></label><p v-else-if="edit.kind==='import' || edit.kind==='version'" class="muted">保存后将由服务端自动提取知识点建议，确认后即可开始复述。</p>
      </template>
      <template v-if="edit.kind==='import' || edit.kind==='version'">
        <p v-if="coursewareBusy" class="muted" role="status">正在解析课件，请稍候…</p>
        <p v-if="coursewareSummary" class="notice" role="status">{{ coursewareSummary }}</p>
        <p v-if="coursewareWarning" class="muted" role="status">{{ coursewareWarning }}</p>
      </template>
      <p v-if="dialogError" class="error" role="alert">{{ dialogError }}</p>
      <button class="primary" :disabled="busy || coursewareBusy || (edit.kind==='attach' && !available.length)">{{ busy?'处理中…':edit.kind==='import'?'导入并保存':edit.kind==='version'?'保存新版本':'保存' }}</button>
    </form>
  </Dialog>
</template>

<style scoped>
.library-layout { display:grid; grid-template-columns:minmax(200px,27%) minmax(0,1fr); gap:1rem; align-items:start }
.course-nav .material-row { margin:.35rem 0 }
.course-nav strong,.chapter-picker button,.resource-title { overflow-wrap:anywhere }
.course-head,.chapter-heading { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:.5rem }
.course-head p, .course-head :is(.secondary,.link) { color:var(--ink) }
.course-head :is(.secondary,.link):hover:not(:disabled) { color:var(--ink); background:var(--paper); border-color:var(--accent) }
.course-head { margin-bottom:1rem; background:linear-gradient(115deg,var(--soft),var(--paper) 80%); color:var(--ink); }
.chapter-picker { display:flex; flex-wrap:wrap; margin:.65rem 0; }
.chapter-heading { margin:.6rem 0; }
.tab-panel { margin-top:.8rem }
.tab-panel > * + * { margin-top:.6rem }
.resource-title { flex:1; min-width:0; color:inherit; text-decoration:none; }
.resource-title small { display:block }
.entry { padding:.75rem; border:1px solid #dce9f1; border-radius:12px; background:#f9fcfd; overflow-wrap:anywhere }
.entry details { margin-top:.65rem }
.entry summary { cursor:pointer }
.card-grid { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:.65rem }
.file-field { display:grid; gap:.4rem; margin:15px 0; font-size:13px; font-weight:650 }
.file-picker { display:flex; flex-wrap:wrap; align-items:center; gap:.5rem }
.file-name { min-width:0; overflow-wrap:anywhere; font-weight:500; color:var(--ink) }
.file-name.muted { font-weight:500 }
@media(max-width:740px) { .library-layout{grid-template-columns:1fr} .card-grid{grid-template-columns:1fr} }
@media(max-width:440px) { .resource-title{min-width:65%}.course-head{align-items:flex-start}.course-nav .material-row{padding:.45rem} }
</style>
