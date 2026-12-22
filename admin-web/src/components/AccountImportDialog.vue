<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElButton, ElTable, ElTableColumn, ElTag } from 'element-plus'
import { Download, FileSpreadsheet, Upload } from 'lucide-vue-next'
import { api, message } from '../api/client'
import Dialog from './Dialog.vue'
import { buildAccountTemplateXlsx, parseAccountSpreadsheet, validateImportRows, type ImportRow } from './excel-accounts.mjs'

const props = defineProps<{ kind: 'TEACHER' | 'STUDENT' }>()
const emit = defineEmits<{ close: []; imported: [] }>()

type ServerRowResult = {
  rowNo: number
  account: string
  displayName: string
  classCodes: string[]
  success: boolean
  message: string
  setupToken?: string
}
type ImportResponse = {
  total: number
  succeeded: number
  failed: number
  items: ServerRowResult[]
}

const roleTitle = computed(() => (props.kind === 'TEACHER' ? '教师' : '学生'))
const endpoint = computed(() => (props.kind === 'TEACHER' ? '/admin/admins/import' : '/admin/global/students/import'))

const rows = ref<ImportRow[]>([])
const result = ref<ImportResponse | null>(null)
const parseError = ref('')
const submitError = ref('')
const busy = ref(false)
const fileName = ref('')

const validCount = computed(() => rows.value.filter(r => !r.localError).length)
const invalidCount = computed(() => rows.value.length - validCount.value)

function revalidate() {
  rows.value = validateImportRows(rows.value)
}

async function downloadTemplate() {
  try {
    const { zipSync } = await import('fflate')
    const bytes = buildAccountTemplateXlsx(props.kind, zipSync)
    const copy = new Uint8Array(bytes.byteLength)
    copy.set(bytes)
    const blob = new Blob([copy], { type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = props.kind === 'TEACHER' ? '教师批量导入模板.xlsx' : '学生批量导入模板.xlsx'
    document.body.appendChild(a)
    a.click()
    a.remove()
    URL.revokeObjectURL(url)
  } catch (cause) {
    parseError.value = message(cause)
  }
}

async function onFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  parseError.value = ''
  submitError.value = ''
  result.value = null
  fileName.value = file.name
  try {
    const bytes = new Uint8Array(await file.arrayBuffer())
    const { unzipSync } = await import('fflate')
    const parsed = parseAccountSpreadsheet(file.name, bytes, unzipSync)
    rows.value = parsed.rows
  } catch (cause) {
    rows.value = []
    parseError.value = message(cause)
  }
}

function removeRow(index: number) {
  rows.value.splice(index, 1)
  revalidate()
}

async function submitImport() {
  revalidate()
  if (!rows.value.length || invalidCount.value) {
    submitError.value = invalidCount.value ? `请先修正 ${invalidCount.value} 行格式错误` : ''
    return
  }
  busy.value = true
  submitError.value = ''
  try {
    const payload = {
      rows: rows.value.map(r => ({
        rowNo: r.rowNo,
        account: r.account,
        displayName: r.displayName,
        classCodes: r.classCodes,
      })),
    }
    const res = await api<ImportResponse>(endpoint.value, 'POST', payload)
    result.value = res
    if (res.succeeded > 0) emit('imported')
  } catch (cause) {
    submitError.value = message(cause)
  } finally {
    busy.value = false
  }
}

function retryFailedRows() {
  if (!result.value) return
  const failed = result.value.items
    .filter(item => !item.success)
    .map(item => ({
      rowNo: item.rowNo,
      account: item.account,
      displayName: item.displayName,
      classCodes: item.classCodes || [],
      classCodesText: (item.classCodes || []).join(', '),
    }))
  rows.value = validateImportRows(failed)
  result.value = null
  submitError.value = ''
}
</script>

<template>
  <Dialog :title="roleTitle + '账号 Excel 批量导入'" wide @close="emit('close')">
    <div class="import-body">
      <p class="muted import-hint">
        角色固定为<strong>{{ roleTitle }}</strong><template v-if="props.kind === 'TEACHER'">（不支持导入超级管理员）</template>；成功行会各自签发初始登录口令，请通知对方用「账号 + 初始登录口令」正常登录，登录后会强制设置新密码。
        必填列：<code>用户名</code>、<code>昵称</code>；可选列：<code>入班码</code>（兼容“所属班级编号”，多个用逗号分隔）。
      </p>

      <div class="import-toolbar">
        <ElButton @click="downloadTemplate"><Download :size="15" /> 下载 {{ roleTitle }}模板 (.xlsx)</ElButton>
        <label class="file-pick-btn">
          <Upload :size="15" />
          <span>选择 .xlsx / .csv 文件</span>
          <input type="file" accept=".xlsx,.csv" :disabled="busy" @change="onFileChange" />
        </label>
        <span v-if="fileName" class="muted"><FileSpreadsheet :size="14" /> {{ fileName }}</span>
      </div>

      <p v-if="parseError" class="error" role="alert">{{ parseError }}</p>
      <p v-if="submitError" class="error" role="alert">{{ submitError }}</p>

      <!-- 提交后的逐行结果视图 -->
      <template v-if="result">
        <div class="result-banner">
          <ElTag type="success">成功 {{ result.succeeded }} 条</ElTag>
          <ElTag :type="result.failed ? 'danger' : 'info'">失败 {{ result.failed }} 条</ElTag>
          <span class="muted">初始登录口令仅显示一次，请立即复制发给对应账号；对方用「账号 + 初始登录口令」正常登录后会被强制设置新密码。</span>
        </div>
        <ElTable :data="result.items" max-height="320" stripe>
          <ElTableColumn prop="rowNo" label="行号" width="66" />
          <ElTableColumn prop="account" label="用户名" min-width="130" />
          <ElTableColumn prop="displayName" label="昵称" min-width="110" />
          <ElTableColumn label="结果" width="84">
            <template #default="{ row }">
              <ElTag :type="row.success ? 'success' : 'danger'">{{ row.success ? '成功' : '失败' }}</ElTag>
            </template>
          </ElTableColumn>
          <ElTableColumn label="初始登录口令" min-width="140">
            <template #default="{ row }">{{ row.setupToken || '—' }}</template>
          </ElTableColumn>
          <ElTableColumn prop="message" label="说明" min-width="180" />
        </ElTable>
        <div class="dialog-actions-row" style="margin-top: 14px">
          <button v-if="result.failed > 0" type="button" class="secondary" @click="retryFailedRows">修正并重提失败行（{{ result.failed }}）</button>
          <button type="button" class="primary" @click="emit('close')">完成</button>
        </div>
      </template>

      <!-- 上传后的预览与在线修正视图 -->
      <template v-else-if="rows.length">
        <div class="result-banner">
          <ElTag type="info">共 {{ rows.length }} 行</ElTag>
          <ElTag type="success">预检通过 {{ validCount }}</ElTag>
          <ElTag v-if="invalidCount" type="warning">待修正 {{ invalidCount }}</ElTag>
        </div>
        <div class="preview-table-wrap">
          <table class="preview-table">
            <thead>
              <tr>
                <th>行号</th>
                <th>用户名 *</th>
                <th>昵称 *</th>
                <th>入班码（可选）</th>
                <th>预检状态</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(row, idx) in rows" :key="row.rowNo + '-' + idx">
                <td>{{ row.rowNo }}</td>
                <td><input v-model.trim="row.account" maxlength="254" @input="revalidate" /></td>
                <td><input v-model.trim="row.displayName" maxlength="80" @input="revalidate" /></td>
                <td><input v-model="row.classCodesText" placeholder="多个用逗号分隔" @input="revalidate" /></td>
                <td>
                  <ElTag v-if="!row.localError" type="success" size="small">就绪</ElTag>
                  <ElTag v-else type="danger" size="small">{{ row.localError }}</ElTag>
                </td>
                <td><button type="button" class="link danger" @click="removeRow(idx)">移除</button></td>
              </tr>
            </tbody>
          </table>
        </div>
        <div class="dialog-actions-row" style="margin-top: 14px">
          <button type="button" class="link" :disabled="busy" @click="emit('close')">取消</button>
          <button type="button" class="primary" :disabled="busy || !rows.length" @click="submitImport">
            {{ busy ? '正在导入…' : `确认导入（${rows.length} 行）` }}
          </button>
        </div>
      </template>
    </div>
  </Dialog>
</template>

<style scoped>
.import-body { width: 100%; min-width: 0; }
.import-hint { font-size: 13px; margin: 0 0 12px; line-height: 1.6; }
.import-toolbar { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-bottom: 12px; }
.file-pick-btn {
  display: inline-flex; align-items: center; gap: 6px;
  margin: 0; padding: 8px 14px; border-radius: 9px;
  background: var(--btn-primary-bg); color: var(--btn-primary-text); font-size: 13px; font-weight: 600; cursor: pointer;
}
.file-pick-btn input[type="file"] { display: none; }
.result-banner { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin: 8px 0 12px; }
.preview-table-wrap { max-height: 320px; overflow: auto; border: 1px solid var(--line); border-radius: 10px; }
.preview-table { width: 100%; border-collapse: collapse; font-size: 13px; }
.preview-table th, .preview-table td { padding: 6px 8px; border-bottom: 1px solid var(--line); text-align: left; }
.preview-table input { padding: 6px 8px; font-size: 12.5px; border-radius: 7px; }
</style>
