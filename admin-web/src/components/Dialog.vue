<script setup lang="ts">
import { onMounted, ref, useId } from 'vue'
import { X } from 'lucide-vue-next'
defineProps<{title:string; locked?:boolean; wide?:boolean}>()
const emit = defineEmits<{close: []}>()
const dialog = ref<HTMLDialogElement>()
const heading = useId()
onMounted(() => dialog.value?.showModal())
</script>

<template>
  <dialog ref="dialog" class="dialog" :class="{ wide }" :aria-labelledby="heading" @cancel.prevent="emit('close')">
    <header class="section-head"><h2 :id="heading">{{ title }}</h2><button v-if="!locked" class="icon-button" type="button" aria-label="关闭" @click="emit('close')"><X :size="21" /></button></header>
    <slot />
  </dialog>
</template>
