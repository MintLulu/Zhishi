import {readFileSync as loadSample} from 'node:fs';
import { fixtureFetch } from './test-fixtures.mjs'
import assert from 'node:assert/strict'

const root = process.env.TEST_URL || 'http://127.0.0.1:8080/api/v1'
const password = 'Study-v2-passphrase'
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
const id = () => crypto.randomUUID()

async function send(path, method = 'GET', body, token) {
  return fixtureFetch(root + path, {
    method,
    headers: {
      ...(body && !(body instanceof FormData) ? {'Content-Type':'application/json'} : {}),
      ...(token ? {Authorization:'Bearer ' + token} : {}),
    },
    body: body instanceof FormData ? body : body === undefined ? undefined : JSON.stringify(body),
  })
}

async function call(path, method, body, token, expected = 200) {
  const response = await send(path, method, body, token)
  const json = await response.json()
  assert.equal(response.status, expected, path + ' ' + JSON.stringify(json))
  return json
}

async function register() {
  return call('/auth/register', 'POST', {
    username: 'reliability_' + id().slice(0, 8), name: '可靠性测试', password,
  })
}

const {token:owner, user} = await register()
const {token:peer} = await register()
const {token:admin} = await call('/auth/login','POST',{
  username:process.env.TEST_ADMIN_USER || process.env.TEST_ADMIN_ACCOUNT, password:process.env.TEST_ADMIN_PASSWORD || process.env.TEST_ADMIN_PASSWORD,
})
const otherCohort = process.env.TEST_OTHER_COHORT_URL
if (otherCohort) {
  assert.notEqual(otherCohort,root)
}

// Duplicate registration must fail explicitly and must not replace the existing password.
const duplicate = await fetch(root+'/auth/register',{
  method:'POST',headers:{'Content-Type':'application/json'},
  body:JSON.stringify({account:process.env.TEST_ADMIN_ACCOUNT,displayName:'保留名',password}),
})
assert.equal(duplicate.status,409)
assert.equal((await duplicate.json()).code,'ACCOUNT_EXISTS')
await call('/auth/login','POST',{username:process.env.TEST_ADMIN_ACCOUNT,password},null,401)
await call('/auth/login','POST',{username:user.username,password:'你'.repeat(25)},null,400)
await call('/profile','PATCH',{name:'暂不支持的方法'},owner,405)

const first = {id:id(),mode:'FOCUS',goal:1}
const second = {...first,id:id()}
const starts = await Promise.all([send('/studies','POST',first,owner),send('/studies','POST',second,owner)])
assert.deepEqual(starts.map(x=>x.status).sort(),[200,409])
const study = (await starts.find(x=>x.ok).json()).id
const req = study === first.id ? first : second
assert.equal((await call('/studies','POST',req,owner)).id,study)
await call('/studies','POST',{...req,goal:2},owner,409)
const path = '/studies/' + study
const event = (seq,action,more,expected) => call(path+'/events','POST',{seq,action,...more},owner,expected)
await call(path,'GET',undefined,peer,404)
const active = await call(path,'GET',undefined,owner)
assert.equal(active.eligible,false)
assert.ok(active.eligibilityReason)
assert.ok(active.studyLeaseMs>=1000)
const gate = '/posts/eligibility?kind=STUDY&recordId=' + study
assert.equal((await call(gate,'GET',undefined,owner)).eligible,false)
await call(gate,'GET',undefined,peer,404)
await sleep(140)
const ticks = await Promise.all([event(1,'TICK'),event(1,'TICK')])
assert.ok(ticks[0].confirmedMs>0)
assert.equal(ticks[0].confirmedMs,ticks[1].confirmedMs)
await event(1,'TICK',{reason:'不是同一请求'},409)
const before=ticks[0].confirmedMs
await sleep(active.studyLeaseMs+180)
const stale=await call(path,'GET',undefined,owner)
assert.equal(stale.state,'INTERRUPTED')
assert.equal(stale.confirmedMs,before)
const stalePause=await event(2,'PAUSE')
assert.equal(stalePause.state,'INTERRUPTED')
assert.equal(stalePause.confirmedMs,before)
assert.equal((await event(2,'PAUSE')).confirmedMs,before)
assert.equal((await event(3,'RESUME')).confirmedMs,before)
await sleep(100)
const ended=await event(4,'END',{summary:'本周完成数组练习'})
assert.ok(ended.confirmedMs>before && ended.confirmedMs<=before+active.studyLeaseMs)
assert.ok(ended.endedAt)
assert.equal(ended.eligible,true)
assert.equal(ended.eligibilityReason,null)
await event(4,'END',{summary:'本周完成数组练习'})
await event(4,'END',{summary:'同序号但变化了总结'},409)
assert.equal((await call(gate,'GET',undefined,owner)).eligible,true)

const data = loadSample(new URL('./fixtures/lesson.png',import.meta.url))
async function upload(token) {
  const form = new FormData()
  form.set('file',new Blob([data],{type:'image/png'}),'sample.png')
  return (await call('/images','POST',form,token)).id
}
const ownImage=await upload(owner)
const otherImage=await upload(peer)
const post = {id:id(),recordId:study,kind:'STUDY',text:'本周学习计划已完成',tags:['学习'],images:[ownImage]}
await call('/posts','POST',{...post,images:[otherImage]},owner,404)
assert.equal((await call('/posts?mine=true','GET',undefined,owner)).length,0)
await call('/posts','POST',post,owner)
const postPath='/posts/'+post.id
await call('/posts','POST',{...post,text:'同编号但修改文案'},owner,409)
await call(postPath,'PUT',{...post,text:'编辑后的文案'},owner)
assert.equal((await call('/posts','POST',post,owner)).text,'编辑后的文案')
assert.equal((await call(postPath,'GET',undefined,peer)).recordId,undefined)
assert.equal((await send('/images/'+ownImage,'GET',undefined,peer)).status,200)
if (otherCohort) {
  const response=await fixtureFetch(otherCohort+'/auth/register',{
    method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({username:'cohort_' + id().slice(0,8),name:'其他班级',password}),
  })
  assert.equal(response.status,200)
  const {token:outside,user:outsideUser}=await response.json()
  assert.notEqual(outsideUser.cohort,user.cohort)
  assert.ok(!(await call('/posts','GET',undefined,outside)).some(row=>row.id===post.id))
  await call(postPath,'GET',undefined,outside,404)
  assert.equal((await send('/images/'+ownImage,'GET',undefined,outside)).status,404)
  await call('/admin/users/'+outsideUser.id,'PUT',{enabled:false,reason:'无同班权限'},admin,404)
}
const comment = {id:id(),text:'很实用'}
await call(postPath+'/comments','POST',comment,peer)
await call(postPath+'/comments','POST',comment,peer)
await call(postPath+'/comments','POST',{...comment,text:'另一段话'},peer,409)
const hideComment='/admin/comments/'+comment.id+'/hide'
await call(hideComment,'POST',{reason:'测试内容治理'},admin)
await call(hideComment,'POST',{reason:'测试内容治理'},admin)
const hidePost='/admin/posts/'+post.id+'/hide'
await call(hidePost,'POST',{reason:'测试成果治理'},admin)
await call(hidePost,'POST',{reason:'测试成果治理'},admin)
const audit = await call('/admin/audit','GET',undefined,admin)
for (const target of [post.id,comment.id]) assert.equal(audit.filter(x=>x.target===target).length,1)
assert.equal((await send('/images/'+ownImage,'GET',undefined,peer)).status,404)
await call(path+'/summary','PUT',{summary:''},owner)
// Moderator evidence survives summary changes and source deletion.
assert.equal((await send('/images/'+ownImage,'GET',undefined,admin)).status,200)
assert.equal((await send('/images/'+ownImage,'GET',undefined,peer)).status,404)
await call(path,'DELETE',undefined,owner)
await call(path,'DELETE',undefined,owner)
await call(gate,'GET',undefined,owner,404)
await call('/admin/users/'+user.id,'PUT',{enabled:false,reason:'测试令牌撤销'},admin)
await call('/admin/users/'+user.id,'PUT',{enabled:false,reason:'测试令牌撤销'},admin)
await call('/profile','GET',undefined,owner,401)
await call('/admin/users/'+user.id,'PUT',{enabled:true,reason:'测试账号恢复'},admin)
await call('/profile','GET',undefined,owner,401)
await call('/auth/login','POST',{username:user.username,password},null)
console.log('V2 concurrency, exact retries, timer expiry, publication gate, attachment ownership and moderation passed')
