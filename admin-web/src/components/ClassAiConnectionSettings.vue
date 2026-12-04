<script setup lang="ts">
import { computed, onMounted, reactive, ref, useId } from 'vue'
import type { AiSettings } from '../../../packages/web-api'
import { aiSettingsTransport, api, RequestError, saveClassAiSettings } from '../api/client'

type ClassAiSettings = AiSettings & { enabled: boolean; usable: boolean; canRetainKey: boolean }
const props = defineProps<{classId:string}>()
const path = '/admin/classes/' + encodeURIComponent(props.classId) + '/ai/settings'
const transport = aiSettingsTransport(path)
const heading = useId()
const status = ref<ClassAiSettings>()
const busy = ref(false)
const error = ref('')
const notice = ref('')
const form = reactive({presetId:'', model:'', apiKey:'', enabled:false})
const selected = computed(() => status.value?.presets.find(item => item.id === form.presetId))
const hasSaved = computed(() => !!status.value?.endpoint)
const canSave = computed(() => transport !== 'unavailable' && status.value?.storageReady)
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
  if (!hasSaved.value) return '尚未配置共享连接'
  if (!status.value?.enabled) return '共享已停用'
  return status.value.usable ? '共享已启用' : '共享已开启，当前不可用'
})

function apply(settings: ClassAiSettings) {
  status.value = settings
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
  if (busy.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try { apply(await work()); notice.value = success }
  catch (cause) {
    error.value = cause instanceof RequestError && cause.code === 'AI_SETTINGS_TRANSPORT_EXPIRED'
      ? '本次密钥传输已失效，请重新保存。' : failure
  } finally { busy.value = false }
}

function load() {
  return act(() => api<ClassAiSettings>(path), '暂时无法读取本班的 AI 配置。')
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
  if (!window.confirm('删除本班保存的 AI 连接？')) return
  return act(() => api<ClassAiSettings>(path, 'DELETE'), '删除失败，请重试。', '班级连接已删除')
}

onMounted(load)
</script>

<template>
  <section class="panel class-ai-card" :aria-labelledby="heading" :aria-busy="busy">
    <h2 :id="heading">班级 AI 共享</h2>
    <p class="muted">开启后，本班未配置个人密钥的学生可选择使用此连接。调用消耗提供者账号的模型额度，学生仍可手选自评。</p>
    <p v-if="transport === 'encrypted-http'" class="muted">HTTP 课程模式会加密提交的设置。登录和页面仍经 HTTP，网络可篡改页面或公钥。演示请用可撤销的测试密钥。</p>
    <template v-if="status">
      <p class="muted">{{ stateLabel }}<span v-if="status.configured" aria-hidden="true"> ••••••••</span></p>
      <p v-if="!status.storageReady" class="muted">服务端密钥存储未就绪，请团队检查 AI_BYOK_MASTER_KEY。可以先选择服务和填写模型。</p>
      <p v-else-if="transport === 'unavailable'" class="muted">当前浏览器或 API 地址无法加密提交。请使用同源课程页面或 HTTPS。</p>
      <p v-if="status.workflowReady === false" class="muted">复述 AI 还需团队配置 AI_DIFY_WORKFLOW_KEY。</p>
      <p v-if="hasSaved && !status.canRetainKey" class="muted">可以停用或删除现有连接。更换或重新启用须填写自己的密钥。</p>
      <form autocomplete="off" @submit.prevent="save">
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
              :disabled="!canSave" :required="!canRetainKey" maxlength="2048" :placeholder="canRetainKey ? '留空保留已保存的密钥' : undefined" />
          </label>
          <label class="checkbox"><input v-model="form.enabled" type="checkbox" /> 为本班开启共享</label>
          <button type="submit" class="primary" :disabled="!canSave || !selected">保存班级配置</button>
        </fieldset>
      </form>
      <div v-if="hasSaved" class="actions subhead">
        <button v-if="status.enabled" type="button" class="secondary" :disabled="busy" @click="disable">停用共享</button>
        <button type="button" class="link danger" :disabled="busy" @click="remove">删除班级连接</button>
      </div>
    </template>
    <p v-else-if="busy" class="muted" role="status">正在读取班级 AI 配置…</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>
    <button v-if="!status && error" type="button" class="link" :disabled="busy" @click="load">重试读取</button>
  </section>
</template>

<style scoped>
.class-ai-card { grid-column: 1 / -1; }
.class-ai-fields { display: grid; gap: 12px; border: 0; padding: 0; margin: 0; min-width: 0; }
</style>
