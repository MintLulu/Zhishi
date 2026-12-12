import { fixtureFetch } from './test-fixtures.mjs'
import assert from 'node:assert/strict'
const base=process.env.TEST_URL||'http://127.0.0.1:8080/api/v1'
const other=process.env.TEST_OTHER_COHORT_URL
async function call(path, token, method='GET', data, expected=200, url=base) {
  const response=await fixtureFetch(url+path,{method,headers:{
    ...(token?{Authorization:'Bearer '+token}:{}),...(data?{'Content-Type':'application/json'}:{})
  },body:data?JSON.stringify(data):undefined})
  assert.equal(response.status,expected,path+' '+await response.clone().text())
  return response.json()
}
const admin=(await call('/auth/login',null,'POST',{username:process.env.TEST_ADMIN_ACCOUNT,password:process.env.TEST_ADMIN_PASSWORD})).token
const register=url=>call('/auth/register',null,'POST',{username:'class_'+crypto.randomUUID().slice(0,8),name:'班级验收',password:'Classroom-test-2026'},200,url)
const student=(await register(base)).token
const peer=(await register(base)).token
const info=await call('/admin/classroom',admin)
assert.ok(info.name)
await call('/admin/classroom',student,'GET',undefined,403)
const id=crypto.randomUUID()
const assignment={id,title:'期末练习',notes:'讲清定义',due:'2026-12-20'}
assert.equal((await call('/admin/assignments',admin,'POST',assignment)).id,id)
assert.equal((await call('/admin/assignments',admin,'POST',assignment)).id,id)
assert.ok((await call('/learning-plan/assignments',student)).some(row=>row.id===id))
const task={id:crypto.randomUUID(),title:'我的期末练习',notes:'个人记录',due:assignment.due,kind:'TASK',priority:'HIGH',assignmentId:id}
if(other){
  const foreign=(await register(other)).token
  assert.equal((await call('/learning-plan/assignments',foreign)).some(row=>row.id===id),false)
  await call('/learning-plan',foreign,'POST',task,404)
}
const automatic=(await call('/learning-plan',student)).tasks.find(t=>t.sourceId===id)
assert.equal(automatic.title,assignment.title)
assert.equal(automatic.due,assignment.due)
await call('/learning-plan/'+automatic.id,student,'PUT',{...automatic,due:'2026-12-21'},400)
const adjusted=await call('/learning-plan/'+automatic.id,student,'PUT',{...automatic,title:'不能替换班级标题',due:'2026-12-19'})
assert.equal(adjusted.title,assignment.title)
assert.equal(adjusted.classDue,assignment.due)
assert.equal(adjusted.due,'2026-12-19')
const saved=await call('/learning-plan',student,'POST',task)
assert.equal((await call('/learning-plan',student,'POST',{...task,id:crypto.randomUUID()})).id,saved.id)
await call('/admin/assignments/'+id,admin,'DELETE')
assert.equal((await call('/learning-plan/assignments',student)).some(row=>row.id===id),false)
assert.equal((await call('/learning-plan',student)).tasks.some(row=>row.id===saved.id),false)
assert.ok((await call('/admin/audit',admin)).some(row=>row.target===id&&row.action==='ASSIGNMENT_WITHDRAW'))
const material=(await call('/materials',student))[0]
const recitationId=crypto.randomUUID()
await call('/recitations/draft',student,'PUT',{id:recitationId,materialId:material.id,versionId:material.versionId,mode:'HINT',text:'第一次复述'})
await call('/recitations/'+recitationId+'/evaluate',student,'POST')
await call('/recitations/'+recitationId+'/complete',student,'POST',{ratings:material.points.map((_,index)=>index===0?'MISSED':'MASTERED')})
const review=(await call('/reviews',student))[0]
const reviewPlan=await call('/learning-plan',student,'POST',{...task,id:crypto.randomUUID(),assignmentId:'',reviewId:review.id})
assert.equal(reviewPlan.sourceKind,'REVIEW')
const visible=await call('/posts',student,'POST',{id:crypto.randomUUID(),kind:'RECITATION',
  recordId:recitationId,text:'请同学指出不清楚的地方',tags:[],images:[]})
const commentId=crypto.randomUUID()
await call('/posts/'+visible.id+'/comments',peer,'POST',{id:commentId,text:'可以给一个反例帮助解释。'})
const feedback={...task,id:crypto.randomUUID(),assignmentId:'',commentId,postId:visible.id}
await call('/learning-plan',peer,'POST',feedback,404)
const correction=await call('/learning-plan',student,'POST',feedback)
assert.equal(correction.sourceKind,'FEEDBACK')
assert.ok(!(await call('/learning-plan',peer)).tasks.some(row=>row.id===correction.id))
console.log('V3 classroom, cross-class authorization, assignment replay and withdrawal and personal deadline passed')
