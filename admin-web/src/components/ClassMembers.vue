<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElButton, ElInput, ElTable, ElTableColumn, ElTag } from 'element-plus'
import { Search } from 'lucide-vue-next'
import { api, createRequestGeneration, currentClassDisabled, dateLabel, message, session, type Page } from '../api/client'
import Dialog from './Dialog.vue'
import ClassMemberAdjust from './ClassMemberAdjust.vue'

type ClassMember = {
  id: string
  account: string
  displayName: string
  role: 'TEACHER' | 'STUDENT' | 'ADMIN'
  status: string
  enabled?: boolean
  createdAt?: string
  joinedAt: string
}

const roleNames: Record<string, string> = { STUDENT: '学生', TEACHER: '教师', ADMIN: '管理员' }
const members = ref<ClassMember[]>([])
const search = ref('')
const roleFilter = ref<'ALL' | 'TEACHER' | 'STUDENT'>('ALL')
const statusFilter = ref<'ALL' | 'ACTIVE' | 'DISABLED'>('ALL')
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const notice = ref('')
const adjusting = ref(false)
const className = computed(() => session.classes.find(row => row.id === session.classId)?.name || '当前班级')
const modalError = ref('')
const pendingAction = ref<{ title: string; detail: string; danger?: boolean; run: () => Promise<void> } | null>(null)
const resultDialog = ref<{ title: string; lines: string[] } | null>(null)
const loadGeneration = createRequestGeneration()

const isManager = computed(() => session.user?.role === 'ADMIN' || session.user?.role === 'TEACHER')
const canToggleStudent = computed(() => session.user?.role === 'ADMIN')

let noticeTimer: ReturnType<typeof setTimeout> | undefined
function flash(text: string) {
  notice.value = text
  if (noticeTimer !== undefined) clearTimeout(noticeTimer)
  noticeTimer = setTimeout(() => { notice.value = ''; noticeTimer = undefined }, 4000)
}

async function load() {
  if (!session.classId) return
  const generation = loadGeneration.next()
  loading.value = true
  error.value = ''
  try {
    const params = new URLSearchParams()
    if (search.value.trim()) params.set('q', search.value.trim())
    if (roleFilter.value !== 'ALL') params.set('role', roleFilter.value)
    if (statusFilter.value !== 'ALL') params.set('status', statusFilter.value)
    const qs = params.toString() ? '?' + params.toString() : ''
    const result = await api<ClassMember[] | Page<ClassMember>>('/admin/classes/' + session.classId + '/members' + qs)
    if (!loadGeneration.isCurrent(generation)) return
    members.value = Array.isArray(result) ? result : result.items
  } catch (cause) {
    if (loadGeneration.isCurrent(generation)) error.value = message(cause)
  } finally {
    if (loadGeneration.isCurrent(generation)) loading.value = false
  }
}

function askToggleStudent(row: ClassMember) {
  if (currentClassDisabled.value) return
  const isActive = row.status === 'ACTIVE'
  modalError.value = ''
  pendingAction.value = {
    title: isActive ? '停用学生账号' : '恢复学生账号',
    danger: isActive,
    detail: isActive
      ? `确认停用学生「${row.displayName}（${row.account}）」？此操作将影响该账号所在的全部班级，并立即使其当前登录会话失效。`
      : `确认恢复学生「${row.displayName}（${row.account}）」？此操作将影响该账号所在的全部班级。`,
    run: async () => {
      await api('/admin/users/' + row.id, 'PUT', {
        enabled: !isActive,
        reason: isActive ? '停用学生账号' : '恢复学生账号',
      })
      flash(isActive ? '学生账号已停用并记录审计' : '学生账号已恢复并记录审计')
      await load()
    },
  }
}

function askResetStudentPwd(row: ClassMember) {
  if (currentClassDisabled.value) return
  modalError.value = ''
  pendingAction.value = {
    title: '重置学生密码',
    danger: true,
    detail: `确认重置学生「${row.displayName}（${row.account}）」的密码？将签发初始登录口令，影响该账号所在的全部班级，当前会话全部失效。`,
    run: async () => {
      const res = await api<{ setupToken: string }>('/admin/users/' + row.id + '/password', 'PUT')
      resultDialog.value = {
        title: '学生密码重置成功',
        lines: [
          `学生账号：${row.account}（${row.displayName}）`,
          `初始登录口令：${res.setupToken}`,
          '请通知学生：在学生端登录页输入「账号 + 初始登录口令」正常登录，登录后会强制设置新密码。口令仅显示一次。',
        ],
      }
      await load()
    },
  }
}

async function confirmExecute() {
  if (currentClassDisabled.value) return
  if (!pendingAction.value) return
  busy.value = true
  modalError.value = ''
  try {
    await pendingAction.value.run()
    pendingAction.value = null
  } catch (cause) {
    modalError.value = message(cause)
  } finally {
    busy.value = false
  }
}

onMounted(() => void load())
</script>

<template>
  <section class="panel table-panel">
    <div class="section-head">
      <h2>班级成员与账号管理</h2>
      <div class="actions">
        <span class="pill">共 {{ members.length }} 位成员</span>
        <ElButton v-if="isManager" type="primary" :disabled="currentClassDisabled" :title="currentClassDisabled ? '恢复班级后可调整成员' : '调整成员'" @click="adjusting = true">调整成员</ElButton>
      </div>
    </div>
    <p v-if="currentClassDisabled" class="muted">恢复班级后可调整成员</p>
    <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>
    <form class="filters" @submit.prevent="load">
      <ElInput v-model="search" placeholder="搜索账号或昵称" clearable />
      <select v-model="roleFilter" aria-label="按角色筛选" @change="load">
        <option value="ALL">全部角色</option>
        <option value="TEACHER">教师</option>
        <option value="STUDENT">学生</option>
      </select>
      <select v-model="statusFilter" aria-label="按状态筛选" @change="load">
        <option value="ALL">全部状态</option>
        <option value="ACTIVE">已启用</option>
        <option value="DISABLED">已停用</option>
      </select>
      <ElButton native-type="submit" type="primary"><Search :size="15" /> 搜索</ElButton>
    </form>
    <p v-if="loading" class="empty" role="status">正在加载班级成员…</p>
    <ElTable v-else :data="members" empty-text="暂无符合条件的班级成员" stripe>
      <ElTableColumn prop="account" label="账号" min-width="140" show-overflow-tooltip />
      <ElTableColumn prop="displayName" label="昵称" min-width="120" show-overflow-tooltip />
      <ElTableColumn label="角色" min-width="90">
        <template #default="{ row }">
          <ElTag :type="row.role === 'TEACHER' ? 'primary' : 'info'">{{ roleNames[row.role] || row.role }}</ElTag>
        </template>
      </ElTableColumn>
      <ElTableColumn label="状态" min-width="95">
        <template #default="{ row }">
          <ElTag :type="row.status === 'ACTIVE' ? 'success' : 'warning'">{{ row.status === 'ACTIVE' ? '已启用' : '已停用' }}</ElTag>
        </template>
      </ElTableColumn>
      <ElTableColumn label="入班时间" min-width="135">
        <template #default="{ row }">{{ dateLabel(row.joinedAt) }}</template>
      </ElTableColumn>
      <ElTableColumn label="注册时间" min-width="135">
        <template #default="{ row }">{{ row.createdAt ? dateLabel(row.createdAt) : '—' }}</template>
      </ElTableColumn>
      <ElTableColumn label="操作" min-width="165" fixed="right">
        <template #default="{ row }">
          <template v-if="isManager && row.role === 'STUDENT' && !currentClassDisabled">
            <ElButton v-if="canToggleStudent" link :type="row.status === 'ACTIVE' ? 'danger' : 'primary'" @click="askToggleStudent(row)">{{ row.status === 'ACTIVE' ? '停用' : '恢复' }}</ElButton>
            <ElButton link type="warning" :disabled="row.status !== 'ACTIVE'" @click="askResetStudentPwd(row)">重置密码</ElButton>
          </template>
          <span v-else class="muted">{{ currentClassDisabled ? '只读' : '本班教师' }}</span>
        </template>
      </ElTableColumn>
    </ElTable>
  </section>

  <ClassMemberAdjust v-if="adjusting" :class-id="session.classId" :class-name="className" :disabled="currentClassDisabled" @close="adjusting = false" @changed="text => { flash(text); void load() }" />

  <Dialog v-if="pendingAction" :title="pendingAction.title" @close="pendingAction = null">
    <p>{{ pendingAction.detail }}</p>
    <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
    <div class="dialog-actions-row">
      <button type="button" class="link" @click="pendingAction = null">取消</button>
      <button :class="pendingAction.danger ? 'danger-button' : 'primary'" :disabled="busy" @click="confirmExecute">确认</button>
    </div>
  </Dialog>

  <Dialog v-if="resultDialog" :title="resultDialog.title" @close="resultDialog = null">
    <p v-for="(line, idx) in resultDialog.lines" :key="idx" style="margin: 6px 0">{{ line }}</p>
    <div class="dialog-actions-row">
      <button type="button" class="primary" @click="resultDialog = null">我知道了</button>
    </div>
  </Dialog>
</template>
