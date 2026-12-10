<script setup lang="ts">
import { computed, onMounted, reactive, ref, useId } from 'vue'
import type { AiSettings } from '../../../packages/web-api'
import { aiSettingsTransport, api, currentClassDisabled, RequestError, saveClassAiSettings } from '../api/client'

type ClassAiSettings = AiSettings & { enabled: boolean; usable: boolean; canRetainKey: boolean; reconfigurationRequired?: boolean }
const props = defineProps<{classId:string}>()
const path = '/admin/classes/' + encodeURIComponent(props.classId) + '/ai/settings'
const accessPath = '/admin/classes/' + encodeURIComponent(props.classId) + '/ai/student-access'
const studentAccess = ref<boolean>()
const accessBusy = ref(false)
const accessError = ref('')
async function studentSharing(next?:boolean) {
  if (next !== undefined && currentClassDisabled.value) return
  accessBusy.value = true
  accessError.value = ''
  try {
    const data = await api<{studentApiEnabled:boolean}>(accessPath, next === undefined ? 'GET' : 'PUT', next === undefined ? undefined : {studentApiEnabled:next})
    studentAccess.value = data.studentApiEnabled
  } catch { accessError.value = '班级学生使用权限未能同步，请重试。' }
  finally { accessBusy.value = false }
}
onMounted(() => void studentSharing())
type DailyUsage = {dailyLimit:number | null; todayCalls:number}
const usagePath = '/admin/classes/' + encodeURIComponent(props.classId) + '/ai/daily-usage'
const dailyUsage = ref<DailyUsage>()
const limitInput = ref<number | ''>('')
const usageBusy = ref(false)
const usageError = ref('')
const usageNotice = ref('')

async function syncDailyUsage(save = false) {
  if (save && currentClassDisabled.value) return
  if (usageBusy.value) return
  usageBusy.value = true
  usageError.value = ''
  usageNotice.value = ''
  try {
    const body = save ? {dailyLimit:limitInput.value === '' ? null : limitInput.value} : undefined
    const result = await api<DailyUsage>(usagePath, save ? 'PUT' : 'GET', body)
    dailyUsage.value = result
    limitInput.value = result.dailyLimit ?? ''
    if (save) usageNotice.value = '调用上限已保存'
  } catch (cause) {
    usageError.value = cause instanceof Error ? cause.message : '暂时无法同步调用上限和今日用量。'
  } finally {
    usageBusy.value = false
  }
}
onMounted(() => void syncDailyUsage())
const transport = ref(aiSettingsTransport(path))
const heading = useId()
const status = ref<ClassAiSettings>()
const busy = ref(false)
const loading = ref(false)
const readFailed = ref(false)
const hasDraft = ref(false)
const error = ref('')
const notice = ref('')
const form = reactive({presetId:'', model:'', apiKey:'', enabled:false})
const selected = computed(() => status.value?.presets.find(item => item.id === form.presetId))
const hasSaved = computed(() => !!status.value?.endpoint)
const canSave = computed(() => transport.value !== 'unavailable' && status.value?.storageReady &&
  !loading.value && !readFailed.value && !busy.value)
const canRetainKey = computed(() => {
  const current = status.value
  const next = selected.value
  if (!current?.canRetainKey || !next) return false
  const previous = current.presets.find(item => item.protocol === current.protocol && item.endpoint === current.endpoint)
  return !!previous && (previous.id === next.id || (
    previous.id.startsWith('DEEPSEEK_') && next.id.startsWith('DEEPSEEK_')
  ))
})
const stateLabel = computed(() => {
  if (status.value?.reconfigurationRequired) return '原配置人的授权已失效，请重新填写密钥并保存。'
  if (!hasSaved.value) return '尚未配置共享连接'
  if (!status.value?.enabled) return '共享已停用'
  return status.value.usable ? '共享已启用' : '共享已开启，当前不可用'
})

function apply(settings: ClassAiSettings, keepDraft = false) {
  status.value = settings
  if (keepDraft) return
  hasDraft.value = false
  form.presetId = settings.presets.find(item => item.endpoint === settings.endpoint && item.protocol === settings.protocol)?.id ?? ''
  form.model = settings.model ?? ''
  form.enabled = settings.enabled
  form.apiKey = ''
}

function choose() {
  form.model = selected.value?.model ?? ''
  form.apiKey = ''
}

async function act(work: () => Promise<ClassAiSettings>, failure: string, success = '') {
  if (busy.value || loading.value || currentClassDisabled.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try { apply(await work()); notice.value = success }
  catch (cause) {
    if (cause instanceof RequestError && cause.code === 'AI_KEY_STORAGE_UNAVAILABLE') {
      if (status.value) status.value.storageReady = false
      error.value = '服务端密钥存储未就绪，输入仍在当前页面。服务恢复后请重新检查保存条件。'
    } else {
      error.value = cause instanceof RequestError && cause.code === 'AI_SETTINGS_TRANSPORT_EXPIRED'
        ? '本次密钥传输已失效，请重新保存。' : failure
    }
  } finally { busy.value = false }
}

async function load() {
  if (busy.value || loading.value) return
  transport.value = aiSettingsTransport(path)
  loading.value = true
  error.value = ''
  notice.value = ''
  try {
    apply(await api<ClassAiSettings>(path), hasDraft.value)
    readFailed.value = false
  } catch {
    readFailed.value = true
    error.value = '暂时无法读取本班的 AI 配置。'
  } finally {
    loading.value = false
  }
}

function save() {
  const preset = selected.value
  if (!canSave.value || !preset || (!canRetainKey.value && !form.apiKey)) return
  return act(() => saveClassAiSettings<ClassAiSettings>(path, {
    protocol:preset.protocol, endpoint:preset.endpoint, model:form.model,
    enabled:form.enabled, ...(form.apiKey ? {apiKey:form.apiKey} : {}),
  }), '保存失败，输入仍在当前页面。请核对班级权限、模型和密钥后重试。', '班级配置已保存')
}

function disable() {
  return act(() => api<ClassAiSettings>(path, 'PATCH', {enabled:false}), '停用失败，请重试。', '班级共享已关闭')
}

function remove() {
  if (currentClassDisabled.value) return
  if (!window.confirm('删除本班保存的 AI 连接？')) return
  return act(() => api<ClassAiSettings>(path, 'DELETE'), '删除失败，请重试。', '班级连接已删除')
}

onMounted(load)
</script>

<template>
  <section class="panel class-ai-card" :aria-labelledby="heading" :aria-busy="busy || loading">
    <h2 :id="heading">班级 AI 共享</h2>
    <p class="muted">开启后，本班学生可在自评时选择此连接。调用消耗提供者账号的模型额度，学生仍可手选自评。</p>
    <p v-if="transport === 'encrypted-http'" class="muted">HTTP 课程模式会加密提交的设置。登录和页面仍经 HTTP，网络可篡改页面或公钥。演示请用可撤销的测试密钥。</p>
    <template v-if="status">
      <p class="muted">{{ stateLabel }}<span v-if="status.configured" aria-hidden="true"> ••••••••</span></p>
      <p v-if="!readFailed && !status.storageReady" class="muted">服务端密钥存储未就绪，可以先在本页填写。服务恢复后请重新检查保存条件。</p>
      <p v-if="transport === 'unavailable'" class="muted">当前浏览器或 API 地址无法加密提交。请使用同源课程页面或 HTTPS。</p>
      <p v-if="status.workflowReady === false" class="muted">复述 AI 还需团队配置 AI_DIFY_WORKFLOW_KEY。</p>
      <p v-if="hasSaved && !status.canRetainKey" class="muted">可以停用或删除现有连接。更换或重新启用须填写自己的密钥。</p>
      <form v-if="!currentClassDisabled" autocomplete="off" @input="hasDraft = true" @change="hasDraft = true" @submit.prevent="save">
        <fieldset class="class-ai-fields" :disabled="busy">
          <label>服务预设
            <select v-model="form.presetId" required @change="choose">
              <option value="" disabled>请选择官方服务</option>
              <option v-for="item in status.presets" :key="item.id" :value="item.id">{{ item.label }}</option>
            </select>
          </label>
          <label v-if="selected">服务地址<input :value="selected.endpoint" readonly /></label>
          <label>模型
            <input v-model.trim="form.model" :required="!selected?.model" :placeholder="selected?.model" maxlength="200" />
          </label>
          <label>API 密钥
            <input v-model.trim="form.apiKey" type="password" autocomplete="new-password" spellcheck="false"
              :required="!canRetainKey" maxlength="2048" :placeholder="canRetainKey ? '留空保留已保存的密钥' : undefined" />
          </label>
          <label class="checkbox"><input v-model="form.enabled" type="checkbox" /> 启用班级 AI 连接</label>
          <button type="submit" class="primary" :disabled="!canSave || !selected">保存班级配置</button>
        </fieldset>
      </form>
      <div v-if="hasSaved && !currentClassDisabled" class="actions subhead">
        <button v-if="status.enabled" type="button" class="secondary" :disabled="busy || loading" @click="disable">停用共享</button>
        <button type="button" class="link danger" :disabled="busy || loading" @click="remove">删除班级连接</button>
      </div>
    </template>
    <form v-if="dailyUsage" @submit.prevent="syncDailyUsage(true)">
      <p>今日班级调用 {{ dailyUsage.todayCalls }} 次</p>
      <label>每人每日调用上限
        <input v-model.number="limitInput" type="number" min="1" max="10000" step="1"
          placeholder="留空表示无限制" :disabled="usageBusy || currentClassDisabled" />
      </label>
      <div class="actions">
        <button v-if="!currentClassDisabled" type="submit" class="secondary" :disabled="usageBusy">保存调用上限</button>
        <button type="button" class="link" :disabled="usageBusy || currentClassDisabled" @click="syncDailyUsage()">刷新用量</button>
      </div>
    </form>
    <p v-if="usageNotice" role="status">{{ usageNotice }}</p>
    <p v-if="usageError" role="alert">{{ usageError }}
      <button v-if="!dailyUsage" type="button" class="link" @click="syncDailyUsage()">重新读取用量</button>
    </p>
    <label v-if="studentAccess !== undefined" class="checkbox"><input type="checkbox" :checked="studentAccess" :disabled="accessBusy || currentClassDisabled" @change="studentSharing(!studentAccess)" />允许本班学生使用班级额度</label>
    <p v-if="accessError" role="alert">{{ accessError }} <button class="link" @click="studentSharing()">重新读取</button></p>
    <p v-if="loading" class="muted" role="status">正在读取班级 AI 配置…</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>
    <button v-if="!loading && (readFailed || status?.storageReady === false || transport === 'unavailable')" type="button" class="link" :disabled="busy" @click="load">重新检查保存条件</button>
  </section>
</template>

<style scoped>
.class-ai-card { grid-column: 1 / -1; }
.class-ai-fields { display: grid; gap: 12px; border: 0; padding: 0; margin: 0; min-width: 0; }
</style>
