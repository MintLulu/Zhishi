<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ArrowUpRight, Bell, Bookmark, BookOpen, Flag, ImagePlus, Plus, RefreshCw, Reply, Sparkles, Users, X } from 'lucide-vue-next'
import { api, dateLabel, message, newId, session } from '../api'
import type { Recitation, Study } from '../types'
import type { CircleComment, CircleNotice, CirclePost, CircleSettings } from '../circle-types'
import { buildAutoResultCard } from '../../../packages/web-api/analytics'
import Dialog from '../components/Dialog.vue'
import Media from '../components/Media.vue'
import CirclePostCard from '../components/CirclePostCard.vue'
const props=defineProps<{route:string}>()
const query=new URLSearchParams(props.route.split('?')[1])
const posts=ref<CirclePost[]>([])
const mode=ref<'class'|'mine'|'bookmarks'>('class')
const tag=ref('')
const date=ref('')
const course=ref('')
const courses=ref<string[]>([])
const detail=ref<CirclePost>()
const imageViewer=ref<string>()
const editing=ref<CirclePost | null>()
const recordId=ref('')
const records=ref<{key:string;label:string;suggestedCard:string;suggestedCourse:string}[]>([])
const publishClassId=ref('')
const publishClasses=ref<{id:string;name:string}[]>([])
const classLoading=ref(false)
const classError=ref('')
const caption=ref('')
const sharedCourse=ref('')
const resultCard=ref('')
const tags=ref('')
const images=ref<string[]>([])
const comment=ref('')
const replyTo=ref<CircleComment>()
const focusedComment=ref(query.get('comment')||'')
const markers=ref(new Set<string>())
const settings=ref<CircleSettings>({likesEnabled:true,commentsEnabled:true,reportsEnabled:true})
const publishingOpen=computed(() => settings.value.publishEnabled!==false)
const inbox=ref<CircleNotice[]>([])
const inboxOpen=ref(false)
const inboxLoading=ref(false)
const inboxError=ref('')
const unread=computed(()=>inbox.value.filter(item=>!item.read).length)
const reporting=ref<{postId:string;commentId?:string}>()
const reportReason=ref('')
const reportResult=ref('')
const loading=ref(true)
const busy=ref(false)
const uploading=ref(false)
const error=ref('')
const notice=ref('')
const modalError=ref('')
const detailNotice=ref('')
const imageNotice=ref('')
let requestId=newId()
let commentId=newId()
let feedRevision=0

async function load() {
  const revision=++feedRevision
  loading.value=true;error.value=''
  const search=new URLSearchParams({mine:String(mode.value==='mine'),bookmarked:String(mode.value==='bookmarks'),tag:tag.value.trim(),date:date.value,course:course.value.trim()})
  try {const rows=await api<CirclePost[]>('/posts?'+search);if(revision===feedRevision)posts.value=rows}
  catch(e) {if(revision===feedRevision)error.value=message(e)}
  finally {if(revision===feedRevision)loading.value=false}
}
async function loadCourses(){try {courses.value=await api<string[]>('/posts/courses')}catch{}}
async function compose(post?:CirclePost) {
  modalError.value=''
  if (!post && !publishingOpen.value) { notice.value='本班已关闭公开发布。';return }
  try {
    const link = query.get('recitation') ? 'RECITATION:'+query.get('recitation') : query.get('study') ? 'STUDY:'+query.get('study') : ''
    if(!post) {
      const [recitations,studies,ownPosts]=await Promise.all([api<Recitation[]>('/recitations'),api<Study[]>('/studies'),api<CirclePost[]>('/posts?mine=true')])
      const matched=ownPosts.find(item=>item.kind+':'+item.recordId===link && item.state!=='WITHDRAWN')
      if(matched?.state==='VISIBLE') { await compose(matched); return }
      if(matched?.state==='HIDDEN') { error.value='这条记录的分享已被下架';return }
      const published=new Set(ownPosts.filter(item=>item.state!=='WITHDRAWN').map(item=>item.kind+':'+item.recordId))
      records.value=[
        ...recitations.filter(row=>row.state==='COMPLETE' || row.state==='COMPLETED').map(row=>({
          key:'RECITATION:'+row.id,
          label:row.title+' · '+dateLabel(row.updated),
          suggestedCard:buildAutoResultCard('RECITATION',row.title,'V'+row.version),
          suggestedCourse:'',
        })),
        ...studies.filter(row=>row.eligible).map(row=>{
          const mins=Math.max(1,Math.round(row.confirmedMs/60000))
          return {
            key:'STUDY:'+row.id,
            label:'自习 '+Math.floor(row.confirmedMs/1000)+' 秒 · '+dateLabel(row.updated),
            suggestedCard:buildAutoResultCard('STUDY',mins+' 分钟',row.objective||row.courseLabel||'达成学习目标'),
            suggestedCourse:row.courseLabel||'',
          }
        }),
      ].filter(item=>!published.has(item.key))
    }
    requestId=newId()
    recordId.value=records.value.some(row=>row.key===link)?link:''
    const picked=records.value.find(row=>row.key===recordId.value)
    publishClasses.value=session.classId?[{id:session.classId,name:session.classes.find(item=>item.id===session.classId)?.name||'当前班级'}]:[]
    publishClassId.value=session.classId||session.classes[0]?.id||''
    caption.value=post?.text||''
    sharedCourse.value=post?.course==='未分类'?'':post?.course||picked?.suggestedCourse||''
    resultCard.value=post?.resultCard||picked?.suggestedCard||''
    tags.value=post?.tags.join('、')||''
    imageNotice.value=''
    images.value=post?[...post.images]:[]
    editing.value=post||null
    if(!post&&recordId.value) await loadPublishClasses()
  } catch(e) {error.value=message(e)}
}
function applySuggestedCard(force=false) {
  const picked=records.value.find(row=>row.key===recordId.value)
  if(!picked) return
  if(force || !resultCard.value.trim()) resultCard.value=picked.suggestedCard
  if(!sharedCourse.value.trim() && picked.suggestedCourse) sharedCourse.value=picked.suggestedCourse
}
async function loadPublishClasses() {
  const [kind,id]=recordId.value.split(':')
  classError.value=''
  if(!kind||!id){publishClasses.value=[];return}
  classLoading.value=true
  try {
    const targets=kind==='RECITATION'
      ? await api<{id:string;name:string}[]>('/recitations/'+id+'/share-targets')
      : session.classId ? [{id:session.classId,name:session.classes.find(item=>item.id===session.classId)?.name||'当前班级'}] : []
    publishClasses.value=targets
    if(!targets.some(item=>item.id===publishClassId.value)) publishClassId.value=targets[0]?.id||''
  } catch(e) {
    classError.value=message(e)
    publishClasses.value=[]
    publishClassId.value=''
  } finally { classLoading.value=false }
}
async function selectRecord() {
  applySuggestedCard(false)
  await loadPublishClasses()
}
async function act(work:()=>Promise<void>) {
  busy.value=true;modalError.value=''
  try {await work()}
  catch(e) {modalError.value=message(e)}
  finally {busy.value=false}
}
async function save() {
  await act(async()=>{
    const [kind,id]=recordId.value.split(':')
    const body={id:requestId,kind,recordId:id,classId:publishClassId.value||session.classId,text:caption.value,course:sharedCourse.value,resultCard:resultCard.value,
      tags:tags.value.split(/[,，、]/).map(tag=>tag.trim()).filter(Boolean),images:images.value}
    const row=await api<CirclePost & {filtered?:boolean}>(editing.value?'/posts/'+editing.value.id:'/posts',editing.value?'PUT':'POST',body)
    notice.value=(editing.value?'成果已更新':'成果已发布')+(row.filtered?'，敏感内容已替换为 ***':'')
    editing.value=undefined
    detail.value=undefined
    await load()
    await loadCourses()
    if (row.state==='VISIBLE') {
      await open(row.id)
      if(row.filtered) detailNotice.value=notice.value
    }
  })
}
async function upload(event:Event) {
  const input=event.target as HTMLInputElement
  const files=Array.from(input.files||[])
  input.value=''
  uploading.value=true;modalError.value=''
  try {
    for(const file of files.slice(0,4-images.value.length)){
      const data=new FormData();data.set('file',file)
      const response=await api<{id:string,scanState:string}>('/images','POST',data)
      if(!images.value.includes(response.id)) images.value.push(response.id)
      if(response.scanState==='BLURRED') imageNotice.value='图片含敏感文字，已对整张图片做模糊处理。'
    }
  } catch(e){modalError.value=message(e)}
  finally{uploading.value=false}
}
async function open(id:string) {
  try{
    detail.value=await api('/posts/'+id);comment.value='';replyTo.value=undefined;modalError.value='';detailNotice.value='';commentId=newId()
    if(focusedComment.value) {
      await nextTick()
      document.getElementById('circle-comment-'+focusedComment.value)?.scrollIntoView({block:'nearest'})
    }
  } catch(e){await load();error.value=message(e)}
}
async function sendComment() {
  await act(async()=>{
    const sent=await api<CirclePost & {filtered?:boolean}>('/posts/'+detail.value?.id+'/comments','POST',{text:comment.value,id:commentId,replyTo:replyTo.value?.id})
    detail.value=sent;detailNotice.value=sent.filtered?'评论中的敏感内容已替换为 ***':''
    comment.value='';replyTo.value=undefined;commentId=newId();await load()
  })
}
async function setCommentVisibility(entry:CircleComment,next:'PUBLIC'|'PRIVATE') {
  if(!detail.value)return
  if(!window.confirm(next==='PRIVATE'?'设为非公开后，其他同学将看不到这条评论。继续？':'恢复公开后，本班同学可以再次看到这条评论。继续？'))return
  await act(async()=>{
    detail.value=await api('/comments/'+entry.id+'/visibility','PUT',{visibility:next})
    await load()
  })
}
async function removeComment(entry:CircleComment) {
  if(!detail.value || !window.confirm('删除这条评论？此操作不可撤销。'))return
  await act(async()=>{
    detail.value=await api('/comments/'+entry.id,'DELETE')
    await load()
  })
}
function chooseReply(entry?:CircleComment) {
  replyTo.value=entry
  commentId=newId()
  void nextTick(()=>document.getElementById('comment-input')?.focus())
}
async function mark(post:CirclePost,kind:'likes'|'bookmark') {
  if(markers.value.has(post.id))return
  markers.value.add(post.id)
  error.value='';modalError.value=''
  try {
    const result=await api<Partial<CirclePost>>('/posts/'+post.id+'/'+kind,'PUT',{enabled:kind==='likes'?!post.liked:!post.saved})
    if(detail.value?.id===post.id)Object.assign(detail.value,result)
    for(const item of posts.value)if(item.id===post.id)Object.assign(item,result)
    if(mode.value==='bookmarks' && kind==='bookmark')await load()
  } catch(e) { error.value=message(e);modalError.value=error.value }
  finally {markers.value.delete(post.id)}
}
async function loadInbox() {
  inboxLoading.value=true;inboxError.value=''
  try {inbox.value=await api<CircleNotice[]>('/notices')}
  catch(e) {inboxError.value=message(e)}
  finally {inboxLoading.value=false}
}
async function read(item:CircleNotice) {
  try {
    if(!item.read){await api('/notices/'+item.id+'/read','PUT');item.read=true}
    if(item.postId){inboxOpen.value=false;focusedComment.value=item.commentId||'';await open(item.postId)}
  }catch(e){inboxError.value=message(e)}
}
function report(postId:string,commentId?:string) {
  reporting.value={postId,commentId};reportReason.value='';reportResult.value='';modalError.value=''
}
async function sendReport() {
  const target=reporting.value
  if(!target || busy.value || reportResult.value || !reportReason.value)return
  busy.value=true
  modalError.value=''
  try {
    const result=await api<{state:string}>('/posts/'+target.postId+'/reports','POST',{commentId:target.commentId,reason:reportReason.value})
    reportResult.value=result.state==='OPEN'?'举报已提交，可在通知中查看处理结果':'该举报已处理，请到通知中查看结果'
  } catch(e) {
    modalError.value='举报提交未确认。'+message(e)
  } finally { busy.value=false }
}
async function toggleVisibility(post:CirclePost) {
  const visibility=post.visibility==='PRIVATE'?'PUBLIC':'PRIVATE'
  if(visibility==='PUBLIC'&&!window.confirm('确认向当前班级公开这条成果？'))return
  await act(async()=>{
    await api('/posts/'+post.id+'/visibility','PUT',{visibility})
    detail.value=undefined
    notice.value=visibility==='PUBLIC'?'成果已公开':'成果已设为非公开'
    await load()
  })
}
async function withdraw() {
  if(!detail.value || !window.confirm('撤回这条成果？原分享及图片链接会立即失效。'))return
  await act(async()=>{await api('/posts/'+detail.value?.id,'DELETE');detail.value=undefined;notice.value='成果已撤回';await load()})
}
function refreshOnReturn() {
  if (document.visibilityState==='visible') void load()
}
onMounted(async()=>{
  document.addEventListener('visibilitychange',refreshOnReturn)
  mode.value=query.get('mine')==='true'?'mine':query.get('bookmarked')==='true'?'bookmarks':'class'
  void Promise.allSettled([loadCourses(),loadInbox(),api<CircleSettings>('/circle/settings').then(value=>settings.value=value)])
  await load()
  const post=query.get('post')
  if(post)await open(post)
  else if(query.has('recitation')||query.has('study'))await compose()
})
onBeforeUnmount(()=>document.removeEventListener('visibilitychange',refreshOnReturn))
</script>

<template>
  <div class="circle-page">
  <div class="page-title"><div><h1>学习圈子</h1><p>分享你选择公开的学习成果，与班级同学交流。</p></div><div class="actions">
    <button class="secondary" :disabled="loading" aria-label="刷新学习圈子" @click="load"><RefreshCw :size="17" :class="{spin:loading}" /> 刷新</button>
    <button class="secondary" @click="inboxOpen=true;loadInbox()"><Bell :size="17" /> 通知<span v-if="unread" class="notice-count">{{ unread }}</span></button>
    <button v-if="publishingOpen" class="primary" @click="compose()"><Plus :size="18" /> 发布成果</button>
  </div></div>
  <p v-if="error" class="error" role="alert">{{ error }} <button class="link" @click="load">重试</button></p>
  <p v-if="notice" class="notice" role="status">{{ notice }}</p>
  <p v-if="!publishingOpen" class="muted">本班已关闭公开发布，你仍可查看自己的成果。</p>
  <section class="panel circle-panel">
    <div class="section-head"><div class="segments">
      <button :class="{chosen:mode==='class'}" @click="mode='class';load()">班级成果</button><button :class="{chosen:mode==='mine'}" @click="mode='mine';load()">我的成果</button>
      <button :class="{chosen:mode==='bookmarks'}" @click="mode='bookmarks';load()"><Bookmark :size="15" /> 我的收藏</button>
    </div></div>
    <form class="filters" @submit.prevent="load"><input v-model="course" list="circle-courses" maxlength="80" placeholder="按课程查找" aria-label="筛选课程" />
      <datalist id="circle-courses"><option v-for="name in courses" :key="name" :value="name" /></datalist>
      <input v-model="tag" placeholder="按标签查找" maxlength="24" aria-label="标签" /><input v-model="date" type="date" aria-label="发布日期" />
      <button class="filter-search">搜索</button><button v-if="tag||date||course" type="button" class="link" @click="course='';tag='';date='';load()">清除筛选</button>
    </form>
    <p v-if="loading" class="empty">正在载入成果…</p>
    <div v-else-if="!posts.length" class="empty"><Users :size="34" /><h3>{{ mode==='bookmarks'?'暂无符合条件的收藏':'暂无符合条件的成果' }}</h3><button v-if="publishingOpen && mode!=='bookmarks'" class="link" @click="compose()">发布学习成果 <ArrowUpRight :size="16" /></button></div>
    <CirclePostCard v-for="post in posts" :key="post.id" :post="post" :bookmarks-enabled="settings.bookmarksEnabled" :likes-enabled="settings.likesEnabled" :pending="markers.has(post.id) || !publishingOpen"
      @tag="tag=$event;load()" @course="course=$event;load()" @open="focusedComment='';open(post.id)" @like="mark(post,'likes')" @bookmark="mark(post,'bookmark')" />
  </section>
  <Dialog v-if="editing!==undefined" :title="editing?'编辑成果':'发布学习成果'" @close="editing=undefined">
    <form v-if="editing || records.length" @submit.prevent="save">
      <label v-if="!editing">关联有效记录<select v-model="recordId" required @change="selectRecord"><option value="" disabled>选择一条已完成的记录</option><option v-for="item in records" :key="item.key" :value="item.key">{{ item.label }}</option></select></label>
      <p v-if="!editing">发布班级 · {{ publishClasses.find(c=>c.id===publishClassId)?.name || session.classes.find(c=>c.id===session.classId)?.name }}</p>
      <label v-if="!editing">发布到班级<select v-model="publishClassId" required :disabled="classLoading||!recordId"><option value="" disabled>{{ classLoading?'正在读取可发布班级…':'请选择发布班级' }}</option><option v-for="item in publishClasses" :key="item.id" :value="item.id">{{ item.name }}</option></select></label>
      <p v-if="classError" class="error" role="alert">{{ classError }}</p>
      <label>公开文案<textarea v-model="caption" rows="5" maxlength="6000" required placeholder="写下你愿意与同学分享的收获"></textarea></label>
      <label>共享课程分类<input v-model.trim="sharedCourse" list="circle-courses" maxlength="80" placeholder="可选，留空将显示未分类" /></label>
      <label>成果卡标题<input v-model.trim="resultCard" maxlength="120" placeholder="可选，例如：能用两个例子解释概念" /></label>
      <button v-if="!editing && recordId" type="button" class="link suggest-btn" @click="applySuggestedCard(true)"><Sparkles :size="14" /> 按所选记录自动生成战报卡标题</button>
      <label>标签<input v-model="tags" placeholder="使用逗号分隔，最多 8 个" /></label>
      <div v-if="images.length" class="upload-grid"><div v-for="id in images" :key="id"><Media :id="id" /><button type="button" class="icon-button" aria-label="移除图片" @click="images=images.filter(image=>image!==id)"><X :size="16" /></button></div></div>
      <p v-if="imageNotice" class="notice" role="status">{{ imageNotice }}</p>
      <label v-if="images.length<4" class="upload-label"><ImagePlus :size="18" /> {{ uploading?'正在上传并检测…':'添加图片（PNG / JPEG）' }}<input type="file" accept="image/png,image/jpeg" multiple :disabled="uploading" @change="upload" /></label>
      <p v-if="modalError" class="error">{{ modalError }}</p>
      <button class="primary" :disabled="busy||uploading||(!editing&&(!publishClassId||classLoading))">{{ editing?'保存修改':'确认发布' }}</button>
    </form>
    <div v-else class="empty"><BookOpen :size="30" /><p>完成一次复述及自评，或保存一条有效自习记录后即可发布。</p><a class="link" href="#recite">开始复述</a></div>
  </Dialog>
  <Dialog v-if="detail && editing===undefined && !reporting" title="成果详情" @close="detail=undefined">
    <p v-if="detailNotice" class="notice" role="status">{{ detailNotice }}</p>
    <div class="post-author"><span class="avatar">{{ detail.author[0] }}</span><div><strong>{{ detail.author }}</strong><small>{{ dateLabel(detail.created) }}</small></div></div>
    <div v-if="detail.resultCard" class="detail-card"><small>{{ detail.course }} · {{ detail.kind==='STUDY'?'已核验自习':'已完成复述及自评' }}</small><strong>{{ detail.resultCard }}</strong></div>
    <p class="pre">{{ detail.text }}</p><div v-if="detail.images.length" class="post-images"><Media v-for="image in detail.images" :key="image" :id="image" :interactive="true" @open="imageViewer=image" /></div>
    <div class="actions">
      <button v-if="publishingOpen && detail.visibility!=='PRIVATE' && (settings.bookmarksEnabled!==false||detail.saved)" class="link" @click="mark(detail,'bookmark')">{{ detail.saved?'取消收藏':'收藏' }}</button>
      <template v-if="detail.mine"><button v-if="publishingOpen || detail.visibility!=='PRIVATE'" class="link" @click="toggleVisibility(detail)">{{detail.visibility==='PRIVATE'?'设为公开':'设为非公开'}}</button><button class="secondary" @click="compose(detail)">编辑成果</button><button class="link danger" @click="withdraw">撤回成果</button></template>
      <button v-else-if="publishingOpen && settings.reportsEnabled" class="link danger" @click="report(detail.id)"><Flag :size="15" /> 举报成果</button>
    </div>
    <div class="section-head subhead"><h2>评论</h2><span class="pill">{{ detail.commentCount }} 条</span></div>
    <p v-if="!detail.comments?.length" class="muted">还没有评论。</p>
    <div v-for="entry in detail.comments" :id="'circle-comment-'+entry.id" :key="entry.id" class="comment" :class="{highlight:focusedComment===entry.id}">
      <strong>{{ entry.author }}</strong> <small class="muted">{{ dateLabel(entry.created) }}</small><small v-if="entry.replyAuthor" class="reply-label">回复 {{ entry.replyAuthor }}</small>
      <p class="pre">{{ entry.text }}</p>
      <div class="actions">
        <button v-if="detail.visibility!=='PRIVATE' && publishingOpen && settings.commentsEnabled" class="link" @click="chooseReply(entry)"><Reply :size="14" /> 回复</button>
        <template v-if="entry.mine">
          <span v-if="entry.state==='HIDDEN'" class="pill">管理员已设为非公开</span>
          <button v-else class="link" @click="setCommentVisibility(entry,entry.visibility==='PRIVATE'?'PUBLIC':'PRIVATE')">{{ entry.visibility==='PRIVATE'?'恢复公开':'设为非公开' }}</button>
          <button class="link danger" @click="removeComment(entry)">删除</button>
        </template>
        <a v-if="detail.mine && !entry.mine" class="link" :href="'#plan?post='+detail.id+'&comment='+entry.id">纳入改进计划</a>
        <button v-if="settings.reportsEnabled && !entry.mine" class="link danger" @click="report(detail.id,entry.id)">举报评论</button>
      </div>
    </div>
    <form v-if="detail.visibility!=='PRIVATE' && publishingOpen && settings.commentsEnabled" @submit.prevent="sendComment">
      <p v-if="replyTo" class="reply-compose">回复 {{ replyTo.author }} <button type="button" class="link" @click="chooseReply()">取消回复</button></p>
      <label>添加评论<textarea id="comment-input" v-model="comment" rows="2" maxlength="1000" required></textarea></label>
      <button class="primary" :disabled="busy||!comment.trim()">发送评论</button>
    </form>
    <p v-else-if="detail.visibility==='PRIVATE'" class="muted">这条成果仅自己可见，不开放点赞、评论或回复。</p>
    <p v-else class="muted">本班暂未开放评论。</p>
    <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
  </Dialog>
  <Dialog v-if="imageViewer" title="查看成果配图" @close="imageViewer=undefined">
    <div class="image-viewer"><Media :id="imageViewer" /></div>
  </Dialog>
  <Dialog v-if="reporting" :title="reporting.commentId?'举报评论':'举报成果'" @close="!busy && (reporting=undefined)">
    <div v-if="reportResult">
      <p role="status">{{ reportResult }}</p>
      <button class="primary" @click="reporting=undefined">知道了</button>
    </div>
    <form v-else @submit.prevent="sendReport"><label>举报原因<textarea v-model.trim="reportReason" :disabled="busy" rows="4" maxlength="500" required></textarea></label>
      <p class="muted">举报原因仅向负责本班内容的管理人员提供。</p>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p><button class="primary" :disabled="busy||!reportReason">{{ busy?'提交中…':'提交举报' }}</button>
    </form>
  </Dialog>
  <Dialog v-if="inboxOpen" title="班级通知" @close="inboxOpen=false">
    <p v-if="inboxLoading" class="muted">正在载入通知…</p>
    <p v-if="inboxError" class="error" role="alert">{{ inboxError }}</p>
    <p v-if="!inboxLoading&&!inbox.length&&!inboxError" class="empty">暂无通知</p>
    <article v-for="item in inbox" :key="item.id" class="circle-notice">
      <div class="section-head"><strong>{{ item.title }} <span v-if="!item.read" class="pill blue">未读</span></strong><small class="muted">{{ dateLabel(item.created) }}</small></div>
      <p v-if="item.body" class="pre">{{ item.body }}</p>
      <button v-if="!item.read || item.postId" class="link" @click="read(item)">{{ item.postId?'查看讨论':'标为已读' }}</button>
    </article>
  </Dialog>
  </div>
</template>

<style scoped>
/* 配色统一走工作台主题变量（灰白底 + 青绿主色），不再使用粉紫渐变 */
.circle-page :deep(svg){stroke-width:1.7}
.circle-page .filter-search{
  display:inline-flex; align-items:center; justify-content:center; gap:8px;
  min-height:42px; padding:10px 20px; border-radius:10px;
  border:1px solid transparent; background:var(--btn-primary-bg); color:var(--btn-primary-text);
  font-size:13px; font-weight:600; box-shadow:none;
  transition:background .14s ease, color .14s ease, border-color .14s ease;
}
.circle-page .filter-search:hover{background:var(--btn-primary-hover); color:var(--btn-primary-text); border-color:transparent}
.notice-count{display:inline-grid; min-width:1.2rem; height:1.2rem; place-items:center; border-radius:20px; padding:0 4px; margin-left:5px; background:var(--brand-deep); color:#fff; font-size:.73rem; font-weight:700}
.reply-label,.reply-compose{margin-inline-start:6px; color:var(--primary)}
.highlight{border-radius:12px; padding-inline:10px; background:var(--soft)}
.circle-notice{padding:10px 0; border-bottom:1px solid var(--line); overflow-wrap:anywhere}
.circle-notice p{margin:6px 0}
.detail-card{display:grid; gap:5px; margin:12px 0; padding:12px 14px; border:1px solid var(--separator); border-left:3px solid var(--brand); border-radius:12px; background:var(--brand-soft); overflow-wrap:anywhere}
.detail-card small{color:var(--muted)}
.detail-card strong{color:var(--ink)}
.circle-page :deep(.post-images .media-button){display:block;width:100%;padding:0;border:0;border-radius:10px;background:transparent;cursor:zoom-in}
.circle-page :deep(.post-images .media-button img){width:100%;max-height:260px;object-fit:cover;border-radius:10px}
.image-viewer{display:grid;place-items:center;min-height:180px;padding:8px;background:var(--soft);border-radius:10px}
.image-viewer :deep(img){max-width:100%;max-height:min(70vh,680px);object-fit:contain}
@media (prefers-reduced-motion:reduce){.circle-page :deep(.post-card){transition:none}.circle-page :deep(.post-card:hover){transform:none}}
/* 手机端：操作按钮与成果切换标签铺满面板同宽并均分居中，避免只占左半边、右侧留白 */
@media (max-width: 760px) {
  .circle-page .page-title { flex-direction: column; align-items: stretch; gap: 12px; }
  .circle-page .page-title .actions { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; width: 100%; }
  .circle-page .page-title .actions button { width: 100%; justify-content: center; }
  .circle-page .circle-panel .section-head { display: block; }
  .circle-page .circle-panel .segments { display: flex; width: 100%; }
  .circle-page .circle-panel .segments button { flex: 1 1 0; display: inline-flex; align-items: center; justify-content: center; gap: 4px; min-height: 38px; padding: 8px 4px; }
}
</style>
