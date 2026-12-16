<script setup lang="ts">
import SharedDialog from '@zhishi/web-ui/Dialog.vue'

defineProps<{ title: string; locked?: boolean; wide?: boolean }>()
defineEmits<{ close: [] }>()
</script>

<template>
  <SharedDialog :title="title" :locked="locked" :wide="wide" @close="$emit('close')">
    <slot />
  </SharedDialog>
</template>
