<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { CalendarDays, Check, Flag, Plus } from 'lucide-vue-next'
import { api,message,newId } from '../api'
import type { CourseItem,Plan,Task } from '../workspace'
import Dialog from '../components/Dialog.vue'
import MonthCalendar from '../components/MonthCalendar.vue'
const props=defineProps<{route:string}>()
const route=new URLSearchParams(props.route.split('?')[1])
const data=ref<Plan>()
const courses=ref<CourseItem[]>([])
type ClassTask={id:string;title:string;notes:string;due:string;materialId:string|null}
const assignments=ref<ClassTask[]>([])
const assignment=ref<ClassTask>()
const editor=ref(false)
const editing=ref<Task>()
const selected=ref(route.get('task')||'')
const day=ref('')
const tab=ref<'OPEN'|'DONE'|'ALL'>('OPEN')
const error=ref('')
const busy=ref(false)
const notice=ref('')
const source=ref(false)
const draft=ref({title:'',notes:'',due:'',priority:'NORMAL',kind:'TASK',courseId:'',parentId:'',id:''})
const tasks=computed(()=>data.value?.tasks||[])
const roots=computed(()=>tasks.value.filter(item=>!item.parentId && (selected.value===item.id||(
  (!day.value||item.due===day.value)&&(tab.value==='ALL'||Boolean(item.done)===(tab.value==='DONE'))))))
const dateCounts=computed(()=>tasks.value.reduce<Record<string,number>>((counts,item)=>{
  if(item.due)counts[item.due]=(counts[item.due]||0)+1
  return counts
},{}))
const exams=computed(()=>tasks.value.filter(task=>task.kind==='EXAM'&&!task.done&&task.due&&data.value&&task.due>=data.value.today)
  .sort((a,b)=>(a.due||'').localeCompare(b.due||'')).slice(0,3))
const joined=(item:ClassTask)=>tasks.value.find(task=>task.sourceKind==='CLASS'&&task.sourceId===item.id)
const children=(item:Task)=>tasks.value.filter(row=>row.parentId===item.id)
const dueIn=(value:string|null)=>Math.round((Date.parse(value||'')-Date.parse(data.value?.today||''))/86400000)
async function load() {
  try {[data.value,courses.value,assignments.value]=await Promise.all([
    api<Plan>('/learning-plan'),api<CourseItem[]>('/library/courses'),api<ClassTask[]>('/learning-plan/assignments'),
  ])}
  catch(e){error.value=message(e)}
}
function edit(item?:Task,parent?:Task) {
  source.value=false
  assignment.value=undefined
  editing.value=item
  draft.value={title:item?.title||'',notes:item?.notes||'',due:item?.due||day.value,priority:item?.priority||'NORMAL',
    kind:item?.kind||'TASK',courseId:item?.courseId||parent?.courseId||'',parentId:parent?.id||'',id:item?.id||newId()}
  editor.value=true;error.value=''
}
function addAssignment(item:ClassTask) {
  edit()
  assignment.value=item
  draft.value.title=item.title;draft.value.notes=item.notes;draft.value.due=item.due
}
async function act(work:()=>Promise<void>) {
  busy.value=true;error.value='';notice.value=''
  try{await work()}catch(e){error.value=message(e)}finally{busy.value=false}
}
async function save() {
  await act(async()=>{
    const item=editing.value
    const origin=assignment.value?{assignmentId:assignment.value.id}:source.value
      ?{reviewId:route.get('review')||'',postId:route.get('post')||'',commentId:route.get('comment')||''}:{}
    const result=await api<Task>(item?'/learning-plan/'+item.id:'/learning-plan',item?'PUT':'POST',
      {...draft.value,...origin,revision:item?.revision,done:Boolean(item?.done)})
    editor.value=false;selected.value=result.id;notice.value='计划已保存';await load()
  })
}
function toggle(item:Task) {
  return act(async()=>{await api('/learning-plan/'+item.id,'PUT',{...item,courseId:item.courseId||'',due:item.due||'',done:!item.done});await load()})
}
async function remove(item:Task) {
  if(!window.confirm('删除这项计划及其子任务？'))return
  await act(async()=>{await api('/learning-plan/'+item.id,'DELETE');await load()})
}
onMounted(async()=>{
  await load()
  if(route.has('review')||route.has('comment')){
    edit();source.value=true
    draft.value.title=route.has('review')?'复习薄弱知识点':'练习同伴反馈中的问题'
    draft.value.priority='HIGH'
    draft.value.due=data.value?.today||''
  }
})
</script>
<template>
  <div class="page-title"><div><h1>学习计划</h1><p>安排任务、考试和复习，把下一步放到日程上。</p></div><button class="primary" @click="edit()"><Plus :size="17" /> 新建计划</button></div>
  <p v-if="error && !editor" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
  <p v-if="notice" class="notice" role="status">{{ notice }}</p>
  <div class="planner-grid">
    <section class="panel">
      <div class="section-head"><h2>{{ day||'任务列表' }}</h2><button v-if="day" class="link" @click="day='';selected=''">查看所有日期</button></div>
      <div class="segments"><button v-for="option in [{code:'OPEN' as const,label:'待完成'},{code:'DONE' as const,label:'已完成'},{code:'ALL' as const,label:'全部'}]" :key="option.code" :class="{chosen:tab===option.code}" @click="tab=option.code;selected=''">{{ option.label }}</button></div>
      <p v-if="!data" class="empty">正在载入计划…</p><p v-else-if="!roots.length" class="empty"><CalendarDays :size="27" /> 当前没有匹配计划。</p>
      <article v-for="task in roots" :key="task.id" class="plan-task" :class="{highlight:selected===task.id}">
        <div class="plan-line"><button class="task-check" :aria-label="(task.done?'重开 ':'完成 ')+task.title" :aria-pressed="!!task.done" :disabled="busy" @click="toggle(task)"><Check v-if="task.done" :size="15" /></button><div><strong>{{ task.title }}</strong><p class="muted">{{ [task.course,task.due,task.kind==='EXAM'?'考试':null].filter(Boolean).join(' · ') }}</p></div><span v-if="task.priority==='HIGH'" class="pill amber"><Flag :size="13" /> 高优先级</span></div>
        <p v-if="task.notes" class="muted pre">{{ task.notes }}</p>
        <div v-for="child in children(task)" :key="child.id" class="plan-child"><button class="task-check" :aria-label="(child.done?'重开 ':'完成 ')+child.title" :aria-pressed="!!child.done" :disabled="busy" @click="toggle(child)"><Check v-if="child.done" :size="15" /></button><span>{{ child.title }}</span><button class="link" @click="edit(child)">编辑</button></div>
        <div class="actions"><button class="link" @click="edit(task)">编辑</button><button v-if="!task.done&&task.kind==='TASK'" class="link" @click="edit(undefined,task)">加子任务</button>
          <a v-if="task.sourceKind==='REVIEW'" class="link" :href="'#recite?review='+task.sourceId+'&task='+task.id">开始复习</a>
          <a v-else class="link" :href="'#recite?task='+task.id">去复述</a>
          <a class="link" :href="'#focus?task='+task.id">开始专注</a>
          <a v-if="task.recitationId" class="link" :href="'#recite?record='+task.recitationId">查看关联复述</a>
          <a v-if="task.studyId" class="link" :href="'#focus?record='+task.studyId">查看关联自习</a>
          <a v-if="task.sourceKind==='FEEDBACK'" class="link" :href="'#circle?post='+task.sourcePost">查看同伴反馈</a>
        </div>
      </article>
    </section>
    <aside class="planner-aside">
      <section v-if="data" class="panel"><h2>计划日历</h2><MonthCalendar :today="data.today" :entries="dateCounts" :selected="day" @pick="day=$event;selected='';tab='ALL'" /></section>
      <section class="panel"><h2>考试倒计时</h2><p v-if="!exams.length" class="muted">添加考试及日期后，这里会显示倒计时。</p><div v-for="exam in exams" :key="exam.id" class="progress-row"><span>{{ exam.title }}</span><strong>{{ dueIn(exam.due)===0?'今天':dueIn(exam.due)+' 天' }}</strong></div></section>
      <section class="panel"><div class="section-head"><h2>班级任务</h2></div><p v-if="!assignments.length" class="muted">暂无已发布的班级任务。</p>
        <article v-for="item in assignments.slice(0,10)" :key="item.id" class="plan-task"><strong>{{ item.title }}</strong><p class="muted">{{ item.due }} 到期</p><p v-if="item.notes" class="pre muted">{{ item.notes }}</p>
          <div class="actions"><button v-if="!joined(item)" class="link" @click="addAssignment(item)">加入个人计划</button><button v-else class="link" @click="selected=joined(item)?.id||'';day=''">查看个人任务</button><a v-if="item.materialId" class="link" :href="'#recite?material='+item.materialId">查看材料</a></div>
        </article>
      </section>
    </aside>
  </div>
  <Dialog v-if="editor" :title="editing?'编辑计划':draft.parentId?'添加子任务':'新建计划'" @close="editor=false">
    <form @submit.prevent="save">
      <p v-if="source||assignment" class="muted">{{ assignment?'这份班级任务会加入你的私人计划。':'此计划会关联你的复习任务或同班公开反馈。' }}</p>
      <label>任务名称<input v-model.trim="draft.title" maxlength="140" required /></label>
      <label v-if="!draft.parentId&&!editing">类型<select v-model="draft.kind"><option value="TASK">学习任务</option><option value="EXAM">考试</option></select></label>
      <div class="field-pair"><label>截止日期<input v-model="draft.due" type="date" :required="draft.kind==='EXAM'" /></label><label>优先级<select v-model="draft.priority"><option value="HIGH">高</option><option value="NORMAL">普通</option><option value="LOW">低</option></select></label></div>
      <label>课程<select v-model="draft.courseId"><option value="">选择课程（可选）</option><option v-for="course in courses" :key="course.id" :value="course.id">{{ course.title }}</option></select></label>
      <label>备注<textarea v-model="draft.notes" rows="3" maxlength="1000"></textarea></label>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <div class="actions"><button class="primary" :disabled="busy">保存计划</button><button v-if="editing" type="button" class="link danger" :disabled="busy" @click="remove(editing);editor=false">删除计划</button></div>
    </form>
  </Dialog>
</template>
