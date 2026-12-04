<script setup lang="ts">
import { computed, onMounted, reactive, ref, useId } from 'vue'
import { api, canWriteAiSettings, type AiProtocol, type AiSettings } from '../api'

const protocols: Record<AiProtocol, string> = {
  OPENAI_CHAT_COMPLETIONS: 'OpenAI 兼容',
  ANTHROPIC_MESSAGES: 'Anthropic Messages',
}
const heading = useId()
const status = ref<Pick<AiSettings, 'configured' | 'storageReady' | 'presets'> & { hasSaved: boolean }>()
const form = reactive({ protocol: 'OPENAI_CHAT_COMPLETIONS' as AiProtocol, endpoint: '', model: '', apiKey: '' })
const secure = canWriteAiSettings()
const busy = ref(false)
const error = ref('')
const notice = ref('')
const preset = computed(() => status.value?.presets.find(item =>
  item.endpoint === form.endpoint && item.protocol === form.protocol,
))
const canSave = computed(() => secure && status.value?.storageReady)

function applySettings(settings: AiSettings) {
  const { configured, storageReady, presets } = settings
  status.value = { configured, storageReady, presets, hasSaved: configured || !!settings.endpoint }
  form.protocol = settings.protocol ?? 'OPENAI_CHAT_COMPLETIONS'
  form.endpoint = settings.endpoint ?? ''
  form.model = settings.model ?? ''
  form.apiKey = ''
}

function choosePreset(event: Event) {
  const id = (event.target as HTMLSelectElement).value
  const selected = status.value?.presets.find(item => item.id === id)
  if (selected) form.protocol = selected.protocol
  form.endpoint = selected?.endpoint ?? ''
  form.model = selected?.model ?? ''
  form.apiKey = ''
}

async function act(work: () => Promise<void>, failure: string) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try { await work() }
  catch { error.value = failure }
  finally { busy.value = false }
}

function load() {
  return act(async () => applySettings(await api<AiSettings>('/ai/settings')), '无法读取 AI 连接设置，请重试。')
}

function save() {
  if (!canSave.value || busy.value) return
  const { protocol, endpoint, model, apiKey } = form
  if (!endpoint.startsWith('https://')) {
    notice.value = ''
    error.value = '服务地址须使用 HTTPS。'
    return
  }
  form.apiKey = ''
  return act(async () => {
    applySettings(await api<AiSettings>('/ai/settings', 'PUT', {
      protocol, endpoint, model, ...(apiKey ? { apiKey } : {}),
    }))
    notice.value = '连接已保存'
  }, '保存失败，请核对地址、模型和 API 密钥。更换服务时可能需要重新输入密钥。')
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
  }, '删除失败，请重试。')
}

onMounted(load)
</script>

<template>
  <section :aria-labelledby="heading" :aria-busy="busy">
    <div class="section-head subhead"><h2 :id="heading">AI 连接</h2></div>
    <p v-if="busy && !status" class="muted" role="status">正在载入 AI 连接设置…</p>
    <template v-if="status">
      <p class="muted">
        {{ status.configured ? '已保存 API 密钥' : status.hasSaved ? '已保存的 API 密钥不可用' : '尚未保存 API 密钥' }}
        <span v-if="status.configured" aria-hidden="true"> ••••••••</span>
      </p>
      <p v-if="!status.storageReady" class="muted">服务端暂无法保存或使用 API 密钥。</p>
      <p v-else-if="!secure" class="muted">请通过 HTTPS 或本机回环地址连接智识有方后保存密钥。</p>
      <p v-else-if="status.hasSaved && !status.configured" class="muted">请重新输入 API 密钥以恢复连接。</p>
      <form autocomplete="off" @submit.prevent="save">
        <fieldset class="ai-connection-fields" :disabled="busy || !canSave">
          <label>服务预设
            <select :value="preset?.id ?? ''" @change="choosePreset">
              <option value="">自定义连接</option>
              <option v-for="item in status.presets" :key="item.id" :value="item.id">{{ item.label }}</option>
            </select>
          </label>
          <label>协议
            <select v-model="form.protocol" @change="form.apiKey = ''">
              <option v-for="(label, value) in protocols" :key="value" :value="value">{{ label }}</option>
            </select>
          </label>
          <label>服务地址
            <input v-model.trim="form.endpoint" type="url" required @input="form.apiKey = ''" />
          </label>
          <label>模型
            <input v-model.trim="form.model" :required="!preset?.model" :placeholder="preset?.model" />
          </label>
          <label>API 密钥
            <input v-model.trim="form.apiKey" type="password" autocomplete="new-password" spellcheck="false"
              :required="!status.configured" :placeholder="status.configured ? '填入新密钥可替换' : undefined" />
          </label>
          <button type="submit" class="primary">保存连接</button>
        </fieldset>
      </form>
      <div class="actions subhead">
        <button type="button" class="secondary" :disabled="busy || !status.configured || !status.storageReady" @click="testConnection">测试已保存的连接</button>
        <button v-if="status.hasSaved" type="button" class="link" :disabled="busy" @click="removeConnection">删除连接</button>
      </div>
    </template>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>
    <button v-if="!status && error" type="button" class="link" :disabled="busy" @click="load">重试读取 AI 连接</button>
  </section>
</template>

<style scoped>
.ai-connection-fields { display: grid; gap: 12px; border: 0; padding: 0; margin: 0; min-width: 0; }
</style>
