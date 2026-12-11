<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { ArrowUpRight, Bell, Bookmark, BookOpen, Flag, ImagePlus, Plus, Reply, Search, Sparkles, Users, X } from 'lucide-vue-next'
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
const loading=ref(true)
const busy=ref(false)
const uploading=ref(false)
const error=ref('')
const notice=ref('')
const modalError=ref('')
const detailNotice=ref('')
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
        ...recitations.filter(row=>row.state==='COMPLETE').map(row=>({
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
    const row=await api<CirclePost>(editing.value?'/posts/'+editing.value.id:'/posts',editing.value?'PUT':'POST',body)
    notice.value=editing.value?'成果已更新':'成果已发布'
    editing.value=undefined
    detail.value=undefined
    await load()
    await loadCourses()
    if (row.state==='VISIBLE') await open(row.id)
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
      const response=await api<{id:string}>('/images','POST',data)
      images.value.push(response.id)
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
    detail.value=await api('/posts/'+detail.value?.id+'/comments','POST',{text:comment.value,id:commentId,replyTo:replyTo.value?.id})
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
  reporting.value={postId,commentId};reportReason.value='';modalError.value=''
}
async function sendReport() {
  const target=reporting.value
  if(!target)return
  await act(async()=>{
    await api('/posts/'+target.postId+'/reports','POST',{commentId:target.commentId,reason:reportReason.value})
    reporting.value=undefined
    detailNotice.value='举报已提交，可在通知中查看处理结果'
  })
}
async function setVisibility(next:'PUBLIC'|'PRIVATE') {
  if(!detail.value)return
  if(!window.confirm(next==='PRIVATE'?'设为非公开后，其他同学将看不到这条成果。继续？':'恢复公开后，本班同学可以再次看到这条成果。继续？'))return
  await act(async()=>{
    detail.value=await api('/posts/'+detail.value?.id+'/visibility','PUT',{visibility:next})
    notice.value=next==='PRIVATE'?'成果已设为非公开':'成果已恢复公开'
    await load()
  })
}
async function withdraw() {
  if(!detail.value || !window.confirm('撤回这条成果？原分享及图片链接会立即失效。'))return
  await act(async()=>{await api('/posts/'+detail.value?.id,'DELETE');detail.value=undefined;notice.value='成果已撤回';await load()})
}
onMounted(async()=>{
  mode.value=query.get('mine')==='true'?'mine':query.get('bookmarked')==='true'?'bookmarks':'class'
  void Promise.allSettled([loadCourses(),loadInbox(),api<CircleSettings>('/circle/settings').then(value=>settings.value=value)])
  await load()
  const post=query.get('post')
  if(post)await open(post)
  else if(query.has('recitation')||query.has('study'))await compose()
})
</script>

<template>
  <div class="circle-page">
  <div class="page-title"><div><h1>学习圈子</h1><p>分享你选择公开的学习成果，与班级同学交流。</p></div><div class="actions">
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
      <button class="secondary"><Search :size="17" /> 搜索</button><button v-if="tag||date||course" type="button" class="link" @click="course='';tag='';date='';load()">清除筛选</button>
    </form>
    <p v-if="loading" class="empty">正在载入成果…</p>
    <div v-else-if="!posts.length" class="empty"><Users :size="34" /><h3>{{ mode==='bookmarks'?'暂无符合条件的收藏':'暂无符合条件的成果' }}</h3><button v-if="publishingOpen && mode!=='bookmarks'" class="link" @click="compose()">发布学习成果 <ArrowUpRight :size="16" /></button></div>
    <CirclePostCard v-for="post in posts" :key="post.id" :post="post" :likes-enabled="settings.likesEnabled" :pending="markers.has(post.id) || !publishingOpen"
      @tag="tag=$event;load()" @course="course=$event;load()" @open="focusedComment='';open(post.id)" @like="mark(post,'likes')" @bookmark="mark(post,'bookmark')" />
  </section>
  <Dialog v-if="editing!==undefined" :title="editing?'编辑成果':'发布学习成果'" @close="editing=undefined">
    <form v-if="editing || records.length" @submit.prevent="save">
      <label v-if="!editing">关联有效记录<select v-model="recordId" required @change="selectRecord"><option value="" disabled>选择一条已完成的记录</option><option v-for="item in records" :key="item.key" :value="item.key">{{ item.label }}</option></select></label>
      <label v-if="!editing">发布到班级<select v-model="publishClassId" required :disabled="classLoading||!recordId"><option value="" disabled>{{ classLoading?'正在读取可发布班级…':'请选择发布班级' }}</option><option v-for="item in publishClasses" :key="item.id" :value="item.id">{{ item.name }}</option></select></label>
      <p v-if="classError" class="error" role="alert">{{ classError }}</p>
      <label>公开文案<textarea v-model="caption" rows="5" maxlength="6000" required placeholder="写下你愿意与同学分享的收获"></textarea></label>
      <label>共享课程分类<input v-model.trim="sharedCourse" list="circle-courses" maxlength="80" placeholder="可选，留空将显示未分类" /></label>
      <label>成果卡标题<input v-model.trim="resultCard" maxlength="120" placeholder="可选，例如：能用两个例子解释概念" /></label>
      <button v-if="!editing && recordId" type="button" class="link suggest-btn" @click="applySuggestedCard(true)"><Sparkles :size="14" /> 按所选记录自动生成战报卡标题</button>
      <label>标签<input v-model="tags" placeholder="使用逗号分隔，最多 8 个" /></label>
      <div v-if="images.length" class="upload-grid"><div v-for="id in images" :key="id"><Media :id="id" /><button type="button" class="icon-button" aria-label="移除图片" @click="images=images.filter(image=>image!==id)"><X :size="16" /></button></div></div>
      <label v-if="images.length<4" class="upload-label"><ImagePlus :size="18" /> {{ uploading?'正在上传…':'添加图片（PNG / JPEG）' }}<input type="file" accept="image/png,image/jpeg" multiple :disabled="uploading" @change="upload" /></label>
      <p v-if="modalError" class="error">{{ modalError }}</p>
      <button class="primary" :disabled="busy||uploading||(!editing&&(!publishClassId||classLoading))">{{ editing?'保存修改':'确认发布' }}</button>
    </form>
    <div v-else class="empty"><BookOpen :size="30" /><p>完成一次复述及自评，或保存一条有效自习记录后即可发布。</p><a class="link" href="#recite">开始复述</a></div>
  </Dialog>
  <Dialog v-if="detail && editing===undefined && !reporting" title="成果详情" @close="detail=undefined">
    <p v-if="detailNotice" class="notice" role="status">{{ detailNotice }}</p>
    <div class="post-author"><span class="avatar">{{ detail.author[0] }}</span><div><strong>{{ detail.author }}</strong><small>{{ dateLabel(detail.created) }}</small></div></div>
    <div v-if="detail.resultCard" class="detail-card"><small>{{ detail.course }} · {{ detail.kind==='STUDY'?'已核验自习':'已完成复述及自评' }}</small><strong>{{ detail.resultCard }}</strong></div>
    <p class="pre">{{ detail.text }}</p><div v-if="detail.images.length" class="post-images"><Media v-for="image in detail.images" :key="image" :id="image" /></div>
    <div class="actions">
      <button v-if="publishingOpen" class="link" @click="mark(detail,'bookmark')">{{ detail.saved?'取消收藏':'收藏' }}</button>
      <template v-if="detail.mine">
        <span v-if="detail.state==='HIDDEN'" class="pill">管理员已设为非公开</span>
        <button v-else class="link" @click="setVisibility(detail.visibility==='PRIVATE'?'PUBLIC':'PRIVATE')">{{ detail.visibility==='PRIVATE'?'恢复公开':'设为非公开' }}</button>
        <button v-if="detail.state!=='HIDDEN'" class="secondary" @click="compose(detail)">编辑成果</button><button class="link danger" @click="withdraw">撤回成果</button>
      </template>
      <button v-else-if="publishingOpen && settings.reportsEnabled" class="link danger" @click="report(detail.id)"><Flag :size="15" /> 举报成果</button>
    </div>
    <div class="section-head subhead"><h2>评论</h2><span class="pill">{{ detail.commentCount }} 条</span></div>
    <p v-if="!detail.comments?.length" class="muted">还没有评论。</p>
    <div v-for="entry in detail.comments" :id="'circle-comment-'+entry.id" :key="entry.id" class="comment" :class="{highlight:focusedComment===entry.id}">
      <strong>{{ entry.author }}</strong> <small class="muted">{{ dateLabel(entry.created) }}</small><small v-if="entry.replyAuthor" class="reply-label">回复 {{ entry.replyAuthor }}</small>
      <p class="pre">{{ entry.text }}</p>
      <div class="actions">
        <button v-if="publishingOpen && settings.commentsEnabled" class="link" @click="chooseReply(entry)"><Reply :size="14" /> 回复</button>
        <template v-if="entry.mine">
          <span v-if="entry.state==='HIDDEN'" class="pill">管理员已设为非公开</span>
          <button v-else class="link" @click="setCommentVisibility(entry,entry.visibility==='PRIVATE'?'PUBLIC':'PRIVATE')">{{ entry.visibility==='PRIVATE'?'恢复公开':'设为非公开' }}</button>
          <button class="link danger" @click="removeComment(entry)">删除</button>
        </template>
        <a v-if="detail.mine && !entry.mine" class="link" :href="'#plan?post='+detail.id+'&comment='+entry.id">纳入改进计划</a>
        <button v-if="settings.reportsEnabled && !entry.mine" class="link danger" @click="report(detail.id,entry.id)">举报评论</button>
      </div>
    </div>
    <form v-if="publishingOpen && settings.commentsEnabled" @submit.prevent="sendComment">
      <p v-if="replyTo" class="reply-compose">回复 {{ replyTo.author }} <button type="button" class="link" @click="chooseReply()">取消回复</button></p>
      <label>添加评论<textarea id="comment-input" v-model="comment" rows="2" maxlength="1000" required></textarea></label>
      <button class="primary" :disabled="busy||!comment.trim()">发送评论</button>
    </form>
    <p v-else class="muted">本班暂未开放评论。</p>
    <p v-if="modalError" class="error" role="alert">{{ modalError }}</p>
  </Dialog>
  <Dialog v-if="reporting" :title="reporting.commentId?'举报评论':'举报成果'" @close="reporting=undefined">
    <form @submit.prevent="sendReport"><label>举报原因<textarea v-model.trim="reportReason" rows="4" maxlength="500" required></textarea></label>
      <p class="muted">举报原因仅向负责本班内容的管理人员提供。</p>
      <p v-if="modalError" class="error" role="alert">{{ modalError }}</p><button class="primary" :disabled="busy||!reportReason">提交举报</button>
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
.circle-page{
  --circle-line:#efd3e2;
  --line:#efd3e2;
  --ink:#453244;
  --muted:#7c6575;
  --soft:#fff0f6;
  --accent:#4f9f87;
  position:relative;
}
.circle-page .page-title h1{color:#50374d; letter-spacing:-.02em}
.circle-page .page-title h1::after{content:""; display:block; width:56px; height:3px; margin-top:7px; border-radius:999px; background:linear-gradient(90deg,#e58ab2,#78cbb2)}
.circle-page .page-title p{color:#806a79}
.circle-page .primary{
  background:linear-gradient(135deg,#f2a9c7,#9fe4c9);
  border:1px solid #eab8ce;
  color:#3f2a3e;
  box-shadow:0 7px 18px rgba(190,110,148,.20),inset 0 1px 0 rgba(255,255,255,.65);
}
.circle-page .primary:hover:not(:disabled){background:linear-gradient(135deg,#ee96ba,#8bdbbc); color:#382337}
.circle-page .secondary{background:#fffafc; border-color:#ecd0df; color:#5b3f53}
.circle-page .secondary:hover:not(:disabled),.circle-page .secondary.chosen{background:#eefbf6; border-color:#b8e2d4; color:#2f7664}
.circle-page .segments{background:linear-gradient(135deg,#ffe8f2,#e8fbf3); border:1px solid #f1d4e2}
.circle-page .segments button{color:#7a5c6d}
.circle-page .segments button.chosen{background:#fff; color:#9b416a; box-shadow:0 2px 8px rgba(190,95,138,.14),0 0 0 1px rgba(190,95,138,.05)}
.circle-page .circle-panel{
  background:
    radial-gradient(110% 80% at 100% 0%,rgba(255,190,216,.22),transparent 56%),
    radial-gradient(90% 75% at 0% 100%,rgba(169,235,210,.26),transparent 58%),
    linear-gradient(160deg,#fffafc 0%,#fff 48%,#f6fffb 100%);
  border-color:var(--circle-line);
  box-shadow:0 20px 55px rgba(179,108,141,.10),0 2px 6px rgba(60,140,115,.05);
}
.circle-page .circle-panel .filters{
  padding:10px 12px;
  background:linear-gradient(135deg,#fff4f9,#f0fdf8);
  border:1px solid #eed4e2;
  border-radius:14px;
}
.circle-page :deep(input),.circle-page :deep(textarea),.circle-page :deep(select){
  background:#fffdfd; border-color:#e9ccda; color:#463143;
}
.circle-page :deep(input:focus),.circle-page :deep(textarea:focus),.circle-page :deep(select:focus){
  border-color:#5eae95; box-shadow:0 0 0 3px rgba(94,174,149,.16);
}
.circle-page :deep(input::placeholder),.circle-page :deep(textarea::placeholder){color:#a58b9a}
.circle-page :deep(.post-card){
  border-color:#f2d6e3;
  border-radius:16px;
  background:linear-gradient(165deg,#fff 0%,#fff8fb 55%,#f3fffa 100%);
  box-shadow:0 8px 22px rgba(176,112,144,.08),inset 0 1px 0 rgba(255,255,255,.9);
  transition:transform .18s ease,box-shadow .18s ease,border-color .18s ease;
}
.circle-page :deep(.post-card:hover){
  transform:translateY(-2px);
  border-color:#e9bcd2;
  box-shadow:0 15px 34px rgba(176,112,144,.14),inset 0 1px 0 rgba(255,255,255,.95);
}
.circle-page :deep(.post-author .avatar),.circle-page :deep(.avatar){
  background:linear-gradient(135deg,#ffd3e5,#b9efdc);
  color:#6d3c5b;
  box-shadow:0 0 0 2px #fff,0 4px 10px rgba(180,100,140,.14);
}
.circle-page :deep(.link){color:#9a4a70}
.circle-page :deep(.link:hover){color:#73314f; background:#fff0f6}
.circle-page :deep(.link.danger){color:#b23a5c}
.circle-page :deep(.link.danger:hover){color:#8f2947; background:#ffedf2}
.circle-page :deep(.icon-button){color:#9a4a70}
.circle-page :deep(.icon-button:hover){color:#73314f; background:#fff0f6}
.circle-page :deep(.pill){background:#fceaf2; color:#92506f; border:1px solid #f4d4e2}
.circle-page :deep(.pill.blue){background:#e8faf3; color:#367d68; border-color:#ccefe1}
.circle-page :deep(.pill.amber){background:#fff0e5; color:#a05e36; border-color:#f6dcc7}
.circle-page :deep(.tag-button){background:#fdebf3; color:#964a6e}
.circle-page :deep(.tag-button:hover){background:#e8faf3; color:#2f7b65}
.circle-page :deep(.card-actions){border-top-color:#f3dbe6}
.circle-page :deep(.result-card){
  border-color:#f0c8db;
  border-left-color:#63b99f;
  background:linear-gradient(135deg,#fff0f7 0%,#f3fdf8 72%);
  box-shadow:inset 0 1px 0 rgba(255,255,255,.9);
}
.circle-page :deep(.result-card span){color:#a24f75}
.circle-page :deep(.result-card strong){color:#3e3548}
.circle-page :deep(.dialog){
  background:linear-gradient(160deg,#fffafc 0%,#f4fffa 100%);
  border-color:#efd0df;
}
.circle-page :deep(.dialog)::backdrop{background:rgba(70,45,60,.32); backdrop-filter:blur(6px)}
.notice-count{display:inline-grid;min-width:1.2rem;height:1.2rem;place-items:center;border-radius:20px;padding:0 4px;background:linear-gradient(135deg,#c65f8d,#4f9f87);color:white;font-size:.73rem;box-shadow:0 3px 8px rgba(180,90,130,.22)}
.reply-label,.reply-compose{margin-inline-start:6px;color:#a24f75}
.highlight{border-radius:12px;padding-inline:10px;background:#fff1f7}
.circle-notice{padding:10px 0;border-bottom:1px solid #f3dbe6;overflow-wrap:anywhere}
.circle-notice p{margin:6px 0}
.detail-card{display:grid;gap:5px;margin:12px 0;padding:12px 14px;border:1px solid #f0cbdc;border-left:4px solid #66b99f;border-radius:12px;background:linear-gradient(135deg,#fff0f7,#f1fdf8);overflow-wrap:anywhere}
.detail-card small{color:#a24f75}
html[data-theme=dark] .circle-page{
  --ink:#f5eaf1;
  --muted:#baa6b4;
  --line:#4b3747;
  --soft:#2b2230;
  --accent:#8cdcc2;
}
html[data-theme=dark] .circle-page .page-title h1{color:#f7eaf3}
html[data-theme=dark] .circle-page .page-title p{color:#bda7b5}
html[data-theme=dark] .circle-page .primary{background:linear-gradient(135deg,#8f4e6d,#3d8b74); border-color:#a5607e; color:#fff5fa; box-shadow:0 7px 20px rgba(0,0,0,.24)}
html[data-theme=dark] .circle-page .secondary{background:#2b2230; border-color:#533c4d; color:#f0dfe8}
html[data-theme=dark] .circle-page .segments{background:linear-gradient(135deg,#33232e,#213a33); border-color:#4b3747}
html[data-theme=dark] .circle-page .segments button{color:#c7aebc}
html[data-theme=dark] .circle-page .segments button.chosen{background:#3b2b38; color:#ffd9e8}
html[data-theme=dark] .circle-page .circle-panel{
  background:
    radial-gradient(110% 80% at 100% 0%,rgba(214,125,163,.13),transparent 56%),
    radial-gradient(90% 75% at 0% 100%,rgba(94,190,162,.14),transparent 58%),
    linear-gradient(160deg,#241d29,#192a26);
  border-color:#4b3747;
  box-shadow:0 20px 55px rgba(0,0,0,.24);
}
html[data-theme=dark] .circle-page .circle-panel .filters{background:linear-gradient(135deg,#2d2230,#1e342e); border-color:#4b3747}
html[data-theme=dark] .circle-page :deep(input),html[data-theme=dark] .circle-page :deep(textarea),html[data-theme=dark] .circle-page :deep(select){background:#241d29; border-color:#533c4d; color:#f5eaf1}
html[data-theme=dark] .circle-page :deep(.post-card){background:linear-gradient(165deg,#241d29,#1c2d29); border-color:#4b3747; box-shadow:0 8px 24px rgba(0,0,0,.22)}
html[data-theme=dark] .circle-page :deep(.post-card:hover){border-color:#6b4a5f; box-shadow:0 15px 34px rgba(0,0,0,.3)}
html[data-theme=dark] .circle-page :deep(.link){color:#e7a9c4}
html[data-theme=dark] .circle-page :deep(.link:hover){color:#ffd3e5; background:#33232e}
html[data-theme=dark] .circle-page :deep(.icon-button){color:#e7a9c4}
html[data-theme=dark] .circle-page :deep(.pill){background:#33232e; color:#e2b6c9; border-color:#4b3747}
html[data-theme=dark] .circle-page :deep(.pill.blue){background:#203a32; color:#9fe6cf; border-color:#31594c}
html[data-theme=dark] .circle-page :deep(.tag-button){background:#33232e; color:#e7a9c4}
html[data-theme=dark] .circle-page :deep(.result-card){background:linear-gradient(135deg,#33232e,#1f3730); border-color:#5a3d4e; border-left-color:#6fc4aa}
html[data-theme=dark] .circle-page :deep(.result-card span){color:#e7a9c4}
html[data-theme=dark] .circle-page :deep(.result-card strong){color:#f6e9f0}
html[data-theme=dark] .circle-page :deep(.dialog){background:linear-gradient(160deg,#241d29,#192a26); border-color:#4b3747}
html[data-theme=dark] .circle-page .detail-card{background:linear-gradient(135deg,#33232e,#1f3730); border-color:#5a3d4e; border-left-color:#6fc4aa}
html[data-theme=dark] .circle-page .circle-notice{border-bottom-color:#4b3747}
@media (prefers-reduced-motion:reduce){.circle-page :deep(.post-card){transition:none}.circle-page :deep(.post-card:hover){transform:none}}
</style>
