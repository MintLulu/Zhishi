import test from 'node:test'
import assert from 'node:assert/strict'
import {createServer} from 'node:http'
import {fixtureFetch} from './test-fixtures.mjs'

test('legacy admin requests select configured class rather than first class; explicit scope is preserved',async()=>{
  const previous=process.env.TEST_CLASS_JOIN_CODE
  process.env.TEST_CLASS_JOIN_CODE='MAIN-CODE'
  const requests=[]
  const server=createServer(async(req,res)=>{
    requests.push({path:req.url,scope:req.headers['x-class-id']})
    res.setHeader('Content-Type','application/json')
    const data=req.url==='/api/v1/auth/login'?{accessToken:'test-admin-token',user:{role:'ADMIN',account:'fixture-admin'}}:
      req.url==='/api/v1/admin/classes'?[{id:'foreign-first',joinCode:'OTHER'},{id:'expected-main',joinCode:'MAIN-CODE'}]:{scope:req.headers['x-class-id']??null}
    res.end(JSON.stringify({code:'OK',data}))
  })
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve))
  try{
    const base='http://127.0.0.1:'+server.address().port+'/api/v1'
    const login=await (await fixtureFetch(base+'/auth/login',{method:'POST',body:JSON.stringify({username:'fixture-admin',password:'test-only'})})).json()
    assert.equal(login.user.cohort,'expected-main')
    const value=await (await fixtureFetch(base+'/admin/classroom',{headers:{Authorization:'Bearer '+login.token}})).json()
    assert.equal(value.scope,'expected-main')
    const explicit=await (await fixtureFetch(base+'/admin/classroom',{headers:{Authorization:'Bearer '+login.token,'X-Class-Id':'explicit-class'}})).json()
    assert.equal(explicit.scope,'explicit-class')
    assert.equal(requests.find(r=>r.path==='/api/v1/admin/classes').scope,undefined)
    process.env.TEST_CLASS_JOIN_CODE='MISSING-CODE'
    await assert.rejects(fixtureFetch(base+'/auth/login',{method:'POST',body:JSON.stringify({username:'fixture-admin',password:'test-only'})}),/missing or disabled/)
  }finally{await new Promise(resolve=>server.close(resolve));if(previous===undefined)delete process.env.TEST_CLASS_JOIN_CODE;else process.env.TEST_CLASS_JOIN_CODE=previous}
})
