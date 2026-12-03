import { fixtureFetch } from './test-fixtures.mjs'
import assert from 'node:assert/strict'
const base=process.env.TEST_URL||'http://127.0.0.1:8080/api/v1'
const id=()=>crypto.randomUUID()
async function call(path, token, method='GET', data, expected=200) {
  const response=await fixtureFetch(base+path,{method,headers:{
    ...(token?{Authorization:'Bearer '+token}:{}),...(data?{'Content-Type':'application/json'}:{})
  },body:data?JSON.stringify(data):undefined})
  assert.equal(response.status,expected,path+' '+await response.clone().text())
  return response.json()
}
const register=()=>call('/auth/register',null,'POST',{username:'space_'+id().replaceAll('-','').slice(0,12),name:'空间验收',password:'Workspace-test-2026'})
const a=await register()
const b=await register()
const plan='/learning-plan'
const task={id:id(),title:'准备期末复述',notes:'从定义到实例',kind:'TASK',priority:'HIGH',due:'2026-12-18'}
const parent=await call(plan,a.token,'POST',task)
assert.equal((await call(plan,a.token,'POST',task)).id,parent.id)
const child=await call(plan,a.token,'POST',{...task,id:id(),parentId:parent.id,title:'复述栈的定义'})
await call(plan+'/'+parent.id,a.token,'PUT',{...task,done:true,revision:1},409)
await call(plan+'/'+child.id,a.token,'PUT',{...task,title:child.title,done:true,revision:1})
await call(plan+'/'+parent.id,a.token,'PUT',{...task,done:true,revision:1})
await call(plan+'/'+parent.id,b.token,'PUT',{...task,done:false,revision:2},404)
await call(plan+'/'+parent.id,a.token,'PUT',{...task,done:false,revision:1},409)
await call('/studies',b.token,'POST',{id:id(),mode:'NORMAL',goal:1,taskId:parent.id},404)
const study=await call('/studies',a.token,'POST',{id:id(),mode:'NORMAL',goal:1,taskId:parent.id,timerKind:'STOPWATCH',objective:'解释栈',courseLabel:'数据结构'})
assert.equal(study.taskId,parent.id);assert.equal(study.timerKind,'STOPWATCH')
await new Promise(resolve=>setTimeout(resolve,100))
const tick=await call('/studies/'+study.id+'/events',a.token,'POST',{seq:1,action:'TICK'})
assert.ok(tick.confirmedMs>0)
assert.equal((await call('/studies/'+study.id+'/events',a.token,'POST',{seq:1,action:'TICK'})).confirmedMs,tick.confirmedMs)
const end=await call('/studies/'+study.id+'/events',a.token,'POST',{seq:2,action:'END',summary:'完成解释'})
assert.equal(end.eligible,true)
const materials=await call('/materials',a.token)
const material=materials[0]
const draft={id:id(),materialId:material.id,versionId:material.versionId,mode:'HINT',text:'有关概念的复述',taskId:parent.id}
await call('/recitations/draft',b.token,'PUT',draft,404)
const saved=await call('/recitations/draft',a.token,'PUT',draft)
assert.equal(saved.taskId,parent.id)
const links=(await call(plan,a.token)).tasks.find(row=>row.id===parent.id)
assert.equal(links.recitationId,saved.id)
assert.equal(links.studyId,study.id)
const settings={theme:'DARK',fontSize:'LARGE',avatar:'STAR',focusGoal:43,reviewGoal:7,reminders:false}
assert.deepEqual(await call('/settings',a.token,'PUT',settings),settings)
assert.deepEqual(await call('/settings',a.token),settings)
assert.equal((await call('/settings',b.token)).theme,'SYSTEM')
assert.equal((await call('/settings/export',a.token)).plan.length,2)
assert.equal((await call('/settings/export',b.token)).plan.length,0)
const second=await call('/auth/login',null,'POST',{username:a.user.username,password:'Workspace-test-2026'})
assert.equal((await call('/settings/sessions',a.token,'DELETE')).revoked,1)
await call('/settings',second.token,'GET',undefined,401)
await call('/settings',a.token)
assert.equal((await call('/overview/activity?period=90',a.token)).days.length,90)
await call('/overview/activity?period=2',a.token,'GET',undefined,400)
await call(plan+'/'+parent.id,a.token,'DELETE')
assert.equal((await call(plan,a.token)).tasks.length,0)
assert.equal((await call('/studies/'+study.id,a.token)).taskId,null)
assert.equal((await call('/recitations/'+saved.id,a.token)).taskId,null)
console.log('V3 planner, ownership, task linkage, settings, sessions and report passed')
