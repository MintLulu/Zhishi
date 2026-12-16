<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, useId } from 'vue'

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
  dialog.value?.close()
  if (restoreFocus?.isConnected) restoreFocus.focus()
})
</script>

<template>
  <dialog ref="dialog" class="dialog" :class="{ wide }" role="dialog" aria-modal="true" :aria-labelledby="heading" :aria-describedby="description" @cancel="handleCancel">
    <header class="section-head"><h2 :id="heading">{{ title }}</h2><button v-if="!locked" data-dialog-close class="icon-button" type="button" aria-label="关闭" @click="requestClose"><svg aria-hidden="true" viewBox="0 0 24 24" width="21" height="21" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18" /></svg></button></header>
    <div :id="description"><slot /></div>
  </dialog>
</template>
