<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, dateLabel, message, session, type Page } from '../api/client'
import type { Material } from '../types'

type Member = { id: string; account: string; displayName: string; role: string; status: string; joinedAt: string }
type Progress = { knowledgePointId: string; pointText: string; mastered: number; missed: number; unsure: number; assessed: number }
type MaterialVersion = { versionId: string; version: number; title: string }
const roleNames: Record<string, string> = { STUDENT: '学生', TEACHER: '教师', ADMIN: '管理员' }

const props = defineProps<{ view: 'members' | 'progress' }>()
const path = '/admin/classes/' + session.classId
const loading = ref(false)
const error = ref('')
const materials = ref<Material[]>([])
const members = ref<Member[]>([])
const progress = ref<Progress[]>([])
const versions = ref<MaterialVersion[]>([])
const materialId = ref('')
const versionId = ref('')
let requestVersion = 0

async function run(work: (request: number) => Promise<void>) {
  const request = ++requestVersion
  loading.value = true
  error.value = ''
  try { await work(request) }
  catch (cause) { if (request === requestVersion) error.value = message(cause) }
  finally { if (request === requestVersion) loading.value = false }
}

function selectVersion() {
  progress.value = []
  if (!versionId.value) {
    requestVersion++
    loading.value = false
    return
  }
  void run(async request => {
    const result = await api<{items: Progress[]}>(path + '/knowledge-point-progress?versionId=' + encodeURIComponent(versionId.value))
    if (request === requestVersion) progress.value = result.items
  })
}

function selectMaterial() {
  versions.value = []
  versionId.value = ''
  progress.value = []
  if (!materialId.value) {
    requestVersion++
    loading.value = false
    return
  }
  void run(async request => {
    const result = await api<MaterialVersion[]>('/materials/' + materialId.value + '/versions')
    if (request !== requestVersion) return
    versions.value = result
    versionId.value = result[0]?.versionId || ''
    selectVersion()
  })
}

function load() {
  void run(async request => {
    if (props.view === 'members') {
      const result = await api<Member[] | Page<Member>>(path + '/members')
      if (request === requestVersion) members.value = Array.isArray(result) ? result : result.items
    } else {
      const result = await api<Material[] | Page<Material>>(path + '/materials')
      if (request !== requestVersion) return
      materials.value = Array.isArray(result) ? result : result.items
      materialId.value = materials.value[0]?.id || ''
      selectMaterial()
    }
  })
}
onMounted(load)
</script>

<template>
  <section class="panel table-panel class-records">
    <div v-if="view==='progress'" class="actions">
      <label>班级材料<select aria-label="班级材料" v-model="materialId" @change="selectMaterial"><option value="">请选择材料</option><option v-for="item in materials" :key="item.id" :value="item.id">{{ item.title }}</option></select></label>
      <label>材料版本<select aria-label="材料版本" v-model="versionId" :disabled="!versions.length" @change="selectVersion"><option value="">请选择版本</option><option v-for="item in versions" :key="item.versionId" :value="item.versionId">V{{ item.version }} · {{ item.title }}</option></select></label>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
    <p v-else-if="loading" role="status" class="empty">正在加载…</p>
    <template v-else-if="view==='members'">
      <p v-if="!members.length" class="empty">暂无班级成员</p>
      <table v-else>
        <thead><tr><th scope="col">账号</th><th scope="col">昵称</th><th scope="col">角色</th><th scope="col">状态</th><th scope="col">加入时间</th></tr></thead>
        <tbody><tr v-for="member in members" :key="member.id"><td>{{ member.account }}</td><td>{{ member.displayName }}</td><td>{{ roleNames[member.role] || member.role }}</td><td>{{ member.status==='ACTIVE' ? '已启用' : '已停用' }}</td><td>{{ dateLabel(member.joinedAt) }}</td></tr></tbody>
      </table>
    </template>
    <template v-else>
      <p v-if="!progress.length" class="empty">{{ versionId ? '该版本暂无知识点自评数据' : '请选择要查看的材料版本' }}</p>
      <table v-else>
        <thead><tr><th scope="col">知识点</th><th scope="col">已掌握</th><th scope="col">遗漏</th><th scope="col">存疑</th><th scope="col">已评人数</th></tr></thead>
        <tbody><tr v-for="point in progress" :key="point.knowledgePointId"><th scope="row">{{ point.pointText }}</th><td>{{ point.mastered }}</td><td>{{ point.missed }}</td><td>{{ point.unsure }}</td><td>{{ point.assessed }}</td></tr></tbody>
      </table>
    </template>
  </section>
</template>

<style scoped>
.class-records { overflow-x:auto; }
.actions label { flex:1; min-width:min(100%, 13rem); }
table { width:100%; border-collapse:collapse; text-align:left; }
th,td { padding:.65rem; border-bottom:1px solid var(--line); overflow-wrap:anywhere; }
thead th { white-space:nowrap; }
</style>
