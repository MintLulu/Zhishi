import {readFileSync as loadSample} from 'node:fs';
import assert from 'node:assert/strict';

const base = process.env.TEST_URL ?? 'http://127.0.0.1:18082/api/v1';
for (const key of ['TEST_CLASS_JOIN_CODE','TEST_ADMIN_ACCOUNT','TEST_ADMIN_PASSWORD',
  'TEST_TEACHER_ACCOUNT','TEST_TEACHER_PASSWORD','TEST_FOREIGN_TEACHER_ACCOUNT','TEST_FOREIGN_TEACHER_PASSWORD']) {
  assert.ok(process.env[key], key + ' must identify isolated QA fixtures');
}
const png = loadSample(new URL('./fixtures/lesson.png',import.meta.url));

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
async function image(owner,bytes=png,expected='CLEAN') {
  const form=new FormData();
  form.set('file',new Blob([bytes],{type:'image/png'}),'test.png');
  const response=await fetch(base+'/images',{method:'POST',headers:{
    Authorization:'Bearer '+owner.token,'X-Class-Id':owner.classId,
  },body:form});
  if(expected==='BLOCKED') {
    assert.equal(response.status,422);
    return;
  }
  assert.equal(response.status,200,await response.clone().text());
  const data=(await response.json()).data;
  assert.equal(data.scanState,expected);
  return data.id;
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
    id:crypto.randomUUID(),recordId:draft.id,kind:'RECITATION',text:'自选公开内容 刷 单返现',tags:['代考包过'],images:[asset],
  },owner.token,owner.classId);
  assert.equal(post.filtered,true);
  assert.equal(post.text,'自选公开内容 ***');
  assert.deepEqual(post.tags,['***']);
  return {post:post.id,image:asset,record:draft.id};
}

const owner=await student(),peer=await student();
const materialForm=new FormData();
materialForm.set('file',new Blob([png],{type:'image/png'}),'lesson.png');
const materialUrl=base+'/materials/ocr';
assert.equal((await fetch(materialUrl,{method:'POST',body:materialForm})).status,401);
const recognized=await fetch(materialUrl,{method:'POST',headers:{
  Authorization:'Bearer '+owner.token,'X-Class-Id':owner.classId,
},body:materialForm});
assert.equal(recognized.status,200);
const extracted=(await recognized.json()).data;
assert.equal(extracted.text.replaceAll(' ',''),'ComputerNetwork');
assert.equal(extracted.lines,extracted.text.split('\n').length);
assert.deepEqual(extracted.reviewLines,[]);
async function extractFixture(filename, data, expected, mode='AUTO', token=owner.token) {
  const form=new FormData()
  form.set('file',new Blob([data]),filename)
  form.set('mode',mode)
  const response=await fetch(base+'/materials/extract',{method:'POST',
    headers:token?{Authorization:'Bearer '+token,'X-Class-Id':owner.classId}:{},body:form})
  assert.equal(response.status,expected,filename)
  return (await response.json()).data
}
await extractFixture('lesson.png',png,401,'AUTO',null)
await extractFixture('lesson.doc',png,415)
await extractFixture('lesson.pdf',png,422)
await extractFixture('lesson.txt','invalid mode',400,'UNKNOWN')
const textPreview=await extractFixture('lesson.md','# 计算机网络',200)
assert.equal(textPreview.blocks[0].text,'# 计算机网络')
assert.equal(textPreview.nextOffset,null)
const photoPreview=await extractFixture('lesson.png',png,200)
assert.equal(photoPreview.blocks[0].kind,'OCR')
assert.match(photoPreview.blocks[0].text,/Computer/)
const unrelatedImage=await image(peer);
assert.equal(await image(peer),unrelatedImage);
await image(peer,loadSample(new URL('./fixtures/blank.png',import.meta.url)),'BLOCKED');
const hit=loadSample(new URL('./fixtures/match.png',import.meta.url));
const blurred=await image(peer,hit,'BLURRED');
await imageStatus(blurred,owner.token,owner.classId,404);
const safe=await fetch(base+'/images/'+blurred,{headers:{Authorization:'Bearer '+peer.token,'X-Class-Id':peer.classId}});
assert.equal(safe.status,200);
assert.notDeepEqual(Buffer.from(await safe.arrayBuffer()),hit);
const admin=await login('TEST_ADMIN'),teacher=await login('TEST_TEACHER');
const foreignTeacher=await login('TEST_FOREIGN_TEACHER');
const announcement=await api('/admin/announcements','POST',{
  id:crypto.randomUUID(),title:'公告 刷单返现',body:'代考包过',
},teacher,owner.classId);
assert.equal(announcement.filtered,true);
const visible=await published(owner);
const comment={id:crypto.randomUUID(),text:'代考包过'};
for(let i=0;i<2;i++) {
  const result=await api('/posts/'+visible.post+'/comments','POST',comment,peer.token,peer.classId);
  assert.equal(result.filtered,true);
  assert.equal(result.comments.filter(c=>c.text==='***').length,1);
}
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
