import assert from 'node:assert/strict';

const base = process.env.TEST_URL ?? 'http://127.0.0.1:8080/api/v1';
const joinCode = process.env.TEST_CLASS_JOIN_CODE;
assert.ok(joinCode, 'TEST_CLASS_JOIN_CODE must be an isolated test class');

async function api(path, { method = 'GET', body, token, status = 200 } = {}) {
  const response = await fetch(base + path, {
    method, headers: {
      'X-Request-Id': 'integration-test',
      ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
      ...(token ? { Authorization: 'Bearer ' + token } : {})
    },
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  const result = await response.json();
  assert.equal(response.status, status, path + ' ' + JSON.stringify(result));
  if (path !== '/health') {
    assert.equal(response.headers.get('x-request-id'), 'integration-test');
    assert.equal(result.requestId, 'integration-test');
    if (status < 400) assert.equal(result.code, 'OK');
  }
  return result.data ?? result;
}

async function student(code) {
  const auth = await api('/auth/register', {
    method: 'POST', status: 201,
    body: { account: 'contract-' + crypto.randomUUID(), displayName: 'Contract Test', password: 'ci-only-Password7!' }
  });
  const membership = await api('/classes/join', {
    method: 'POST', token: auth.accessToken, body: { joinCode: code }
  });
  return { token: auth.accessToken, classId: membership.class.id };
}

assert.equal((await api('/health')).status,'ok');
const { token,classId } = await student(joinCode);
const peer = await student(joinCode);
const otherClass = process.env.TEST_OTHER_CLASS_JOIN_CODE ? await student(process.env.TEST_OTHER_CLASS_JOIN_CODE) : null;

const material = await api('/materials', {
  method: 'POST', status: 201, token,
  body: { classId, sourceType: 'STUDENT_PERSONAL', visibility: 'OWNER_AND_TEACHERS',
    title: 'Cache', content: 'A cache stores reusable data.', parseMode: 'AUTO' }
});
assert.equal(material.parseStatus,'AWAITING_CONFIRMATION');
assert.equal(material.parseMode,'AUTO');
const suggestions = await api('/material-versions/' + material.currentVersionId + '/knowledge-points', {token});
assert.ok(suggestions.items.length > 0);
assert.ok(suggestions.items.every(point=>point.origin==='AUTO'));
await api('/recitations', {token,method:'POST',status:422,body:{versionId:material.currentVersionId,mode:'HINT'}});
await api('/material-versions/' + material.currentVersionId + '/knowledge-points', {
  token,method:'PUT',body:{items:suggestions.items.map(({id,pointText,positionNo})=>({id,pointText,positionNo}))}
});
const autoVersion = await api('/material-versions/'+material.currentVersionId,{token});
assert.equal(autoVersion.parseStatus,'READY');
assert.equal(autoVersion.parseMode,'AUTO');
const kept = await api('/material-versions/'+material.currentVersionId+'/knowledge-points',{token});
assert.deepEqual(kept.items.map(p=>[p.id,p.origin]),suggestions.items.map(p=>[p.id,p.origin]));
const failed = await api('/materials', {token,method:'POST',status:201,body:{classId,title:'Unparseable',content:'??? ���',parseMode:'AUTO'}});
assert.equal(failed.parseStatus,'PROCESSING_FAILED');
await api('/materials/' + material.id, { token: peer.token, status: 404 });
const versionId = material.currentVersionId;
const { items: points } = await api('/material-versions/' + versionId + '/knowledge-points', {
  token, method: 'PUT', body: { items: [{ pointText: 'Cache purpose', positionNo: 1 }] }
});
const [point] = points;
const { terms } = await api('/material-versions/' + versionId + '/my-keywords', {
  token, method: 'PUT', body: { terms: ['cache', ' cache '] }
});
assert.deepEqual(terms,['cache']);
await api('/materials/' + material.id, { token, method: 'PATCH', body: {visibility:'CLASS'} });
await api('/materials/' + material.id, { token: peer.token });
if (otherClass) await api('/materials/' + material.id, { token: otherClass.token,status:404 });

const recitation = await api('/recitations', {
  token, method: 'POST', status: 201, body: { versionId, mode: 'CHALLENGE', body: 'Stores data for reuse.' }
});
assert.equal(recitation.state, 'DRAFT');
assert.equal(recitation.keywords, undefined);
assert.equal(recitation.content, undefined);
await api('/recitations/' + recitation.id, { token: peer.token, status: 404 });
await api('/recitations/' + recitation.id, {
  token, method: 'PATCH', status: 409, body: { revision: 99, body: 'Must not overwrite the draft.' }
});
await api('/recitations/' + recitation.id + '/complete', { token, method: 'POST', status: 409 });
await api('/material-versions/' + versionId + '/knowledge-points',{token,method:'PUT',status:409,body:{items:[]}});
const assessed = await api('/recitations/' + recitation.id + '/evaluate', {token,method:'POST'});
assert.equal(assessed.stage,'ASSESS');
assert.equal((await api('/recitations/' + recitation.id,{token})).stage,'ASSESS');
await api('/recitations/' + recitation.id, {token,method:'PATCH',status:409,body:{revision:assessed.revision,body:'forbidden'}});
await api('/recitations/draft', {token,method:'PUT',status:409,body:{id:recitation.id,revision:assessed.revision,text:'forbidden'}});
assert.equal((await api('/recitations/' + recitation.id + '/evaluate',{token,method:'POST'})).revision,assessed.revision);
await api('/recitations/' + recitation.id + '/assessments', {
  token, method: 'PUT', body: { items: [{ knowledgePointId: point.id, result: 'MISSED' }] }
});
const completed = await api('/recitations/' + recitation.id + '/complete', { token, method: 'POST' });
assert.equal(completed.state, 'COMPLETED');
assert.equal((await api('/recitations/' + recitation.id + '/complete',{token,method:'POST'})).state,'COMPLETED');
await api('/recitations/' + recitation.id,{token,method:'PATCH',status:409,body:{revision:completed.revision,body:'forbidden'}});
await api('/recitations/draft',{token,method:'PUT',status:409,body:{id:recitation.id,revision:completed.revision,text:'forbidden'}});
const weaknesses = await api('/weak-points?classId=' + classId, { token });
assert.equal(weaknesses.items.find(item => item.knowledgePointId === point.id)?.latestResult, 'MISSED');
await api('/reviews', { token });
await api('/overview/activity?period=7', { token });
await api('/settings', { token });
await api('/learning-plan', { token });
await api('/library/courses', { token });
await api('/notices', { token });
await api('/ai', { token });
await api('/studies', { token });
await api('/posts', { token });
await api('/admin/classes', { token, status: 403 });
console.log('Passed F1–F3, same-class privacy, revision, frozen points, weak-point derivation and extension reads');
if (otherClass) console.log('Passed cross-class material rejection');
else console.log('Skipped cross-class scenario: no TEST_OTHER_CLASS_JOIN_CODE');
