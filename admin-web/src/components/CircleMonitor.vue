<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Activity, AlertTriangle, Eye, Flag, Hash, MessageCircle, RefreshCw, TrendingUp } from 'lucide-vue-next'
import ActivityChart from './ActivityChart.vue'
import { api, currentClassDisabled, dateLabel, message, session } from '../api/client'
import type { ClassActivity, Post } from '../types'
import type { CircleReport } from '../circle-types'

const props=defineProps<{classId:string}>()
const emit=defineEmits<{openReports:[]}>()

type Stats={posts:number;comments:number;students:number;enabled:number}
const stats=ref<Stats>({posts:0,comments:0,students:0,enabled:0})
const activity=ref<ClassActivity>({days:[],courses:[]})
const reports=ref<CircleReport[]>([])
const posts=ref<Post[]>([])
const loading=ref(true)
const refreshing=ref(false)
const error=ref('')
let request=0

async function load(){
  const current=++request
  loading.value=true;error.value=''
  try{
    const [totals,trend,reportRows,postRows]=await Promise.all([
      api<Stats>('/admin/stats'),
      api<ClassActivity>('/admin/activity?days=7'),
      api<CircleReport[]>('/admin/reports'),
      api<Post[]>('/admin/posts'),
    ])
    if(current===request){stats.value=totals;activity.value=trend;reports.value=reportRows;posts.value=postRows}
  }catch(e){if(current===request)error.value=message(e)}
  finally{if(current===request)loading.value=false;refreshing.value=false}
}
function refresh(){if(!refreshing.value){refreshing.value=true;void load()}}
watch(()=>props.classId,()=>void load(),{immediate:true})

const openReports=computed(()=>reports.value.filter(row=>row.state==='OPEN'))
const hiddenPosts=computed(()=>posts.value.filter(row=>row.state==='HIDDEN'||row.state==='WITHDRAWN').length)
const privatePosts=computed(()=>posts.value.filter(row=>row.visibility==='PRIVATE').length)
const posts7=computed(()=>activity.value.days.reduce((sum,row)=>sum+row.posts,0))
const comments7=computed(()=>activity.value.days.reduce((sum,row)=>sum+row.comments,0))
const reportRate=computed(()=>stats.value.posts?Math.round(openReports.value.length/stats.value.posts*100):0)
const chartDays=computed(()=>activity.value.days.map(row=>row.day))
const chartMetrics=computed(()=>[
  {key:'posts',label:'成果发布',unit:'条',values:activity.value.days.map(row=>row.posts)},
  {key:'comments',label:'讨论评论',unit:'条',values:activity.value.days.map(row=>row.comments)},
])
const tagTopics=computed(()=>{
  const counts=new Map<string,number>()
  for(const post of posts.value) for(const tag of post.tags||[]) counts.set(tag,(counts.get(tag)||0)+1)
  return [...counts.entries()].sort((a,b)=>b[1]-a[1]||a[0].localeCompare(b[0],'zh-CN')).slice(0,8).map(([name,count])=>({name,count}))
})
const courseTopics=computed(()=>{
  const counts=new Map<string,number>()
  for(const post of posts.value) {const course=post.course||'未分类';counts.set(course,(counts.get(course)||0)+1)}
  return [...counts.entries()].sort((a,b)=>b[1]-a[1]||a[0].localeCompare(b[0],'zh-CN')).slice(0,5).map(([name,count])=>({name,count}))
})
const attentionReports=computed(()=>openReports.value.slice(0,5))
</script>

<template>
  <section class="circle-monitor">
    <div class="monitor-head">
      <div>
        <div class="monitor-kicker"><Activity :size="15" /> 班级舆情观察台</div>
        <h2>学习圈子运营总览</h2>
        <p class="muted">用真实发布、讨论、举报和处置数据观察班级内容生态，不把推测当成情绪结论。</p>
      </div>
      <button class="secondary monitor-refresh" type="button" :disabled="loading||refreshing" @click="refresh"><RefreshCw :size="15" :class="{spin:refreshing}" /> 刷新监控</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
    <div v-if="loading" class="panel empty monitor-loading">正在读取当前班级的圈子运营数据…</div>
    <template v-else>
      <div class="monitor-kpis">
        <article class="monitor-kpi"><span class="monitor-icon cyan"><Eye :size="18" /></span><div><strong>{{ stats.posts }}</strong><small>当前公开成果</small></div></article>
        <article class="monitor-kpi"><span class="monitor-icon violet"><TrendingUp :size="18" /></span><div><strong>{{ posts7 }}</strong><small>近 7 天新增成果</small></div></article>
        <article class="monitor-kpi"><span class="monitor-icon blue"><MessageCircle :size="18" /></span><div><strong>{{ comments7 }}</strong><small>近 7 天讨论评论</small></div></article>
        <article class="monitor-kpi" :class="{danger:openReports.length}"><span class="monitor-icon amber"><Flag :size="18" /></span><div><strong>{{ openReports.length }}</strong><small>待处理举报 · {{ reportRate }}%</small></div></article>
        <article class="monitor-kpi"><span class="monitor-icon slate"><AlertTriangle :size="18" /></span><div><strong>{{ hiddenPosts }}</strong><small>已下架或撤回成果</small></div></article>
      </div>

      <div class="monitor-grid">
        <ActivityChart title="讨论趋势" :days="chartDays" :metrics="chartMetrics" />
        <section class="panel monitor-panel attention-panel">
          <div class="section-head"><div><h3>需要关注</h3><p class="muted">按待处理举报优先展示</p></div><span class="pill" :class="{amber:openReports.length}">{{ openReports.length }} 项</span></div>
          <p v-if="!attentionReports.length" class="empty compact-empty">当前没有待处理举报，内容治理队列保持清空。</p>
          <article v-for="row in attentionReports" :key="row.id" class="attention-row">
            <div class="attention-title"><Flag :size="15" /><strong>{{ row.targetKind==='COMMENT'?'评论举报':'成果举报' }}</strong><time>{{ dateLabel(row.created) }}</time></div>
            <p>{{ row.reason }}</p>
          </article>
          <button v-if="openReports.length" class="link monitor-action" type="button" @click="emit('openReports')">进入举报管理 →</button>
        </section>
      </div>

      <div class="monitor-grid lower">
        <section class="panel monitor-panel">
          <div class="section-head"><div><h3>热门话题</h3><p class="muted">根据当前成果中的标签统计</p></div><Hash :size="18" class="muted" /></div>
          <p v-if="!tagTopics.length" class="empty compact-empty">暂时没有足够的标签数据。</p>
          <div v-else class="topic-list"><span v-for="topic in tagTopics" :key="topic.name" class="topic-chip"><Hash :size="13" />{{ topic.name }}<b>{{ topic.count }}</b></span></div>
        </section>
        <section class="panel monitor-panel">
          <div class="section-head"><div><h3>课程讨论分布</h3><p class="muted">当前成果按课程聚合</p></div><span class="muted">{{ posts.length }} 条样本</span></div>
          <p v-if="!courseTopics.length" class="empty compact-empty">暂无课程讨论数据。</p>
          <ol v-else class="course-list"><li v-for="(course,index) in courseTopics" :key="course.name"><span class="rank">{{ index+1 }}</span><span class="course-name">{{ course.name }}</span><strong>{{ course.count }} 条</strong><span class="course-bar"><i :style="{width:(course.count/courseTopics[0].count*100)+'%'}"></i></span></li></ol>
        </section>
        <section class="panel monitor-panel">
          <div class="section-head"><div><h3>内容结构</h3><p class="muted">帮助管理员判断运营动作</p></div><AlertTriangle :size="18" class="muted" /></div>
          <dl class="structure-list"><div><dt>私密成果</dt><dd>{{ privatePosts }} 条</dd></div><div><dt>配图成果</dt><dd>{{ posts.filter(row=>row.images?.length).length }} 条</dd></div><div><dt>启用学生</dt><dd>{{ stats.enabled }} 人</dd></div></dl>
          <p class="monitor-footnote">数据只用于班级运营观察；下架、删除和举报处理仍需在对应治理页面确认原因。</p>
        </section>
      </div>
    </template>
  </section>
</template>

<style scoped>
.circle-monitor{display:grid;gap:14px;margin-bottom:16px}
.monitor-head{display:flex;justify-content:space-between;gap:16px;align-items:flex-start;padding:4px 2px}
.monitor-kicker{display:flex;align-items:center;gap:7px;color:var(--brand-deep-2);font-size:12px;font-weight:700;margin-bottom:5px}
.monitor-head h2{margin:0;font-size:22px;letter-spacing:-.02em}
.monitor-head p{margin:6px 0 0;max-width:680px}
.monitor-refresh{white-space:nowrap}
.monitor-loading{padding:28px;text-align:center}
.monitor-kpis{display:grid;grid-template-columns:repeat(5,minmax(0,1fr));gap:10px}
.monitor-kpi{display:flex;gap:11px;align-items:center;padding:15px;border:1px solid var(--separator);border-radius:var(--radius-card);background:var(--bg-card);min-width:0;box-shadow:var(--shadow-card)}
.monitor-kpi.danger{border-color:rgba(255,59,48,.35)}
.monitor-kpi strong{display:block;font-size:23px;line-height:1;font-variant-numeric:tabular-nums;color:var(--brand-deep)}
.monitor-kpi small{display:block;margin-top:6px;color:var(--text-secondary);font-size:12px;white-space:nowrap}
.monitor-icon{width:34px;height:34px;border-radius:10px;display:grid;place-items:center;flex:0 0 auto;background:var(--brand-soft);color:var(--brand-deep-2)}
.monitor-icon.cyan,.monitor-icon.violet,.monitor-icon.blue,.monitor-icon.amber,.monitor-icon.slate{background:var(--brand-soft);color:var(--brand-deep-2)}
.monitor-grid{display:grid;grid-template-columns:minmax(0,1.35fr) minmax(300px,.85fr);gap:14px;align-items:stretch}
.monitor-grid.lower{grid-template-columns:repeat(3,minmax(0,1fr))}
.monitor-panel{padding:16px}
.monitor-panel h3{margin:0;font-size:16px;color:var(--text-primary)}
.monitor-panel .section-head{margin-bottom:10px}
.compact-empty{padding:18px 4px;text-align:center}
.attention-row{padding:10px 0;border-top:1px solid var(--separator)}
.attention-title{display:flex;align-items:center;gap:7px;color:var(--text-primary)}
.attention-title svg{color:var(--warning)}
.attention-title time{margin-left:auto;color:var(--text-secondary);font-size:12px}
.attention-row p{margin:6px 0 0;color:var(--text-secondary);font-size:13px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.monitor-action{display:block;margin-top:10px}
.topic-list{display:flex;flex-wrap:wrap;gap:8px}
.topic-chip{display:inline-flex;align-items:center;gap:4px;padding:7px 9px;border-radius:8px;background:var(--bg-subtle);color:var(--text-primary);font-size:13px}
.topic-chip svg{color:var(--brand-deep-2)}
.topic-chip b{font-variant-numeric:tabular-nums;color:var(--text-secondary);font-size:12px}
.course-list{list-style:none;margin:0;padding:0;display:grid;gap:10px}
.course-list li{display:grid;grid-template-columns:22px minmax(0,1fr) auto;gap:7px;align-items:center;font-size:13px}
.rank{color:var(--text-secondary);font-variant-numeric:tabular-nums}
.course-name{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.course-list strong{font-size:12px;color:var(--text-secondary);font-variant-numeric:tabular-nums}
.course-bar{grid-column:2/-1;height:5px;border-radius:99px;background:var(--ring-track);overflow:hidden}
.course-bar i{display:block;height:100%;border-radius:inherit;background:var(--ring-fill)}
.structure-list{display:grid;gap:9px;margin:0}
.structure-list div{display:flex;justify-content:space-between;gap:12px;padding-bottom:8px;border-bottom:1px solid var(--separator)}
.structure-list dt{color:var(--text-secondary)}
.structure-list dd{margin:0;font-weight:700;font-variant-numeric:tabular-nums}
.monitor-footnote{margin:12px 0 0;color:var(--text-secondary);font-size:12px;line-height:1.55}
@media(max-width:1100px){.monitor-kpis{grid-template-columns:repeat(3,minmax(0,1fr))}.monitor-grid.lower{grid-template-columns:repeat(2,minmax(0,1fr))}}
@media(max-width:760px){.monitor-head{display:block}.monitor-refresh{margin-top:12px}.monitor-kpis,.monitor-grid,.monitor-grid.lower{grid-template-columns:minmax(0,1fr)}.monitor-kpi small{white-space:normal}}
</style>
