<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { media } from '../api'
import { inAndroid } from '../android'
import ImagePreview from './ImagePreview.vue'
const preview = ref(false)
const props = defineProps<{id:string;interactive?:boolean}>()
const emit = defineEmits<{open:[]}>()
const url = ref('')
const error = ref(false)
watch(() => props.id, async (id, _old, cleanup) => {
  let current = true
  preview.value = false
  if (url.value) { URL.revokeObjectURL(url.value); url.value = '' }
  error.value = false
  cleanup(() => { current = false })
  try {
    const source = await media(id)
    if (!current) { URL.revokeObjectURL(source); return }
    url.value = source
  } catch { if (current) error.value = true }
}, {immediate:true})
onBeforeUnmount(() => { if (url.value) URL.revokeObjectURL(url.value) })
</script>
<template>
  <button v-if="url && props.interactive" type="button" class="media-button" aria-label="打开成果配图" @click="emit('open')">
    <img :src="url" alt="成果配图，点击查看大图" loading="lazy" />
  </button>
  <img v-else-if="url && inAndroid" :src="url" alt="预览成果配图" loading="lazy" role="button" tabindex="0"
    aria-haspopup="dialog" @click.stop="preview = true" @keydown.enter.stop="preview = true"
    @keydown.space.prevent.stop="preview = true" />
  <img v-else-if="url" :src="url" alt="成果配图" loading="lazy" />
  <span v-else class="image-placeholder">{{ error ? '图片不可用' : '正在载入图片' }}</span>
  <ImagePreview v-if="preview && url" :src="url" @close="preview = false" />
</template>

<style scoped>
.media-button{display:block;padding:0;border:0;background:transparent;cursor:zoom-in;max-width:100%;border-radius:9px}
.media-button:focus-visible{outline:3px solid var(--ui-focus,#0f766e);outline-offset:3px}
.media-button img{display:block;max-width:100%}
</style>
