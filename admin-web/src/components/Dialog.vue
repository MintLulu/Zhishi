<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, useId } from 'vue'
import { X } from 'lucide-vue-next'

const props = defineProps<{title:string; locked?:boolean; wide?:boolean}>()
const emit = defineEmits<{close: []}>()
const dialog = ref<HTMLDialogElement>()
const heading = useId()
const description = useId()
let restoreFocus: HTMLElement | null = null

function requestClose() {
  if (!props.locked) emit('close')
}
function handleCancel(event: Event) {
  event.preventDefault()
  requestClose()
}
onMounted(async () => {
  restoreFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
  dialog.value?.showModal()
  await nextTick()
  const initial = dialog.value?.querySelector<HTMLElement>('[data-dialog-close]')
  ;(initial || dialog.value)?.focus()
})
onBeforeUnmount(() => {
  if (restoreFocus?.isConnected) restoreFocus.focus()
})
</script>

<template>
  <dialog ref="dialog" class="dialog" :class="{ wide }" role="dialog" aria-modal="true" :aria-labelledby="heading" :aria-describedby="description" @cancel="handleCancel">
    <header class="section-head"><h2 :id="heading">{{ title }}</h2><button v-if="!locked" data-dialog-close class="icon-button" type="button" aria-label="关闭" @click="requestClose"><X :size="21" /></button></header>
    <div :id="description"><slot /></div>
  </dialog>
</template>
