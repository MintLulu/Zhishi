<script setup lang="ts">
import { ref } from 'vue'
import { joinClass, message } from '../api'

const emit = defineEmits<{ joined: [name: string] }>()
const code = ref('')
const busy = ref(false)
const error = ref('')

async function join() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    const membership = await joinClass(code.value)
    code.value = ''
    emit('joined', membership.class.name)
  } catch (cause) {
    error.value = message(cause)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <form @submit.prevent="join">
    <label>班级码<input v-model.trim="code" required autocomplete="off" placeholder="输入教师提供的班级码" /></label>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <button class="primary" :disabled="busy || !code">{{ busy ? '正在加入…' : '加入班级' }}</button>
  </form>
</template>
