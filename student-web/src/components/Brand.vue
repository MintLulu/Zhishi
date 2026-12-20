<script setup lang="ts">
defineProps<{caption:string}>()
</script>

<template>
  <div class="brand">
    <div class="brand-icon" aria-hidden="true">
      <svg viewBox="0 0 36 36" fill="none">
        <path d="M6 10c4.5-.4 8.8 1.2 12 4.5 3.2-3.3 7.5-4.9 12-4.5v14c-4.5-.3-8.8 1.1-12 4.3-3.2-3.2-7.5-4.6-12-4.3z" stroke="currentColor" stroke-width="2" stroke-linejoin="round"/>
        <path d="M18 14.5v13.8M11 17c1.1.2 2 .5 3 1.1m-3 3c1.1.2 2 .5 3 1.1m8-4.1c1-.6 1.9-.9 3-1.1m-3 5.2c1-.6 1.9-.9 3-1.1" stroke="currentColor" stroke-width="1.5" stroke-linecap="round"/>
        <path d="M24 5v4m-2-2h4" stroke="currentColor" stroke-width="1.5" stroke-linecap="round"/>
      </svg>
    </div>
    <div>智识有方<small>{{ caption }}</small></div>
  </div>
</template>
