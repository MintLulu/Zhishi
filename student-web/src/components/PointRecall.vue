<script setup lang="ts">
import { ref } from 'vue'
import { api, message, newId } from '../api'
import Dialog from './Dialog.vue'

const props=defineProps<{id:string; title:string; version:number; pointIndex:number}>()
const emit=defineEmits<{close:[]; completed:[due:string]}>()
const answer=ref('')
const error=ref('')
const busy=ref(false)
const attemptId=newId()
const attemptedRating=ref('')
const path='/reviews/'+encodeURIComponent(props.id)+'/recall'
const options=[['MASTERED','掌握'],['UNSURE','存疑'],['MISSED','遗漏']] as const
async function reveal() {
  busy.value=true
  error.value=''
  try { answer.value=(await api<{point:string}>(path)).point }
  catch (cause) {error.value=message(cause)}
  finally {busy.value=false}
}
async function submit(rating:string) {
  if (busy.value || !answer.value) return
  attemptedRating.value=rating
  busy.value=true
  error.value=''
  try {
    const result=await api<{due:string}>(path,'POST',{rating,attemptId})
    emit('completed',result.due)
  } catch (cause) { error.value=message(cause) }
  finally {busy.value=false}
}
</script>

<template>
  <Dialog title="单个知识点复习" @close="!busy && emit('close')">
    <p>{{ title }} · V{{ version }} · 第 {{ pointIndex+1 }} 个知识点</p>
    <template v-if="answer">
      <p class="pre">{{ answer }}</p>
      <p>对照刚才的回忆，为这次练习评级。</p>
      <div class="actions"><button v-for="[rating,label] in options" :key="rating" type="button" class="secondary" :disabled="busy || (!!attemptedRating && attemptedRating!==rating)" @click="submit(rating)">{{ label }}</button></div>
    </template>
    <template v-else>
      <p>先用自己的话回忆这个知识点，想好后再揭示。</p>
      <button type="button" class="primary" :disabled="busy" @click="reveal">揭示知识点</button>
    </template>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
  </Dialog>
</template>
