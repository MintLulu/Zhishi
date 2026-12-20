<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElButton, ElInput, ElTable, ElTableColumn, ElTag } from 'element-plus'
import { api, createRequestGeneration, message } from '../api/client'
import Dialog from './Dialog.vue'
import { runDeleteBatches } from './delete-batches.mjs'
import { buildDeleteResultsCsv, type DeleteResultExport } from './delete-results-csv.mjs'

type GlobalMaterial = {
  id: string; classId: string; className: string; classCode: string
  title: string; courseName: string; courseNo: string; version: number
}
type DeleteResult = { id: string; success: boolean; message: string }

const rows = ref<GlobalMaterial[]>([])
const allRows = ref<GlobalMaterial[]>([])
const selected = ref<GlobalMaterial[]>([])
const classId = ref('')
const courseNo = ref('')
const name = ref('')
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const confirmation = ref(false)
const reason = ref('')
const results = ref<DeleteResultExport[]>([])
const loadGeneration = createRequestGeneration()
const classes = computed(() => [...new Map(allRows.value.map(row => [row.classId, { id: row.classId, name: row.className, code: row.classCode }])).values()]
  .sort((a, b) => a.name.localeCompare(b.name, 'zh-CN')))

function queryString() {
  const query = new URLSearchParams()
  if (classId.value) query.set('classId', classId.value)
  if (courseNo.value.trim()) query.set('courseNo', courseNo.value.trim())
  if (name.value.trim()) query.set('name', name.value.trim())
  return query.size ? '?' + query.toString() : ''
}

async function loadRows(discoverClasses = false) {
  const generation = loadGeneration.next()
  loading.value = true
  error.value = ''
  try {
    const data = await api<GlobalMaterial[]>('/admin/global/materials' + queryString())
    if (!loadGeneration.isCurrent(generation)) return
    rows.value = data
    selected.value = []
    if (discoverClasses) allRows.value = data
  } catch (cause) {
    if (loadGeneration.isCurrent(generation)) error.value = message(cause)
  } finally {
    if (loadGeneration.isCurrent(generation)) loading.value = false
  }
}

function clearFilters() {
  classId.value = ''
  courseNo.value = ''
  name.value = ''
  void loadRows()
}

function confirmDeletion() {
  reason.value = ''
  error.value = ''
  confirmation.value = true
}

async function deleteSelected() {
  if (!selected.value.length || !reason.value.trim()) return
  busy.value = true
  error.value = ''
  try {
    const targets = [...selected.value]
    const responseItems = await runDeleteBatches(targets, ids =>
      api<{ items: DeleteResult[] }>('/admin/global/materials/batch-delete', 'POST', {
        ids,
        reason: reason.value.trim(),
      }), message)
    results.value = responseItems.map(item => {
      const material = targets.find(row => row.id === item.id)
      return { ...item, title: material?.title || item.id, className: material?.className || '', classCode: material?.classCode || '' }
    })
    confirmation.value = false
    await loadRows()
  } catch (cause) {
    error.value = message(cause)
  } finally {
    busy.value = false
  }
}

function downloadResults() {
  const url = URL.createObjectURL(new Blob([buildDeleteResultsCsv(results.value)], { type: 'text/csv;charset=utf-8' }))
  const link = document.createElement('a')
  link.href = url
  link.download = '材料批量删除结果.csv'
  link.click()
  URL.revokeObjectURL(url)
}

onMounted(() => void loadRows(true))
</script>

<template>
  <section class="panel table-panel global-materials">
    <div class="section-head">
      <div><h2>全局材料管理</h2><p class="muted">按全系统范围检索与批量清理各班级的开放材料。</p></div>
      <ElButton type="danger" :disabled="!selected.length" @click="confirmDeletion">批量删除（{{ selected.length }}）</ElButton>
    </div>

    <form class="filters" @submit.prevent="loadRows()">
      <label>班级<select v-model="classId" aria-label="按班级筛选"><option value="">全部班级</option><option v-for="item in classes" :key="item.id" :value="item.id">{{ item.name }}（{{ item.code }}）</option></select></label>
      <label>课程号<ElInput v-model="courseNo" placeholder="输入课程号" clearable /></label>
      <label>材料名称<ElInput v-model="name" placeholder="搜索材料名称" clearable /></label>
      <div class="filter-actions"><ElButton native-type="submit" type="primary">筛选</ElButton><ElButton native-type="button" @click="clearFilters">清空</ElButton></div>
    </form>

    <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="loadRows()">重试</button></p>
    <ElTable v-loading="loading" :data="rows" row-key="id" empty-text="暂无符合条件的班级材料" stripe @selection-change="selected = $event">
      <ElTableColumn type="selection" width="48" />
      <ElTableColumn prop="className" label="班级名称" min-width="145" />
      <ElTableColumn prop="classCode" label="班级编号" min-width="130" />
      <ElTableColumn prop="courseName" label="课程名称" min-width="145" />
      <ElTableColumn prop="courseNo" label="课程号" min-width="120" />
      <ElTableColumn prop="title" label="材料标题" min-width="190" show-overflow-tooltip />
      <ElTableColumn label="当前版本" min-width="100"><template #default="{ row }">V{{ row.version }}</template></ElTableColumn>
    </ElTable>

    <section v-if="results.length" class="delete-results" aria-live="polite">
      <div class="section-head"><h3>删除结果</h3><span class="muted">{{ results.filter(item => item.success).length }}/{{ results.length }} 项成功</span><ElButton @click="downloadResults">下载结果 CSV</ElButton></div>
      <ul>
        <li v-for="result in results" :key="result.id">
          <ElTag :type="result.success ? 'success' : 'danger'">{{ result.success ? '成功' : '失败' }}</ElTag>
          <span>{{ result.title }}</span>
          <span class="muted">{{ result.message }}</span>
        </li>
      </ul>
    </section>
  </section>

  <Dialog v-if="confirmation" title="确认批量删除材料" @close="!busy && (confirmation = false)">
    <p>将删除以下 {{ selected.length }} 份班级材料：</p>
    <ul class="confirmation-list">
      <li v-for="row in selected" :key="row.id"><strong>{{ row.title }}</strong><span>{{ row.className }}（{{ row.classCode }}） · {{ row.courseName }}（{{ row.courseNo }}） · V{{ row.version }}</span></li>
    </ul>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <form @submit.prevent="deleteSelected">
      <label>删除原因<textarea v-model.trim="reason" required maxlength="500" rows="3" placeholder="填写本次批量删除的原因"></textarea></label>
      <div class="filter-actions"><button class="secondary" type="button" :disabled="busy" @click="confirmation = false">取消</button><button class="danger-button" type="submit" :disabled="busy || !reason.trim()">{{ busy ? '正在删除…' : '确认删除所选材料' }}</button></div>
    </form>
  </Dialog>
</template>

<style scoped>
.global-materials > .section-head { align-items: flex-start; margin-bottom: 18px }
.global-materials > .section-head p { margin-top: 4px }
.filters { display: grid; grid-template-columns: minmax(160px,1.1fr) minmax(150px,.8fr) minmax(180px,1fr) auto; align-items: end; gap: 12px; margin-bottom: 16px }
.filters label { margin: 0; gap: 6px }
.filter-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin: 12px 0 }
.filters .filter-actions { margin: 0; white-space: nowrap }
.delete-results { margin-top: 22px; border-top: 1px solid var(--line); padding-top: 16px }
.delete-results ul,.confirmation-list { display: grid; gap: 8px; list-style: none; margin: 12px 0 0; padding: 0 }
.delete-results li { display: grid; grid-template-columns: auto minmax(90px,1fr) minmax(120px,1.5fr); align-items: center; gap: 10px; padding: 9px; border-radius: 9px; background: var(--bg-subtle); font-size: 13px }
.confirmation-list { max-height: 38vh; overflow-y: auto; margin-bottom: 16px }
.confirmation-list li { display: grid; gap: 3px; padding: 10px 12px; border: 1px solid var(--line); border-radius: 9px; font-size: 13px }
.confirmation-list span { color: var(--muted); overflow-wrap: anywhere }
@media (max-width: 820px) { .filters { grid-template-columns: repeat(2,minmax(0,1fr)) } }
@media (max-width: 480px) { .filters { grid-template-columns: 1fr } .global-materials > .section-head { flex-direction: column } .delete-results li { grid-template-columns: auto 1fr } .delete-results li .muted { grid-column: 2 } }
</style>
