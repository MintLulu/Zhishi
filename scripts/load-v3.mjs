import { fixtureFetch } from './test-fixtures.mjs'
import assert from 'node:assert/strict'
const base=process.env.TEST_URL||'http://127.0.0.1:8080/api/v1'
const response=await fixtureFetch(base+'/auth/login',{
  method:'POST',headers:{'Content-Type':'application/json'},
  body:JSON.stringify({username:process.env.TEST_STUDENT_ACCOUNT,password:process.env.TEST_STUDENT_PASSWORD}),
})
assert.equal(response.status,200)
const headers={Authorization:'Bearer '+(await response.json()).token}
const overview=await fixtureFetch(base+'/overview',{headers})
assert.equal(overview.status,200)
const {recitations}=await overview.json()
assert.ok(recitations>=1000,'请先在隔离恢复库准备 1000 条完成复述')
const paths=['/overview/activity?period=90','/learning-plan','/library/courses','/overview/courses','/reviews']
for(const path of paths) {
  const ping=await fixtureFetch(base+path,{headers})
  assert.equal(ping.status,200,path)
  await ping.arrayBuffer()
}
const spans=[]
await Promise.all(Array.from({length:20},async(_,worker)=>{
  for(let round=0;round<10;round++){
    const begin=performance.now()
    const path=paths[(worker+round)%paths.length]
    const result=await fixtureFetch(base+path,{headers})
    assert.equal(result.status,200,path)
    await result.arrayBuffer()
    spans.push(performance.now()-begin)
  }
}))
spans.sort((a,b)=>a-b)
console.log(JSON.stringify({recitations,workers:20,requests:spans.length,p95Ms:Math.round(spans[Math.ceil(spans.length*.95)-1]),maxMs:Math.round(spans.at(-1))}))
