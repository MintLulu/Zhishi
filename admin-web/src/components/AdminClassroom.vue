<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { CalendarDays, ClipboardList, Copy, Plus, RefreshCw, School } from 'lucide-vue-next'
import { api, createRequestGeneration, currentClassDisabled, loadClasses, message, newId, session } from '../api/client'
import { writeClipboard } from '../clipboard'
import type { Material } from '../types'
import Dialog from './Dialog.vue'
import AdminSocial from './AdminSocial.vue'
import ClassAiConnectionSettings from './ClassAiConnectionSettings.vue'

type Classroom = { name: string; cohort: string; students: number }
type Assignment = {
  id: string
  title: string
  notes: string
  due: string
  materialId: string | null
  state: 'VISIBLE' | 'WITHDRAWN'
}

const isSuper = computed(() => session.user?.role === 'ADMIN')
const currentJoinCode = computed(() => session.classes.find(item => item.id === session.classId)?.joinCode || '')

const room = ref<Classroom>()
const name = ref('')
const assignments = ref<Assignment[]>([])
const materials = ref<Material[]>([])
const editing = ref<{ id: string; title: string; notes: string; due: string; materialId: string }>()
const removing = ref<Assignment>()
const resetDialog = ref(false)
const joinCodeInput = ref('')
const newCodeResult = ref('')
const loading = ref(true)
const busy = ref(false)
const error = ref('')
const modalError = ref('')
const notice = ref('')
const available = computed(() => materials.value.filter(row => !row.archived))
const sourceName = (row: Assignment) => materials.value.find(item => item.id === row.materialId)?.title || ''
const loadGeneration = createRequestGeneration()

async function load() {
  const generation = loadGeneration.next()
  loading.value = true
  error.value = ''
  try {
    const [classroom, rows, subjects] = await Promise.all([
      api<Classroom>('/admin/classroom'),
      api<Assignment[]>('/admin/assignments'),
      api<Material[]>('/admin/classes/' + session.classId + '/materials'),
    ])
    if (!loadGeneration.isCurrent(generation)) return
    room.value = classroom
    name.value = classroom.name
    assignments.value = rows
    materials.value = subjects
  } catch (e) {
    if (loadGeneration.isCurrent(generation)) error.value = message(e)
  } finally {
    if (loadGeneration.isCurrent(generation)) loading.value = false
  }
}

async function perform(work: () => Promise<void>, modal = false) {
  const target = modal ? modalError : error
  target.value = ''
  notice.value = ''
  busy.value = true
  try {
    await work()
  } catch (e) {
    target.value = message(e)
  } finally {
    busy.value = false
  }
}

async function rename() {
  if (!isSuper.value || currentClassDisabled.value) return
  await perform(async () => {
    room.value = await api<Classroom>('/admin/classroom', 'PUT', { name: name.value })
    name.value = room.value.name
    await loadClasses(true)
    notice.value = '班级名称已更新'
  })
}

async function copyJoinCode() {
  if (!currentJoinCode.value) return
  const ok = await writeClipboard(currentJoinCode.value)
  notice.value = ok ? `入班码 ${currentJoinCode.value} 已复制` : `请手动复制入班码：${currentJoinCode.value}`
}

function openResetJoinCode() {
  if (busy.value || currentClassDisabled.value) return
  joinCodeInput.value = ''
  modalError.value = ''
  resetDialog.value = true
}

async function confirmResetJoinCode() {
  if (!session.classId || !resetDialog.value || busy.value || currentClassDisabled.value) return
  const code = joinCodeInput.value.trim().toUpperCase()
  if (code && !isSuper.value) { modalError.value = '仅超级管理员可自定义入班码'; return }
  if (code.length > 32) { modalError.value = '入班码不能超过 32 个字符'; return }
  await perform(async () => {
    const res = await api<{ joinCode: string }>('/admin/classes/' + session.classId, 'PUT', {
      ...(code ? { joinCode: code } : { resetJoinCode: true }),
      reason: '重置班级入班码',
    })
    resetDialog.value = false
    newCodeResult.value = res.joinCode
    await loadClasses(true)
    notice.value = '入班码已重置，旧码立即失效'
  }, true)
}

function compose() {
  if (currentClassDisabled.value) return
  modalError.value = ''
  editing.value = { id: newId(), title: '', notes: '', due: '', materialId: '' }
}

async function publish() {
  const draft = editing.value
  if (!draft || currentClassDisabled.value || busy.value) return
  await perform(async () => {
    await api('/admin/assignments', 'POST', draft)
    editing.value = undefined
    notice.value = '班级任务已发布'
    await load()
  }, true)
}

async function withdraw() {
  if (currentClassDisabled.value) return
  const target = removing.value
  if (!target) return
  await perform(async () => {
    await api('/admin/assignments/' + target.id, 'DELETE')
    removing.value = undefined
    notice.value = '班级任务已撤回'
    await load()
  }, true)
}

onMounted(load)
</script>

<template>
  <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
  <p v-if="notice" class="notice" role="status">{{ notice }}</p>
  <p v-if="loading" class="panel empty">正在载入…</p>
  <div v-else-if="room" class="classroom-stack">
    <div class="classroom-layout">
      <section class="panel">
        <div class="section-head wrap-head">
          <h2><School :size="18" /> 班级资料</h2>
          <span class="pill blue">{{ room.students }} 位学生</span>
        </div>
        <p class="muted class-id-line">内部 ID：<code>{{ room.cohort }}</code></p>
        <form v-if="isSuper && !currentClassDisabled" @submit.prevent="rename">
          <label>班级显示名称<input v-model.trim="name" maxlength="80" required /></label>
          <button class="primary" :disabled="busy || !name || name === room.name">保存班级名称</button>
        </form>
        <div v-else class="readonly-name">
          <small class="muted">班级名称（由超级管理员统一维护）</small>
          <strong>{{ room.name }}</strong>
        </div>
        <hr />
        <div class="code-box">
          <div>
            <small class="muted">当前入班码</small>
            <strong class="code-value">{{ currentJoinCode || '—' }}</strong>
          </div>
          <div class="actions">
            <button v-if="currentJoinCode" type="button" class="secondary" @click="copyJoinCode"><Copy :size="14" /> 复制</button>
            <button v-if="!currentClassDisabled" type="button" class="secondary" :disabled="busy" @click="openResetJoinCode"><RefreshCw :size="14" /> 重置入班码</button>
          </div>
        </div>
        <p v-if="!currentClassDisabled" class="muted" style="margin-top: 8px; font-size: 12.5px">重置后旧入班码立即失效，已在班同学不受影响。</p>
      </section>

      <section class="panel">
        <div class="section-head">
          <h2><ClipboardList :size="18" /> 班级任务</h2>
          <button class="primary" :disabled="currentClassDisabled" @click="compose"><Plus :size="17" /> 发布班级任务</button>
        </div>
        <p v-if="!assignments.length" class="empty">暂无班级任务</p>
        <article v-for="row in assignments" :key="row.id" class="assignment-row">
          <div class="section-head"><strong>{{ row.title }}</strong><span class="pill" :class="{ blue: row.state === 'VISIBLE' }">{{ row.state === 'VISIBLE' ? '已发布' : '已撤回' }}</span></div>
          <p v-if="row.notes" class="pre">{{ row.notes }}</p>
          <div class="section-head">
            <div class="actions">
              <span v-if="row.due" class="pill"><CalendarDays :size="14" /> {{ row.due }}</span>
              <span v-if="sourceName(row)" class="pill">{{ sourceName(row) }}</span>
            </div>
            <button v-if="row.state === 'VISIBLE' && !currentClassDisabled" class="link danger" @click="removing = row; modalError = ''">撤回任务</button>
          </div>
        </article>
      </section>
    </div>

    <AdminSocial :key="session.classId" view="class" />
    <ClassAiConnectionSettings v-if="!currentClassDisabled" :key="session.user?.id + ':' + session.classId" :class-id="session.classId" />
    <p v-else class="panel muted">班级已禁用，恢复后可配置</p>
  </div>

  <Dialog v-if="editing" title="发布班级任务" @close="editing = undefined">
    <form @submit.prevent="publish">
      <label>任务名称<input v-model.trim="editing.title" maxlength="140" required /></label>
      <label>任务说明<textarea v-model.trim="editing.notes" maxlength="1000" rows="4"></textarea></label>
      <label>完成日期<input v-model="editing.due" type="date" min="2000-01-01" max="2100-12-31" required /></label>
      <label>关联班级材料<select v-model="editing.materialId"><option value="">不关联材料</option><option v-for="item in available" :key="item.id" :value="item.id">{{ item.title }}</option></select></label>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
      <button class="primary" :disabled="busy || !editing.title || !editing.due">确认发布任务</button>
    </form>
  </Dialog>

  <Dialog v-if="removing" title="撤回班级任务" @close="removing = undefined">
    <p>「{{ removing.title }}」将从学生可领取的班级任务中下线。</p>
    <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
    <button class="danger-button" :disabled="busy" @click="withdraw">确认撤回任务</button>
  </Dialog>

  <Dialog v-if="resetDialog" title="重置入班码" @close="!busy && (resetDialog = false)">
    <form @submit.prevent="confirmResetJoinCode">
    <p>确认重置「{{ room?.name }}」的入班码？旧入班码将立即失效，已在班级里的同学不受影响。</p>
    <label v-if="isSuper">新入班码（可选）<input v-model="joinCodeInput" maxlength="32" :disabled="busy" placeholder="填写自定义入班码；留空随机生成" /></label>
    <p class="muted">{{ isSuper ? '最多 32 个字符，字母自动转为大写；留空确认将生成随机入班码。' : '确认后将生成随机入班码。' }}</p>
    <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
    <div class="dialog-actions-row">
      <button type="button" class="link" :disabled="busy" @click="resetDialog = false">取消</button>
      <button class="danger-button" :disabled="busy">{{ busy ? '正在重置…' : '确认重置' }}</button>
    </div>
    </form>
  </Dialog>

  <Dialog v-if="newCodeResult" title="入班码已重置" @close="newCodeResult = ''">
    <p>新入班码：<strong>{{ newCodeResult }}</strong></p>
    <p class="muted">旧入班码已失效，请及时将新码告知需要入班的学生。</p>
    <div class="dialog-actions-row">
      <button type="button" class="secondary" @click="writeClipboard(newCodeResult)">复制新码</button>
      <button type="button" class="primary" @click="newCodeResult = ''">我知道了</button>
    </div>
  </Dialog>
</template>

<style scoped>
.classroom-stack { display: grid; gap: 16px; }
.classroom-layout { display: grid; grid-template-columns: minmax(260px, 2fr) minmax(0, 3fr); gap: 14px; align-items: stretch; }
.wrap-head { flex-wrap: wrap; gap: 8px; }
.wrap-head h2 { white-space: nowrap; }
.class-id-line { margin: 8px 0 12px; font-size: 12.5px; word-break: break-all; }
.readonly-name { display: grid; gap: 4px; padding: 10px 12px; border-radius: 10px; background: var(--bg-subtle); border: 1px solid var(--separator); }
.readonly-name strong { font-size: 15px; }
.code-box { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.code-box > div:first-child { display: grid; gap: 2px; }
.code-value { font-size: 18px; letter-spacing: .06em; color: var(--brand-deep); font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
.assignment-row { padding: 14px 0; border-top: 1px solid var(--line); overflow-wrap: anywhere; }
.assignment-row p { margin: 7px 0; }
@media (max-width: 820px) { .classroom-layout { grid-template-columns: minmax(0, 1fr); } }
</style>
