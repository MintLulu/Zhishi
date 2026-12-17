<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElButton, ElInput, ElTable, ElTableColumn, ElTag } from 'element-plus'
import 'element-plus/dist/index.css'
import {
  ArrowLeft, BarChart3, BookOpen, Building2, Download, ExternalLink, Flag,
  FolderKanban, GraduationCap, Hash, Heart, KeyRound, LogOut, MessageSquare,
  School, ShieldCheck, Sparkles, UserCheck, Users, UsersRound,
} from 'lucide-vue-next'
import { api, blob, currentClassDisabled, dateLabel, loadClasses, message, newId, selectClass, session, type Page } from '../api/client'
import { writeClipboard } from '../clipboard'
import type { ClassActivity, Material, Post } from '../types'
import Dialog from '../components/Dialog.vue'
import KnowledgePointEditor, { type EditablePoint } from '../components/KnowledgePointEditor.vue'
import MarkdownView from '../components/MarkdownView.vue'
import { parseCourseware } from '../courseware'
import Media from '../components/Media.vue'
import ActivityChart from '../components/ActivityChart.vue'
import CircleMonitor from '../components/CircleMonitor.vue'
import AdminCirclePostCard from '../components/AdminCirclePostCard.vue'
import AdminSocial from '../components/AdminSocial.vue'
import AdminClassroom from '../components/AdminClassroom.vue'
import ClassRecords from '../components/ClassRecords.vue'
import ClassMembers from '../components/ClassMembers.vue'
import GlobalMaterials from '../components/GlobalMaterials.vue'
import GlobalStudents from '../components/GlobalStudents.vue'
import AccountImportDialog from '../components/AccountImportDialog.vue'

const props = defineProps<{ error?: string; sessionNotice?: string; studentUrl: string }>()
const emit = defineEmits<{ openPassword: []; logout: []; logoutOthers: [] }>()

type NavItem = { id: string; label: string; icon: unknown }

const globalNav: NavItem[] = [
  { id: 'classes', label: '班级管理', icon: Building2 },
  { id: 'admins', label: '教师管理', icon: UserCheck },
  { id: 'global-students', label: '学生管理', icon: GraduationCap },
  { id: 'global-materials', label: '材料管理', icon: FolderKanban },
  { id: 'audit', label: '操作审计', icon: ShieldCheck },
]

const classNav: NavItem[] = [
  { id: 'stats', label: '数据概览', icon: BarChart3 },
  { id: 'materials', label: '学习材料', icon: BookOpen },
  { id: 'progress', label: '掌握情况', icon: Sparkles },
  { id: 'circle', label: '学习圈子', icon: MessageSquare },
  { id: 'reports', label: '举报管理', icon: Flag },
  { id: 'members', label: '班级成员', icon: UsersRound },
  { id: 'classroom', label: '班级信息', icon: School },
]

const isSuper = computed(() => session.user?.role === 'ADMIN')
const inClassView = computed(() => !!session.classId)
const navItems = computed<NavItem[]>(() => {
  if (inClassView.value) return classNav
  return isSuper.value ? globalNav : []
})

const currentClass = computed(() => session.classes.find(item => item.id === session.classId))
const currentClassName = computed(() => currentClass.value?.name || '')
const currentJoinCode = computed(() => currentClass.value?.joinCode || '')

const actions: Record<string, string> = {
  USER_DISABLE: '停用账号', USER_RESTORE: '恢复账号', USER_PASSWORD_RESET: '重置密码',
  ADMIN_CREATE: '新增教师', ADMIN_UPDATE: '更新教师', ADMIN_PASSWORD_RESET: '重置教师密码',
  ADMIN_DELETE: '删除教师', ADMIN_CLASS_ASSIGN: '分配管理班级', ADMIN_IMPORT: 'Excel 导入教师',
  STUDENT_CREATE: '新增学生', STUDENT_UPDATE: '更新学生', STUDENT_DELETE: '删除学生', STUDENT_IMPORT: 'Excel 导入学生',
  LOCAL_ACCOUNT_RENAME: '修改账号名称',
  CLASS_CREATE: '新增班级', CLASS_UPDATE: '更新班级', CLASS_DELETE: '删除班级', CLASS_MEMBERS_UPDATE: '调整班级成员',
  MATERIAL_CREATE: '新增材料', MATERIAL_VERSION: '发布材料版本', MATERIAL_VISIBILITY: '调整材料状态', MATERIAL_DELETE: '删除全局材料',
  POST_HIDE: '下架成果', POST_RESTORE: '恢复公开', COMMENT_HIDE: '下架评论', COMMENT_RESTORE: '恢复评论公开', REPORT_HIDDEN: '处理举报并下架', REPORT_DISMISSED: '结束举报',
  ANNOUNCEMENT_PUBLISH: '发布公告', ANNOUNCEMENT_WITHDRAW: '撤回公告', CIRCLE_SETTINGS: '更新圈子配置',
  CLASS_NAME_UPDATE: '更新班级名称', ASSIGNMENT_CREATE: '发布班级任务', ASSIGNMENT_WITHDRAW: '撤回班级任务',
}

type AdminAccount = {
  id: string; account: string; displayName: string; role: 'ADMIN' | 'TEACHER'
  enabled: boolean; mustChangePassword: boolean; classNames?: string[]; classIds?: string[]; createdAt: string
}
type ClassRow = {
  id: string; name: string; status: string; joinCode?: string; createdAt?: string
  teacherCount?: number; studentCount?: number
}
type Audit = {
  id: number; actor: string; action: string; targetType?: string; target: string
  reason: string; result?: string; created: string; className?: string
}
type CandidateUser = { id: string; account: string; displayName: string; role: 'TEACHER' | 'STUDENT' }

const navIds = computed(() => new Set(navItems.value.map(item => item.id)))
function hashTab() {
  const hash = typeof location === 'undefined' ? '' : location.hash
  const value = hash.replace(/^#admin\/?/, '').split('?')[0]
  return value && navItems.value.some(item => item.id === value) ? value : ''
}
const tab = ref(hashTab() || (session.classId ? 'stats' : (session.user?.role === 'ADMIN' ? 'classes' : '')))
const activeNav = computed(() => navItems.value.find(item => item.id === tab.value))
function navigate(next: string) {
  if (!navIds.value.has(next)) return
  const hash = '#admin/' + next
  if (typeof location !== 'undefined' && typeof history !== 'undefined' && location.hash !== hash) history.pushState(null, '', hash)
  void load(next)
}
function handleHashChange() {
  const next = hashTab()
  if (next && next !== tab.value) void load(next)
}

const stats = ref<Record<string, number>>({})
const activity = ref<ClassActivity>()
const period = ref(7)
const admins = ref<AdminAccount[]>([])
const selectedAdmins = ref<AdminAccount[]>([])
const adminDraft = ref<{ account: string; displayName: string } | null>(null)
const teacherImportOpen = ref(false)
const classRows = ref<ClassRow[]>([])
const classDraft = ref<{ name: string; joinCode: string } | null>(null)
const renameDraft = ref<{ kind: 'class'; id: string; value: string } | null>(null)
const materials = ref<Material[]>([])
const courseOptions = ref<Array<{ id: string; name: string; courseNo: string }>>([])
const posts = ref<Post[]>([])
const audit = ref<Audit[]>([])

// 审计筛选
const auditAction = ref('')
const auditActor = ref('')
const auditClassId = ref('')
const auditFrom = ref('')
const auditTo = ref('')

// 班级批量成员管理弹窗（超管）
const classMemberModal = ref<{ classId: string; className: string; disabled: boolean; search: string; action: 'ADD' | 'REMOVE'; roleFilter: 'ALL' | 'TEACHER' | 'STUDENT'; selectedIds: string[] } | null>(null)
const candidateUsers = ref<CandidateUser[]>([])
const currentMemberIds = ref<string[]>([])
const memberLoading = ref(false)
let memberRequest = 0
watch(() => [classMemberModal.value?.action, classMemberModal.value?.roleFilter, classMemberModal.value?.search], () => {
  if (classMemberModal.value) classMemberModal.value.selectedIds = []
}, { flush: 'sync' })
const joinCodeDraft = ref<ClassRow | null>(null)
const joinCodeInput = ref('')

const courseFilter = ref('')
const circleQuery = ref('')
const circleState = ref<'ALL'|'VISIBLE'|'HIDDEN'|'WITHDRAWN'|'PRIVATE'>('ALL')
const shownPosts = computed(() => posts.value.filter(row =>
  (!circleQuery.value || [row.author, row.text, row.course || '', row.resultCard || '', ...(row.tags || [])].some(value => value.toLowerCase().includes(circleQuery.value.toLowerCase()))) &&
  (circleState.value === 'ALL' || (circleState.value === 'PRIVATE' ? row.visibility === 'PRIVATE' : row.state === circleState.value)),
))
const classFilter = ref('')
const classStatus = ref<'ALL' | 'ACTIVE' | 'DISABLED'>('ALL')
const shownClasses = computed(() => classRows.value.filter(row =>
  (!classFilter.value || row.name.toLowerCase().includes(classFilter.value.toLowerCase())) &&
  (classStatus.value === 'ALL' || (row.status || 'ACTIVE') === classStatus.value),
))

const adminFilter = ref('')
const adminStatus = ref<'ALL' | 'ON' | 'OFF'>('ALL')
const adminClassFilter = ref<'ALL' | 'NONE' | string>('ALL')
const shownAdmins = computed(() => admins.value.filter(row =>
  (!adminFilter.value || row.account.toLowerCase().includes(adminFilter.value.toLowerCase()) || row.displayName.toLowerCase().includes(adminFilter.value.toLowerCase())) &&
  (adminStatus.value === 'ALL' || (adminStatus.value === 'ON') === row.enabled) &&
  (adminClassFilter.value === 'ALL' ||
    (adminClassFilter.value === 'NONE' ? row.role === 'TEACHER' && !row.classIds?.length : row.role === 'ADMIN' || row.classIds?.includes(adminClassFilter.value))),
))

const selectableTeacherIds = computed(() => selectedAdmins.value.filter(a => a.role === 'TEACHER').map(a => a.id))

const fault = ref('')
const modalError = ref('')
const notice = ref('')
const avatarMenuOpen = ref(false)
const copied = ref(false)

let noticeTimer: ReturnType<typeof setTimeout> | undefined
let copyTimer: ReturnType<typeof setTimeout> | undefined
function flash(text: string) {
  notice.value = text
  if (noticeTimer !== undefined) clearTimeout(noticeTimer)
  noticeTimer = setTimeout(() => { notice.value = ''; noticeTimer = undefined }, 4000)
}
function clearNotice() {
  notice.value = ''
  if (noticeTimer !== undefined) { clearTimeout(noticeTimer); noticeTimer = undefined }
}

const loading = ref(false)
const busy = ref(false)
const versionList = ref<Material[]>()
const editing = ref<Material | null>()
const coursewareBusy = ref(false)
const coursewareSummary = ref('')
const coursewareWarning = ref('')
let coursewareRequest = 0
function resetCourseware() {
  ++coursewareRequest
  coursewareBusy.value = false
  coursewareSummary.value = ''
  coursewareWarning.value = ''
}
watch(editing, resetCourseware, { flush: 'sync' })
onBeforeUnmount(() => {
  resetCourseware()
  if (typeof window !== 'undefined') {
    window.removeEventListener('hashchange', handleHashChange)
    window.removeEventListener('pointerdown', closeAvatarOnOutside)
    window.removeEventListener('keydown', closeAvatarOnEscape)
  }
  if (noticeTimer !== undefined) clearTimeout(noticeTimer)
  if (copyTimer !== undefined) clearTimeout(copyTimer)
})

const editingPoints = ref<Material>()
const editingPointItems = ref<EditablePoint[]>([])
const loadingPoints = ref(false)
let pointsRequest = 0
const draft = ref({ title: '', course: '', courseId: '', courseName: '', content: '', points: '', parseMode: 'MANUAL' })
const post = ref<Post>()
const postImageViewer = ref<string>()
const postCommentDraft = ref('')
const postInteractionBusy = ref(false)
const postInteractionError = ref('')
const pendingLikeIds = ref<string[]>([])
const confirmation = ref<{ label: string; path: string; method: string; data?: object }>()
const reason = ref('')

// 统一替代 window.alert / window.confirm 的非阻塞弹窗
const actionConfirm = ref<{ title: string; detail: string; danger?: boolean; run: () => Promise<void> } | null>(null)
const resultDialog = ref<{ title: string; lines: string[]; copyValue?: string; copyFeedback?: string; copyPending?: boolean; copyFailed?: boolean } | null>(null)

const categories = computed(() => [...new Set(materials.value.map(row => row.course || '未分类'))].sort((a, b) => a.localeCompare(b, 'zh-CN')))
const shownMaterials = computed(() => materials.value.filter(row => !courseFilter.value || (row.course || '未分类') === courseFilter.value))
const metrics = computed(() => [
  { key: 'posts', label: '成果', unit: '条', values: activity.value?.days.map(day => day.posts) || [] },
  { key: 'comments', label: '评论', unit: '条', values: activity.value?.days.map(day => day.comments) || [] },
  { key: 'registrations', label: '注册', unit: '人', values: activity.value?.days.map(day => day.registrations) || [] },
])

let loadVersion = 0
async function load(next = tab.value) {
  const version = ++loadVersion
  if (next !== tab.value) clearNotice()
  tab.value = next
  loading.value = true
  fault.value = ''
  try {
    switch (next) {
      case 'stats': {
        const [totals, trend] = await Promise.all([
          api<Record<string, number>>('/admin/stats'),
          api<ClassActivity>('/admin/activity?days=' + period.value),
        ])
        if (version === loadVersion) { stats.value = totals; activity.value = trend }
        break
      }
      case 'classes': {
        const result = await api<ClassRow[]>('/admin/classes/all')
        if (version === loadVersion) classRows.value = result
        break
      }
      case 'materials': {
        const [result, courses] = await Promise.all([
          classMaterials(),
          api<Array<{ id: string; name: string; courseNo: string }>>('/courses'),
        ])
        if (version === loadVersion) { materials.value = result; courseOptions.value = courses }
        break
      }
      case 'circle': {
        const result = await api<Post[]>('/admin/posts')
        if (version === loadVersion) posts.value = result
        break
      }
      case 'admins': {
        const [result, cls] = await Promise.all([
          api<AdminAccount[]>('/admin/admins'),
          api<ClassRow[]>('/admin/classes/all'),
        ])
        if (version === loadVersion) { admins.value = result; classRows.value = cls; selectedAdmins.value = [] }
        break
      }
      case 'audit': {
        const params = new URLSearchParams()
        if (auditAction.value) params.set('action', auditAction.value)
        if (auditActor.value.trim()) params.set('actor', auditActor.value.trim())
        if (auditClassId.value) params.set('classId', auditClassId.value)
        if (auditFrom.value) params.set('from', auditFrom.value)
        if (auditTo.value) params.set('to', auditTo.value)
        const qs = params.toString() ? '?' + params.toString() : ''
        const [result, cls] = await Promise.all([
          api<Audit[]>('/admin/audit' + qs),
          classRows.value.length ? Promise.resolve(classRows.value) : api<ClassRow[]>('/admin/classes/all'),
        ])
        if (version === loadVersion) { audit.value = result; classRows.value = cls }
        break
      }
    }
  } catch (e) {
    if (version === loadVersion) fault.value = message(e)
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

function confirm(label: string, path: string, method = 'POST', data?: object) {
  if (currentClassDisabled.value) return
  confirmation.value = { label, path, method, data }
  reason.value = ''
  modalError.value = ''
}

async function act(work: () => Promise<void>) {
  busy.value = true
  modalError.value = ''
  try { await work() }
  catch (e) { modalError.value = message(e) }
  finally { busy.value = false }
}

async function perform() {
  if (currentClassDisabled.value) return
  if (!confirmation.value) return
  const current = confirmation.value
  await act(async () => {
    await api(current.path, current.method, { ...current.data, reason: reason.value })
    confirmation.value = undefined
    flash('操作已保存至审计记录')
    if (post.value) post.value = await api('/admin/posts/' + post.value.id)
    await load()
  })
}

function askAction(title: string, detail: string, run: () => Promise<void>, danger = true) {
  modalError.value = ''
  actionConfirm.value = { title, detail, danger, run }
}

async function executeAction() {
  if (!actionConfirm.value) return
  const work = actionConfirm.value.run
  await act(async () => {
    await work()
    actionConfirm.value = null
  })
}

// ===== 教师管理 =====
async function createAdmin() {
  if (!adminDraft.value) return
  const d = adminDraft.value
  await act(async () => {
    const result = await api<{ setupToken: string }>('/admin/admins', 'POST', { account: d.account, displayName: d.displayName })
    adminDraft.value = null
    resultDialog.value = {
      title: '教师账号创建成功',
      copyValue: result.setupToken,
      lines: [
        `账号：${d.account}（${d.displayName}）`,
        `一次性设置口令：${result.setupToken}`,
        '请通知对方在登录页使用「设置初始密码」，输入该口令后自行设置登录密码。口令仅显示一次。',
      ],
    }
    await load('admins')
  })
}

function toggleAdmin(row: AdminAccount) {
  askAction(
    row.enabled ? '停用教师账号' : '恢复教师账号',
    row.enabled
      ? `确认停用教师「${row.displayName}（${row.account}）」？此操作将影响其管理的所有班级，并立即使其当前会话失效。`
      : `确认恢复教师「${row.displayName}（${row.account}）」的登录权限？`,
    async () => {
      await api('/admin/admins/' + row.id, 'PUT', { enabled: !row.enabled, reason: row.enabled ? '超管停用教师账号' : '超管恢复教师账号' })
      flash('操作已保存至审计记录')
      await load('admins')
    },
    row.enabled,
  )
}

function resetAdminPwd(row: AdminAccount) {
  askAction(
    '重置教师密码',
    `确认重置教师「${row.displayName}（${row.account}）」的密码？将签发一次性设置口令，对方当前登录会话全部失效。`,
    async () => {
      const result = await api<{ setupToken: string }>('/admin/admins/' + row.id + '/password', 'PUT')
      resultDialog.value = {
        title: '教师密码已重置',
        copyValue: result.setupToken,
        lines: [
          `教师账号：${row.account}（${row.displayName}）`,
          `一次性设置口令：${result.setupToken}`,
          '请通知对方在登录页使用「设置初始密码」。口令仅显示一次。',
        ],
      }
      await load('admins')
    },
  )
}

function deleteAdmin(row: AdminAccount) {
  askAction(
    '逻辑删除教师账号',
    `确认逻辑删除教师「${row.displayName}（${row.account}）」？将立即吊销全部会话、移出全部已分配班级并从默认列表隐藏（账号名保留不可复用）。`,
    async () => {
      await api('/admin/admins/' + row.id + '?reason=' + encodeURIComponent('超管逻辑删除教师账号'), 'DELETE')
      flash('教师账号已逻辑删除并记录审计')
      await load('admins')
    },
  )
}

function batchAdmins(action: 'ENABLE' | 'DISABLE' | 'RESET_PASSWORD' | 'DELETE') {
  if (!selectableTeacherIds.value.length) return
  const labels: Record<typeof action, string> = {
    ENABLE: '批量恢复', DISABLE: '批量停用', RESET_PASSWORD: '批量重置密码', DELETE: '批量逻辑删除',
  }
  askAction(
    `${labels[action]}（已选 ${selectableTeacherIds.value.length} 位教师）`,
    `确认对选中的 ${selectableTeacherIds.value.length} 位教师执行「${labels[action]}」？超级管理员账号不会受影响。`,
    async () => {
      const res = await api<{ items: { id: string; success: boolean; setupToken?: string }[] }>('/admin/admins/batch', 'POST', {
        action, ids: selectableTeacherIds.value, reason: `超管${labels[action]}教师账号`,
      })
      const ok = res.items.filter(item => item.success).length
      const tokens = res.items.filter(item => item.success && item.setupToken)
      if (action === 'RESET_PASSWORD' && tokens.length) {
        resultDialog.value = {
          title: '已签发一次性设置口令',
          copyValue: tokens.map(item => `${item.id}: ${item.setupToken}`).join('\n'),
          lines: [
            ...tokens.map(item => `${item.id}：${item.setupToken}`),
            '请分别通知对方在登录页使用「设置初始密码」。口令仅显示一次。',
          ],
        }
      }
      flash(`${labels[action]}完成：成功 ${ok} 位${res.items.length - ok ? `，失败 ${res.items.length - ok} 位` : ''}`)
      await load('admins')
    },
    action !== 'ENABLE',
  )
}

const teacherEditDraft = ref<{ id: string; account: string; displayName: string; classIds: string[]; originalClassIds: string[] } | null>(null)
const teacherEditClasses = ref<ClassRow[]>([])
let teacherEditRequest = 0
async function openTeacherEdit(row: AdminAccount) {
  if (busy.value) return
  const request = ++teacherEditRequest
  modalError.value = ''
  teacherEditDraft.value = null
  try {
    const classes = await api<ClassRow[]>('/admin/classes/all')
    if (request !== teacherEditRequest) return
    teacherEditClasses.value = classes
    teacherEditDraft.value = { id: row.id, account: row.account, displayName: row.displayName,
      classIds: [...(row.classIds || [])], originalClassIds: [...(row.classIds || [])] }
  } catch (e) { if (request === teacherEditRequest) fault.value = message(e) }
}
function closeTeacherEdit() {
  if (busy.value) return
  ++teacherEditRequest
  teacherEditDraft.value = null
  modalError.value = ''
}
async function saveTeacherEdit() {
  if (!teacherEditDraft.value || busy.value) return
  const d = teacherEditDraft.value
  if (!d.displayName.trim()) { modalError.value = '请输入教师显示名'; return }
  if (teacherEditClasses.value.some(c => c.status !== 'ACTIVE' && d.classIds.includes(c.id) !== d.originalClassIds.includes(c.id))) {
    modalError.value = '禁用班级的成员关系已冻结，恢复班级后可调整'
    return
  }
  await act(async () => {
    await api('/admin/admins/' + d.id, 'PUT', { displayName: d.displayName.trim(), classIds: d.classIds, reason: '超管更新教师资料与管理班级' })
    teacherEditDraft.value = null
    flash('教师信息已更新并记录审计')
    await load('admins')
  })
}

async function saveRename() {
  if (!renameDraft.value) return
  const d = renameDraft.value
  await act(async () => {
    await api('/admin/classes/' + d.id, 'PUT', { name: d.value })
    renameDraft.value = null
    flash('名称已更新')
    await loadClasses(true)
    await load('classes')
  })
}

// ===== 班级管理 =====
async function createClass() {
  if (!classDraft.value) return
  const d = classDraft.value
  await act(async () => {
    const result = await api<{ id: string; name: string; joinCode: string }>('/admin/classes', 'POST', { name: d.name, joinCode: d.joinCode || undefined })
    classDraft.value = null
    resultDialog.value = {
      title: '班级创建成功',
      copyValue: result.joinCode,
      lines: [
        `班级名称：${result.name}`,
        `入班码：${result.joinCode}`,
        '请将入班码告知学生，学生登录学生端后输入入班码即可加入班级。',
      ],
    }
    await loadClasses(true)
    await load('classes')
  })
}

function toggleClass(row: ClassRow) {
  const active = row.status === 'ACTIVE'
  askAction(
    active ? '禁用班级' : '恢复班级',
    active
      ? `确认禁用「${row.name}」？禁用后该班师生将无法继续访问该班级空间。`
      : `确认恢复开放「${row.name}」？`,
    async () => {
      await api('/admin/classes/' + row.id, 'PUT', { status: active ? 'DISABLED' : 'ACTIVE', reason: active ? '超管禁用班级' : '超管恢复班级' })
      flash('班级状态已更新并记录审计')
      await loadClasses(true)
      await load('classes')
    },
    active,
  )
}

function deleteClass(row: ClassRow) {
  askAction(
    '逻辑删除班级',
    `确认逻辑删除「${row.name}」？当前包含 ${row.teacherCount ?? 0} 位教师与 ${row.studentCount ?? 0} 位学生。删除后将隐藏列表、关闭入班并移出成员关系（历史数据与审计留痕保留）。`,
    async () => {
      await api('/admin/classes/' + row.id + '?reason=' + encodeURIComponent('超管逻辑删除班级'), 'DELETE')
      flash('班级已逻辑删除并记录审计')
      await loadClasses(true)
      await load('classes')
    },
  )
}

function isDisabledClass(id: string) {
  return classRows.value.some(row => row.id === id && row.status === 'DISABLED') ||
    session.classes.some(row => row.id === id && (row as { status?: string }).status === 'DISABLED')
}

function resetJoinCode(row: ClassRow) {
  if (row.status !== 'ACTIVE' || isDisabledClass(row.id)) return
  if (!isSuper.value || busy.value) return
  modalError.value = ''
  joinCodeInput.value = ''
  joinCodeDraft.value = row
}

async function confirmResetJoinCode() {
  if (!isSuper.value || !joinCodeDraft.value || joinCodeDraft.value.status !== 'ACTIVE' || isDisabledClass(joinCodeDraft.value.id) || busy.value) return
  const row = joinCodeDraft.value
  const code = joinCodeInput.value.trim().toUpperCase()
  if (code.length > 32) { modalError.value = '入班码不能超过 32 个字符'; return }
  await act(async () => {
    const result = await api<{ joinCode: string }>('/admin/classes/' + row.id, 'PUT', {
      ...(code ? { joinCode: code } : { resetJoinCode: true }), reason: '重置入班码',
    })
    joinCodeDraft.value = null
    resultDialog.value = {
      title: '入班码已重置', copyValue: result.joinCode,
      lines: [`班级：${row.name}`, `新入班码：${result.joinCode}`, '旧入班码已失效，请及时告知需要入班的学生。'],
    }
    await loadClasses(true)
    await load(tab.value)
  })
}

async function openClassMembersModal(row: ClassRow) {
  if (row.status !== 'ACTIVE' || isDisabledClass(row.id)) { modalError.value = '恢复班级后可调整成员'; return }
  if (!isSuper.value) return
  const request = ++memberRequest
  modalError.value = ''
  candidateUsers.value = []
  currentMemberIds.value = []
  classMemberModal.value = {
    classId: row.id, className: row.name, disabled: row.status !== 'ACTIVE', search: '',
    action: row.status === 'ACTIVE' ? 'ADD' : 'REMOVE', roleFilter: 'ALL', selectedIds: [],
  }
  memberLoading.value = true
  try {
    const [teacherList, studentList, members] = await Promise.all([
      api<AdminAccount[]>('/admin/admins'),
      api<CandidateUser[]>('/admin/global/students'),
      api<CandidateUser[] | Page<CandidateUser>>('/admin/classes/' + row.id + '/members'),
    ])
    if (request !== memberRequest || classMemberModal.value?.classId !== row.id) return
    const memberRows = Array.isArray(members) ? members : members.items
    currentMemberIds.value = memberRows.map(item => item.id)
    const all = [
      ...teacherList.filter(t => t.role === 'TEACHER').map(t => ({ ...t, role: 'TEACHER' as const })),
      ...studentList.map(t => ({ ...t, role: 'STUDENT' as const })),
      ...memberRows.filter(t => t.role === 'TEACHER' || t.role === 'STUDENT'),
    ]
    candidateUsers.value = [...new Map(all.map(item => [item.id, item])).values()]
  } catch (e) {
    if (request === memberRequest) modalError.value = message(e)
  } finally {
    if (request === memberRequest) memberLoading.value = false
  }
}

const filteredCandidates = computed(() => {
  const m = classMemberModal.value
  if (!m || m.disabled || isDisabledClass(m.classId)) return []
  const ids = new Set(currentMemberIds.value)
  const term = m.search.trim().toLowerCase()
  return candidateUsers.value.filter(u =>
    (m.action === 'REMOVE' ? ids.has(u.id) : !ids.has(u.id)) &&
    (m.roleFilter === 'ALL' || u.role === m.roleFilter) &&
    (!term || u.displayName.toLowerCase().includes(term) || u.account.toLowerCase().includes(term)),
  )
})

async function submitClassMembersBatch() {
  const m = classMemberModal.value
  if (!isSuper.value || !m || memberLoading.value || busy.value || m.disabled || isDisabledClass(m.classId)) return
  const visible = new Set(filteredCandidates.value.map(item => item.id))
  const userIds = m.selectedIds.filter(id => visible.has(id))
  if (!userIds.length) return
  await act(async () => {
    const res = await api<{ affected: number; items?: Array<{ success: boolean; message: string }> }>('/admin/classes/' + m.classId + '/members/batch', 'POST', {
      action: m.action, userIds,
    })
    classMemberModal.value = null
    const failed = res.items?.filter(item => !item.success).length || 0
    flash(`已${m.action === 'ADD' ? '批量添加' : '批量移出'} ${res.affected} 位成员${failed ? `，${failed} 项失败` : ''}`)
    await load('classes')
  })
}

// ===== 审计导出 =====
async function exportAuditCsv(all: boolean) {
  try {
    const params = new URLSearchParams()
    if (!all) {
      if (auditAction.value) params.set('action', auditAction.value)
      if (auditActor.value.trim()) params.set('actor', auditActor.value.trim())
      if (auditClassId.value) params.set('classId', auditClassId.value)
      if (auditFrom.value) params.set('from', auditFrom.value)
      if (auditTo.value) params.set('to', auditTo.value)
    }
    const query = params.toString()
    const blobData = await blob('/admin/audit/export' + (query ? '?' + query : ''))
    const objectUrl = URL.createObjectURL(blobData)
    const link = document.createElement('a')
    link.href = objectUrl
    link.download = all ? 'audit-log-all.csv' : 'audit-log-filtered.csv'
    document.body.appendChild(link)
    link.click()
    link.remove()
    URL.revokeObjectURL(objectUrl)
    flash(all ? '已导出全部审计记录 CSV' : '已导出当前筛选审计记录 CSV')
  } catch (e) {
    fault.value = message(e)
  }
}

async function copyText(text: string) {
  const done = await writeClipboard(text)
  flash(done ? '已复制：' + text : '复制失败，请手动记录：' + text)
}

async function copyResult() {
  const target = resultDialog.value
  if (!target?.copyValue || target.copyPending) return
  target.copyPending = true
  target.copyFeedback = ''
  try {
    const done = await writeClipboard(target.copyValue)
    if (resultDialog.value !== target) return
    target.copyFailed = !done
    target.copyFeedback = done ? '已复制：' + target.copyValue : '复制失败，请选中内容手动复制：' + target.copyValue
  } finally {
    target.copyPending = false
  }
}

async function copyTopJoinCode() {
  if (!currentJoinCode.value) return
  const done = await writeClipboard(currentJoinCode.value)
  if (done) {
    copied.value = true
    if (copyTimer !== undefined) clearTimeout(copyTimer)
    copyTimer = setTimeout(() => { copied.value = false; copyTimer = undefined }, 1600)
  } else {
    flash('复制失败，请手动记录：' + currentJoinCode.value)
  }
}

function changeClass(event: Event) {
  selectClass((event.target as HTMLSelectElement).value)
}

// ===== 学习材料 =====
function edit(material: Material | null) {
  if (currentClassDisabled.value) return
  resetCourseware()
  editing.value = material
  modalError.value = ''
  draft.value = {
    title: material?.title || '',
    course: material?.course === '未分类' ? '' : material?.course || '',
    courseId: material?.courseId || '',
    courseName: material?.courseId ? '' : (material?.course === '未分类' ? '' : material?.course || ''),
    content: material?.content || '',
    points: material?.points.join('\n') || '',
    parseMode: 'MANUAL',
  }
}

async function readCourseware(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  const request = ++coursewareRequest
  coursewareBusy.value = true
  coursewareSummary.value = ''
  coursewareWarning.value = ''
  modalError.value = ''
  try {
    const result = await parseCourseware(file)
    if (request !== coursewareRequest || editing.value === undefined) return
    draft.value.content = result.content
    if (!draft.value.title) draft.value.title = result.title.slice(0, 160)
    if (/\.(pdf|docx|pptx)$/i.test(file.name) && !draft.value.points.trim()) draft.value.parseMode = 'AUTO'
    coursewareSummary.value = result.summary
    coursewareWarning.value = result.warning
  } catch (cause) {
    if (request === coursewareRequest) modalError.value = message(cause)
  } finally {
    if (request === coursewareRequest) coursewareBusy.value = false
  }
}

async function saveMaterial() {
  if (currentClassDisabled.value) return
  if (coursewareBusy.value) return
  await act(async () => {
    const current = editing.value
    const points = draft.value.parseMode === 'AUTO' ? [] : draft.value.points.split('\n').map(value => value.trim()).filter(Boolean)
    if (draft.value.parseMode === 'MANUAL' && !points.length) throw new Error('请至少填写一条有效知识点（每行一条）。')
    const path = current ? '/materials/' + current.id + '/versions' : '/materials'
    if (draft.value.courseId && draft.value.courseName) throw new Error('已有课程和新课程名称只能选择一项。')
    const course = draft.value.courseId
      ? { courseId: draft.value.courseId }
      : draft.value.courseName
        ? { courseName: draft.value.courseName }
        : current ? {} : { courseName: '未分类' }
    await api(path, 'POST', {
      ...(current ? {} : { classId: session.classId, sourceType: 'TEACHER_CLASS', visibility: 'CLASS' }),
      ...course,
      title: draft.value.title, content: draft.value.content,
      parseMode: draft.value.parseMode, expectedVersionId: current?.versionId,
      points,
    })
    editing.value = undefined
    flash('材料版本已保存')
    await load()
  })
}

async function openPoints(row: Material) {
  if (currentClassDisabled.value) return
  const request = ++pointsRequest
  editingPoints.value = row
  modalError.value = ''
  editingPointItems.value = row.points.map(pointText => ({ pointText, origin: 'MANUAL' }))
  loadingPoints.value = true
  try {
    const { items } = await api<{ items: { id: string; pointText: string; origin?: 'AUTO' | 'MANUAL' }[] }>('/material-versions/' + row.versionId + '/knowledge-points')
    if (request !== pointsRequest || editingPoints.value?.versionId !== row.versionId) return
    editingPointItems.value = items.map(point => ({ id: point.id, pointText: point.pointText, origin: point.origin === 'AUTO' ? 'AUTO' : 'MANUAL' }))
  } catch (e) {
    if (request === pointsRequest) modalError.value = message(e)
  } finally {
    if (request === pointsRequest) loadingPoints.value = false
  }
}
function closePoints() { ++pointsRequest; loadingPoints.value = false; editingPoints.value = undefined }
async function savePoints(items: { id?: string; pointText: string }[]) {
  if (currentClassDisabled.value) return
  if (!editingPoints.value) return
  const target = editingPoints.value
  await act(async () => {
    await api('/material-versions/' + target.versionId + '/knowledge-points', 'PUT', {
      items: items.map((entry, index) => ({ ...(entry.id ? { id: entry.id } : {}), pointText: entry.pointText, positionNo: index + 1 })),
    })
    closePoints()
    flash('知识点已确认保存')
    await load()
  })
}
const needsPoints = (row: Material) => !row.points.length || row.parseStatus !== 'READY'

async function classMaterials() {
  const rows: Material[] = []
  for (let page = 1; ; page++) {
    const result = await api<Material[] | Page<Material>>('/admin/classes/' + session.classId + '/materials?page=' + page + '&size=100')
    if (Array.isArray(result)) return result
    rows.push(...result.items)
    if (!result.items.length || rows.length >= result.total) return rows
  }
}
async function versions(id: string) {
  try { versionList.value = await api('/materials/' + id + '/versions') }
  catch (e) { fault.value = message(e) }
}
function archive(row: Material) {
  if (currentClassDisabled.value) return
  askAction(
    row.archived ? '恢复班级材料' : '归档班级材料',
    row.archived ? `确认恢复「${row.title}」并重新向学生开放？` : `确认归档「${row.title}」？归档后学生端将不再展示该材料的新学习入口。`,
    async () => {
      await api('/admin/materials/' + row.id + '/archive', 'PUT', { archived: !row.archived })
      flash('材料状态已更新')
      await load()
    },
    !row.archived,
  )
}
async function open(id: string) {
  try {
    postInteractionError.value = ''
    postCommentDraft.value = ''
    post.value = await api('/admin/posts/' + id)
  } catch (e) { fault.value = message(e) }
}
async function likePost(row: Post) {
  if (row.state !== 'VISIBLE' || row.visibility !== 'PUBLIC' || currentClassDisabled.value || pendingLikeIds.value.includes(row.id)) return
  pendingLikeIds.value = [...pendingLikeIds.value, row.id]
  try {
    const result = await api<{liked:boolean;likeCount:number}>('/posts/' + row.id + '/likes', 'PUT', { enabled: !row.liked })
    const patch = (item: Post) => item.id === row.id ? { ...item, liked: result.liked, likeCount: result.likeCount } : item
    posts.value = posts.value.map(patch)
    if (post.value?.id === row.id) post.value = patch(post.value)
  } catch (e) { fault.value = message(e) }
  finally { pendingLikeIds.value = pendingLikeIds.value.filter(id => id !== row.id) }
}
async function addAdminComment() {
  const target = post.value
  const text = postCommentDraft.value.trim()
  if (!target || !text || target.state !== 'VISIBLE' || target.visibility !== 'PUBLIC' || currentClassDisabled.value || postInteractionBusy.value) return
  postInteractionBusy.value = true;postInteractionError.value = ''
  try {
    await api('/posts/' + target.id + '/comments', 'POST', { id: newId(), text })
    postCommentDraft.value = ''
    post.value = await api('/admin/posts/' + target.id)
    posts.value = posts.value.map(row => row.id === target.id ? { ...row, commentCount: post.value?.commentCount ?? row.commentCount } : row)
  } catch (e) { postInteractionError.value = message(e) }
  finally { postInteractionBusy.value = false }
}

function enterClass(id: string) { selectClass(id) }
function exitToGlobal() { selectClass('') }

const avatarInitial = computed(() => (session.user?.displayName || '管').slice(0, 1))
function closeAvatarOnOutside(event: PointerEvent) {
  const target = event.target
  if (target instanceof Node && !(target as Element).closest('.sidebar-footer')) avatarMenuOpen.value = false
}
function closeAvatarOnEscape(event: KeyboardEvent) {
  if (event.key === 'Escape') avatarMenuOpen.value = false
}

onMounted(() => {
  window.addEventListener('hashchange', handleHashChange)
  window.addEventListener('pointerdown', closeAvatarOnOutside)
  window.addEventListener('keydown', closeAvatarOnEscape)
  void load(hashTab() || tab.value)
})
</script>

<template>
  <div class="admin-layout">
    <aside class="admin-sidebar" aria-label="管理导航侧边栏">
      <div class="sidebar-brand">
        <span class="mark">知</span>
        <div>
          <strong>智识有方</strong>
          <small>{{ isSuper ? (inClassView ? '班级透视模式' : '平台全局总控') : '教师工作台' }}</small>
        </div>
      </div>

      <button v-if="isSuper && inClassView" type="button" class="sidebar-back" @click="exitToGlobal()">
        <ArrowLeft :size="15" />
        <span>返回平台管理</span>
      </button>

      <div v-if="inClassView && currentClassName" class="sidebar-context-chip">
        <School :size="14" />
        <span :title="currentClassName">{{ currentClassName }}</span>
      </div>

      <p v-if="navItems.length" class="sidebar-section-title">
        {{ inClassView ? '班级空间' : '平台全局管理' }}
      </p>

      <nav v-if="navItems.length" class="sidebar-nav" aria-label="管理模块">
        <button
          v-for="item in navItems"
          :key="item.id"
          type="button"
          :class="{ selected: tab === item.id }"
          :aria-current="tab === item.id ? 'page' : undefined"
          @click="navigate(item.id)"
        >
          <component :is="item.icon" :size="17" />
          <span>{{ item.label }}</span>
        </button>
      </nav>

      <div class="sidebar-footer">
        <div v-if="avatarMenuOpen" id="admin-account-menu" class="avatar-popover" role="menu" aria-label="账号菜单">
          <button type="button" role="menuitem" @click="avatarMenuOpen = false; emit('openPassword')">
            <KeyRound :size="15" /> 修改密码
          </button>
          <button type="button" role="menuitem" @click="avatarMenuOpen = false; emit('logoutOthers')">
            <ShieldCheck :size="15" /> 注销其他会话
          </button>
          <button type="button" role="menuitem" class="danger-item" @click="avatarMenuOpen = false; emit('logout')">
            <LogOut :size="15" /> 退出登录
          </button>
        </div>
        <button type="button" class="avatar-trigger" aria-haspopup="menu" aria-controls="admin-account-menu" :aria-expanded="avatarMenuOpen" @click="avatarMenuOpen = !avatarMenuOpen">
          <span class="avatar-circle">{{ avatarInitial }}</span>
          <span class="avatar-meta">
            <strong>{{ session.user?.displayName }}</strong>
            <small>{{ isSuper ? '超级管理员' : '教师管理员' }}</small>
          </span>
        </button>
      </div>
    </aside>

    <div class="admin-stage">
      <header class="workspace-topbar">
        <div class="topbar-left">
          <p class="eyebrow">
            {{ inClassView ? ('班级空间 / ' + currentClassName) : '平台全局管理' }}
          </p>
          <h1>{{ activeNav?.label || '管理后台' }}</h1>
        </div>
        <div class="topbar-right">
          <select
            v-if="session.user?.role === 'TEACHER' && session.classes.length"
            aria-label="当前班级"
            class="class-switcher"
            :value="session.classId"
            @change="changeClass"
          >
            <option v-for="item in session.classes" :key="item.id" :value="item.id">{{ item.name }}</option>
          </select>
          <button
            v-if="inClassView && currentJoinCode"
            class="join-code"
            type="button"
            :title="'点击复制入班码 ' + currentJoinCode"
            @click="copyTopJoinCode"
          >
            <Hash :size="14" /><span>入班码</span><strong>{{ copied ? '已复制 ✓' : currentJoinCode }}</strong>
          </button>
          <button v-if="tab === 'materials'" type="button" class="primary" :disabled="currentClassDisabled" @click="edit(null)">＋ 新增材料</button>
          <a class="icon-button" :href="props.studentUrl" title="前往学生端" aria-label="前往学生端"><ExternalLink :size="17" /></a>
        </div>
      </header>

      <main class="admin-workspace">
        <div class="admin-content">
          <p v-if="props.error || fault" class="error" role="alert">{{ props.error || fault }} <button class="link" @click="load()">重试</button></p>
          <p v-if="props.sessionNotice || notice" class="notice" role="status">{{ props.sessionNotice || notice }}</p>
          <p v-if="currentClassDisabled" class="warning-banner" role="status">该班级已禁用，仅供超级管理员查看保留数据与状态。恢复班级后可调整成员或编辑班级内容。</p>
          <p v-if="loading" class="panel empty">正在加载…</p>

          <!-- ===== 班级空间：1. 数据概览（顶部 4 卡纯展示不可点击） ===== -->
          <div v-else-if="tab === 'stats'">
            <div class="stat-grid-4">
              <div class="stat-card">
                <span class="motion-icon blue"><Users :size="20" /></span>
                <div>
                  <strong>{{ stats.students ?? '—' }}</strong>
                  <small>班级学生（启用 {{ stats.enabled ?? 0 }}）</small>
                </div>
              </div>
              <div class="stat-card">
                <span class="motion-icon blue"><UserCheck :size="20" /></span>
                <div>
                  <strong>{{ stats.teachers ?? '—' }}</strong>
                  <small>本班教师</small>
                </div>
              </div>
              <div class="stat-card">
                <span class="motion-icon cyan"><BookOpen :size="20" /></span>
                <div>
                  <strong>{{ stats.materials ?? '—' }}</strong>
                  <small>开放材料</small>
                </div>
              </div>
              <div class="stat-card">
                <span class="motion-icon cyan"><MessageSquare :size="20" /></span>
                <div>
                  <strong>{{ (stats.posts ?? 0) + (stats.comments ?? 0) }}</strong>
                  <small>成果 {{ stats.posts ?? 0 }} · 评论 {{ stats.comments ?? 0 }}</small>
                </div>
              </div>
            </div>

            <div v-if="activity" class="admin-dashboard-grid">
              <div class="dashboard-trend">
                <label class="inline-field">统计区间
                  <select v-model.number="period" @change="load()">
                    <option :value="7">最近 7 天</option>
                    <option :value="14">最近 14 天</option>
                  </select>
                </label>
                <ActivityChart title="班级公开活动" :days="activity.days.map(day => day.day)" :metrics="metrics" />
              </div>
              <section class="panel">
                <div class="section-head"><h2>开放材料分布</h2><button class="link" @click="courseFilter = ''; load('materials')">管理材料</button></div>
                <p v-if="!activity.courses.length" class="empty">暂无开放材料。</p>
                <button v-for="item in activity.courses" :key="item.course" class="course-distribution" @click="courseFilter = item.course; load('materials')">
                  <span>{{ item.course }}</span><strong>{{ item.count }} 份</strong>
                  <span class="course-track" aria-hidden="true"><i :style="{ width: (item.count / Math.max(1, stats.materials)) * 100 + '%' }"></i></span>
                </button>
              </section>
            </div>
          </div>

          <!-- ===== 班级空间：2. 学习材料 ===== -->
          <section v-else-if="tab === 'materials'" class="panel table-panel">
            <label class="inline-field">课程筛选
              <select v-model="courseFilter">
                <option value="">全部课程</option>
                <option v-for="course in categories" :key="course">{{ course }}</option>
              </select>
            </label>
            <ElTable :data="shownMaterials" empty-text="暂无符合条件的班级材料" stripe>
              <ElTableColumn prop="title" label="课程材料" min-width="180" />
              <ElTableColumn prop="course" label="所属课程" min-width="115" />
              <ElTableColumn prop="version" label="当前版本" min-width="90" />
              <ElTableColumn label="状态" min-width="135">
                <template #default="{ row }">
                  <ElTag :type="row.archived ? 'info' : 'success'">{{ row.archived ? '已归档' : '开放' }}</ElTag>
                  <ElTag v-if="needsPoints(row)" type="warning" style="margin-left: 4px">{{ row.parseStatus === 'AWAITING_CONFIRMATION' ? '待确认知识点' : '待补知识点' }}</ElTag>
                </template>
              </ElTableColumn>
              <ElTableColumn label="操作" min-width="260" fixed="right">
                <template #default="{ row }">
                  <ElButton v-if="!currentClassDisabled" type="primary" link @click="edit(row)">编辑</ElButton>
                  <ElButton v-if="!currentClassDisabled" type="primary" link @click="openPoints(row)">维护知识点</ElButton>
                  <ElButton type="primary" link @click="versions(row.id)">版本历史</ElButton>
                  <ElButton v-if="!currentClassDisabled" type="warning" link @click="archive(row)">{{ row.archived ? '恢复' : '归档' }}</ElButton>
                </template>
              </ElTableColumn>
            </ElTable>
          </section>

          <!-- ===== 班级空间：3. 掌握情况 ===== -->
          <ClassRecords v-else-if="tab === 'progress'" view="progress" />

          <!-- ===== 班级空间：4. 学习圈子（为刘名芝预留独立模块容器） ===== -->
          <section v-else-if="tab === 'circle'" class="circle-workspace" :data-circle-class-id="session.classId">
            <CircleMonitor :key="session.classId" :class-id="session.classId" @open-reports="navigate('reports')" />
            <div class="panel table-panel">
            <div class="section-head">
              <div><h2>学习圈子内容管理</h2><p class="muted">查看成果详情、图片、评论和审核状态。</p></div>
              <span class="pill">显示 {{ shownPosts.length }} / {{ posts.length }} 条</span>
            </div>
            <div class="filters circle-admin-filters">
              <ElInput v-model="circleQuery" clearable placeholder="搜索发布者、正文、课程、卡片或标签" aria-label="搜索学习圈子成果" />
              <select v-model="circleState" aria-label="筛选成果状态">
                <option value="ALL">全部状态</option><option value="VISIBLE">公开可见</option><option value="PRIVATE">仅作者可见</option><option value="HIDDEN">已下架</option><option value="WITHDRAWN">已撤回</option>
              </select>
              <ElButton link type="primary" @click="circleQuery='';circleState='ALL'">清除筛选</ElButton>
            </div>
            <div v-if="shownPosts.length" class="circle-feed">
              <AdminCirclePostCard
                v-for="row in shownPosts"
                :key="row.id"
                :post="row"
                :disabled="currentClassDisabled"
                :pending="pendingLikeIds.includes(row.id)"
                @open="open(row.id)"
                @like="likePost(row)"
                @hide="confirm('下架成果', '/admin/posts/' + row.id + '/hide')"
                @restore="confirm('恢复公开', '/admin/posts/' + row.id + '/restore')"
              />
            </div>
            <p v-else class="empty circle-empty">暂无符合筛选条件的成果</p>
            </div>
          </section>

          <!-- ===== 班级空间：5. 举报管理 ===== -->
          <AdminSocial v-else-if="tab === 'reports'" :key="session.classId + ':reports'" view="reports" @open-post="open" />

          <!-- ===== 班级空间：6. 班级成员（合并原成员 + 用户管理） ===== -->
          <ClassMembers v-else-if="tab === 'members'" />

          <!-- ===== 班级空间：7. 班级信息（合并班级与任务 + 公告 + 圈子配置 + AI共享 + 入班码重置） ===== -->
          <AdminClassroom v-else-if="tab === 'classroom'" />

          <!-- ===== 平台全局：1. 班级管理 ===== -->
          <section v-else-if="tab === 'classes' && isSuper" class="panel table-panel">
            <div class="section-head">
              <h2>班级管理</h2>
              <ElButton type="primary" @click="modalError = ''; classDraft = { name: '', joinCode: '' }">＋ 新增班级</ElButton>
            </div>
            <div class="filters">
              <ElInput v-model="classFilter" placeholder="搜索班级名称" clearable />
              <select v-model="classStatus" aria-label="按状态筛选">
                <option value="ALL">全部状态</option>
                <option value="ACTIVE">开放中</option>
                <option value="DISABLED">已禁用</option>
              </select>
            </div>
            <ElTable :data="shownClasses" empty-text="暂无班级" stripe>
              <ElTableColumn prop="name" label="班级名称" min-width="160" show-overflow-tooltip />
              <ElTableColumn label="入班码" min-width="165">
                <template #default="{ row }">
                  <button v-if="row.joinCode" class="link code-link" type="button" :title="'点击复制入班码 ' + row.joinCode" @click="copyText(row.joinCode || '')">{{ row.joinCode }}</button>
                  <span v-else class="muted">—</span>
                </template>
              </ElTableColumn>
              <ElTableColumn label="师生人数" min-width="120">
                <template #default="{ row }">师 {{ row.teacherCount ?? 0 }} / 生 {{ row.studentCount ?? 0 }}</template>
              </ElTableColumn>
              <ElTableColumn label="状态" min-width="95">
                <template #default="{ row }">
                  <ElTag :type="row.status === 'ACTIVE' ? 'success' : 'warning'">{{ row.status === 'ACTIVE' ? '开放中' : '已禁用' }}</ElTag>
                </template>
              </ElTableColumn>
              <ElTableColumn label="创建时间" min-width="135">
                <template #default="{ row }">{{ dateLabel(row.createdAt) }}</template>
              </ElTableColumn>
              <ElTableColumn label="操作" min-width="290">
                <template #default="{ row }">
                  <div class="table-actions">
                    <ElButton link type="primary" @click="enterClass(row.id)">详情</ElButton>
                    <ElButton link type="primary" :disabled="row.status !== 'ACTIVE'" :title="row.status !== 'ACTIVE' ? '恢复班级后可调整成员' : '调整成员'" @click="openClassMembersModal(row)">成员</ElButton>
                    <ElButton v-if="row.status === 'ACTIVE'" link type="primary" @click="modalError = ''; renameDraft = { kind: 'class', id: row.id, value: row.name }">改名</ElButton>
                    <ElButton v-if="row.status === 'ACTIVE'" link type="warning" @click="resetJoinCode(row)">重置入班码</ElButton>
                    <ElButton link :type="row.status === 'ACTIVE' ? 'warning' : 'primary'" @click="toggleClass(row)">{{ row.status === 'ACTIVE' ? '禁用' : '恢复' }}</ElButton>
                    <ElButton v-if="row.status === 'ACTIVE'" link type="danger" @click="deleteClass(row)">删除</ElButton>
                  </div>
                </template>
              </ElTableColumn>
            </ElTable>
            <p class="muted" style="margin-top: 10px">点击「详情」可进入该班级的班级空间进行透视管理；点击「成员」可批量拉入或移出师生。</p>
          </section>

          <!-- ===== 平台全局：2. 教师管理 ===== -->
          <section v-else-if="tab === 'admins' && isSuper" class="panel table-panel">
            <div class="section-head">
              <h2>教师与管理员账号</h2>
              <div class="actions">
                <ElButton @click="teacherImportOpen = true">Excel 批量导入</ElButton>
                <ElButton type="primary" @click="modalError = ''; adminDraft = { account: '', displayName: '' }">＋ 新增教师</ElButton>
              </div>
            </div>
            <div class="filters">
              <ElInput v-model="adminFilter" placeholder="搜索账号或显示名" clearable />
              <select v-model="adminClassFilter" aria-label="按班级筛选">
                <option value="ALL">全部班级</option>
                <option v-for="c in classRows" :key="c.id" :value="c.id">{{ c.name }}</option>
                <option value="NONE">未分配</option>
              </select>
              <select v-model="adminStatus" aria-label="按状态筛选">
                <option value="ALL">全部状态</option>
                <option value="ON">已启用</option>
                <option value="OFF">已停用</option>
              </select>
            </div>
            <div class="batch-bar">
              <span class="muted">已选 {{ selectableTeacherIds.length }} 位教师</span>
              <ElButton size="small" :disabled="!selectableTeacherIds.length || busy" @click="batchAdmins('ENABLE')">批量恢复</ElButton>
              <ElButton size="small" type="warning" :disabled="!selectableTeacherIds.length || busy" @click="batchAdmins('DISABLE')">批量停用</ElButton>
              <ElButton size="small" type="warning" :disabled="!selectableTeacherIds.length || busy" @click="batchAdmins('RESET_PASSWORD')">批量重置密码</ElButton>
              <ElButton size="small" type="danger" :disabled="!selectableTeacherIds.length || busy" @click="batchAdmins('DELETE')">批量删除</ElButton>
            </div>
            <ElTable :data="shownAdmins" empty-text="未找到符合条件的教师或管理员" stripe @selection-change="val => (selectedAdmins = val)">
              <ElTableColumn type="selection" width="44" :selectable="(row: AdminAccount) => row.role === 'TEACHER'" />
              <ElTableColumn prop="account" label="账号" min-width="135" show-overflow-tooltip />
              <ElTableColumn prop="displayName" label="显示名" min-width="120" show-overflow-tooltip />
              <ElTableColumn label="角色" min-width="110">
                <template #default="{ row }">
                  <ElTag :type="row.role === 'ADMIN' ? 'danger' : 'info'">{{ row.role === 'ADMIN' ? '超级管理员' : '教师管理员' }}</ElTag>
                </template>
              </ElTableColumn>
              <ElTableColumn label="状态" min-width="130">
                <template #default="{ row }">
                  <ElTag :type="row.enabled ? 'success' : 'warning'">{{ row.enabled ? '已启用' : '已停用' }}</ElTag>
                  <ElTag v-if="row.mustChangePassword" type="warning" style="margin-left: 4px">待改密</ElTag>
                </template>
              </ElTableColumn>
              <ElTableColumn label="管理班级" min-width="160">
                <template #default="{ row }">
                  <span v-if="row.role === 'ADMIN'" class="muted">全部班级</span>
                  <span v-else-if="row.classNames?.length">{{ row.classNames.join('、') }}</span>
                  <ElTag v-else type="info">未分配</ElTag>
                </template>
              </ElTableColumn>
              <ElTableColumn label="创建时间" min-width="135">
                <template #default="{ row }">{{ dateLabel(row.createdAt) }}</template>
              </ElTableColumn>
              <ElTableColumn label="操作" min-width="265">
                <template #default="{ row }">
                  <div v-if="row.role === 'TEACHER'" class="table-actions">
                    <ElButton link type="primary" @click="openTeacherEdit(row)">编辑</ElButton>
                    <ElButton link :type="row.enabled ? 'warning' : 'primary'" @click="toggleAdmin(row)">{{ row.enabled ? '停用' : '恢复' }}</ElButton>
                    <ElButton link type="warning" :disabled="!row.enabled" @click="resetAdminPwd(row)">重置密码</ElButton>
                    <ElButton link type="danger" @click="deleteAdmin(row)">删除</ElButton>
                  </div>
                  <span v-else class="muted">系统最高权限</span>
                </template>
              </ElTableColumn>
            </ElTable>
          </section>

          <!-- ===== 平台全局：3. 学生管理 ===== -->
          <GlobalStudents v-else-if="tab === 'global-students' && isSuper" />

          <!-- ===== 平台全局：4. 材料管理 ===== -->
          <GlobalMaterials v-else-if="tab === 'global-materials' && isSuper" />

          <!-- ===== 平台全局：5. 操作审计 ===== -->
          <section v-else-if="tab === 'audit' && isSuper" class="panel table-panel">
            <div class="section-head">
              <h2>操作审计日志</h2>
              <div class="actions">
                <ElButton @click="exportAuditCsv(false)"><Download :size="15" /> 导出当前筛选</ElButton>
                <ElButton type="primary" @click="exportAuditCsv(true)"><Download :size="15" /> 导出全部 CSV</ElButton>
              </div>
            </div>
            <form class="filters audit-filters" @submit.prevent="load('audit')">
              <ElInput v-model="auditActor" placeholder="操作人账号或昵称" clearable />
              <select v-model="auditAction" aria-label="按操作类型筛选">
                <option value="">全部操作类型</option>
                <option v-for="(label, key) in actions" :key="key" :value="key">{{ label }}</option>
              </select>
              <select v-model="auditClassId" aria-label="按班级筛选">
                <option value="">全部班级</option>
                <option v-for="c in classRows" :key="c.id" :value="c.id">{{ c.name }}</option>
              </select>
              <label class="date-field">起<input v-model="auditFrom" type="date" aria-label="开始日期" /></label>
              <label class="date-field">止<input v-model="auditTo" type="date" aria-label="结束日期" /></label>
              <ElButton native-type="submit" type="primary">筛选</ElButton>
            </form>
            <ElTable :data="audit" empty-text="暂无审计记录" stripe>
              <ElTableColumn prop="actor" label="操作人" min-width="110" />
              <ElTableColumn label="操作" min-width="135">
                <template #default="{ row }">{{ actions[row.action] || row.action }}</template>
              </ElTableColumn>
              <ElTableColumn label="结果" min-width="85">
                <template #default="{ row }">
                  <ElTag :type="row.result === 'FAILED' || row.result === 'DENIED' ? 'danger' : 'success'">{{ row.result || 'SUCCESS' }}</ElTag>
                </template>
              </ElTableColumn>
              <ElTableColumn label="所属班级" min-width="120">
                <template #default="{ row }">{{ row.className || '全局' }}</template>
              </ElTableColumn>
              <ElTableColumn prop="target" label="对象编号" min-width="145" show-overflow-tooltip />
              <ElTableColumn prop="reason" label="原因" min-width="180" show-overflow-tooltip />
              <ElTableColumn label="时间" min-width="140">
                <template #default="{ row }">{{ dateLabel(row.created) }}</template>
              </ElTableColumn>
            </ElTable>
          </section>

          <!-- ===== 教师未分配班级空态 ===== -->
          <section v-else class="panel empty-panel">
            <h2>暂无可管理的班级</h2>
            <p class="muted">您尚未被分配管理班级。请联系超级管理员在「教师管理」中为您分配班级，分配完成后重新登录即可进入班级空间。</p>
          </section>
        </div>
      </main>
    </div>
  </div>

  <!-- ===== 公共业务弹窗 ===== -->
  <Dialog v-if="editing !== undefined" :title="editing ? '发布材料新版本' : '新增班级材料'" @close="editing = undefined">
    <form @submit.prevent="saveMaterial">
      <label>课件文件<input type="file" accept=".txt,.md,.markdown,.pdf,.docx,.pptx" :disabled="busy" @change="readCourseware" /></label>
      <p v-if="coursewareBusy" class="muted" role="status">正在解析课件，请稍候…</p>
      <p v-if="coursewareSummary" class="notice" role="status">{{ coursewareSummary }}</p>
      <p v-if="coursewareWarning" class="muted" role="status">{{ coursewareWarning }}</p>
      <label>标题<input v-model.trim="draft.title" required maxlength="160" /></label>
      <label>所属课程（已有课程）
        <select v-model="draft.courseId" :disabled="!!draft.courseName">
          <option value="">选择已有课程</option>
          <option v-for="course in courseOptions" :key="course.id" :value="course.id">{{ course.name }}（{{ course.courseNo }}）</option>
        </select>
      </label>
      <label>新建课程名称（可选）<input v-model.trim="draft.courseName" maxlength="120" :disabled="!!draft.courseId" placeholder="填写后将创建新的课程号" /></label>
      <label>材料正文<textarea v-model.trim="draft.content" required rows="5" maxlength="16000"></textarea></label>
      <label>知识点提取方式
        <select v-model="draft.parseMode" @change="draft.parseMode === 'AUTO' && (draft.points = '')">
          <option value="MANUAL">MANUAL · 手动填写</option>
          <option value="AUTO">AUTO · 本地提取，确认后使用</option>
        </select>
      </label>
      <label v-if="draft.parseMode === 'MANUAL'">知识点（每行一条）<textarea v-model="draft.points" required rows="4"></textarea></label>
      <p v-else class="muted">保存后将由服务端自动提取知识点建议，确认后即可开放复述。</p>
      <p v-if="modalError" class="error">{{ modalError }}</p>
      <button class="primary" :disabled="busy || coursewareBusy">保存版本</button>
    </form>
  </Dialog>

  <Dialog v-if="editingPoints" title="维护本版本知识点" @close="closePoints">
    <KnowledgePointEditor :points="editingPointItems" :loading="loadingPoints" :busy="busy" :error="modalError" @save="savePoints" @cancel="closePoints" />
  </Dialog>

  <Dialog v-if="versionList" title="版本历史" @close="versionList = undefined">
    <article v-for="item in versionList" :key="item.versionId" class="version-item">
      <div class="section-head"><strong>V{{ item.version }} · {{ item.title }}</strong><span class="muted">{{ item.course || '未分类' }}</span></div>
      <MarkdownView :content="item.content" />
      <ul class="point-list"><li v-for="point in item.points" :key="point">{{ point }}</li></ul>
    </article>
  </Dialog>

  <Dialog v-if="post && !confirmation" title="学习成果详情" @close="post = undefined; postImageViewer = undefined">
    <div class="post-detail-head">
      <div><strong>{{ post.author }}</strong><small>{{ dateLabel(post.created) }}</small></div>
      <ElTag :type="post.state === 'VISIBLE' && post.visibility !== 'PRIVATE' ? 'success' : 'warning'">{{ post.state === 'HIDDEN' ? '已下架' : post.state === 'WITHDRAWN' ? '已撤回' : post.visibility === 'PRIVATE' ? '仅作者可见' : '公开可见' }}</ElTag>
    </div>
    <div class="post-detail-meta"><span v-if="post.course">课程：{{ post.course }}</span><span>评论 {{ post.commentCount }}</span><span v-if="post.likeCount !== undefined">点赞 {{ post.likeCount }}</span></div>
    <div v-if="post.state === 'VISIBLE' && post.visibility === 'PUBLIC'" class="post-detail-social">
      <button class="link" type="button" :aria-pressed="post.liked" :disabled="postInteractionBusy || currentClassDisabled" @click="likePost(post)"><Heart :size="16" :fill="post.liked?'currentColor':'none'" /> {{ post.liked ? '已点赞' : '点赞' }} {{ post.likeCount ?? 0 }}</button>
      <span class="muted">教师账号可以参与公开讨论，但不发布学习成果。</span>
    </div>
    <p v-else class="muted post-detail-boundary">私密、下架或撤回内容仅供监管查看，不开放点赞和评论。</p>
    <div v-if="post.resultCard" class="post-result-card"><small>成果卡片</small><strong>{{ post.resultCard }}</strong></div>
    <p class="pre post-detail-copy">{{ post.text }}</p>
    <div v-if="post.tags?.length" class="post-tags"><ElTag v-for="tag in post.tags" :key="tag" effect="plain"># {{ tag }}</ElTag></div>
    <div v-if="post.images.length" class="media-grid post-detail-images"><Media v-for="img in post.images" :key="img" :id="img" :interactive="true" @open="postImageViewer = img" /></div>
    <p v-else class="muted">这条成果没有配图。</p>
    <form v-if="post.state === 'VISIBLE' && post.visibility === 'PUBLIC' && !currentClassDisabled" class="post-comment-form" @submit.prevent="addAdminComment">
      <label for="admin-circle-comment">参与公开讨论</label>
      <textarea id="admin-circle-comment" v-model.trim="postCommentDraft" maxlength="1000" rows="3" placeholder="以教师身份回复这条公开成果"></textarea>
      <p v-if="postInteractionError" class="error" role="alert">{{ postInteractionError }}</p>
      <button class="primary" type="submit" :disabled="postInteractionBusy || !postCommentDraft">{{ postInteractionBusy ? '发送中…' : '发表评论' }}</button>
    </form>
    <p v-else-if="postInteractionError" class="error" role="alert">{{ postInteractionError }}</p>
    <div v-if="post.comments?.length" class="comments-block">
      <div class="section-head"><h3>评论与回复</h3><span class="pill">{{ post.comments.length }} 条</span></div>
      <article v-for="comment in post.comments" :key="comment.id" class="comment-row">
        <div class="section-head"><strong>{{ comment.author }}</strong><span class="muted">{{ dateLabel(comment.created) }} · {{ comment.state === 'VISIBLE' ? '公开' : comment.state === 'HIDDEN' ? '已隐藏' : '已删除' }}</span></div>
        <p v-if="comment.replyAuthor" class="muted">回复 {{ comment.replyAuthor }}</p>
        <p class="pre">{{ comment.text }}</p>
        <button v-if="comment.state === 'VISIBLE'" class="link danger" @click="confirm('下架评论', '/admin/comments/' + comment.id + '/hide')">下架评论</button>
        <button v-else-if="comment.state === 'HIDDEN'" class="link" @click="confirm('恢复评论公开', '/admin/comments/' + comment.id + '/restore')">恢复公开</button>
      </article>
    </div>
    <p v-else class="muted">这条成果还没有评论。</p>
  </Dialog>

  <Dialog v-if="postImageViewer" title="查看成果配图" @close="postImageViewer = undefined">
    <div class="post-image-viewer"><Media :id="postImageViewer" /></div>
  </Dialog>

  <Dialog v-if="confirmation" :title="confirmation.label" @close="confirmation = undefined">
    <form @submit.prevent="perform">
      <label>操作原因<textarea v-model.trim="reason" required maxlength="500" rows="4"></textarea></label>
      <p v-if="modalError" class="error">{{ modalError }}</p>
      <button class="danger-button" :disabled="busy || !reason">确认{{ confirmation.label }}</button>
    </form>
  </Dialog>

  <Dialog v-if="adminDraft" title="新增教师账号" @close="adminDraft = null">
    <form @submit.prevent="createAdmin">
      <label>账号<input v-model.trim="adminDraft.account" required maxlength="254" placeholder="如工号或拼音名" /></label>
      <label>显示名<input v-model.trim="adminDraft.displayName" required maxlength="80" placeholder="如李老师" /></label>
      <p class="muted">创建后会显示一次性设置口令。请通知对方在登录页使用「设置初始密码」，口令仅显示一次。</p>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
      <button class="primary" :disabled="busy || !adminDraft.account || !adminDraft.displayName">创建教师</button>
    </form>
  </Dialog>

  <Dialog v-if="classDraft" title="新增班级" @close="classDraft = null">
    <form @submit.prevent="createClass">
      <label>班级名称<input v-model.trim="classDraft.name" required maxlength="120" placeholder="如软件工程 2024 级 1 班" /></label>
      <label>入班码（留空自动生成）<input v-model.trim="classDraft.joinCode" maxlength="32" placeholder="可选，留空系统随机生成 8 位码" /></label>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
      <button class="primary" :disabled="busy || !classDraft.name">创建班级</button>
    </form>
  </Dialog>

  <Dialog v-if="renameDraft" title="修改班级名称" @close="renameDraft = null">
    <form @submit.prevent="saveRename">
      <label>新班级名称<input v-model.trim="renameDraft.value" required maxlength="120" /></label>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
      <button class="primary" :disabled="busy || !renameDraft.value">保存</button>
    </form>
  </Dialog>

  <Dialog v-if="teacherEditDraft" :title="'编辑教师 · ' + teacherEditDraft.account" @close="closeTeacherEdit">
    <form @submit.prevent="saveTeacherEdit">
      <label>账号<input :value="teacherEditDraft.account" disabled /></label>
      <label>显示名<input v-model.trim="teacherEditDraft.displayName" required maxlength="80" :disabled="busy" /></label>
      <p class="muted">管理班级（可多选；禁用班级的成员关系保持冻结）</p>
      <p v-if="!teacherEditClasses.length" class="muted">暂无可分配的班级。</p>
      <div v-else class="assign-list">
        <label v-for="c in teacherEditClasses" :key="c.id" class="assign-row">
          <input type="checkbox" :value="c.id" v-model="teacherEditDraft.classIds" :disabled="busy || c.status !== 'ACTIVE'" />
          <span>{{ c.name }}</span>
          <ElTag v-if="c.status !== 'ACTIVE'" size="small" type="warning">已禁用，成员关系冻结</ElTag>
        </label>
      </div>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
      <div class="dialog-actions-row">
        <button type="button" class="link" :disabled="busy" @click="closeTeacherEdit">取消</button>
        <button class="primary" :disabled="busy || !teacherEditDraft.displayName.trim()">{{ busy ? '正在保存…' : '保存' }}（已选 {{ teacherEditDraft.classIds.length }} 个班级）</button>
      </div>
    </form>
  </Dialog>

  <Dialog v-if="classMemberModal" :title="'批量调整成员 · ' + classMemberModal.className" @close="classMemberModal = null">
    <form @submit.prevent="submitClassMembersBatch">
      <div class="filters">
        <select v-model="classMemberModal.action" aria-label="操作方向" :disabled="classMemberModal.disabled || memberLoading || busy">
          <option value="ADD" :disabled="classMemberModal.disabled">批量拉入本班</option>
          <option value="REMOVE">批量移出本班</option>
        </select>
        <select v-model="classMemberModal.roleFilter" aria-label="筛选角色" :disabled="classMemberModal.disabled || memberLoading || busy">
          <option value="ALL">全部师生</option>
          <option value="TEACHER">仅教师</option>
          <option value="STUDENT">仅学生</option>
        </select>
      </div>
      <label>搜索成员<ElInput v-model="classMemberModal.search" placeholder="按昵称或账号搜索" clearable :disabled="classMemberModal.disabled || memberLoading || busy" /></label>
      <p class="muted">{{ classMemberModal.action === 'ADD' ? '仅列出尚未加入本班的师生，已有成员已排除。' : '仅列出本班现有师生。' }}{{ classMemberModal.disabled ? '恢复班级后可调整成员。' : '' }}</p>
      <p v-if="memberLoading" class="empty" role="status">正在加载成员…</p>
      <p v-else-if="!filteredCandidates.length" class="empty">暂无符合条件的成员</p>
      <div v-else class="assign-list">
        <label v-for="u in filteredCandidates" :key="u.id" class="assign-row">
          <input type="checkbox" :value="u.id" v-model="classMemberModal.selectedIds" :disabled="classMemberModal.disabled || busy" />
          <span>{{ u.displayName }}（{{ u.account }}）</span>
          <ElTag size="small" :type="u.role === 'TEACHER' ? 'primary' : 'info'">{{ u.role === 'TEACHER' ? '教师' : '学生' }}</ElTag>
        </label>
      </div>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
      <div class="dialog-actions-row">
        <button type="button" class="link" @click="classMemberModal = null">取消</button>
        <button class="primary" :disabled="busy || memberLoading || !classMemberModal.selectedIds.length || classMemberModal.disabled">
          确认{{ classMemberModal.action === 'ADD' ? '添加' : '移出' }}（{{ classMemberModal.selectedIds.length }} 人）
        </button>
      </div>
    </form>
  </Dialog>

  <Dialog v-if="joinCodeDraft && isSuper" title="重置入班码" @close="!busy && (joinCodeDraft = null)">
    <form @submit.prevent="confirmResetJoinCode">
      <p>重置「{{ joinCodeDraft.name }}」的入班码后旧码立即失效，已在班级的同学不受影响。</p>
      <label>新入班码（可选）<input v-model="joinCodeInput" maxlength="32" :disabled="busy" placeholder="填写自定义入班码；留空随机生成" /></label>
      <p class="muted">最多 32 个字符，字母自动转为大写；留空确认将生成随机入班码。</p>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
      <div class="dialog-actions-row">
        <button type="button" class="link" :disabled="busy" @click="joinCodeDraft = null">取消</button>
        <button class="danger-button" :disabled="busy">{{ busy ? '正在重置…' : '确认重置' }}</button>
      </div>
    </form>
  </Dialog>

  <Dialog v-if="actionConfirm" :title="actionConfirm.title" @close="actionConfirm = null">
    <p>{{ actionConfirm.detail }}</p>
    <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
    <div class="dialog-actions-row">
      <button type="button" class="link" @click="actionConfirm = null">取消</button>
      <button :class="actionConfirm.danger ? 'danger-button' : 'primary'" :disabled="busy" @click="executeAction">确认</button>
    </div>
  </Dialog>

  <Dialog v-if="resultDialog" :title="resultDialog.title" @close="resultDialog = null">
    <p v-for="(line, idx) in resultDialog.lines" :key="idx" style="margin: 6px 0">{{ line }}</p>
    <p v-if="resultDialog.copyFeedback" :class="resultDialog.copyFailed ? 'error' : 'notice'" role="status" aria-live="polite">{{ resultDialog.copyFeedback }}</p>
    <div class="dialog-actions-row">
      <button v-if="resultDialog.copyValue" type="button" class="secondary" :disabled="resultDialog.copyPending" @click="copyResult">{{ resultDialog.copyPending ? '正在复制…' : '一键复制' }}</button>
      <button type="button" class="primary" @click="resultDialog = null">我知道了</button>
    </div>
  </Dialog>

  <AccountImportDialog v-if="teacherImportOpen" kind="TEACHER" @close="teacherImportOpen = false" @imported="load('admins')" />
</template>
