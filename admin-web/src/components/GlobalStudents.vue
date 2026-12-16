<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElButton, ElInput, ElTable, ElTableColumn, ElTag } from 'element-plus'
import { api, createRequestGeneration, dateLabel, message } from '../api/client'
import Dialog from './Dialog.vue'
import AccountImportDialog from './AccountImportDialog.vue'

type GlobalStudent = {
  id: string
  account: string
  displayName: string
  status: string
  enabled: boolean
  mustChangePassword: boolean
  createdAt: string
  classIds: string[]
  classNames: string[]
}
type ClassOption = { id: string; name: string; status: string }

const rows = ref<GlobalStudent[]>([])
const classes = ref<ClassOption[]>([])
const selected = ref<GlobalStudent[]>([])
const query = ref('')
const statusFilter = ref<'ALL' | 'ACTIVE' | 'DISABLED'>('ALL')
const classFilter = ref('')
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const notice = ref('')
const modalError = ref('')
const loadGeneration = createRequestGeneration()

const createDraft = ref<{ account: string; displayName: string; classIds: string[] } | null>(null)
const editDraft = ref<{ id: string; account: string; displayName: string; classIds: string[] } | null>(null)
const importOpen = ref(false)
const confirmAction = ref<{ title: string; detail: string; danger?: boolean; run: () => Promise<void> } | null>(null)
const resultDialog = ref<{ title: string; lines: string[] } | null>(null)

const selectedIds = computed(() => selected.value.map(item => item.id))

let noticeTimer: ReturnType<typeof setTimeout> | undefined
function flash(text: string) {
  notice.value = text
  if (noticeTimer !== undefined) clearTimeout(noticeTimer)
  noticeTimer = setTimeout(() => { notice.value = ''; noticeTimer = undefined }, 4000)
}

async function load() {
  const generation = loadGeneration.next()
  loading.value = true
  error.value = ''
  try {
    const params = new URLSearchParams()
    if (query.value.trim()) params.set('q', query.value.trim())
    if (statusFilter.value !== 'ALL') params.set('status', statusFilter.value)
    if (classFilter.value) params.set('classId', classFilter.value)
    const [studentList, classList] = await Promise.all([
      api<GlobalStudent[]>('/admin/global/students' + (params.toString() ? '?' + params.toString() : '')),
      api<ClassOption[]>('/admin/classes/all'),
    ])
    if (!loadGeneration.isCurrent(generation)) return
    rows.value = studentList
    classes.value = classList
    selected.value = []
  } catch (cause) {
    if (loadGeneration.isCurrent(generation)) error.value = message(cause)
  } finally {
    if (loadGeneration.isCurrent(generation)) loading.value = false
  }
}

async function runModal(work: () => Promise<void>) {
  busy.value = true
  modalError.value = ''
  try { await work() }
  catch (cause) { modalError.value = message(cause) }
  finally { busy.value = false }
}

async function createStudent() {
  if (!createDraft.value) return
  const draft = createDraft.value
  await runModal(async () => {
    const res = await api<{ id: string; setupToken: string }>('/admin/global/students', 'POST', {
      account: draft.account,
      displayName: draft.displayName,
      classIds: draft.classIds,
    })
    createDraft.value = null
    resultDialog.value = {
      title: '学生账号创建成功',
      lines: [
        `账号：${draft.account}`,
        `昵称：${draft.displayName}`,
        `初始登录口令：${res.setupToken}`,
        '请通知学生：在学生端登录页输入「账号 + 初始登录口令」正常登录，登录后会强制设置新密码（输入两次新密码即可）。口令仅显示一次。',
      ],
    }
    await load()
  })
}

async function saveEdit() {
  if (!editDraft.value) return
  const draft = editDraft.value
  await runModal(async () => {
    await api('/admin/global/students/' + draft.id, 'PUT', {
      displayName: draft.displayName,
      classIds: draft.classIds,
      reason: '超管更新学生资料与所属班级',
    })
    editDraft.value = null
    flash('学生信息已更新并记录审计')
    await load()
  })
}

function askToggle(row: GlobalStudent) {
  confirmAction.value = {
    title: row.enabled ? '停用学生账号' : '恢复学生账号',
    danger: row.enabled,
    detail: row.enabled
      ? `确认停用学生「${row.displayName}（${row.account}）」？此操作将影响该账号所在的全部班级，并立即吊销其登录会话。`
      : `确认恢复学生「${row.displayName}（${row.account}）」的登录权限？`,
    run: async () => {
      await api('/admin/global/students/' + row.id, 'PUT', {
        enabled: !row.enabled,
        reason: row.enabled ? '超管停用学生账号' : '超管恢复学生账号',
      })
      flash(row.enabled ? '学生账号已停用' : '学生账号已恢复')
      await load()
    },
  }
}

function askResetPwd(row: GlobalStudent) {
  confirmAction.value = {
    title: '重置学生密码',
    danger: true,
    detail: `确认重置学生「${row.displayName}（${row.account}）」的密码？将签发初始登录口令，影响该账号所在的全部班级，当前会话全部失效。`,
    run: async () => {
      const res = await api<{ setupToken: string }>('/admin/global/students/' + row.id + '/password', 'PUT')
      resultDialog.value = {
        title: '学生密码已重置',
        lines: [
          `账号：${row.account}（${row.displayName}）`,
          `初始登录口令：${res.setupToken}`,
          '请通知学生：在学生端登录页输入「账号 + 初始登录口令」正常登录，登录后会强制设置新密码。口令仅显示一次。',
        ],
      }
      await load()
    },
  }
}

function askDelete(row: GlobalStudent) {
  confirmAction.value = {
    title: '逻辑删除学生账号',
    danger: true,
    detail: `确认逻辑删除学生「${row.displayName}（${row.account}）」？此操作将影响该账号所在的全部班级，立即吊销会话并从默认列表隐藏（账号名保留不可复用，审计留痕）。`,
    run: async () => {
      await api('/admin/global/students/' + row.id + '?reason=' + encodeURIComponent('超管逻辑删除学生账号'), 'DELETE')
      flash('学生账号已逻辑删除并记录审计')
      await load()
    },
  }
}

function askBatch(action: 'ENABLE' | 'DISABLE' | 'RESET_PASSWORD' | 'DELETE') {
  if (!selectedIds.value.length) return
  const labels: Record<typeof action, string> = {
    ENABLE: '批量恢复',
    DISABLE: '批量停用',
    RESET_PASSWORD: '批量重置密码',
    DELETE: '批量逻辑删除',
  }
  confirmAction.value = {
    title: `${labels[action]}（已选 ${selectedIds.value.length} 人）`,
    danger: action !== 'ENABLE',
    detail: `确认对已选中的 ${selectedIds.value.length} 位学生执行「${labels[action]}」？此操作将影响这些账号所在的全部班级。`,
    run: async () => {
      const res = await api<{ items: { id: string; success: boolean; message: string; setupToken?: string }[] }>('/admin/global/students/batch', 'POST', {
        action,
        ids: selectedIds.value,
        reason: `超管${labels[action]}学生账号`,
      })
      const okCount = res.items.filter(item => item.success).length
      const failCount = res.items.length - okCount
      const tokens = res.items.filter(item => item.success && item.setupToken)
      if (action === 'RESET_PASSWORD' && tokens.length) {
        resultDialog.value = {
          title: '已签发初始登录口令',
          lines: [
            ...tokens.map(item => `${item.id}：${item.setupToken}`),
            '请分别通知学生：在学生端登录页用「账号 + 初始登录口令」正常登录，登录后会强制设置新密码。口令仅显示一次。',
          ],
        }
      }
      flash(`${labels[action]}完成：成功 ${okCount} 人${failCount ? `，失败 ${failCount} 人` : ''}`)
      await load()
    },
  }
}

async function executeConfirm() {
  if (!confirmAction.value) return
  const work = confirmAction.value.run
  await runModal(async () => {
    await work()
    confirmAction.value = null
  })
}

onMounted(() => void load())
</script>

<template>
  <section class="panel table-panel">
    <div class="section-head">
      <h2>全局学生管理</h2>
      <div class="actions">
        <ElButton @click="importOpen = true">Excel 批量导入</ElButton>
        <ElButton type="primary" @click="modalError = ''; createDraft = { account: '', displayName: '', classIds: [] }">＋ 新增学生</ElButton>
      </div>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>
    <form class="filters" @submit.prevent="load">
      <ElInput v-model="query" placeholder="搜索账号或昵称" clearable />
      <select v-model="classFilter" aria-label="按班级筛选" @change="load">
        <option value="">全部班级</option>
        <option v-for="c in classes" :key="c.id" :value="c.id">{{ c.name }}</option>
      </select>
      <select v-model="statusFilter" aria-label="按状态筛选" @change="load">
        <option value="ALL">全部状态</option>
        <option value="ACTIVE">已启用</option>
        <option value="DISABLED">已停用</option>
      </select>
      <ElButton native-type="submit" type="primary">筛选</ElButton>
    </form>
    <div class="batch-bar">
      <span class="muted">已选 {{ selectedIds.length }} 人</span>
      <ElButton size="small" :disabled="!selectedIds.length || busy" @click="askBatch('ENABLE')">批量恢复</ElButton>
      <ElButton size="small" type="warning" :disabled="!selectedIds.length || busy" @click="askBatch('DISABLE')">批量停用</ElButton>
      <ElButton size="small" type="warning" :disabled="!selectedIds.length || busy" @click="askBatch('RESET_PASSWORD')">批量重置密码</ElButton>
      <ElButton size="small" type="danger" :disabled="!selectedIds.length || busy" @click="askBatch('DELETE')">批量删除</ElButton>
    </div>
    <p v-if="loading" class="empty" role="status">正在加载学生列表…</p>
    <ElTable v-else :data="rows" empty-text="暂无符合条件的学生账号" stripe @selection-change="val => (selected = val)">
      <ElTableColumn type="selection" width="44" />
      <ElTableColumn prop="account" label="账号" min-width="140" show-overflow-tooltip />
      <ElTableColumn prop="displayName" label="昵称" min-width="120" show-overflow-tooltip />
      <ElTableColumn label="状态" min-width="120">
        <template #default="{ row }">
          <ElTag :type="row.enabled ? 'success' : 'warning'">{{ row.enabled ? '已启用' : '已停用' }}</ElTag>
          <ElTag v-if="row.mustChangePassword" type="warning" style="margin-left: 4px">待改密</ElTag>
        </template>
      </ElTableColumn>
      <ElTableColumn label="所属班级" min-width="160">
        <template #default="{ row }">
          <span v-if="row.classNames?.length">{{ row.classNames.join('、') }}</span>
          <ElTag v-else type="info">未入班</ElTag>
        </template>
      </ElTableColumn>
      <ElTableColumn label="注册时间" min-width="140">
        <template #default="{ row }">{{ dateLabel(row.createdAt) }}</template>
      </ElTableColumn>
      <ElTableColumn label="操作" min-width="240" fixed="right">
        <template #default="{ row }">
          <ElButton link type="primary" @click="modalError = ''; editDraft = { id: row.id, account: row.account, displayName: row.displayName, classIds: [...(row.classIds || [])] }">编辑</ElButton>
          <ElButton link :type="row.enabled ? 'warning' : 'primary'" @click="askToggle(row)">{{ row.enabled ? '停用' : '恢复' }}</ElButton>
          <ElButton link type="warning" :disabled="!row.enabled" @click="askResetPwd(row)">重置密码</ElButton>
          <ElButton link type="danger" @click="askDelete(row)">删除</ElButton>
        </template>
      </ElTableColumn>
    </ElTable>
  </section>

  <Dialog v-if="createDraft" title="新增学生账号" @close="createDraft = null">
    <form @submit.prevent="createStudent">
      <label>账号<input v-model.trim="createDraft.account" required maxlength="254" placeholder="如学号或登录名" /></label>
      <label>昵称<input v-model.trim="createDraft.displayName" required maxlength="80" placeholder="学生姓名或昵称" /></label>
      <div class="assign-block">
        <span class="field-title">初始加入班级（可选）</span>
        <div class="assign-list">
          <label v-for="c in classes" :key="c.id" class="assign-row">
            <input type="checkbox" :value="c.id" v-model="createDraft.classIds" />
            <span>{{ c.name }}</span>
          </label>
        </div>
      </div>
      <p class="muted">创建后会显示初始登录口令。请通知学生在学生端登录页用「账号 + 初始登录口令」正常登录，登录后会强制设置新密码；口令仅显示一次。</p>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
      <div class="dialog-actions-row">
        <button type="button" class="link" @click="createDraft = null">取消</button>
        <button class="primary" :disabled="busy || !createDraft.account || !createDraft.displayName">创建学生</button>
      </div>
    </form>
  </Dialog>

  <Dialog v-if="editDraft" :title="'编辑学生 · ' + editDraft.account" @close="editDraft = null">
    <form @submit.prevent="saveEdit">
      <label>昵称<input v-model.trim="editDraft.displayName" required maxlength="80" /></label>
      <div class="assign-block">
        <span class="field-title">所属班级</span>
        <div class="assign-list">
          <label v-for="c in classes" :key="c.id" class="assign-row">
            <input type="checkbox" :value="c.id" v-model="editDraft.classIds" />
            <span>{{ c.name }}</span>
          </label>
        </div>
      </div>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
      <div class="dialog-actions-row">
        <button type="button" class="link" @click="editDraft = null">取消</button>
        <button class="primary" :disabled="busy || !editDraft.displayName">保存修改</button>
      </div>
    </form>
  </Dialog>

  <Dialog v-if="confirmAction" :title="confirmAction.title" @close="confirmAction = null">
    <p>{{ confirmAction.detail }}</p>
    <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
    <div class="dialog-actions-row">
      <button type="button" class="link" @click="confirmAction = null">取消</button>
      <button :class="confirmAction.danger ? 'danger-button' : 'primary'" :disabled="busy" @click="executeConfirm">确认执行</button>
    </div>
  </Dialog>

  <Dialog v-if="resultDialog" :title="resultDialog.title" @close="resultDialog = null">
    <p v-for="(line, idx) in resultDialog.lines" :key="idx" style="margin: 6px 0">{{ line }}</p>
    <div class="dialog-actions-row">
      <button type="button" class="primary" @click="resultDialog = null">我知道了</button>
    </div>
  </Dialog>

  <AccountImportDialog v-if="importOpen" kind="STUDENT" @close="importOpen = false" @imported="load()" />
</template>

<style scoped>
.batch-bar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin: 10px 0 14px; }
.assign-block { margin: 12px 0; }
.field-title { display: block; font-size: 13px; font-weight: 650; margin-bottom: 6px; }
.assign-list { max-height: 180px; overflow: auto; border: 1px solid var(--line); border-radius: 10px; padding: 6px 10px; }
.assign-row { display: flex; align-items: center; gap: 8px; margin: 6px 0; font-weight: 500; cursor: pointer; }
.assign-row input[type="checkbox"] { width: auto; flex: none; margin: 0; }
</style>
