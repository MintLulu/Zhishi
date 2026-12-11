import assert from 'node:assert/strict';

const base = process.env.TEST_URL ?? 'http://127.0.0.1:18082/api/v1';
for (const key of ['TEST_CLASS_JOIN_CODE','TEST_ADMIN_ACCOUNT','TEST_ADMIN_PASSWORD',
  'TEST_TEACHER_ACCOUNT','TEST_TEACHER_PASSWORD','TEST_FOREIGN_TEACHER_ACCOUNT','TEST_FOREIGN_TEACHER_PASSWORD']) {
  assert.ok(process.env[key], key + ' must identify isolated QA fixtures');
}
const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFklEQVR4nGOQirpjtuYOg9maO1JRdwAoAgYdUVO6NwAAAABJRU5ErkJggg==','base64');

async function api(path, method, body, token, classId, status=200) {
  const response = await fetch(base+path, {
    method, headers: {
      ...(token ? {Authorization:'Bearer '+token} : {}),
      ...(classId ? {'X-Class-Id':classId} : {}),
      ...(body ? {'Content-Type':'application/json'} : {}),
    }, body: body ? JSON.stringify(body) : undefined,
  });
  const value=await response.json();
  assert.equal(response.status,status,path+' '+JSON.stringify(value));
  return value.data;
}
async function login(prefix) {
  return (await api('/auth/login','POST',{
    account:process.env[prefix+'_ACCOUNT'],password:process.env[prefix+'_PASSWORD'],
  })).accessToken;
}
async function student() {
  const account='image-'+crypto.randomUUID(), password='Images-QA-fixture-2026!'
  await api('/auth/register','POST',{account,displayName:'图片权限验收',password},undefined,undefined,201)
  const accessToken=(await api('/auth/login','POST',{account,password})).accessToken
  const membership=await api('/classes/join','POST',{joinCode:process.env.TEST_CLASS_JOIN_CODE},accessToken)
  return {token:accessToken,classId:membership.class.id};
}
async function imageStatus(id,token,classId,status) {
  const response=await fetch(base+'/images/'+id,{
    headers:{Authorization:'Bearer '+token,...(classId?{'X-Class-Id':classId}:{})},
  });
  assert.equal(response.status,status,'image access '+status);
  if(status===200) assert.match(response.headers.get('content-type'),/^image\/png/);
}
async function image(owner) {
  const form=new FormData();
  form.set('file',new Blob([png],{type:'image/png'}),'test.png');
  const response=await fetch(base+'/images',{method:'POST',headers:{
    Authorization:'Bearer '+owner.token,'X-Class-Id':owner.classId,
  },body:form});
  assert.equal(response.status,200,await response.clone().text());
  return (await response.json()).data.id;
}
async function published(owner) {
  const material=await api('/materials','POST',{
    classId:owner.classId,title:'图片生命周期',content:'用于隔离验收。',points:['权限隔离'],
  },owner.token,owner.classId,201);
  const draft=await api('/recitations','POST',{
    versionId:material.versionId,mode:'HINT',body:'公开副本不会暴露私人复述。',
  },owner.token,owner.classId,201);
  const points=await api('/material-versions/'+material.versionId+'/knowledge-points','GET',undefined,owner.token,owner.classId);
  await api('/recitations/'+draft.id+'/assessments','PUT',{
    items:points.items.map(p=>({knowledgePointId:p.id,result:'MASTERED'})),
  },owner.token,owner.classId);
  await api('/recitations/'+draft.id+'/complete','POST',undefined,owner.token,owner.classId);
  const asset=await image(owner);
  const post=await api('/posts','POST',{
    id:crypto.randomUUID(),recordId:draft.id,kind:'RECITATION',text:'自选公开内容',tags:[],images:[asset],
  },owner.token,owner.classId);
  return {post:post.id,image:asset,record:draft.id};
}

const owner=await student(),peer=await student();
const unrelatedImage=await image(peer);
const admin=await login('TEST_ADMIN'),teacher=await login('TEST_TEACHER');
const foreignTeacher=await login('TEST_FOREIGN_TEACHER');
const visible=await published(owner);
await imageStatus(visible.image,peer.token,owner.classId,200);

const previousSettings=await api('/admin/settings','GET',undefined,teacher,owner.classId);
const setPublishing=enabled=>api('/admin/settings','PUT',{
  ...previousSettings,publishEnabled:enabled,reason:'隔离测试班级可见性',
},teacher,owner.classId);
try {
  await setPublishing(false);
  await imageStatus(visible.image,peer.token,owner.classId,404);
  await imageStatus(visible.image,owner.token,owner.classId,200);
  await imageStatus(visible.image,teacher,owner.classId,200);
} finally {
  await setPublishing(previousSettings.publishEnabled);
}
await imageStatus(visible.image,peer.token,owner.classId,200);

await api('/posts/'+visible.post,'DELETE',undefined,owner.token,owner.classId);
await api('/posts/'+visible.post,'DELETE',undefined,owner.token,owner.classId);
await imageStatus(visible.image,owner.token,owner.classId,404);
await imageStatus(visible.image,admin,owner.classId,404);

const hidden=await published(owner);
await api('/admin/posts/'+hidden.post+'/hide','POST',{reason:'隔离测试审核'},teacher,owner.classId);
await imageStatus(hidden.image,teacher,owner.classId,200);
await imageStatus(hidden.image,admin,owner.classId,200);
await imageStatus(hidden.image,owner.token,owner.classId,404);
await imageStatus(hidden.image,peer.token,owner.classId,404);
await imageStatus(hidden.image,foreignTeacher,undefined,404);
await imageStatus(hidden.image,foreignTeacher,owner.classId,403);
await api('/posts/'+hidden.post,'DELETE',undefined,owner.token,owner.classId);
await api('/recitations/'+hidden.record,'DELETE',undefined,owner.token,owner.classId);
await imageStatus(hidden.image,teacher,owner.classId,200);
await imageStatus(hidden.image,peer.token,owner.classId,404);

const deleted=await published(owner);
await api('/recitations/'+deleted.record,'DELETE',undefined,owner.token,owner.classId);
await imageStatus(deleted.image,owner.token,owner.classId,404);
await imageStatus(hidden.image,teacher,owner.classId,200);
const reported=await published(owner);
await api('/posts/'+reported.post+'/reports','POST',{id:crypto.randomUUID(),reason:'审核附件留存'},
  peer.token,peer.classId);
await api('/posts/'+reported.post,'PUT',{text:'保留正文',tags:[],images:[]},
  owner.token,owner.classId,409);
await api('/posts/'+reported.post,'DELETE',undefined,owner.token,owner.classId);
await imageStatus(reported.image,teacher,owner.classId,200);
await imageStatus(reported.image,peer.token,owner.classId,404);
await imageStatus(unrelatedImage,peer.token,peer.classId,200);
console.log(JSON.stringify({
  discardedImages:[visible.image,deleted.image],
  retainedImages:[hidden.image,reported.image],
  unrelatedImage,
}));
console.log('Image access, teacher class isolation, withdrawal cleanup, source deletion and moderation retention passed');
