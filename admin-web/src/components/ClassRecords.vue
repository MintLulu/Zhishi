<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { api, dateLabel, message, session, type Page } from '../api/client'
import Dialog from './Dialog.vue'
import type { Material } from '../types'

type Member = { id: string; account: string; displayName: string; role: string; status: string; joinedAt: string }
type Progress = { knowledgePointId: string; pointText: string; studentCount: number; mastered: number; missed: number; unsure: number; assessed: number; unassessed: number; lastAssessedAt?: string }
type MaterialVersion = { versionId: string; version: number; title: string }
type MatrixPoint = { knowledgePointId: string; pointText: string; positionNo: number }
type MatrixStudent = {
  studentId: string
  account: string
  displayName: string
  mastered: number
  unsure: number
  missed: number
  assessed: number
  unassessed: number
  ratings: Record<string, 'MASTERED' | 'UNSURE' | 'MISSED' | undefined>
  assessmentTimes: Record<string, string | null | undefined>
}
const roleNames: Record<string, string> = { STUDENT: '学生', TEACHER: '教师', ADMIN: '管理员' }
const ratingLabels: Record<string, string> = { MASTERED: '已掌握', UNSURE: '存疑', MISSED: '遗漏' }

const props = defineProps<{ view: 'members' | 'progress' }>()
const path = '/admin/classes/' + session.classId
const loading = ref(false)
const error = ref('')
const materials = ref<Material[]>([])
const members = ref<Member[]>([])
const progress = ref<Progress[]>([])
const versions = ref<MaterialVersion[]>([])
const courseFilter = ref('')
const materialId = ref('')
const versionId = ref('')

const detailOpen = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const detailPoints = ref<MatrixPoint[]>([])
const detailStudents = ref<MatrixStudent[]>([])

const courses = computed(() =>
  [...new Set(materials.value.map(item => item.course || '未分类'))].sort((a, b) => a.localeCompare(b, 'zh-CN')),
)
const filteredMaterials = computed(() =>
  materials.value.filter(item => !courseFilter.value || (item.course || '未分类') === courseFilter.value),
)

const weakLeaders = computed(() =>
  progress.value
    .filter(point => point.assessed > 0 && point.missed + point.unsure > 0)
    .slice()
    .sort(
      (a, b) =>
        (b.missed + b.unsure) / b.assessed - (a.missed + a.unsure) / a.assessed ||
        b.missed + b.unsure - (a.missed + a.unsure) ||
        a.knowledgePointId.localeCompare(b.knowledgePointId),
    )
    .slice(0, 3),
)
const weakRate = (point: Progress) => Math.round(((point.missed + point.unsure) / Math.max(1, point.studentCount)) * 100)
const masteryRate = (point: Progress) => (point.studentCount ? Math.round((point.mastered / point.studentCount) * 100) : 0)
const cockpitStats = computed(() => {
  const totalAssessed = progress.value.reduce((s, p) => s + p.assessed, 0)
  const totalMastered = progress.value.reduce((s, p) => s + p.mastered, 0)
  const totalStudents = progress.value[0]?.studentCount || 0
  const weakPointsCount = progress.value.filter(p => p.missed + p.unsure > 0).length
  const avgMastery = totalStudents && progress.value.length ? Math.round((totalMastered / (totalStudents * progress.value.length)) * 100) : 0
  return { totalAssessed, totalMastered, totalStudents, weakPointsCount, avgMastery }
})

async function openDetails() {
  if (!versionId.value) return
  detailOpen.value = true
  detailLoading.value = true
  detailError.value = ''
  try {
    const res = await api<{ points: MatrixPoint[]; students: MatrixStudent[] }>(
      path + '/knowledge-point-progress/details?versionId=' + encodeURIComponent(versionId.value),
    )
    detailPoints.value = res.points
    detailStudents.value = res.students
  } catch (cause) {
    detailError.value = message(cause)
  } finally {
    detailLoading.value = false
  }
}

let requestVersion = 0

async function run(work: (request: number) => Promise<void>) {
  const request = ++requestVersion
  loading.value = true
  error.value = ''
  try {
    await work(request)
  } catch (cause) {
    if (request === requestVersion) error.value = message(cause)
  } finally {
    if (request === requestVersion) loading.value = false
  }
}

function selectVersion() {
  progress.value = []
  if (!versionId.value) {
    requestVersion++
    loading.value = false
    return
  }
  void run(async request => {
    const result = await api<{ items: Progress[] }>(path + '/knowledge-point-progress?versionId=' + encodeURIComponent(versionId.value))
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

function selectCourse() {
  const next = filteredMaterials.value[0]?.id || ''
  materialId.value = next
  selectMaterial()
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
      materialId.value = filteredMaterials.value[0]?.id || ''
      selectMaterial()
    }
  })
}
onMounted(load)
</script>

<template>
  <section class="panel table-panel class-records">
    <div v-if="view === 'progress'" class="actions progress-filters">
      <label>
        所属课程
        <select aria-label="所属课程" v-model="courseFilter" @change="selectCourse">
          <option value="">全部课程</option>
          <option v-for="c in courses" :key="c" :value="c">{{ c }}</option>
        </select>
      </label>
      <label>
        班级材料
        <select aria-label="班级材料" v-model="materialId" @change="selectMaterial">
          <option value="">请选择材料</option>
          <option v-for="item in filteredMaterials" :key="item.id" :value="item.id">{{ item.title }}</option>
        </select>
      </label>
      <label>
        材料版本
        <select aria-label="材料版本" v-model="versionId" :disabled="!versions.length" @change="selectVersion">
          <option value="">请选择版本</option>
          <option v-for="item in versions" :key="item.versionId" :value="item.versionId">V{{ item.version }} · {{ item.title }}</option>
        </select>
      </label>
      <button v-if="versionId" type="button" class="secondary detail-btn" @click="openDetails">查看学生掌握明细</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
    <p v-else-if="loading" role="status" class="empty">正在加载…</p>
    <template v-else-if="view === 'members'">
      <p v-if="!members.length" class="empty">暂无班级成员</p>
      <table v-else>
        <thead><tr><th scope="col">账号</th><th scope="col">昵称</th><th scope="col">角色</th><th scope="col">状态</th><th scope="col">加入时间</th></tr></thead>
        <tbody><tr v-for="member in members" :key="member.id"><td>{{ member.account }}</td><td>{{ member.displayName }}</td><td>{{ roleNames[member.role] || member.role }}</td><td>{{ member.status === 'ACTIVE' ? '已启用' : '已停用' }}</td><td>{{ dateLabel(member.joinedAt) }}</td></tr></tbody>
      </table>
    </template>
    <template v-else>
      <section v-if="progress.length" class="cockpit-kpis" aria-label="班级掌握概览">
        <div class="kpi-tile">
          <small>全班平均掌握率</small>
          <strong>{{ cockpitStats.avgMastery }}%</strong>
          <div class="kpi-bar" aria-hidden="true"><i :style="{ width: cockpitStats.avgMastery + '%' }"></i></div>
        </div>
        <div class="kpi-tile">
          <small>薄弱风险知识点</small>
          <strong>{{ cockpitStats.weakPointsCount }} / {{ progress.length }}</strong>
          <span class="muted">存在遗漏或存疑项</span>
        </div>
        <div class="kpi-tile">
          <small>累计自评人次</small>
          <strong>{{ cockpitStats.totalAssessed }}</strong>
          <span class="muted">仅聚合统计，保护学生隐私</span>
        </div>
      </section>
      <section v-if="weakLeaders.length" class="panel weak-leaders-box" aria-label="全班高频卡壳 Top 3">
        <div class="section-head"><h2>全班高频卡壳 Top 3</h2><span class="muted">只读分析</span></div>
        <div v-for="point in weakLeaders" :key="point.knowledgePointId" class="progress-row">
          <span>{{ point.pointText }}</span><strong>{{ weakRate(point) }}%</strong>
          <small class="muted">薄弱 {{ point.missed + point.unsure }} 人 / 全班 {{ point.studentCount }} 人</small>
        </div>
      </section>
      <section v-if="progress.length" class="cockpit-bars" aria-label="知识点掌握度堆叠分布">
        <div class="section-head">
          <h3>掌握度分布热力条</h3>
          <div class="bar-legend">
            <span><i class="dot-mastered"></i> 已掌握</span>
            <span><i class="dot-unsure"></i> 存疑</span>
            <span><i class="dot-missed"></i> 遗漏</span>
          </div>
        </div>
        <div v-for="point in progress" :key="'bar-' + point.knowledgePointId" class="stacked-item">
          <div class="stacked-head">
            <span class="stacked-name">{{ point.pointText }}</span>
            <small class="muted">{{ point.studentCount ? masteryRate(point) + '% 掌握 · 未评 ' + point.unassessed + ' 人' : '暂无学生' }}</small>
          </div>
          <div class="stacked-track" aria-hidden="true">
            <i class="seg-m" :style="{ width: (point.studentCount ? (point.mastered / point.studentCount) * 100 : 0) + '%' }"></i>
            <i class="seg-u" :style="{ width: (point.assessed ? (point.unsure / point.assessed) * 100 : 0) + '%' }"></i>
            <i class="seg-x" :style="{ width: (point.assessed ? (point.missed / point.assessed) * 100 : 0) + '%' }"></i>
          </div>
        </div>
      </section>
      <p v-if="!progress.length" class="empty">{{ versionId ? '该版本暂无知识点自评数据' : '请选择要查看的材料版本' }}</p>
      <table v-else>
        <thead><tr><th scope="col">知识点</th><th scope="col">已掌握</th><th scope="col">遗漏</th><th scope="col">存疑</th><th scope="col">未评估</th><th scope="col">全班人数</th></tr></thead>
        <tbody><tr v-for="point in progress" :key="point.knowledgePointId"><th scope="row">{{ point.pointText }}</th><td>{{ point.mastered }}</td><td>{{ point.missed }}</td><td>{{ point.unsure }}</td><td>{{ point.unassessed }}</td><td>{{ point.studentCount }}</td></tr></tbody>
      </table>
    </template>
  </section>

  <Dialog v-if="detailOpen" title="学生知识点掌握明细" wide @close="detailOpen = false">
    <p class="muted" style="margin-bottom: 10px">仅展示各学生最近一次已完成复述的自评等级，不展示学生私有复述正文与草稿。</p>
    <p v-if="detailError" class="error" role="alert">{{ detailError }}</p>
    <p v-else-if="detailLoading" class="empty" role="status">正在加载学生掌握明细…</p>
    <p v-else-if="!detailStudents.length" class="empty">本班暂无有效学生成员。</p>
    <div v-else class="matrix-wrap">
      <table class="matrix-table">
        <thead>
          <tr>
            <th scope="col">学生</th>
            <th scope="col">已掌握 / 存疑 / 遗漏</th>
            <th v-for="pt in detailPoints" :key="pt.knowledgePointId" scope="col" :title="pt.pointText">P{{ pt.positionNo }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="stu in detailStudents" :key="stu.studentId">
            <th scope="row">{{ stu.displayName }}<small class="muted">（{{ stu.account }}）</small></th>
            <td>{{ stu.mastered }} / {{ stu.unsure }} / {{ stu.missed }}</td>
            <td v-for="pt in detailPoints" :key="pt.knowledgePointId">
              <span class="rating-chip" :class="(stu.ratings[pt.knowledgePointId] || 'NONE').toLowerCase()" :title="stu.assessmentTimes[pt.knowledgePointId] ? dateLabel(stu.assessmentTimes[pt.knowledgePointId]!) : '暂无评估时间'">
                {{ stu.ratings[pt.knowledgePointId] ? ratingLabels[stu.ratings[pt.knowledgePointId]!] : '未评' }}
              </span><small v-if="stu.assessmentTimes[pt.knowledgePointId]" class="muted matrix-time">{{ dateLabel(stu.assessmentTimes[pt.knowledgePointId]!) }}</small>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <div class="dialog-actions-row">
      <button type="button" class="primary" @click="detailOpen = false">关闭</button>
    </div>
  </Dialog>
</template>

<style scoped>
.class-records {
  overflow-x: auto;
  -webkit-overflow-scrolling: touch;
  overscroll-behavior-inline: contain;
}
.class-records > table { min-width: 610px; }
.progress-filters { align-items: end; flex-wrap: wrap; }
.actions label { flex: 1; min-width: min(100%, 11rem); margin: 0; }
.detail-btn { height: 42px; align-self: end; }
.cockpit-kpis { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; margin: 14px 0; }
.kpi-tile { padding: 14px 16px; border: 1px solid var(--separator); border-radius: var(--radius-card); background: var(--bg-card); box-shadow: var(--shadow-card); display: grid; gap: 6px; }
.kpi-tile small { color: var(--text-secondary); font-weight: 600; }
.kpi-tile strong { font-size: 26px; font-variant-numeric: tabular-nums; color: var(--brand-deep); }
.kpi-bar { height: 6px; border-radius: 999px; background: var(--ring-track); overflow: hidden; }
.kpi-bar i { display: block; height: 100%; border-radius: inherit; background: var(--ring-fill); }
.weak-leaders-box { margin: 12px 0; }
.cockpit-bars { margin: 12px 0 18px; padding: 14px 16px; border: 1px solid var(--separator); border-radius: var(--radius-card); background: var(--bg-card); box-shadow: var(--shadow-card); display: grid; gap: 10px; }
.cockpit-bars h3 { margin: 0; font-size: 15px; }
.bar-legend { display: flex; flex-wrap: wrap; gap: 10px; font-size: 12px; color: var(--text-secondary); }
.bar-legend span { display: inline-flex; align-items: center; gap: 5px; }
.bar-legend i { display: inline-block; width: 9px; height: 9px; border-radius: 50%; }
.dot-mastered, .seg-m { background: var(--success); }
.dot-unsure, .seg-u { background: var(--warning); }
.dot-missed, .seg-x { background: var(--danger); }
.stacked-item { display: grid; gap: 5px; }
.stacked-head { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 6px; font-size: 13px; }
.stacked-name { font-weight: 600; overflow-wrap: anywhere; }
.stacked-track { display: flex; height: 9px; border-radius: 999px; background: var(--ring-track); overflow: hidden; }
.stacked-track i { display: block; height: 100%; transition: width .25s ease; }
table { width: 100%; border-collapse: collapse; text-align: left; }
th, td { padding: .65rem; border-bottom: 1px solid var(--separator); overflow-wrap: anywhere; }
thead th { white-space: nowrap; color: var(--text-secondary); background: var(--bg-subtle); }
.matrix-wrap {
  overflow: auto;
  max-height: 55vh;
  margin-bottom: 12px;
  -webkit-overflow-scrolling: touch;
  overscroll-behavior: contain;
}
.matrix-table { min-width: 720px; }
.matrix-table th, .matrix-table td { white-space: nowrap; font-size: 13px; }
.matrix-table th:first-child, .matrix-table td:first-child {
  position: sticky;
  left: 0;
  z-index: 1;
  background: var(--bg-card);
}
.rating-chip { display: inline-block; padding: 2px 8px; border-radius: 999px; font-size: 12px; font-weight: 600; }
.rating-chip.mastered { background: var(--success-bg); color: var(--success-text); }
.rating-chip.unsure { background: var(--warning-bg); color: var(--warning-text); }
.rating-chip.missed { background: var(--danger-bg); color: var(--danger-text); }
.rating-chip.none { background: var(--bg-page); color: var(--text-secondary); }
@media (max-width: 700px) {
  .cockpit-kpis { grid-template-columns: 1fr; }
  .class-records table { font-size: 12px; }
  .class-records th, .class-records td { padding: .58rem .52rem; }
  .matrix-table th, .matrix-table td { font-size: 12px; }
}
</style>
