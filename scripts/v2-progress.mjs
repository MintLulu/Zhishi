import { fixtureFetch } from './test-fixtures.mjs'
import assert from 'node:assert/strict'

const root = process.env.TEST_URL || 'http://127.0.0.1:8080/api/v1'
const password = 'Progress-test-2026'
async function call(path, { method = 'GET', body, token, status = 200 } = {}) {
  const response = await fixtureFetch(root + path, {
    method,
    headers: {
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
      ...(token ? { Authorization: 'Bearer ' + token } : {}),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  assert.equal(response.status, status, path + ' ' + await response.clone().text())
  return response.json()
}
const { token } = await call('/auth/register', {
  method: 'POST',
  body: { username: 'progress_' + crypto.randomUUID().slice(0,8), name: '进度验收', password },
})
const { token: admin } = await call('/auth/login', {
  method: 'POST', body: { username: process.env.TEST_ADMIN_ACCOUNT, password: process.env.TEST_ADMIN_PASSWORD },
})
const activity = () => call('/overview/activity', {token})
const baseline = await activity()
assert.equal(baseline.days.length, 7)
assert.equal(baseline.days.reduce((sum, day) => sum + day.recitations, 0), 0)
await call('/overview/activity', {token:admin,status:403})
await call('/admin/activity', {token,status:403})
const initial = await call('/materials', {
  token, method: 'POST', body: { title: '集合', content: '元素互异且无序', course:'离散数学', points:['集合特征'] },
})
assert.equal(initial.course,'离散数学')
assert.equal((await call('/materials?scope=PERSONAL&course=离散数学',{token})).length,1)
assert.equal((await call('/materials?scope=PERSONAL&course=不存在',{token})).length,0)
const next = await call('/materials/' + initial.id, {
  token, method:'PUT', body:{ title:'集合与子集', content:'包含关系', course:'数学基础', points:['子集定义'], expectedVersionId:initial.versionId },
})
assert.equal(next.course,'数学基础')
const replay = await call('/materials/' + initial.id, {
  token, method:'PUT', body:{ title:'集合与子集', content:'包含关系', course:'数学基础', points:['子集定义'], expectedVersionId:initial.versionId },
})
assert.equal(replay.versionId,next.versionId)
await call('/materials/' + initial.id,{
  token, method:'PUT', status:409, body:{title:'其他版本',content:'内容',points:['测试'],expectedVersionId:initial.versionId},
})
const versions = await call('/materials/' + initial.id + '/versions',{token})
assert.deepEqual(versions.map(item=>item.course), ['数学基础','离散数学'])
assert.equal((await call('/admin/materials',{token:admin})).some(item=>item.id===initial.id),false)
const draft = { id:crypto.randomUUID(), materialId:initial.id, versionId:initial.versionId, mode:'HINT', text:'集合里的元素各不相同。' }
await call('/recitations/draft',{token,method:'PUT',body:draft})
await call('/recitations/'+draft.id+'/evaluate',{token,method:'POST',body:{}})
await call('/recitations/'+draft.id+'/complete',{token,method:'POST',body:{ratings:['MISSED']}})
const after = await activity()
assert.equal(after.days.at(-1).recitations,1)
assert.equal(after.pending,1)
const adminActivity = await call('/admin/activity',{token:admin})
assert.equal(adminActivity.days.length,7)
assert.equal(JSON.stringify(adminActivity).includes(draft.text),false)
await call('/materials/'+initial.id+'/archive',{token,method:'PUT',body:{archived:true}})
assert.equal((await call('/materials?scope=PERSONAL',{token})).some(item=>item.id===initial.id),false)
assert.equal((await call('/materials?scope=PERSONAL&archived=true',{token})).some(item=>item.id===initial.id),true)
await call('/materials/'+initial.id+'/archive',{token,method:'PUT',body:{archived:false}})
assert.equal((await call('/materials?scope=PERSONAL',{token})).some(item=>item.id===initial.id),true)
console.log('V2 course lifecycle, activity, privacy and versioning passed')
