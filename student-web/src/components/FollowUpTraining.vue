<script setup lang="ts">
import { ref } from 'vue'
import { api,message } from '../api'
type FollowUp = {key:string;question:string;answer:string;reason?:string}
const props=defineProps<{recordId:string}>()
const prompts=ref<FollowUp[]>()
const active=ref('')
const answer=ref('')
const busy=ref(false)
const error=ref('')
const notice=ref('')
async function fetchPrompts() {
  busy.value=true
  error.value=''
  try {
    prompts.value=await api<FollowUp[]>('/recitations/'+props.recordId+'/follow-up')
    if(prompts.value[0]) choose(prompts.value[0])
  } catch(e) { error.value=message(e) }
  finally { busy.value=false }
}
function choose(prompt:FollowUp) {
  active.value=prompt.key
  answer.value=prompt.answer
  notice.value=''
}
async function save() {
  if(!active.value)return
  busy.value=true
  notice.value=''
  error.value=''
  try {
    const saved=await api<FollowUp>('/recitations/'+props.recordId+'/follow-up/'+active.value,'PUT',{answer:answer.value})
    prompts.value=prompts.value?.map(item=>item.key===saved.key?saved:item)
    answer.value=saved.answer
    notice.value='追问答案已保存'
  } catch(e) { error.value=message(e) }
  finally { busy.value=false }
}
</script>

<template>
  <details class="follow-up" @toggle="(event:Event)=>(event.currentTarget as HTMLDetailsElement).open && !prompts && !busy && fetchPrompts()">
    <summary>追问训练</summary>
    <p class="muted">挑一条追问，用自己的话补充说明。答案仅存在你的复述档案中。</p>
    <p v-if="busy && !prompts" class="muted">正在加载追问…</p>
    <p v-if="error" class="error" role="alert">{{ error }} <button v-if="!prompts" class="link" @click="fetchPrompts">重试</button></p>
    <form v-if="prompts" @submit.prevent="save">
      <label>选择追问<select :value="active" :disabled="busy" @change="choose(prompts.find(item=>item.key===($event.target as HTMLSelectElement).value)!)">
        <option v-for="prompt in prompts" :key="prompt.key" :value="prompt.key">{{ prompt.reason ? '['+prompt.reason+'] ' : '' }}{{ prompt.question }}</option>
      </select></label>
      <label>我的追问答案<textarea v-model="answer" maxlength="4000" rows="3" :readonly="busy"></textarea></label>
      <div class="actions compact"><button class="secondary" :disabled="busy">保存追问答案</button><small class="muted" role="status">{{ notice }}</small></div>
    </form>
  </details>
</template>

<style scoped>
.follow-up { padding:.8rem 1rem; margin:.8rem 0; border:1px solid #dce9ee; border-radius:12px; background:#f8fcfd; }
.follow-up summary { cursor:pointer; color:#16495e; font-weight:700; }
</style>
