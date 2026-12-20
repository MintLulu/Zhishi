<script setup lang="ts">
import { computed,onBeforeUnmount,onMounted,ref,watch } from 'vue'
import { Mic, Timer } from 'lucide-vue-next'
import { session } from '../api'

interface Speech extends EventTarget {
  lang:string
  continuous:boolean
  interimResults:boolean
  start():void
  stop():void
  abort():void
  onend:(()=>void)|null
  onerror:((event:{error:string})=>void)|null
  onresult:((event:{resultIndex:number;results:ArrayLike<{isFinal:boolean;0:{transcript:string}}>})=>void)|null
}
type VoiceWindow = Window & { SpeechRecognition?:new()=>Speech;webkitSpeechRecognition?:new()=>Speech }
const props=defineProps<{recordId:string;disabled:boolean}>()
const emit=defineEmits<{append:[text:string]}>()
const browser=window as VoiceWindow
const recognizer=browser.SpeechRecognition||browser.webkitSpeechRecognition
const key='zhishi.timer.'+session.user?.id+'.'+session.classId+'.'+props.recordId
const minutes=ref(3)
const now=ref(Date.now())
const deadline=ref(0)
const listening=ref(false)
const error=ref('')
const remaining=computed(()=>Math.max(0,Math.ceil((deadline.value-now.value)/1000)))
const countdown=computed(()=>Math.floor(remaining.value/60).toString().padStart(2,'0')+':'+(remaining.value%60).toString().padStart(2,'0'))
let interval:ReturnType<typeof setInterval>|undefined
let speech:Speech|undefined
function startTimer() {
  now.value=Date.now()
  deadline.value=now.value+minutes.value*60_000
  try { localStorage.setItem(key,deadline.value.toString()) } catch { /* countdown remains available for this page */ }
}
function stopTimer() {
  deadline.value=0
  try { localStorage.removeItem(key) } catch { /* the current countdown is stopped */ }
}
function voice() {
  if(listening.value) { speech?.stop(); return }
  if(!recognizer || !window.confirm('开始语音转文字？浏览器可能向自己的语音服务发送音频。停止后可以继续手动编辑。'))return
  error.value=''
  try {
    speech=new recognizer()
    speech.lang='zh-CN'
    speech.continuous=true
    speech.interimResults=false
    speech.onresult=event=>{
      if(props.disabled)return
      const parts=[]
      for(let index=event.resultIndex;index<event.results.length;index++)
        if(event.results[index].isFinal) parts.push(event.results[index][0].transcript.trim())
      const text=parts.filter(Boolean).join(' ')
      if(text) emit('append',text)
    }
    speech.onerror=event=>{
      listening.value=false
      if(event.error!=='aborted') error.value='语音识别暂不可用，可继续键入文字。'
    }
    speech.onend=()=>{ listening.value=false }
    listening.value=true
    speech.start()
  } catch { listening.value=false;error.value='语音识别无法启动，可继续键入文字。' }
}
onMounted(()=>{
  try {
    const stored=Number(localStorage.getItem(key))
    if(Number.isFinite(stored)&&stored>0)deadline.value=stored
  } catch { /* timer starts without restoring local state */ }
  interval=setInterval(()=>now.value=Date.now(),250)
})
watch(()=>props.disabled,disabled=>{if(disabled&&listening.value)speech?.stop()})
onBeforeUnmount(()=>{clearInterval(interval);if(listening.value)speech?.abort()})
</script>

<template>
  <div class="recitation-tools">
    <div class="tool-set">
      <Timer :size="18" />
      <template v-if="!deadline">
        <select v-model.number="minutes" aria-label="限时复述时长" :disabled="disabled">
          <option v-for="value in [1,2,3,5,10]" :key="value" :value="value">{{ value }} 分钟</option>
        </select>
        <button type="button" class="secondary" :disabled="disabled" @click="startTimer">开始限时</button>
      </template>
      <template v-else>
        <span v-if="remaining" class="pill blue" aria-label="限时复述剩余时间">{{ countdown }}</span>
        <span v-else class="pill amber" role="status">计时结束，可继续编辑</span>
        <button type="button" class="link" :disabled="disabled" @click="stopTimer">关闭限时</button>
      </template>
    </div>
    <div class="tool-set">
      <button v-if="recognizer" type="button" class="secondary" :disabled="disabled" @click="voice"><Mic :size="16" /> {{ listening?'停止语音输入':'语音输入' }}</button>
      <small v-else class="muted">当前浏览器支持文字复述。</small>
      <small v-if="listening" class="muted" role="status">语音识别中…</small>
    </div>
    <small v-if="error" class="muted" role="alert">{{ error }}</small>
  </div>
</template>

<style scoped>
.recitation-tools {display:flex; flex-wrap:wrap; gap:.5rem 1rem; padding:.55rem .65rem; background:var(--bg-subtle); border-radius:12px; align-items:center;}
.tool-set {display:flex; flex-wrap:wrap; gap:.35rem; align-items:center;color:var(--text-secondary)}
.tool-set select {width:auto;margin:0}
.tool-set .pill {font-variant-numeric:tabular-nums}
.tool-set button {display:inline-flex;align-items:center;gap:.3rem}
.recitation-tools small[role=alert] {width:100%}
</style>
