<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { media } from '../api/client'
const props = defineProps<{id:string}>()
const url = ref('')
const error = ref(false)
watch(() => props.id, async (id, _old, cleanup) => {
  let current = true
  error.value = false
  cleanup(() => { current = false })
  try {
    const source = await media(id)
    if (!current) { URL.revokeObjectURL(source); return }
    if (url.value) URL.revokeObjectURL(url.value)
    url.value = source
  } catch { if (current) error.value = true }
}, {immediate:true})
onBeforeUnmount(() => { if (url.value) URL.revokeObjectURL(url.value) })
</script>
<template><img v-if="url" :src="url" alt="成果配图" loading="lazy" /><span v-else class="image-placeholder">{{ error ? '图片不可用' : '正在载入图片' }}</span></template>
