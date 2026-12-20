<script setup lang="ts">
import { computed } from 'vue'
const props=defineProps<{text:string; quote?:string}>()
const start=computed(()=>props.quote ? props.text.indexOf(props.quote) : -1)
</script>

<template>
  <p class="pre"><template v-if="quote && start >= 0">{{ text.slice(0,start) }}<mark class="evidence-match" tabindex="-1">{{ quote }}</mark>{{ text.slice(start + quote.length) }}</template><slot v-else>{{ text }}</slot></p>
</template>

<style scoped>
.evidence-match { background: var(--warning-bg); color: var(--warning-text); scroll-margin-block: 5rem; }
.evidence-match:focus { outline: 2px solid currentColor; outline-offset: 2px; }
</style>
