<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { CalendarDays, ClipboardList, Plus, School } from 'lucide-vue-next'
import { api, message, newId, session } from '../api/client'
import type { Material } from '../types'
import Dialog from './Dialog.vue'
import ClassAiConnectionSettings from './ClassAiConnectionSettings.vue'

type Classroom = { name:string; cohort:string; students:number }
type Assignment = {
  id:string
  title:string
  notes:string
  due:string
  materialId:string|null
  state:'VISIBLE'|'WITHDRAWN'
}
const room=ref<Classroom>()
const name=ref('')
const assignments=ref<Assignment[]>([])
const materials=ref<Material[]>([])
const editing=ref<{id:string;title:string;notes:string;due:string;materialId:string}>()
const removing=ref<Assignment>()
const loading=ref(true)
const busy=ref(false)
const error=ref('')
const modalError=ref('')
const notice=ref('')
const available=computed(()=>materials.value.filter(row=>!row.archived))
const sourceName=(row:Assignment)=>materials.value.find(item=>item.id===row.materialId)?.title || ''

async function load(){
  loading.value=true;error.value=''
  try {
    const [classroom,rows,subjects]=await Promise.all([
      api<Classroom>('/admin/classroom'),api<Assignment[]>('/admin/assignments'),api<Material[]>('/admin/materials'),
    ])
    room.value=classroom;name.value=classroom.name;assignments.value=rows;materials.value=subjects
  }catch(e){error.value=message(e)}
  finally{loading.value=false}
}
async function perform(work:()=>Promise<void>,modal=false){
  const target=modal?modalError:error
  target.value='';notice.value='';busy.value=true
  try{await work()}
  catch(e){target.value=message(e)}
  finally{busy.value=false}
}
async function rename(){
  await perform(async()=>{
    room.value=await api<Classroom>('/admin/classroom','PUT',{name:name.value})
    name.value=room.value.name;notice.value='班级名称已更新'
  })
}
function compose(){
  modalError.value='';editing.value={id:newId(),title:'',notes:'',due:'',materialId:''}
}
async function publish(){
  const draft=editing.value
  if(!draft)return
  await perform(async()=>{
    await api('/admin/assignments','POST',draft)
    editing.value=undefined;notice.value='班级任务已发布';await load()
  },true)
}
async function withdraw(){
  const target=removing.value
  if(!target)return
  await perform(async()=>{
    await api('/admin/assignments/'+target.id,'DELETE')
    removing.value=undefined;notice.value='班级任务已撤回';await load()
  },true)
}
onMounted(load)
</script>

<template>
  <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
  <p v-if="notice" class="notice" role="status">{{ notice }}</p>
  <p v-if="loading" class="panel empty">正在载入…</p>
  <div v-else-if="room" class="classroom-layout">
    <section class="panel">
      <div class="section-head"><h2><School :size="18" /> 班级资料</h2><span class="pill blue">{{ room.cohort }}</span></div>
      <p class="muted">{{ room.students }} 位学生</p>
      <form @submit.prevent="rename">
        <label>班级显示名称<input v-model.trim="name" maxlength="80" required /></label>
        <button class="primary" :disabled="busy||!name||name===room.name">保存班级名称</button>
      </form>
    </section>
    <section class="panel">
      <div class="section-head"><h2><ClipboardList :size="18" /> 班级任务</h2><button class="primary" @click="compose"><Plus :size="17" /> 发布班级任务</button></div>
      <p v-if="!assignments.length" class="empty">暂无班级任务</p>
      <article v-for="row in assignments" :key="row.id" class="assignment-row">
        <div class="section-head"><strong>{{ row.title }}</strong><span class="pill" :class="{blue:row.state==='VISIBLE'}">{{ row.state==='VISIBLE'?'已发布':'已撤回' }}</span></div>
        <p v-if="row.notes" class="pre">{{ row.notes }}</p>
        <div class="section-head"><div class="actions"><span v-if="row.due" class="pill"><CalendarDays :size="14" /> {{ row.due }}</span><span v-if="sourceName(row)" class="pill">{{ sourceName(row) }}</span></div>
          <button v-if="row.state==='VISIBLE'" class="link danger" @click="removing=row;modalError=''">撤回任务</button>
        </div>
      </article>
    </section>
  </div>
  <ClassAiConnectionSettings v-if="room && !loading" :key="session.user?.id + ':' + session.classId" :class-id="session.classId" />
  <Dialog v-if="editing" title="发布班级任务" @close="editing=undefined">
    <form @submit.prevent="publish">
      <label>任务名称<input v-model.trim="editing.title" maxlength="140" required /></label>
      <label>任务说明<textarea v-model.trim="editing.notes" maxlength="1000" rows="4"></textarea></label>
      <label>完成日期<input v-model="editing.due" type="date" min="2000-01-01" max="2100-12-31" required /></label>
      <label>关联班级材料<select v-model="editing.materialId"><option value="">不关联材料</option><option v-for="item in available" :key="item.id" :value="item.id">{{ item.title }}</option></select></label>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
      <button class="primary" :disabled="busy||!editing.title||!editing.due">确认发布任务</button>
    </form>
  </Dialog>
  <Dialog v-if="removing" title="撤回班级任务" @close="removing=undefined">
    <p>「{{ removing.title }}」将从学生可领取的班级任务中下线。</p>
    <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
    <button class="danger-button" :disabled="busy" @click="withdraw">确认撤回任务</button>
  </Dialog>
</template>

<style scoped>
.classroom-layout{display:grid;grid-template-columns:minmax(220px,2fr) minmax(0,3fr);gap:14px;align-items:start}
.assignment-row{padding:14px 0;border-top:1px solid var(--line);overflow-wrap:anywhere}
.assignment-row p{margin:7px 0}
@media(max-width:760px){.classroom-layout{grid-template-columns:minmax(0,1fr)}}
</style>
