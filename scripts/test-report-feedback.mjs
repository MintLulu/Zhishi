import assert from 'node:assert/strict';

const base = process.env.TEST_URL ?? 'http://127.0.0.1:18082/api/v1';

async function api(path, method, body, token, classId, status=200) {
  const response = await fetch(base+path, {
    method, headers: {
      ...(token ? {Authorization:'Bearer '+token} : {}),
      ...(classId ? {'X-Class-Id':classId} : {}),
      ...(body ? {'Content-Type':'application/json'} : {}),
    }, body: body ? JSON.stringify(body) : undefined,
  });
  const value=await response.json();
  assert.equal(response.status,status,path+' '+value.code+' '+value.message);
  return value.data;
}
async function login(prefix) {
  return (await api('/auth/login','POST',{
    account:process.env[prefix+'_ACCOUNT'],password:process.env[prefix+'_PASSWORD'],
  })).accessToken;
}
async function student() {
  const account='report-'+crypto.randomUUID(), password='Reports-QA-fixture-2026!'
  await api('/auth/register','POST',{account,displayName:'举报验收',password},undefined,undefined,201)
  const accessToken=(await api('/auth/login','POST',{account,password})).accessToken
  const membership=await api('/classes/join','POST',{joinCode:process.env.TEST_CLASS_JOIN_CODE},accessToken)
  return {token:accessToken,classId:membership.class.id};
}
async function published(owner) {
  const material=await api('/materials','POST',{
    classId:owner.classId,title:'举报处理',content:'用于隔离验收。',points:['权限隔离'],
  },owner.token,owner.classId,201);
  const draft=await api('/recitations','POST',{
    versionId:material.versionId,mode:'HINT',body:'公开副本不会暴露私人复述。',
  },owner.token,owner.classId,201);
  const points=await api('/material-versions/'+material.versionId+'/knowledge-points','GET',undefined,owner.token,owner.classId);
  await api('/recitations/'+draft.id+'/assessments','PUT',{
    items:points.items.map(p=>({knowledgePointId:p.id,result:'MASTERED'})),
  },owner.token,owner.classId);
  await api('/recitations/'+draft.id+'/complete','POST',undefined,owner.token,owner.classId);
  return (await api('/posts','POST',{
    id:crypto.randomUUID(),recordId:draft.id,kind:'RECITATION',text:'公开内容',tags:[],images:[],
  },owner.token,owner.classId)).id
}

for(const key of ['TEST_CLASS_JOIN_CODE','TEST_ADMIN_ACCOUNT','TEST_ADMIN_PASSWORD']) assert.ok(process.env[key],key)
const admin=await login('TEST_ADMIN')
const owner=await student(), peer=await student()
const cid=owner.classId
for(const comment of [false,true]) {
  for(const action of ['DISMISS','HIDE','DELETE']) {
    const path='/posts/'+await published(owner)
    const commentId=comment?crypto.randomUUID():undefined
    if(comment) await api(path+'/comments','POST',{id:commentId,text:'测试评论'},owner.token,cid)
    const report=await api(path+'/reports','POST',{commentId,reason:'仅管理员可见的举报'},peer.token,cid)
    const reason='处理结果-'+crypto.randomUUID()
    for(let i=0;i<2;i++) await api('/admin/reports/'+report.id+'/resolve','PUT',{action,reason},admin,cid)
    const notices=async user=>(await api('/notices','GET',undefined,user.token,cid)).filter(n=>n.body?.includes(reason))
    const results=await notices(peer)
    assert.equal(results.length,1)
    assert.equal(results[0].kind,'REPORT_RESULT')
    const received=await notices(owner)
    assert.equal(received.length,action==='DISMISS'?0:1)
    if(received.length) {
      assert.equal(received[0].title,'你的'+(comment?'评论':'成果')+'已被'+(action==='HIDE'?'下架':'删除'))
      assert.ok(!received[0].body.includes('仅管理员可见的举报'))
      await api('/notices/'+received[0].id+'/read','PUT',{},peer.token,cid,404)
      await api('/notices/'+received[0].id+'/read','PUT',{},owner.token,cid)
      assert.equal((await notices(owner))[0].read,true)
    }
    console.log(comment?'comment':'post',action,'passed')
  }
}
