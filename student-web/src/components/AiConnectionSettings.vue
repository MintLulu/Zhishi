<script setup lang="ts">
import { computed, onMounted, reactive, ref, useId } from 'vue'
import { api, aiSettingsTransport, RequestError, saveAiSettings, type AiProtocol, type AiSettings } from '../api'

const protocols: Record<AiProtocol, string> = {
  OPENAI_CHAT_COMPLETIONS: 'OpenAI 兼容',
  ANTHROPIC_MESSAGES: 'Anthropic Messages',
}
const heading = useId()
const status = ref<Pick<AiSettings, 'configured' | 'storageReady' | 'workflowReady' | 'presets'> & { hasSaved: boolean }>()
const form = reactive({ protocol: 'OPENAI_CHAT_COMPLETIONS' as AiProtocol, endpoint: '', model: '', apiKey: '' })
const transport = ref(aiSettingsTransport())
const busy = ref(false)
const loading = ref(false)
const readFailed = ref(false)
const hasDraft = ref(false)
const edited = { target:false, model:false }
const error = ref('')
const notice = ref('')
const presets = computed(() => status.value?.presets ?? [])
const preset = computed(() => presets.value.find(item =>
  item.endpoint === form.endpoint && item.protocol === form.protocol,
))
const storageAvailable = computed(() => status.value?.storageReady === true && !loading.value && !readFailed.value)
const canSave = computed(() => storageAvailable.value && transport.value !== 'unavailable' && !busy.value)

function applySettings(settings: AiSettings, keepDraft = false) {
  const { configured, storageReady, workflowReady, presets } = settings
  const initial = !status.value
  status.value = { configured, storageReady, workflowReady, presets, hasSaved: configured || !!settings.endpoint }
  if (!keepDraft || (initial && !edited.target)) {
    form.protocol = settings.protocol ?? 'OPENAI_CHAT_COMPLETIONS'
    form.endpoint = settings.endpoint ?? ''
    if (!keepDraft || !edited.model) form.model = settings.model ?? ''
  }
  if (!keepDraft) {
    hasDraft.value = false
    form.apiKey = ''
  }
}

function changeTarget() {
  edited.target = true
  form.apiKey = ''
}

function choosePreset(event: Event) {
  const id = (event.target as HTMLSelectElement).value
  const selected = presets.value.find(item => item.id === id)
  if (selected) form.protocol = selected.protocol
  form.endpoint = selected?.endpoint ?? ''
  form.model = selected?.model ?? ''
  changeTarget()
}

async function act(work: () => Promise<void>, failure: string | ((error: unknown) => string)) {
  if (busy.value || loading.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try { await work() }
  catch (cause) { error.value = typeof failure === 'string' ? failure : failure(cause) }
  finally { busy.value = false }
}

async function load() {
  if (loading.value || busy.value) return
  transport.value = aiSettingsTransport()
  loading.value = true
  error.value = ''
  notice.value = ''
  try {
    const settings = await api<AiSettings>('/ai/settings')
    applySettings(settings, hasDraft.value)
    readFailed.value = false
  } catch {
    readFailed.value = true
    error.value = '无法读取 AI 连接设置。可以继续填写，请重新检查保存条件。'
  } finally {
    loading.value = false
  }
}

function save() {
  if (!canSave.value) return
  const { protocol, endpoint, model, apiKey } = form
  if (!endpoint.startsWith('https://')) {
    notice.value = ''
    error.value = '服务地址须使用 HTTPS。'
    return
  }
  return act(async () => {
    applySettings(await saveAiSettings({
      protocol, endpoint, model, ...(apiKey ? { apiKey } : {}),
    }))
    notice.value = '连接已保存'
  }, saveFailure)
}

function saveFailure(cause: unknown) {
  if (!(cause instanceof RequestError)) return '暂时无法确认保存结果，请重新检查保存状态。'
  const message = saveErrorMessage(cause)
  const id = cause.requestId
  const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
  if (typeof id === 'string' && uuid.test(id) && !(form.apiKey && id.includes(form.apiKey))) {
    return message + ' 请求编号 ' + id
  }
  return message
}

function saveErrorMessage(cause: RequestError) {
  switch (cause.code) {
    case 'AI_KEY_STORAGE_UNAVAILABLE':
      if (status.value) status.value.storageReady = false
      return '服务端密钥存储未就绪，输入仍在当前页面。服务恢复后请重新检查保存条件。'
    case 'AI_SETTINGS_TRANSPORT_EXPIRED':
      return '本次密钥传输已失效，请重新保存。'
    case 'AI_SETTINGS_INSECURE_TRANSPORT':
    case 'SECURE_CHANNEL_REQUIRED':
      return '当前连接无法安全提交。请使用同源课程页面或 HTTPS。'
    case 'AI_SETTINGS_ENCRYPTION_FAILED':
    case 'AI_SETTINGS_ENVELOPE_INVALID':
      return '本次加密提交无法完成，输入仍在当前页面，请重新保存。'
  }
  if (cause.status === 400) {
    if (cause.code === 'VALIDATION_ERROR') {
      // 匹配后端约定的固定原因，避免把请求内容带入界面提示。
      switch (cause.message) {
        case 'API Key 格式无效':
          return 'API 密钥格式不对，请检查密钥中是否夹了空格、中文或不可见字符。'
        case '请输入有效模型名称':
          return '模型名称格式不对，请核对服务商提供的模型名称。'
        case 'AI 服务地址或模型无效':
          return '请核对服务地址和模型名称。'
        case '请为当前服务填写 API Key':
          return '请为当前服务填写 API 密钥。'
        case '请只在密钥字段填写服务密钥':
          return '请只在 API 密钥栏填写密钥，并检查服务地址和模型名称。'
      }
    }
    return '此配置未通过校验，请检查表单后重试。'
  }
  if (cause.status === 429) return '保存请求过于频繁，请稍后再试。'
  if (cause.status >= 500 && cause.status < 600) return '保存服务暂时不可用，请稍后重新检查保存状态。'
  if (cause.status === 0) return '保存失败，网络请求未收到响应。请检查网络后重新检查保存状态。'
  return '暂时无法确认保存结果，请重新检查保存状态。'
}

function testConnection() {
  return act(async () => {
    const { available } = await api<{available: boolean}>('/ai/settings/test', 'POST')
    if (available) notice.value = '连接测试通过'
    else error.value = '连接测试失败，请核对已保存的服务地址、模型和密钥。'
  }, '连接测试暂不可用，请稍后重试。')
}

function removeConnection() {
  if (!window.confirm('删除当前账号保存的 AI 连接？')) return
  return act(async () => {
    applySettings(await api<AiSettings>('/ai/settings', 'DELETE'))
    notice.value = '连接已删除'
    readFailed.value = false
  }, '删除失败，请重试。')
}

const defaultSource = ref('')
const eligibleClasses = ref<{id:string;name:string}[]>([])
const prefBusy = ref(false)
const prefMessage = ref('')
async function preference(save = false) {
  prefBusy.value = true
  prefMessage.value = ''
  try {
    const value = defaultSource.value
    const body = value === 'PERSONAL' ? {source:'PERSONAL'} : {source:'CLASS',classId:value}
    const data = await api<{source:string; classId:string|null;eligibleClasses:{id:string;name:string}[]}>('/ai/source-preference',save ? 'PUT' : 'GET',save ? body : undefined)
    eligibleClasses.value = data.eligibleClasses ?? []
    defaultSource.value = data.source === 'CLASS' ? eligibleClasses.value.find(c => c.id === data.classId)?.id || '' : 'PERSONAL'
    if (!defaultSource.value) prefMessage.value = '原班级共享已失效，请重新选择默认来源。'
    else if (save) prefMessage.value = '已保存默认来源'
  } catch { prefMessage.value = '默认来源读取或保存失败，可以重试。' }
  finally { prefBusy.value = false }
}
onMounted(() => void preference())
onMounted(load)
</script>

<template>
  <section :aria-labelledby="heading" :aria-busy="busy || loading">
    <div class="section-head subhead"><h2 :id="heading">AI 连接</h2></div>
    <label>默认 AI 来源<select v-model="defaultSource" :disabled="prefBusy"><option value="" disabled>请选择来源</option><option value="PERSONAL">我的个人配置</option><option v-for="c in eligibleClasses" :key="c.id" :value="c.id">班级 · {{ c.name }}</option></select></label>
    <button type="button" class="secondary" :disabled="prefBusy || !defaultSource" @click="preference(true)">保存默认来源</button>
    <p v-if="prefMessage" role="status">{{ prefMessage }}</p>
    <p v-if="loading" class="muted" role="status">正在检查 AI 连接保存条件…</p>
    <template v-if="status">
      <p class="muted">
        {{ status.configured ? '已保存 API 密钥' : status.hasSaved ? '已保存的 API 密钥不可用' : '尚未保存 API 密钥' }}
        <span v-if="status.configured" aria-hidden="true"> ••••••••</span>
      </p>
      <p v-if="!readFailed && !status.storageReady" class="muted">服务端密钥存储未就绪，请团队检查 AI_BYOK_MASTER_KEY 或持久密钥卷。可以先在本页填写。</p>
      <p v-else-if="!readFailed && status.hasSaved && !status.configured" class="muted">请重新输入 API 密钥以恢复连接。</p>
      <p v-if="status.workflowReady === false" class="muted">复述 AI 还需团队配置 AI_DIFY_WORKFLOW_KEY。</p>
    </template>
    <p v-if="transport === 'unavailable'" class="muted">当前浏览器或 API 地址无法加密提交。请使用同源课程页面或 HTTPS。</p>
    <p v-if="transport === 'encrypted-http'" class="muted">HTTP 课程模式会加密提交的设置。登录和页面仍经 HTTP，网络可篡改页面或公钥。演示请用可撤销的测试密钥。</p>
    <form autocomplete="off" @input="hasDraft = true" @change="hasDraft = true" @submit.prevent="save">
      <fieldset class="ai-connection-fields" :disabled="busy">
        <label>服务预设
          <select :value="preset?.id ?? ''" @change="choosePreset">
            <option value="">自定义连接</option>
            <option v-for="item in presets" :key="item.id" :value="item.id">{{ item.label }}</option>
          </select>
        </label>
        <label>协议
          <select v-model="form.protocol" @change="changeTarget">
            <option v-for="(label, value) in protocols" :key="value" :value="value">{{ label }}</option>
          </select>
        </label>
        <label>服务地址
          <input v-model.trim="form.endpoint" type="url" required @input="changeTarget" />
        </label>
        <label>模型
          <input v-model.trim="form.model" @input="edited.model = true" :required="!preset?.model" :placeholder="preset?.model" />
        </label>
        <label>API 密钥
          <input v-model.trim="form.apiKey" type="password" autocomplete="new-password" spellcheck="false"
            maxlength="2048" :required="!status?.configured" :placeholder="status?.configured ? '填入新密钥可替换' : undefined" />
        </label>
        <button type="submit" class="primary" :disabled="!canSave">保存连接</button>
      </fieldset>
    </form>
    <div class="actions subhead">
      <button type="button" class="secondary" :disabled="busy || !storageAvailable || !status?.configured" @click="testConnection">测试已保存的连接</button>
      <button v-if="status?.hasSaved" type="button" class="link" :disabled="busy || loading" @click="removeConnection">删除连接</button>
      <button v-if="!loading && (error || readFailed || status?.storageReady === false || transport === 'unavailable')" type="button" class="link"
        :disabled="busy" @click="load">重新检查保存条件</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>
  </section>
</template>

<style scoped>
.ai-connection-fields { display: grid; gap: 12px; border: 0; padding: 0; margin: 0; min-width: 0; }
</style>
