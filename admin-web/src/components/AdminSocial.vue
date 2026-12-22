<script setup lang="ts">
import { ref, watch } from 'vue'
import { BellRing, Flag, Plus, RefreshCw, SlidersHorizontal } from 'lucide-vue-next'
import { api, currentClassDisabled, dateLabel, message, newId } from '../api/client'
import type { CircleReport, CircleSettings, ClassAnnouncement } from '../circle-types'
import Dialog from './Dialog.vue'

const props=defineProps<{view:'reports'|'class'}>()
const emit=defineEmits<{openPost:[string]}>()
const reports=ref<CircleReport[]>([])
const announcements=ref<ClassAnnouncement[]>([])
const settings=ref<CircleSettings>()
const settingReason=ref('')
const draft=ref<{id:string;title:string;body:string}>()
const chosen=ref<{row:CircleReport;action:'HIDE'|'DELETE'|'DISMISS'}>()
const withdraw=ref<ClassAnnouncement>()
const reason=ref('')
const loading=ref(true)
const busy=ref(false)
const error=ref('')
const modalError=ref('')
const notice=ref('')
const states={OPEN:'待处理',HIDDEN:'已下架',DELETED:'已删除',DISMISSED:'已结束'}
let loadNumber=0

async function load() {
  const current=++loadNumber
  loading.value=true;error.value=''
  try {
    if(props.view==='reports'){
      const rows=await api<CircleReport[]>('/admin/reports')
      if(current===loadNumber)reports.value=rows
    }else{
      const [rows,config]=await Promise.all([api<ClassAnnouncement[]>('/admin/announcements'),api<CircleSettings>('/admin/settings')])
      if(current===loadNumber){announcements.value=rows;settings.value=config}
    }
  }catch(e){if(current===loadNumber)error.value=message(e)}
  finally{if(current===loadNumber)loading.value=false}
}
async function change(work:()=>Promise<void>,form=false) {
  const destination=form?error:modalError
  destination.value='';notice.value='';busy.value=true
  try{await work()}
  catch(e){destination.value=message(e)}
  finally{busy.value=false}
}
function compose(){
  if(currentClassDisabled.value)return
  modalError.value=''
  draft.value={id:newId(),title:'',body:''}
}
async function publish(){
  if(currentClassDisabled.value||busy.value)return
  await change(async()=>{
    const sent=await api<{filtered?:boolean}>('/admin/announcements','POST',draft.value)
    draft.value=undefined;notice.value=sent.filtered?'班级公告已发送，敏感内容已替换为 ***':'班级公告已发送';await load()
  })
}
async function remove(){
  if(currentClassDisabled.value)return
  await change(async()=>{
    await api('/admin/announcements/'+withdraw.value?.id,'DELETE')
    withdraw.value=undefined;notice.value='公告已撤回';await load()
  })
}
function resolve(row:CircleReport,action:'HIDE'|'DELETE'|'DISMISS'){
  if(currentClassDisabled.value)return
  chosen.value={row,action};reason.value='';modalError.value=''
}
async function saveDecision(){
  if(currentClassDisabled.value)return
  const target=chosen.value
  if(!target)return
  await change(async()=>{
    await api('/admin/reports/'+target.row.id+'/resolve','PUT',{action:target.action,reason:reason.value})
    chosen.value=undefined;notice.value='举报处理已保存，学生会收到通知';await load()
  })
}
async function saveSettings(){
  if(currentClassDisabled.value)return
  const before=settings.value
  if(!before)return
  await change(async()=>{
    settings.value=await api('/admin/settings','PUT',{...before,reason:settingReason.value})
    settingReason.value='';notice.value='圈子配置已保存'
  },true)
}
watch(()=>props.view,()=>{notice.value='';void load()},{immediate:true})
</script>

<template>
  <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
  <p v-if="notice" class="notice" role="status">{{ notice }}</p>
  <p v-if="loading" class="panel empty">正在载入…</p>
  <section v-else-if="view==='reports'" class="panel">
    <div class="section-head"><h2><Flag :size="18" /> 举报队列</h2><div class="actions"><span class="pill">{{ reports.filter(item=>item.state==='OPEN').length }} 项待处理</span><button class="secondary" :disabled="loading" aria-label="刷新举报队列" @click="load"><RefreshCw :size="15" :class="{spin:loading}" /> 刷新</button></div></div>
    <p v-if="!reports.length" class="empty">暂无举报</p>
    <article v-for="row in reports" :key="row.id" class="governance-row">
      <div class="section-head"><strong>{{ row.targetKind==='COMMENT'?'评论举报':'成果举报' }} · {{ dateLabel(row.created) }}</strong><span class="pill" :class="{amber:row.state==='OPEN'}">{{ states[row.state] }}</span></div>
      <p class="pre">{{ row.reason }}</p>
      <details v-if="row.excerpt"><summary>查看被举报的公开内容</summary><p class="pre">{{ row.excerpt }}</p></details>
      <p v-else class="muted">{{ row.postId ? '对应成果已撤回（保留审核附件）。' : '对应成果已撤回。' }}</p>
      <p v-if="row.resolution" class="muted pre">{{ row.resolution }}</p>
      <div class="actions">
        <button v-if="row.postId" class="link" @click="emit('openPost',row.postId)">查看成果与讨论</button>
        <template v-if="row.state==='OPEN' && !currentClassDisabled"><button class="secondary" @click="resolve(row,'DISMISS')">驳回举报</button><button v-if="row.postId && !row.withdrawn" class="secondary" @click="resolve(row,'HIDE')">下架内容</button><button v-if="row.postId" class="danger-button" @click="resolve(row,'DELETE')">删除内容</button></template>
      </div>
    </article>
  </section>
  <div v-else class="governance-grid">
    <section class="panel">
      <div class="section-head"><h2><BellRing :size="18" /> 班级公告</h2><div class="actions"><button class="secondary" :disabled="loading" aria-label="刷新班级公告" @click="load"><RefreshCw :size="15" :class="{spin:loading}" /> 刷新</button><button class="primary" :disabled="currentClassDisabled" @click="compose"><Plus :size="17" /> 发布公告</button></div></div>
      <p v-if="!announcements.length" class="empty">暂无公告</p>
      <article v-for="row in announcements" :key="row.id" class="governance-row">
        <div class="section-head"><strong>{{ row.title }}</strong><span class="pill">{{ row.visible?'已发布':'已撤回' }}</span></div>
        <p class="pre">{{ row.body }}</p>
        <div class="section-head"><small class="muted">{{ dateLabel(row.created) }}</small><button v-if="row.visible && !currentClassDisabled" class="link danger" @click="withdraw=row;modalError=''">撤回公告</button></div>
      </article>
    </section>
    <section class="panel">
      <div class="section-head"><h2><SlidersHorizontal :size="18" /> 圈子配置</h2></div>
      <form v-if="settings" @submit.prevent="saveSettings">
        <label class="setting-row"><input :disabled="currentClassDisabled" v-model="settings.publishEnabled" type="checkbox" /> 允许向本班公开成果和评论</label>
        <label class="setting-row"><input :disabled="currentClassDisabled" v-model="settings.likesEnabled" type="checkbox" /> 允许新点赞</label>
        <label class="setting-row"><input :disabled="currentClassDisabled" v-model="settings.commentsEnabled" type="checkbox" /> 允许评论及回复</label>
        <label class="setting-row"><input :disabled="currentClassDisabled" v-model="settings.reportsEnabled" type="checkbox" /> 允许提交举报</label>
        <label class="setting-row"><input :disabled="currentClassDisabled" v-model="settings.bookmarksEnabled" type="checkbox" /> 允许收藏</label>
        <label v-if="!currentClassDisabled">变更原因<input v-model.trim="settingReason" maxlength="500" required /></label>
        <button v-if="!currentClassDisabled" class="primary" :disabled="busy||!settingReason">保存圈子配置</button>
      </form>
    </section>
  </div>
  <Dialog v-if="draft" title="发布班级公告" @close="draft=undefined">
    <form @submit.prevent="publish">
      <label>公告标题<input v-model.trim="draft.title" maxlength="100" required /></label>
      <label>公告正文<textarea v-model.trim="draft.body" maxlength="2000" rows="4" required></textarea></label>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
      <button class="primary" :disabled="busy||!draft.title||!draft.body">发送公告</button>
    </form>
  </Dialog>
  <Dialog v-if="withdraw" title="撤回班级公告" @close="withdraw=undefined">
    <p>撤回后学生的通知列表将隐藏「{{ withdraw.title }}」。</p>
    <p v-if="modalError" class="error" role="alert">{{ modalError }}</p><button class="danger-button" :disabled="busy" @click="remove">确认撤回</button>
  </Dialog>
  <Dialog v-if="chosen" :title="chosen.action==='HIDE'?'下架举报内容':chosen.action==='DELETE'?'删除举报内容':'驳回举报'" @close="chosen=undefined">
    <form @submit.prevent="saveDecision"><label>处理原因<textarea v-model.trim="reason" maxlength="500" rows="4" required></textarea></label>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p><button class="primary" :disabled="busy||!reason">确认处理</button>
    </form>
  </Dialog>
</template>

<style scoped>
.governance-grid{display:grid;grid-template-columns:minmax(0,3fr) minmax(240px,2fr);gap:14px;align-items:stretch}
.governance-row{padding:14px 0;border-top:1px solid var(--line);overflow-wrap:anywhere}
.governance-row p{margin:7px 0}
.setting-row{display:flex;gap:8px;align-items:center;padding:6px 0}
@media(max-width:760px){.governance-grid{grid-template-columns:minmax(0,1fr)}}
</style>
