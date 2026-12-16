import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { fixtureClassId } from './test-fixtures.mjs';

const root=process.env.TEST_URL ?? 'http://127.0.0.1:8080/api/v1';
const account=process.env.TEST_ADMIN_ACCOUNT;
const password=process.env.TEST_ADMIN_PASSWORD;
assert.ok(account && password && process.env.TEST_CLASS_JOIN_CODE,
  'Set TEST_ADMIN_ACCOUNT, TEST_ADMIN_PASSWORD and TEST_CLASS_JOIN_CODE for an isolated regression server');
let classId;

async function call(path,method='GET',data,token) {
  const r=await fetch(root+path,{method,headers:{
    ...(token?{Authorization:'Bearer '+token}:{}),
    ...(token && classId?{'X-Class-Id':classId}:{}),
    ...(data?{'Content-Type':'application/json'}:{})
  },body:data?JSON.stringify(data):undefined});
  const value=await r.json();
  assert.ok(r.ok,path+' '+JSON.stringify(value));
  return value.data;
}
const admin=await call('/auth/login','POST',{account,password});
classId=await fixtureClassId(root,admin.accessToken);
const list=await call('/admin/materials','GET',undefined,admin.accessToken);
if (!list.some(row=>row.title==='V3 验收练习')) {
  await call('/admin/materials','POST',{
    title:'V3 验收练习',content:'栈仅允许从栈顶操作。队列从队尾入队、队首出队。',
    course:'数据结构',points:['栈的规则','队列的规则']
  },admin.accessToken);
}
const cases=['smoke','v2-progress','learning-v2','reliability-v2','workspace-v3','learning-v3','social-v3','classroom-v3'];
const failures=[];
for (const name of cases) {
  const path=fileURLToPath(new URL('./'+name+'.mjs',import.meta.url));
  const result=spawnSync(process.execPath,[path],{stdio:'inherit'});
  if (result.status!==0) failures.push(name);
}
assert.deepEqual(failures,[],'Regression scenarios failed');
console.log(cases.length+' inherited V3 scenario scripts passed');
