import { fixtureFetch } from './test-fixtures.mjs'
import assert from 'node:assert/strict'

const root = process.env.TEST_URL || 'http://127.0.0.1:8080/api/v1'
const response = await fixtureFetch(root+'/auth/login',{
  method:'POST', headers:{'Content-Type':'application/json'},
  body:JSON.stringify({username:process.env.TEST_STUDENT_ACCOUNT,password:process.env.TEST_STUDENT_PASSWORD}),
})
assert.equal(response.status,200)
const { token } = await response.json()
const headers = { Authorization:'Bearer '+token }
const profile = await fixtureFetch(root+'/overview',{headers})
assert.equal(profile.status,200)
const {recitations} = await profile.json()
assert.ok(recitations>=1000,'请先在隔离库准备该演示账号的 1000 条复述夹具')
const paths = ['/overview','/overview/activity','/materials','/reviews','/recitations']
for(const path of paths) {
  const warmup=await fixtureFetch(root+path,{headers})
  assert.equal(warmup.status,200)
  await warmup.arrayBuffer()
}
const durations=[]
await Promise.all(Array.from({length:20},async(_,worker)=>{
  for(let round=0;round<10;round++){
    const started=performance.now()
    const result=await fixtureFetch(root+paths[(worker+round)%paths.length],{headers})
    assert.equal(result.status,200)
    await result.arrayBuffer()
    durations.push(performance.now()-started)
  }
}))
durations.sort((a,b)=>a-b)
console.log(JSON.stringify({recitations,concurrency:20,requests:durations.length,
  p95Ms:Math.round(durations[Math.ceil(durations.length*.95)-1]),maxMs:Math.round(durations.at(-1))}))
