<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { api, message, session, type Page } from '../api/client'
import Dialog from './Dialog.vue'

const props = defineProps<{ classId: string; className: string; disabled?: boolean }>()
const emit = defineEmits<{ close: []; changed: [string] }>()
type Candidate = { id: string; account: string; displayName: string; role: 'TEACHER' | 'STUDENT'; isMember?: boolean }
const isSuper = computed(() => session.user?.role === 'ADMIN')
const action = ref<'ADD' | 'REMOVE'>(props.disabled ? 'REMOVE' : 'ADD')
const roleFilter = ref<'ALL' | 'TEACHER' | 'STUDENT'>('ALL')
const search = ref('')
const candidates = ref<Candidate[]>([])
const selectedIds = ref<string[]>([])
const loading = ref(false)
const busy = ref(false)
const error = ref('')
let request = 0
const shownCandidates = computed(() => candidates.value.filter(row =>
  (isSuper.value || row.role === 'STUDENT') &&
  (roleFilter.value === 'ALL' || row.role === roleFilter.value) &&
  (action.value === 'REMOVE' || !row.isMember) &&
  (!search.value.trim() || row.displayName.toLowerCase().includes(search.value.trim().toLowerCase()) || row.account.toLowerCase().includes(search.value.trim().toLowerCase())),
))
watch([action, roleFilter, search], () => { selectedIds.value = [] }, { flush: 'sync' })
watch(action, () => { void loadCandidates() })

async function loadCandidates() {
  const version = ++request
  candidates.value = []
  selectedIds.value = []
  error.value = ''
  if (props.disabled) { loading.value = false; error.value = '恢复班级后可调整成员'; return }
  loading.value = true
  const params = new URLSearchParams()
  if (search.value.trim()) params.set('q', search.value.trim())
  if (action.value === 'REMOVE' && !isSuper.value) params.set('role', 'STUDENT')
  const suffix = params.size ? '?' + params : ''
  const path = action.value === 'ADD' ? '/member-candidates' : '/members'
  try {
    const result = await api<Candidate[] | Page<Candidate>>('/admin/classes/' + props.classId + path + suffix)
    if (version === request) candidates.value = Array.isArray(result) ? result : result.items
  } catch (cause) {
    if (version === request) error.value = message(cause)
  } finally {
    if (version === request) loading.value = false
  }
}
async function submit() {
  if (props.disabled) { error.value = '恢复班级后可调整成员'; return }
  if (busy.value || loading.value) return
  const visible = new Set(shownCandidates.value.map(row => row.id))
  const userIds = selectedIds.value.filter(id => visible.has(id))
  if (!userIds.length) return
  busy.value = true
  error.value = ''
  try {
    const result = await api<{ affected: number; items?: Array<{ success: boolean; message: string }> }>('/admin/classes/' + props.classId + '/members/batch', 'POST', { action: action.value, userIds })
    const failures = result.items?.filter(item => !item.success) || []
    if (failures.length) {
      error.value = failures.map(item => item.message).join('；')
      return
    }
    emit('changed', `已${action.value === 'ADD' ? '添加' : '移出'} ${result.affected} 位成员`)
    emit('close')
  } catch (cause) {
    error.value = message(cause)
  } finally {
    busy.value = false
  }
}
onMounted(() => void loadCandidates())
</script>

<template>
  <Dialog :title="'调整成员 · ' + className" @close="!busy && emit('close')">
    <div class="filters">
      <select v-model="action" aria-label="操作方向" :disabled="disabled || busy">
        <option value="ADD" :disabled="disabled">加入本班</option>
        <option value="REMOVE">移出本班</option>
      </select>
      <select v-if="isSuper" v-model="roleFilter" aria-label="筛选角色" :disabled="disabled || busy">
        <option value="ALL">全部师生</option><option value="TEACHER">仅教师</option><option value="STUDENT">仅学生</option>
      </select>
    </div>
    <form class="member-search-form" @submit.prevent="loadCandidates">
      <label>搜索昵称或账号<input v-model="search" placeholder="输入名字或账号后搜索" :disabled="disabled || busy" /></label>
      <button type="submit" class="secondary search-submit" :disabled="disabled || busy || loading">搜索</button>
    </form>
    <p class="muted">{{ isSuper ? '可调整本班教师与学生。' : '仅可调整学生（可从全校未入班学生中选择加入本班；教师任教关系由超级管理员维护）。' }}{{ action === 'ADD' ? '已有成员已排除；最多显示 100 位候选，可搜索缩小范围。' : '仅列出本班已有成员。' }}</p>
    <p v-if="disabled" class="muted">恢复班级后可调整成员。</p>
    <p v-if="loading" class="empty" role="status">正在加载成员…</p>
    <p v-else-if="!shownCandidates.length" class="empty">暂无符合条件的成员</p>
    <div v-else class="assign-list">
      <label v-for="row in shownCandidates" :key="row.id" class="assign-row">
        <input v-model="selectedIds" type="checkbox" :value="row.id" :disabled="disabled || busy" />
        <span class="candidate-name">{{ row.displayName }}（{{ row.account }}）</span>
        <span class="candidate-role">{{ row.role === 'TEACHER' ? '教师' : '学生' }}</span>
      </label>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }} <button type="button" class="link" :disabled="disabled || busy" @click="loadCandidates">重新加载</button></p>
    <div class="dialog-actions-row">
      <button type="button" class="link" :disabled="busy" @click="emit('close')">取消</button>
      <button type="button" class="primary" :disabled="disabled || busy || loading || !selectedIds.length" @click="submit">{{ busy ? '正在保存…' : '确认' + (action === 'ADD' ? '添加' : '移出') }}（{{ selectedIds.length }} 人）</button>
    </div>
  </Dialog>
</template>

<style scoped>
.member-search-form { display: flex; align-items: end; gap: 10px; margin: 0 0 12px; }
.member-search-form label { flex: 1; min-width: 0; margin: 0; }
.search-submit { height: 42px; flex: none; }
.candidate-name { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.candidate-role { flex: none; white-space: nowrap; font-size: 11.5px; padding: 2px 7px; border-radius: 999px; background: var(--bg-page); color: var(--text-secondary); font-weight: 600; }
</style>
