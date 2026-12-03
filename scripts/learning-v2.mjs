import { fixtureFetch } from './test-fixtures.mjs'
import assert from 'node:assert/strict'

const base = process.env.TEST_URL || 'http://127.0.0.1:8080/api/v1'
const id = () => crypto.randomUUID()
async function call(path, method = 'GET', body, token, status = 200) {
  const response = await fixtureFetch(base + path, {
    method,
    headers: { ...(body ? { 'Content-Type': 'application/json' } : {}), ...(token ? { Authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  })
  assert.equal(response.status, status, path + ' ' + await response.clone().text())
  return response.json()
}

const register = async prefix => (await call('/auth/register', 'POST', {
  username: prefix + Date.now(), name: 'V2学习验收', password: 'Learning-test-2026',
})).token
const owner = await register('learn_')
const other = await register('peer_')
const material = await call('/materials','POST',{title:'学习功能测试',content:'关于栈的学习材料',points:['栈的特性','应用场景']},owner)
await call('/materials/'+material.id+'/keywords','PUT',{words:['栈','队列','CPU']},owner)
const draft = {id:id(),materialId:material.id,versionId:material.versionId,mode:'HINT',
  text:'栈是一种按后进先出顺序访问的结构，因为只能在栈顶操作，所以最后加入的先离开。例如撤销编辑时可以用这种方式。队列。CPUs。'}
const saved = await call('/recitations/draft','PUT',draft,owner)
assert.deepEqual(saved.keywords,['栈','队列','CPU'])
await call('/recitations/'+draft.id+'/insight','GET',undefined,owner,409)
await call('/recitations/'+draft.id+'/insight','GET',undefined,other,404)
await call('/recitations/'+draft.id+'/evaluate','POST',{revision:saved.revision+1},owner,409)
await call('/recitations/'+draft.id+'/evaluate','POST',{revision:saved.revision},owner)
const insight = await call('/recitations/'+draft.id+'/insight','GET',undefined,owner)
assert.deepEqual(insight.structure.map(item=>item.detected),[true,true,true])
assert.deepEqual(insight.keywords.map(item=>item.use),['EXPANSION_CUE','MENTIONED','NOT_FOUND'])
assert.equal(insight.score,undefined)
await call('/recitations/'+draft.id+'/complete','POST',{ratings:['UNSURE','MASTERED']},owner)
const task = (await call('/reviews','GET',undefined,owner)).find(row=>row.versionId===material.versionId)
assert.ok(task)
const plan={due:'2030-01-02',state:'PENDING',previousDue:task.due,previousState:task.state}
await call('/reviews/'+task.id,'PUT',plan,owner)
await call('/reviews/'+task.id,'PUT',plan,owner)
assert.equal((await call('/reviews/'+task.id+'/history','GET',undefined,owner)).filter(event=>event.action==='ADJUST').length,1)
await call('/reviews/'+task.id,'PUT',{...plan,due:'2030-02-03'},owner,409)
await call('/reviews/'+task.id+'/note','PUT',{text:'我想补一个具体例子'},owner)
await call('/reviews/'+task.id+'/note','PUT',{text:'other'},other,404)
await call('/reviews/'+task.id+'/trajectory','GET',undefined,other,404)
const practiceDraft = {...draft,text:'后进先出可以应用于撤销功能。',reviewId:task.id}
const savedPractices = await Promise.all([id(),id()].map(key => call('/recitations/draft','PUT',{...practiceDraft,id:key},owner)))
assert.equal(savedPractices[0].id,savedPractices[1].id)
const practice = savedPractices[0]
assert.equal((await call('/reviews/'+task.id+'/practice-draft','GET',undefined,owner)).id,practice.id)
await call('/recitations/'+practice.id+'/evaluate','POST',{revision:practice.revision},owner)
await call('/recitations/'+practice.id+'/complete','POST',{ratings:['MASTERED','MASTERED']},owner)
const trajectory = await call('/reviews/'+task.id+'/trajectory','GET',undefined,owner)
assert.equal(trajectory.note,'我想补一个具体例子')
assert.equal(trajectory.total,2)
assert.deepEqual(trajectory.entries.map(event=>event.rating),['MASTERED','UNSURE'])
assert.equal(trajectory.entries[0].linkedPractice,true)
const comparison=await call('/reviews/'+task.id+'/comparison','GET',undefined,owner)
assert.equal(comparison.initial.id,draft.id)
assert.equal(comparison.latest.id,practice.id)
await call('/recitations/'+draft.id,'DELETE',undefined,owner)
assert.equal((await call('/reviews/'+task.id+'/trajectory','GET',undefined,owner)).total,1)
assert.equal((await call('/reviews/'+task.id+'/comparison','GET',undefined,owner)).initial,null)
assert.ok(!(await call('/reviews/'+task.id+'/history','GET',undefined,owner)).some(event=>event.recitationId===draft.id))
console.log('V2 learning passed: expression cues, challenge privacy, draft concurrency, private archive, trajectory, comparison and deletion')
