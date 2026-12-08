<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElButton, ElInput, ElTable, ElTableColumn, ElTag } from 'element-plus'
import 'element-plus/dist/index.css'
import { BookOpen, MessageSquare, Search, Users } from 'lucide-vue-next'
import { api, dateLabel, message, session, loadClasses, selectClass, type Page } from '../api/client'
import { writeClipboard } from '../clipboard'
import type { ClassActivity, Material, Post } from '../types'
import Dialog from '../components/Dialog.vue'
import KnowledgePointEditor, { type EditablePoint } from '../components/KnowledgePointEditor.vue'
import MarkdownView from '../components/MarkdownView.vue'
import { parseCourseware } from '../courseware'
import Media from '../components/Media.vue'
import ActivityChart from '../components/ActivityChart.vue'
import AdminSocial from '../components/AdminSocial.vue'
import AdminClassroom from '../components/AdminClassroom.vue'
import ClassRecords from '../components/ClassRecords.vue'
import GlobalMaterials from '../components/GlobalMaterials.vue'
defineProps<{error?:string}>()
const tabsAll:{id:string;label:string;superOnly?:boolean;teacherOnly?:boolean}[] = [
  { id: 'stats', label: '数据概览' },
  { id: 'materials', label: '材料管理' },
  { id: 'progress', label: '知识点掌握' },
  { id: 'members', label: '班级成员' },
  { id: 'users', label: '用户管理' },
  { id: 'posts', label: '内容管理' },
  { id: 'reports', label: '举报治理' },
  { id: 'class', label: '班级运营' },
  { id: 'classroom', label: '班级与任务' },
  { id: 'admins', label: '管理员管理', superOnly: true },
  { id: 'audit', label: '操作审计', superOnly: true },
  { id: 'classes', label: '班级设置', superOnly: true },
  { id: 'global-materials', label: '全局材料管理', superOnly: true },
  { id: 'joincode', label: '班级设置', teacherOnly: true },
]
const isSuper = computed(() => session.user?.role === 'ADMIN')
const isManager = computed(() => session.user?.role === 'ADMIN' || session.user?.role === 'TEACHER')
// superOnly 仅超管可见：管理员账号/班级设置/操作审计均为超管职责
// 全局三项只在超管的「全局视图」出现；进入班级后的视图与普通管理员一致（仅班级页签），退出走「返回全局」按钮
// 普通管理员在班级视图里额外有裁剪版「班级设置」（仅重置本班入班码），新建/改名/禁用班级为超管专属
const tabs = computed(() => tabsAll.filter(item =>
  item.superOnly ? (isSuper.value && !session.classId)
    : item.teacherOnly ? (session.user?.role === 'TEACHER' && !!session.classId)
    : !!session.classId))
const currentClassName=computed(()=>session.classes.find(item=>item.id===session.classId)?.name||'')
const currentJoinCode=computed(()=>session.classes.find(item=>item.id===session.classId)?.joinCode||'')
const labels:Record<string,string> = { students:'班级学生', enabled:'启用账号', materials:'开放材料', posts:'可见成果', comments:'可见评论' }
const actions:Record<string,string> = { USER_DISABLE:'停用账号', USER_RESTORE:'恢复账号', USER_PASSWORD_RESET:'重置密码', ADMIN_CREATE:'新增管理员', ADMIN_UPDATE:'更新管理员', ADMIN_PASSWORD_RESET:'重置管理员密码', ADMIN_CLASS_ASSIGN:'分配管理班级', CLASS_CREATE:'新增班级', CLASS_UPDATE:'更新班级', MATERIAL_CREATE:'新增材料', MATERIAL_VERSION:'发布材料版本', MATERIAL_VISIBILITY:'调整材料状态', POST_HIDE:'下架成果', COMMENT_HIDE:'下架评论', REPORT_HIDDEN:'处理举报并下架', REPORT_DISMISSED:'结束举报',   ANNOUNCEMENT_PUBLISH:'发布公告', ANNOUNCEMENT_WITHDRAW:'撤回公告', CIRCLE_SETTINGS:'更新圈子配置', CLASS_NAME_UPDATE:'更新班级名称', ASSIGNMENT_CREATE:'发布班级任务', ASSIGNMENT_WITHDRAW:'撤回班级任务' }
type Student = {id:string;username:string;name:string;enabled:boolean;created:string}
type AdminAccount = {id:string;account:string;displayName:string;role:'ADMIN'|'TEACHER';enabled:boolean;mustChangePassword:boolean;classNames?:string[];classIds?:string[];createdAt:string}
type ClassRow = {id:string;name:string;status:string;joinCode?:string;createdAt?:string}
type Audit = {id:number;actor:string;action:string;target:string;reason:string;created:string;className?:string}
// 进入页面：已选班 → 班级概览；超管未选班 → 全局管理员视图；普通管理员未被分配班级 → 空态（无任何班级设置入口）
const tab=ref(session.classId ? 'stats' : (session.user?.role === 'ADMIN' ? 'admins' : ''))
const stats=ref<Record<string,number>>({})
const activity=ref<ClassActivity>()
const period=ref(7)
const users=ref<Student[]>([])
const admins=ref<AdminAccount[]>([])
const adminDraft=ref<{account:string;displayName:string}|null|undefined>(null)
const classRows=ref<ClassRow[]>([])
const classDraft=ref<{name:string;joinCode:string}|null|undefined>(null)
const renameDraft=ref<{kind:'admin'|'class';id:string;value:string}|null|undefined>(null)
const materials=ref<Material[]>([])
const posts=ref<Post[]>([])
const audit=ref<Audit[]>([])
const filter=ref('')
const courseFilter=ref('')
// 本地筛选：用户/管理员按状态，班级按名称与状态（数据本就全量加载，无需新接口）
const userStatus=ref<'ALL'|'ON'|'OFF'>('ALL')
const shownUsers=computed(()=>users.value.filter(row=>userStatus.value==='ALL'||(userStatus.value==='ON')===row.enabled))
const classFilter=ref('')
const classStatus=ref<'ALL'|'ACTIVE'|'DISABLED'>('ALL')
const shownClasses=computed(()=>classRows.value.filter(row=>
  (!classFilter.value||row.name.toLowerCase().includes(classFilter.value.toLowerCase()))&&
  (classStatus.value==='ALL'||(row.status||'ACTIVE')===classStatus.value)))
const adminFilter=ref('')
const adminStatus=ref<'ALL'|'ON'|'OFF'>('ALL')
const adminClassFilter=ref<'ALL'|'NONE'|string>('ALL')
const shownAdmins=computed(()=>admins.value.filter(row=>
  (!adminFilter.value||row.account.toLowerCase().includes(adminFilter.value.toLowerCase())||row.displayName.toLowerCase().includes(adminFilter.value.toLowerCase()))&&
  (adminStatus.value==='ALL'||(adminStatus.value==='ON')===row.enabled)&&
  (adminClassFilter.value==='ALL'||
    (adminClassFilter.value==='NONE' ? row.role==='TEACHER' && !row.classIds?.length : row.role==='ADMIN' || row.classIds?.includes(adminClassFilter.value)))))
const fault=ref('')
const modalError=ref('')
const notice=ref('')
// 操作提示自动消失：横幅只在刚操作完的几秒内可见，避免残留误导（重置类操作另有弹窗）
let noticeTimer:ReturnType<typeof setTimeout>|undefined
function flash(text:string) {
  notice.value=text
  if (noticeTimer!==undefined) clearTimeout(noticeTimer)
  noticeTimer=setTimeout(()=>{notice.value='';noticeTimer=undefined},4000)
}
function clearNotice() {
  notice.value=''
  if (noticeTimer!==undefined) { clearTimeout(noticeTimer); noticeTimer=undefined }
}
const loading=ref(false)
const busy=ref(false)
const versionList=ref<Material[]>()
const editing=ref<Material | null>()
const coursewareBusy=ref(false)
const coursewareSummary=ref('')
const coursewareWarning=ref('')
let coursewareRequest=0
function resetCourseware() {
  ++coursewareRequest
  coursewareBusy.value=false
  coursewareSummary.value=''
  coursewareWarning.value=''
}
watch(editing,resetCourseware,{flush:'sync'})
onBeforeUnmount(resetCourseware)
const editingPoints=ref<Material>()
const editingPointItems=ref<EditablePoint[]>([])
const loadingPoints=ref(false)
let pointsRequest=0
const draft=ref({title:'',course:'',content:'',points:'',parseMode:'MANUAL'})
const post=ref<Post>()
const confirmation=ref<{label:string; path:string; method:string; data?:object}>()
const reason=ref('')
const categories=computed(()=>[...new Set(materials.value.map(row=>row.course || '未分类'))].sort((a,b)=>a.localeCompare(b,'zh-CN')))
const shownMaterials=computed(()=>materials.value.filter(row=>!courseFilter.value || (row.course||'未分类')===courseFilter.value))
const metrics=computed(()=>[
  {key:'posts',label:'成果',unit:'条',values:activity.value?.days.map(day=>day.posts)||[]},
  {key:'comments',label:'评论',unit:'条',values:activity.value?.days.map(day=>day.comments)||[]},
  {key:'registrations',label:'注册',unit:'人',values:activity.value?.days.map(day=>day.registrations)||[]},
])
let loadVersion=0
async function load(next=tab.value) {
  const version=++loadVersion
  if (next!==tab.value) clearNotice()
  tab.value=next
  loading.value=true;fault.value=''
  try {
    switch(next) {
      case 'stats': {
        const [totals,trend]=await Promise.all([
          api<Record<string,number>>('/admin/stats'),api<ClassActivity>('/admin/activity?days='+period.value),
        ])
        if(version===loadVersion){stats.value=totals;activity.value=trend}
        break
      }
      case 'users': {
        const result=await api<Student[]>('/admin/users?q='+encodeURIComponent(filter.value))
        if(version===loadVersion)users.value=result
        break
      }
      case 'classes': {
        const result=await api<ClassRow[]>('/admin/classes/all')
        if(version===loadVersion)classRows.value=result
        break
      }
      case 'materials': {
        const result=await classMaterials()
        if(version===loadVersion)materials.value=result
        break
      }
      case 'posts': {
        const result=await api<Post[]>('/admin/posts')
        if(version===loadVersion)posts.value=result
        break
      }
      case 'admins': {
        const [result,cls]=await Promise.all([
          api<AdminAccount[]>('/admin/admins'),api<ClassRow[]>('/admin/classes/all'),
        ])
        if(version===loadVersion){admins.value=result;classRows.value=cls}
        break
      }
      case 'audit': {
        const result=await api<Audit[]>('/admin/audit')
        if(version===loadVersion)audit.value=result
        break
      }
    }
  } catch(e){if(version===loadVersion)fault.value=message(e)}
  finally{if(version===loadVersion)loading.value=false}
}
function confirm(label:string,path:string,method='POST',data?:object) { confirmation.value={label,path,method,data};reason.value='';modalError.value='' }
async function act(work:()=>Promise<void>) {
  busy.value=true;modalError.value=''
  try{await work()}
  catch(e){modalError.value=message(e)}
  finally{busy.value=false}
}
async function perform() {
  if(!confirmation.value)return
  const current=confirmation.value
  await act(async()=>{
    await api(current.path,current.method,{...current.data,reason:reason.value})
    confirmation.value=undefined
    if(current.path.endsWith('/password')){
      // 重置密码是给老师转告学生的场景，弹窗展示默认密码防止错过
      window.alert('重置成功！该账号的密码已重置为默认密码：12345678\n请通知对方立即用默认密码登录，并按页面提示设置新密码。')
    } else {
      flash('操作已保存至审计记录')
    }
    if(post.value)post.value=await api('/admin/posts/'+post.value.id)
    await load()
  })
}

// ===== 学生账号：停用/恢复、重置密码直接执行，不再弹窗填写原因（审计原因由系统自动记录） =====
async function toggleStudent(row:Student) {
  await act(async()=>{
    await api('/admin/users/'+row.id,'PUT',{enabled:!row.enabled,reason:row.enabled?'停用学生账号':'恢复学生账号'})
    flash('操作已保存至审计记录')
    await load('users')
  })
}
// ===== 重置类操作统一先弹确认框再执行（重置入班码/重置密码均不可静默执行）=====
type ResetRequest={title:string;detail:string;run:()=>Promise<void>}
const resetConfirm=ref<ResetRequest|null>(null)
function askReset(title:string,detail:string,run:()=>Promise<void>){ resetConfirm.value={title,detail,run};modalError.value='' }
async function doReset() {
  if(!resetConfirm.value)return
  const work=resetConfirm.value.run
  resetConfirm.value=null
  busy.value=true
  try{await work()}
  catch(e){flash('操作失败：'+message(e))}
  finally{busy.value=false}
}
async function resetStudentPwd(row:Student) {
  askReset('重置学生密码','确认将该学生的密码重置为默认密码 12345678？重置后对方当前登录会话将全部失效，需用默认密码重新登录。',async()=>{
    await api('/admin/users/'+row.id+'/password','PUT')
    window.alert('重置成功！该账号的密码已重置为默认密码：12345678\n请通知对方立即用默认密码登录，并按页面提示设置新密码。')
    await load('users')
  })
}

// ===== 超管：管理员账号与班级分配 =====
async function createAdmin() {
  if(!adminDraft.value)return
  const draft=adminDraft.value
  await act(async()=>{
    const result=await api<{initialPassword:string}>('/admin/admins','POST',{account:draft.account,displayName:draft.displayName})
    adminDraft.value=null
    window.alert('管理员创建成功！\n账号：'+draft.account+'\n初始密码：'+result.initialPassword+'\n请通知对方立即登录并修改密码。')
    await load('admins')
  })
}
async function toggleAdmin(row:AdminAccount) {
  await act(async()=>{
    await api('/admin/admins/'+row.id,'PUT',{enabled:!row.enabled,reason:row.enabled?'超管停用管理员账号':'超管恢复管理员账号'})
    flash('操作已保存至审计记录')
    await load('admins')
  })
}
async function resetAdminPwd(row:AdminAccount) {
  askReset('重置管理员密码',`确认将管理员 ${row.displayName}（${row.account}）的密码重置为默认密码 12345678？重置后对方当前登录会话将全部失效。`,async()=>{
    await api('/admin/admins/'+row.id+'/password','PUT')
    window.alert('重置成功！该管理员账号的密码已重置为默认密码：12345678\n请通知对方立即登录并修改密码。')
    await load('admins')
  })
}
// 超管为普通管理员分配可管理的班级（多对多勾选）
const assignDraft=ref<{id:string;account:string;selected:string[]}|null|undefined>(null)
const assignClassRows=ref<ClassRow[]>([])
async function openAssign(row:AdminAccount) {
  modalError.value=''
  try {
    assignClassRows.value=await api<ClassRow[]>('/admin/classes/all')
    assignDraft.value={id:row.id,account:row.account,selected:[...(row.classIds||[])]}
  } catch(e){fault.value=message(e)}
}
async function saveAssign() {
  if(!assignDraft.value)return
  const draft=assignDraft.value
  await act(async()=>{
    await api('/admin/admins/'+draft.id+'/classes','PUT',{classIds:draft.selected})
    assignDraft.value=null
    flash('班级分配已保存并记录审计')
    await load('admins')
  })
}

async function saveRename() {
  if(!renameDraft.value)return
  const draft=renameDraft.value
  await act(async()=>{
    if(draft.kind==='admin') await api('/admin/admins/'+draft.id,'PUT',{displayName:draft.value})
    else await api('/admin/classes/'+draft.id,'PUT',{name:draft.value})
    renameDraft.value=null
    flash('已保存')
    if(draft.kind==='class') await loadClasses(true) // 顶栏切换器同步新名称
    await load(draft.kind==='admin'?'admins':'classes')
  })
}
async function createClass() {
  if(!classDraft.value)return
  const draft=classDraft.value
  await act(async()=>{
    const result=await api<{id:string;name:string;joinCode:string}>('/admin/classes','POST',{name:draft.name,joinCode:draft.joinCode||undefined})
    classDraft.value=null
    window.alert('班级创建成功！\n班级名称：'+result.name+'\n入班码：'+result.joinCode+'\n请将入班码告知学生，学生登录学生端后输入入班码即可加入。')
    await loadClasses(true) // 新班级立即进入顶栏切换器，无需刷新页面
    await load('classes')
  })
}
async function toggleClass(row:ClassRow) {
  await act(async()=>{
    await api('/admin/classes/'+row.id,'PUT',{status:row.status==='ACTIVE'?'DISABLED':'ACTIVE',reason:row.status==='ACTIVE'?'超管禁用班级':'超管恢复班级'})
    flash('操作已保存至审计记录')
    await loadClasses(true) // 禁用/恢复同步顶栏切换器
    await load('classes')
  })
}
async function resetJoinCode(row:ClassRow) {
  askReset('重置入班码',`确认重置「${row.name}」的入班码？旧入班码立即失效，已在班级里的同学不受影响，新入班码需重新告知学生。`,async()=>{
    const result=await api<{joinCode:string}>('/admin/classes/'+row.id,'PUT',{resetJoinCode:true,reason:'重置入班码'})
    window.alert('入班码已重置！\n新入班码：'+result.joinCode+'\n旧入班码立即失效，请把新码告知学生。（已在班级里的同学不受影响）')
    await loadClasses(true) // 顶栏展示的入班码同步新码
    await load(tab.value)
  })
}
async function copyText(text:string) {
  const done=await writeClipboard(text)
  flash(done?'入班码 '+text+' 已复制，可直接转告学生':'复制失败，请手动记录：'+text)
}
function edit(material:Material|null) {
  resetCourseware()
  editing.value=material;modalError.value=''
  draft.value={title:material?.title||'',course:material?.course==='未分类'?'':material?.course||'',
    content:material?.content||'',points:material?.points.join('\n')||'',parseMode:'MANUAL'}
}
async function readCourseware(event:Event) {
  const input=event.target as HTMLInputElement
  const file=input.files?.[0]
  input.value=''
  if(!file)return
  const request=++coursewareRequest
  coursewareBusy.value=true
  coursewareSummary.value='';coursewareWarning.value='';modalError.value=''
  try {
    const result=await parseCourseware(file)
    if(request!==coursewareRequest||editing.value===undefined)return
    draft.value.content=result.content
    if(!draft.value.title)draft.value.title=result.title.slice(0,160)
    if(/\.(pdf|docx|pptx)$/i.test(file.name)&&!draft.value.points.trim())draft.value.parseMode='AUTO'
    coursewareSummary.value=result.summary
    coursewareWarning.value=result.warning
  } catch(cause) {
    if(request===coursewareRequest)modalError.value=message(cause)
  } finally {
    if(request===coursewareRequest)coursewareBusy.value=false
  }
}
async function saveMaterial() {
  if(coursewareBusy.value)return
  await act(async()=>{
    const current = editing.value
    const points = draft.value.parseMode==='AUTO' ? [] : draft.value.points.split('\n').map(value => value.trim()).filter(Boolean)
    if (draft.value.parseMode==='MANUAL' && !points.length) throw new Error('请至少填写一条有效知识点（每行一条）。')
    const path = current ? '/materials/' + current.id + '/versions' : '/materials'
    await api(path, 'POST', {
      ...(current ? {} : { classId: session.classId, sourceType: 'TEACHER_CLASS', visibility: 'CLASS' }),
      title: draft.value.title, course: draft.value.course, content: draft.value.content,
      parseMode: draft.value.parseMode, expectedVersionId: current?.versionId,
      points,
    })
    editing.value=undefined;flash('材料版本已保存');await load()
  })
}
async function openPoints(row:Material) {
  const request=++pointsRequest
  editingPoints.value=row; modalError.value=''
  editingPointItems.value=row.points.map(pointText=>({pointText,origin:'MANUAL'}))
  loadingPoints.value=true
  try {
    const {items} = await api<{items:{id:string;pointText:string;origin?:'AUTO'|'MANUAL'}[]}>('/material-versions/'+row.versionId+'/knowledge-points')
    if(request!==pointsRequest||editingPoints.value?.versionId!==row.versionId) return
    editingPointItems.value=items.map(point=>({id:point.id,pointText:point.pointText,origin:point.origin==='AUTO'?'AUTO':'MANUAL'}))
  } catch(e) {
    if(request===pointsRequest) modalError.value=message(e)
  } finally {
    if(request===pointsRequest) loadingPoints.value=false
  }
}
function closePoints() {
  ++pointsRequest
  loadingPoints.value=false
  editingPoints.value=undefined
}
async function savePoints(items:{id?:string;pointText:string}[]) {
  if(!editingPoints.value) return
  const target=editingPoints.value
  await act(async()=>{
    await api('/material-versions/'+target.versionId+'/knowledge-points','PUT',{
      items: items.map((entry,index)=>({
        ...(entry.id ? {id:entry.id} : {}),
        pointText:entry.pointText,positionNo:index+1,
      })),
    })
    closePoints(); flash('知识点已确认保存'); await load()
  })
}
const needsPoints=(row:Material)=>!row.points.length || row.parseStatus!=='READY'
async function classMaterials() {
  const rows: Material[] = []
  for (let page = 1; ; page++) {
    const result = await api<Material[] | Page<Material>>('/admin/classes/' + session.classId + '/materials?page=' + page + '&size=100')
    if (Array.isArray(result)) return result
    rows.push(...result.items)
    if (!result.items.length || rows.length >= result.total) return rows
  }
}
async function versions(id:string) {
  try{versionList.value=await api('/materials/'+id+'/versions')}
  catch(e){fault.value=message(e)}
}
async function archive(row:Material) {
  if(!window.confirm(row.archived?'恢复这份材料？':'归档这份材料？'))return
  try{await api('/admin/materials/'+row.id+'/archive','PUT',{archived:!row.archived});flash('材料状态已更新');await load()}
  catch(e){fault.value=message(e)}
}
async function open(id:string) {
  try{post.value=await api('/admin/posts/'+id)}
  catch(e){fault.value=message(e)}
}
onMounted(()=>load())

// 班级设置「详情」进入该班视图（与普通管理员一致）；「返回全局」退出。classId 变化触发 :key 重挂载并按初始 tab 自动加载
function enterClass(id:string){ selectClass(id) }
function exitToGlobal(){ selectClass('') }
</script>

<template>
  <main class="admin-workspace">
    <section class="heading">
      <div><p class="eyebrow">{{ session.classId ? ('课程空间 / ' + (session.classes.find(item => item.id === session.classId)?.name || '')) : (tab==='global-materials' ? '高级设置 / 系统范围' : '管理后台 · 全局') }}</p><h1>{{ tabs.find(item=>item.id===tab)?.label }}</h1></div>
      <div class="heading-actions">
        <ElButton v-if="session.classId && session.user?.role==='ADMIN'" @click="exitToGlobal()">返回全局</ElButton>
        <button v-if="tab==='materials'" class="primary" @click="edit(null)">＋ 新增材料</button>
      </div>
    </section>
    <nav v-if="tabs.length" class="tabs" aria-label="管理模块">
      <button v-for="item in tabs" :key="item.id" :class="{selected:tab===item.id}" :aria-current="tab===item.id?'page':undefined" @click="load(item.id)">{{ item.label }}</button>
    </nav>
    <div class="admin-content">
        <p v-if="error||fault" class="error" role="alert">{{ error||fault }} <button class="link" @click="load()">重试</button></p>
        <p v-if="notice" class="notice" role="status">{{ notice }}</p>
        <p v-if="loading" class="panel empty">正在加载…</p>
        <div v-else-if="tab==='stats'">
          <div class="quick-grid metric-grid admin-metrics">
            <button v-for="(label,key) in labels" :key="key" class="quick-card" @click="load(key==='materials'?'materials':key==='posts'||key==='comments'?'posts':'users')">
              <span class="motion-icon" :class="key==='posts'||key==='comments'?'cyan':'blue'"><component :is="key==='materials'?BookOpen:key==='posts'||key==='comments'?MessageSquare:Users" :size="20" /></span>
              <strong>{{ stats[key] ?? '—' }}</strong><small>{{ label }}</small>
            </button>
          </div>
          <div v-if="activity" class="admin-dashboard-grid">
            <div class="dashboard-trend"><label class="inline-field">统计区间<select v-model.number="period" @change="load()"><option :value="7">最近 7 天</option><option :value="14">最近 14 天</option></select></label>
              <ActivityChart title="班级公开活动" :days="activity.days.map(day=>day.day)" :metrics="metrics" />
            </div>
            <section class="panel"><div class="section-head"><h2>开放材料分布</h2><button class="link" @click="courseFilter='';load('materials')">管理材料</button></div>
              <p v-if="!activity.courses.length" class="empty">暂无开放材料。</p>
              <button v-for="item in activity.courses" :key="item.course" class="course-distribution" @click="courseFilter=item.course;load('materials')">
                <span>{{ item.course }}</span><strong>{{ item.count }} 份</strong>
                <span class="course-track" aria-hidden="true"><i :style="{width:item.count/Math.max(1,stats.materials)*100+'%'}"></i></span>
              </button>
            </section>
          </div>
        </div>
        <AdminSocial v-else-if="tab==='reports'||tab==='class'" :key="tab" :view="tab" @open-post="open" />
        <AdminClassroom v-else-if="tab==='classroom'" />
        <ClassRecords v-else-if="tab==='members'||tab==='progress'" :key="tab" :view="tab" />
        <section v-else-if="tab==='admins'" class="panel table-panel">
          <div class="section-head"><h2>管理员账号</h2><ElButton type="primary" @click="adminDraft={account:'',displayName:''}">＋ 新增管理员</ElButton></div>
          <div class="filters"><ElInput v-model="adminFilter" placeholder="搜索账号或显示名" clearable /><select v-model="adminClassFilter" aria-label="按班级筛选"><option value="ALL">全部班级</option><option v-for="c in classRows" :key="c.id" :value="c.id">{{ c.name }}</option><option value="NONE">未分配</option></select><select v-model="adminStatus" aria-label="按状态筛选"><option value="ALL">全部状态</option><option value="ON">已启用</option><option value="OFF">已停用</option></select></div>
          <ElTable :data="shownAdmins" empty-text="未找到符合条件的管理员" stripe>
            <ElTableColumn prop="account" label="账号" min-width="140" /><ElTableColumn prop="displayName" label="显示名" min-width="130" />
            <ElTableColumn label="角色" min-width="110"><template #default="{row}"><ElTag :type="row.role==='ADMIN'?'danger':'info'">{{ row.role==='ADMIN'?'超级管理员':'普通管理员' }}</ElTag></template></ElTableColumn>
            <ElTableColumn label="状态" min-width="130"><template #default="{row}"><ElTag :type="row.enabled?'success':'warning'">{{ row.enabled?'已启用':'已停用' }}</ElTag><ElTag v-if="row.mustChangePassword" type="warning">待改密</ElTag></template></ElTableColumn>
            <ElTableColumn label="创建时间" min-width="140"><template #default="{row}">{{ dateLabel(row.createdAt) }}</template></ElTableColumn>
            <ElTableColumn label="管理班级" min-width="180"><template #default="{row}">
              <span v-if="row.role==='ADMIN'" class="muted">全部班级</span>
              <span v-else-if="row.classNames?.length">{{ row.classNames.join('、') }}</span>
              <ElTag v-else type="info">未分配</ElTag>
            </template></ElTableColumn>
            <ElTableColumn label="操作" min-width="270"><template #default="{row}">
              <template v-if="row.role==='TEACHER'">
                <ElButton link type="primary" @click="renameDraft={kind:'admin',id:row.id,value:row.displayName}">改名</ElButton>
                <ElButton link type="primary" @click="openAssign(row)">分配班级</ElButton>
                <ElButton link :type="row.enabled?'danger':'primary'" @click="toggleAdmin(row)">{{ row.enabled?'停用':'恢复' }}</ElButton>
                <ElButton link type="warning" @click="resetAdminPwd(row)">重置密码</ElButton>
              </template>
              <span v-else class="muted">系统最高权限</span>
            </template></ElTableColumn>
          </ElTable>
          <p class="muted">新增管理员初始密码为 12345678，对方首次登录须立即修改；超级管理员不可停用或重置；通过"分配班级"控制普通管理员可管理的班级，未分配任何班级时对方登录后无可操作班级。</p>
        </section>
        <GlobalMaterials v-else-if="tab==='global-materials' && isSuper" />
        <section v-else-if="tab==='classes'" class="panel table-panel">
          <div class="section-head"><h2>班级设置</h2><ElButton type="primary" @click="classDraft={name:'',joinCode:''}">＋ 新增班级</ElButton></div>
          <div class="filters"><ElInput v-model="classFilter" placeholder="搜索班级名称" clearable /><select v-model="classStatus" aria-label="按状态筛选"><option value="ALL">全部状态</option><option value="ACTIVE">开放中</option><option value="DISABLED">已禁用</option></select></div>
          <ElTable :data="shownClasses" empty-text="暂无班级" stripe>
            <ElTableColumn prop="name" label="班级名称" min-width="170" />
            <ElTableColumn label="入班码" min-width="120"><template #default="{row}">
              <button v-if="row.joinCode" class="link" type="button" :title="'点击复制入班码 '+row.joinCode" @click="copyText(row.joinCode||'')">{{ row.joinCode }}</button>
              <span v-else class="muted">—</span>
            </template></ElTableColumn>
            <ElTableColumn label="状态" min-width="100"><template #default="{row}"><ElTag :type="row.status==='ACTIVE'?'success':'warning'">{{ row.status==='ACTIVE'?'开放中':'已禁用' }}</ElTag></template></ElTableColumn>
            <ElTableColumn label="创建时间" min-width="140"><template #default="{row}">{{ dateLabel(row.createdAt) }}</template></ElTableColumn>
            <ElTableColumn label="操作" min-width="240"><template #default="{row}">
              <ElButton v-if="row.status==='ACTIVE'" link type="primary" @click="enterClass(row.id)">详情</ElButton>
              <ElButton link type="primary" @click="renameDraft={kind:'class',id:row.id,value:row.name}">改名</ElButton>
              <ElButton link type="warning" @click="resetJoinCode(row)">重置入班码</ElButton>
              <ElButton link :type="row.status==='ACTIVE'?'danger':'primary'" @click="toggleClass(row)">{{ row.status==='ACTIVE'?'禁用班级':'恢复班级' }}</ElButton>
            </template></ElTableColumn>
          </ElTable>
          <p class="muted">顶栏会显示当前班级的入班码，点击可复制；重置入班码后旧码立即失效，请及时告知学生；禁用班级后该班师生无法继续访问。</p>
        </section>
        <section v-else-if="tab==='joincode'" class="panel table-panel">
          <div class="section-head"><h2>班级设置</h2></div>
          <p class="muted">这里是「{{ currentClassName }}」的班级设置（普通管理员裁剪版）：仅可重置本班入班码；新增班级、班级改名、禁用班级等操作请联系超级管理员。</p>
          <div class="filters">
            <span>当前入班码：<strong>{{ currentJoinCode || '—' }}</strong></span>
            <ElButton type="warning" @click="resetJoinCode({id:session.classId||'',name:currentClassName,status:'ACTIVE'})">重置入班码</ElButton>
          </div>
          <p class="muted">重置后旧入班码立即失效，已在班级里的同学不受影响；新码可从顶栏点击复制，请及时转告学生。</p>
        </section>
        <section v-else-if="tab===''" class="panel empty-panel">
          <h2>暂无可管理的班级</h2>
          <p class="muted">您尚未被分配管理班级。请联系超级管理员在「管理员管理」中为您分配班级，分配完成后重新登录即可进入班级空间。</p>
        </section>
        <section v-else class="panel table-panel">
          <form v-if="tab==='users'" class="filters" @submit.prevent="load()"><ElInput v-model="filter" placeholder="搜索账号或昵称" clearable /><select v-model="userStatus" aria-label="按状态筛选"><option value="ALL">全部状态</option><option value="ON">已启用</option><option value="OFF">已停用</option></select><ElButton native-type="submit" type="primary"><Search :size="16" /> 搜索</ElButton></form>
          <label v-if="tab==='materials'" class="inline-field">课程筛选<select v-model="courseFilter"><option value="">全部课程</option><option v-for="course in categories" :key="course">{{ course }}</option></select></label>
          <ElTable v-if="tab==='users'" :data="shownUsers" empty-text="未找到符合条件的账号" stripe>
            <ElTableColumn prop="username" label="账号" min-width="150" /><ElTableColumn prop="name" label="昵称" min-width="140" />
            <ElTableColumn label="状态" min-width="100"><template #default="{row}"><ElTag :type="row.enabled?'success':'warning'">{{ row.enabled?'已启用':'已停用' }}</ElTag></template></ElTableColumn>
            <ElTableColumn label="注册时间" min-width="145"><template #default="{row}">{{ dateLabel(row.created) }}</template></ElTableColumn>
            <ElTableColumn label="操作" min-width="170"><template #default="{row}"><ElButton v-if="isManager" link :type="row.enabled?'danger':'primary'" @click="toggleStudent(row)">{{ row.enabled?'停用':'恢复' }}</ElButton><ElButton v-if="isManager" link type="warning" @click="resetStudentPwd(row)">重置密码</ElButton></template></ElTableColumn>
          </ElTable>
          <ElTable v-else-if="tab==='materials'" :data="shownMaterials" empty-text="暂无符合条件的班级材料" stripe>
            <ElTableColumn prop="title" label="课程材料" min-width="180" /><ElTableColumn prop="course" label="所属课程" min-width="115" /><ElTableColumn prop="version" label="当前版本" min-width="90" /><ElTableColumn label="状态" min-width="135"><template #default="{row}"><ElTag :type="row.archived?'info':'success'">{{ row.archived?'已归档':'开放' }}</ElTag> <ElTag v-if="needsPoints(row)" type="warning">{{ row.parseStatus==='AWAITING_CONFIRMATION'?'待确认知识点':'待补知识点' }}</ElTag></template></ElTableColumn>
            <ElTableColumn label="操作" min-width="260"><template #default="{row}"><ElButton type="primary" link @click="edit(row)">编辑</ElButton><ElButton type="primary" link @click="openPoints(row)">维护知识点</ElButton><ElButton type="primary" link @click="versions(row.id)">版本历史</ElButton><ElButton type="warning" link @click="archive(row)">{{ row.archived?'恢复':'归档' }}</ElButton></template></ElTableColumn>
          </ElTable>
          <ElTable v-else-if="tab==='posts'" :data="posts" empty-text="暂无可管理的分享" stripe>
            <ElTableColumn prop="author" label="发布者" min-width="112" /><ElTableColumn prop="text" label="公开文案" min-width="215" show-overflow-tooltip /><ElTableColumn prop="commentCount" label="评论" min-width="75" />
            <ElTableColumn label="状态" min-width="95"><template #default="{row}"><ElTag :type="row.state==='VISIBLE'?'success':'warning'">{{ row.state==='VISIBLE'?'可见':'已下架' }}</ElTag></template></ElTableColumn>
            <ElTableColumn label="操作" min-width="135"><template #default="{row}"><ElButton link type="primary" @click="open(row.id)">查看</ElButton><ElButton v-if="row.state==='VISIBLE'" link type="danger" @click="confirm('下架成果','/admin/posts/'+row.id+'/hide')">下架</ElButton></template></ElTableColumn>
          </ElTable>
          <ElTable v-else :data="audit" empty-text="暂无审计记录" stripe>
            <ElTableColumn prop="actor" label="管理员" min-width="115" /><ElTableColumn label="操作" min-width="135"><template #default="{row}">{{ actions[row.action] || row.action }}</template></ElTableColumn>
            <ElTableColumn label="所属班级" min-width="120"><template #default="{row}">{{ row.className || '—' }}</template></ElTableColumn>
            <ElTableColumn prop="target" label="对象编号" min-width="145" show-overflow-tooltip /><ElTableColumn prop="reason" label="原因" min-width="160" /><ElTableColumn label="时间" min-width="145"><template #default="{row}">{{ dateLabel(row.created) }}</template></ElTableColumn>
          </ElTable>
        </section>
    </div>
  </main>
  <Dialog v-if="editing!==undefined" :title="editing?'发布材料新版本':'新增班级材料'" @close="editing=undefined">
    <form @submit.prevent="saveMaterial"><label>课件文件<input type="file" accept=".txt,.md,.markdown,.pdf,.docx,.pptx" :disabled="busy" @change="readCourseware" /></label><p v-if="coursewareBusy" class="muted" role="status">正在解析课件，请稍候…</p><p v-if="coursewareSummary" class="notice" role="status">{{ coursewareSummary }}</p><p v-if="coursewareWarning" class="muted" role="status">{{ coursewareWarning }}</p><label>标题<input v-model.trim="draft.title" required maxlength="160" /></label><label>所属课程<input v-model.trim="draft.course" maxlength="80" list="class-courses" placeholder="留空时归入未分类" /><datalist id="class-courses"><option v-for="course in categories" :key="course" :value="course" /></datalist></label><label>材料正文<textarea v-model.trim="draft.content" required rows="5" maxlength="16000"></textarea></label><label>知识点提取方式<select v-model="draft.parseMode" @change="draft.parseMode==='AUTO' && (draft.points='')"><option value="MANUAL">MANUAL · 手动填写</option><option value="AUTO">AUTO · 本地提取，确认后使用</option></select></label><label v-if="draft.parseMode==='MANUAL'">知识点（每行一条）<textarea v-model="draft.points" required rows="4"></textarea></label><p v-else class="muted">保存后将由服务端自动提取知识点建议，确认后即可开放复述。</p><p v-if="modalError" class="error">{{ modalError }}</p><button class="primary" :disabled="busy || coursewareBusy">保存版本</button></form>
  </Dialog>
  <Dialog v-if="editingPoints" title="维护本版本知识点" @close="closePoints">
    <KnowledgePointEditor
      :points="editingPointItems"
      :loading="loadingPoints"
      :busy="busy"
      :error="modalError"
      hint="确认自动提取的建议或逐条增删排序；若该版本已有学生复述记录，请通过“编辑”发布新版本。"
      @save="savePoints"
    />
  </Dialog>
  <Dialog v-if="versionList" title="材料版本历史" @close="versionList=undefined"><details v-for="item in versionList" :key="item.versionId"><summary>V{{ item.version }} · {{ item.title }} · {{ item.course || '未分类' }}</summary><MarkdownView :content="item.content" compact /><ul><li v-for="point in item.points" :key="point">{{ point }}</li></ul></details></Dialog>
  <Dialog v-if="post && !confirmation" title="公开成果详情" @close="post=undefined">
    <div class="section-head"><strong>{{ post.author }}</strong><span class="pill">{{ post.state==='VISIBLE'?'可见':post.state==='HIDDEN'?'已下架':'已撤回（保留审核证据）' }}</span></div><p class="pre">{{ post.text }}</p>
    <div v-if="post.images.length" class="post-images"><Media v-for="id in post.images" :key="id" :id="id" /></div>
    <div class="section-head subhead"><h2>公开评论</h2></div><p v-if="!post.comments?.length" class="muted">暂无评论。</p>
    <div v-for="entry in post.comments" :key="entry.id" class="comment"><div class="section-head"><strong>{{ entry.author }}</strong><button v-if="entry.state==='VISIBLE'" class="link danger" @click="confirm('下架评论','/admin/comments/'+entry.id+'/hide')">下架评论</button><span v-else class="pill amber">已下架</span></div><p class="pre">{{ entry.text }}</p></div>
  </Dialog>
  <Dialog v-if="confirmation" :title="confirmation.label" @close="confirmation=undefined">
    <form @submit.prevent="perform"><label>操作原因<textarea v-model.trim="reason" required maxlength="500" rows="4"></textarea></label><p v-if="modalError" class="error">{{ modalError }}</p><button class="danger-button" :disabled="busy||!reason">确认{{ confirmation.label }}</button></form>
  </Dialog>
  <Dialog v-if="resetConfirm" :title="'确认'+resetConfirm.title" @close="resetConfirm=null">
    <p class="muted" style="margin:0 0 10px">{{ resetConfirm.detail }}</p>
    <div class="dialog-actions-row">
      <button type="button" class="secondary" :disabled="busy" @click="resetConfirm=null">取消</button>
      <button type="button" class="danger-button" :disabled="busy" @click="doReset">确认{{ resetConfirm.title }}</button>
    </div>
  </Dialog>
  <Dialog v-if="renameDraft" :title="renameDraft.kind==='admin'?'修改管理员显示名':'修改班级名称'" @close="renameDraft=undefined">
    <form @submit.prevent="saveRename"><label>{{ renameDraft.kind==='admin'?'显示名':'班级名称' }}<input v-model.trim="renameDraft.value" required :maxlength="renameDraft.kind==='admin'?80:120" /></label><p v-if="modalError" class="error">{{ modalError }}</p><button class="primary" :disabled="busy">保存</button></form>
  </Dialog>
  <Dialog v-if="classDraft" title="新增班级" @close="classDraft=undefined">
    <form @submit.prevent="createClass"><label>班级名称<input v-model.trim="classDraft.name" required maxlength="120" /></label><label>入班码<input v-model.trim="classDraft.joinCode" maxlength="16" placeholder="留空自动生成 8 位码" /></label><p class="muted">创建成功后会弹窗展示入班码，请转告学生。</p><p v-if="modalError" class="error">{{ modalError }}</p><button class="primary" :disabled="busy">创建</button></form>
  </Dialog>
  <Dialog v-if="adminDraft" title="新增管理员" @close="adminDraft=undefined">
    <form @submit.prevent="createAdmin"><label>登录账号<input v-model.trim="adminDraft.account" required maxlength="254" placeholder="对方用它登录管理后台" /></label><label>显示名<input v-model.trim="adminDraft.displayName" required maxlength="80" /></label><p class="muted">创建后初始密码为 12345678，对方首次登录须立即修改；创建后请在"分配班级"里勾选其可管理的班级。</p><p v-if="modalError" class="error">{{ modalError }}</p><button class="primary" :disabled="busy">创建</button></form>
  </Dialog>
  <Dialog v-if="assignDraft" :title="'分配管理班级 · '+assignDraft.account" @close="assignDraft=undefined">
    <form @submit.prevent="saveAssign">
      <p class="muted">勾选该管理员可管理的班级，可多选；保存后立即生效并记录审计。班级里当前已有的卡片保持原样，取消勾选的班级立即失去权限。</p>
      <div class="assign-list">
        <label v-for="item in assignClassRows" :key="item.id" class="assign-row">
          <input type="checkbox" :value="item.id" v-model="assignDraft.selected" />
          <span class="assign-name">{{ item.name }}</span>
          <ElTag v-if="item.status!=='ACTIVE'" type="warning" size="small">已禁用</ElTag>
        </label>
      </div>
      <p v-if="modalError" class="error">{{ modalError }}</p>
      <button class="primary" :disabled="busy">保存分配</button>
    </form>
  </Dialog>
</template>
