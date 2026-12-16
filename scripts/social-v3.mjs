import { fixtureFetch } from './test-fixtures.mjs'
import assert from 'node:assert/strict'

const base = process.env.TEST_URL || 'http://127.0.0.1:8080/api/v1'
const password = 'Study-Social-V3-2026'
const id = () => crypto.randomUUID()
async function call(path, method, body, token, expected = 200, origin = base) {
  const response = await fixtureFetch(origin + path, {
    method,
    headers: {
      ...(body ? {'Content-Type':'application/json'} : {}),
      ...(token ? {Authorization:'Bearer '+token} : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  })
  const result = await response.json()
  assert.equal(response.status,expected,path+' '+JSON.stringify(result))
  return result
}
async function register(origin) {
  return call('/auth/register','POST',{
    username:'sv3_'+id().slice(0,8),name:'社群验收',password,
  },null,200,origin)
}
const author = (await register()).token
const peer = (await register()).token
const admin = (await call('/auth/login','POST',{
  username:process.env.TEST_ADMIN_USER || process.env.TEST_ADMIN_ACCOUNT,password:process.env.TEST_ADMIN_PASSWORD || process.env.TEST_ADMIN_PASSWORD,
})).token
const course = '圈子测试-'+id().slice(0,6)
const material = await call('/materials','POST',{title:'私密提纲',course,content:'不参与发布的材料',points:['示例']},author)
const record = id()
await call('/recitations/draft','PUT',{id:record,materialId:material.id,versionId:material.versionId,mode:'HINT',text:'本人私密正文'},author)
await call('/recitations/'+record+'/evaluate','POST',{},author)
await call('/recitations/'+record+'/complete','POST',{ratings:['MASTERED']},author)
const post = {id:id(),kind:'RECITATION',recordId:record,text:'公开交流成果',tags:['测试'],images:[],course,resultCard:'练习成果'}
const resource = '/posts/'+post.id
await call('/posts','POST',post,author)
await call(resource+'/visibility','PUT',{visibility:'PRIVATE'},author)
await call(resource,'GET',undefined,peer,404)
assert.equal((await call(resource,'GET',undefined,author)).visibility,'PRIVATE')
await call(resource+'/visibility','PUT',{visibility:'PUBLIC'},author)
const filtered = await call('/posts?course='+encodeURIComponent(course),'GET',undefined,peer)
assert.equal(filtered.length,1)
assert.equal(filtered[0].resultCard,'练习成果')
assert.equal(filtered[0].recordId,undefined)
assert.ok(!JSON.stringify(filtered).includes('本人私密正文'))
await call(resource+'/likes','PUT',{enabled:true},peer)
await call(resource+'/likes','PUT',{enabled:true},peer)
await call(resource+'/bookmark','PUT',{enabled:true},peer)
assert.equal((await call('/posts?bookmarked=true','GET',undefined,peer)).length,1)
assert.equal((await call(resource,'GET',undefined,author)).likeCount,1)
assert.equal((await call(resource,'GET',undefined,author)).saved,false)

const comment = {id:id(),text:'推荐为例子补上一个对照。'}
await call(resource+'/comments','POST',comment,peer)
const feedback=await call('/learning-plan','POST',{
  id:id(),title:'再练一个对照例子',notes:'我自己的下一步',kind:'TASK',priority:'HIGH',postId:post.id,commentId:comment.id,
},author)
assert.equal(feedback.sourceKind,'FEEDBACK')
assert.equal(feedback.sourceId,comment.id)
assert.equal(feedback.sourcePost,post.id)
assert.ok(!(await call('/learning-plan','GET',undefined,peer)).tasks.some(row=>row.id===feedback.id))
const reply={id:id(),text:'好的，我会补上。',replyTo:comment.id}
const detail = await call(resource+'/comments','POST',reply,author)
assert.equal(detail.comments.find(c=>c.id===reply.id).replyAuthor,'社群验收')
const notices = await call('/notices','GET',undefined,peer)
const notice = notices.find(item=>item.commentId===reply.id)
assert.equal(notice.kind,'REPLY')
await call('/notices/'+notice.id+'/read','PUT',{},peer)
assert.equal((await call('/notices','GET',undefined,peer)).find(item=>item.id===notice.id).read,true)
await call('/notices/'+notice.id+'/read','PUT',{},author,404)

const report=await call(resource+'/reports','POST',{commentId:comment.id,reason:'需复核的示范举报'},author)
assert.equal((await call(resource+'/reports','POST',{commentId:comment.id,reason:'需复核的示范举报'},author)).id,report.id)
assert.ok((await call('/admin/reports','GET',undefined,admin)).some(item=>item.id===report.id))
const resolution={action:'HIDE',reason:'测试下架'}
await call('/admin/reports/'+report.id+'/resolve','PUT',resolution,admin)
await call('/admin/reports/'+report.id+'/resolve','PUT',resolution,admin)
const ownComment=(await call(resource,'GET',undefined,peer)).comments.find(item=>item.id===comment.id)
assert.equal(ownComment.state,'HIDDEN')
assert.equal(ownComment.visibility,'PRIVATE')
const moderated=await call(resource,'GET',undefined,author)
assert.ok(!moderated.comments.some(item=>item.id===comment.id))
assert.equal(moderated.comments.find(item=>item.id===reply.id).replyAuthor,null)
assert.ok((await call('/notices','GET',undefined,author)).some(item=>item.kind==='REPORT_RESULT'&&item.body.includes(resolution.reason)))
assert.ok((await call('/notices','GET',undefined,peer)).some(item=>item.kind==='MODERATION'&&item.body===resolution.reason))

const announcement={id:id(),title:'班级学习提醒',body:'复习时可以与同学交流。'}
await call('/admin/announcements','POST',announcement,admin)
assert.ok((await call('/notices','GET',undefined,peer)).some(item=>item.id===announcement.id))
await call('/admin/announcements/'+announcement.id,'DELETE',undefined,admin)
assert.ok(!(await call('/notices','GET',undefined,peer)).some(item=>item.id===announcement.id))
await call('/admin/settings','GET',undefined,admin)
await call('/admin/settings','GET',undefined,author,403)

if (process.env.TEST_OTHER_COHORT_URL) {
  const other=process.env.TEST_OTHER_COHORT_URL
  const outsider=(await register(other)).token
  await call(resource+'/likes','PUT',{enabled:true},outsider,404,other)
  await call(resource+'/bookmark','PUT',{enabled:true},outsider,404,other)
  await call(resource+'/reports','POST',{reason:'无权访问'},outsider,404,other)
}
await call(resource,'DELETE',undefined,author)
assert.equal((await call('/posts?bookmarked=true','GET',undefined,peer)).length,0)
assert.ok(!(await call('/notices','GET',undefined,peer)).some(item=>item.commentId===reply.id))
console.log('V3 course cards, durable reactions, threaded replies, notices and audited moderation passed')
