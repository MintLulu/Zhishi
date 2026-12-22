<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { X } from 'lucide-vue-next'

defineProps<{ src: string }>()
const emit = defineEmits<{ close: [] }>()
const dialog = ref<HTMLDialogElement>()
const image = ref<HTMLImageElement>()
const scale = ref(1)
const x = ref(0)
const y = ref(0)
let previous: ReturnType<typeof gesture> | undefined

function gesture(touches: TouchList) {
  const a = touches[0], b = touches[1] ?? a
  const bounds = dialog.value!.getBoundingClientRect()
  return {
    x: (a.clientX + b.clientX - bounds.width) / 2 - bounds.left,
    y: (a.clientY + b.clientY - bounds.height) / 2 - bounds.top,
    distance: Math.hypot(b.clientX - a.clientX, b.clientY - a.clientY),
  }
}

function rebase(event: TouchEvent) {
  const touches = event.targetTouches
  previous = touches.length && touches.length <= 2 ? gesture(touches) : undefined
}

function move(event: TouchEvent) {
  const img = image.value
  if (!previous || !img?.naturalWidth) return
  const next = gesture(event.targetTouches)
  const ratio = previous.distance ? next.distance / previous.distance : 1
  const zoom = Math.max(1, Math.min(5, scale.value * ratio))
  const factor = zoom / scale.value
  // Keep the image point under the fingers fixed, then clamp to the visible edges.
  const limit = (offset: number, size: number, viewport: number) => {
    const edge = Math.max(0, (size * zoom - viewport) / 2)
    return Math.max(-edge, Math.min(edge, offset))
  }
  x.value = limit(next.x + (x.value - previous.x) * factor, img.offsetWidth, dialog.value!.clientWidth)
  y.value = limit(next.y + (y.value - previous.y) * factor, img.offsetHeight, dialog.value!.clientHeight)
  scale.value = zoom
  previous = next
}

function reset() {
  previous = undefined
  scale.value = 1
  x.value = y.value = 0
}
onMounted(() => {
  dialog.value?.showModal()
  window.addEventListener('resize', reset)
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', reset)
  dialog.value?.close()
})
</script>

<template>
  <Teleport to="body">
    <dialog ref="dialog" class="image-preview" aria-label="成果配图预览" @close="emit('close')"
      @cancel.prevent="emit('close')" @click.stop @touchstart="rebase" @touchmove.prevent="move"
      @touchend="rebase" @touchcancel="rebase">
      <img ref="image" :src="src" alt="成果配图" draggable="false"
        :style="{ transform: `translate(${x}px, ${y}px) scale(${scale})` }" />
      <button type="button" aria-label="关闭图片预览" autofocus @click="emit('close')"><X /></button>
      <button v-if="scale > 1" type="button" class="reset" @click="reset">还原</button>
    </dialog>
  </Teleport>
</template>

<style scoped>
.image-preview[open] {
  position: fixed; inset: 0; margin: 0; padding: 0; border: 0; border-radius: 0;
  width: 100%; height: 100%; max-width: none; max-height: none;
  display: grid; grid-template: minmax(0, 1fr) / minmax(0, 1fr); place-items: center;
  background: #0a1016; overflow: hidden; touch-action: none; overscroll-behavior: none; user-select: none;
}
.image-preview img { max-width: 100%; max-height: 100%; pointer-events: none }
.image-preview button {
  position: absolute; top: 14px; right: 14px; display: grid; place-items: center;
  min-width: 48px; height: 48px; border-radius: 24px; border: 0; background: #17232cdd; color: white;
}
.image-preview .reset { right: auto; left: 14px; padding-inline: 18px }
</style>
