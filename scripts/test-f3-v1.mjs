import assert from 'node:assert/strict';

const base = process.env.TEST_URL ?? 'http://127.0.0.1:15348/api/v1';
assert.equal(new URL(base).hostname, '127.0.0.1', 'F3 fixtures require an isolated loopback API');
const suffix = crypto.randomUUID();
async function call(path, { token, classId, method = 'GET', body, status = 200 } = {}) {
  const response = await fetch(base + path, {
    method,
    headers: {
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
      ...(classId ? { 'X-Class-Id': classId } : {}),
      ...(token ? { Authorization: 'Bearer ' + token } : {})
    },
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  const result = await response.json();
  assert.equal(response.status, status, path + ' ' + JSON.stringify(result));
  return result.data ?? result;
}
async function register(name) {
  const account = name + '-' + suffix
  const password = 'F3-fixture-no-secrets-7!'
  await call('/auth/register', {
    method: 'POST', status: 201,
    body: { account, displayName: name, password }
  })
  return (await call('/auth/login', { method: 'POST', body: { account, password } })).accessToken
}
const token = await register('f3-owner');
const peer = await register('f3-peer');
const get = (path, status = 200) => call(path, { token, status });
const send = (path, method, body, status = 200) => call(path, { token, method, body, status });

const material = await send('/materials', 'POST', {
  title: 'Memory and caching', content: 'Fixture reference text',
  points: ['First knowledge point', 'Second knowledge point']
}, 201);
const versionId = material.versionId;
assert.ok((await get('/materials?scope=PERSONAL')).items.some(item => item.versionId === versionId));
await call('/material-versions/' + versionId, { token: peer, status: 404 });
const versionPath = '/material-versions/' + versionId;
await send(versionPath + '/my-keywords', 'PUT', { terms: ['second', 'first'] });
const { items: [a, b] } = await get(versionPath + '/knowledge-points');
const flow = 'F3_V02';
const draft = await send('/recitations', 'POST', { versionId, mode: 'CHALLENGE', flow }, 201);
const path = '/recitations/' + draft.id;
assert.equal(draft.content, undefined);
assert.equal(draft.keywords, undefined);
await get(path + '/challenge-keywords', 409);
await send(path + '/seal-first', 'POST', { revision: draft.revision, body: '', skipFirst: false }, 400);
const first = await send(path, 'PATCH', { revision: draft.revision, flow, body: 'Independent first.' });
assert.equal((await get(path)).body, 'Independent first.');
const sealed = await send(path + '/seal-first', 'POST', {
  revision: first.revision, body: first.body, skipFirst: false
});
assert.equal(sealed.stage, 'SUPPLEMENT');
assert.equal(sealed.content, undefined);
assert.equal((await get(path)).content, undefined);
await send(versionPath + '/my-keywords', 'PUT', { terms: ['changed'] });
assert.deepEqual((await get(path + '/challenge-keywords')).terms, ['second', 'first']);
await send(path, 'PATCH', { revision: first.revision, flow, body: 'Stale overwrite' }, 409);
await send(path, 'PATCH', { revision: sealed.revision, flow, body: 'Overwrite' }, 409);
const saved = await send(path, 'PATCH', { revision: sealed.revision, flow, supplementBody: 'Supplement.' });
const assessed = await send(path + '/evaluate', 'POST', { revision: saved.revision, flow });
assert.equal(assessed.stage, 'ASSESS');
const noAi = await send(path + '/preassessment', 'POST', { revision: assessed.revision, source: 'PERSONAL' });
assert.equal(noAi.available, false);
const partial = await send(path + '/assessments', 'PUT', {
  revision: assessed.revision, items: [{ knowledgePointId: a.id, result: 'MISSED' }]
});
await send(path + '/complete', 'POST', { revision: partial.revision }, 409);
const choices = [{ knowledgePointId: a.id, result: 'MASTERED' }, { knowledgePointId: b.id, result: 'UNSURE' }];
const picked = await send(path + '/assessments', 'PUT', { revision: partial.revision, items: choices });
const completed = await Promise.all(Array.from({ length: 2 }, () =>
  send(path + '/complete', 'POST', { revision: picked.revision })));
assert.deepEqual(completed[0], completed[1]);
assert.equal(completed[0].stage, 'COMPLETE');
assert.equal(completed[0].body, 'Independent first.');
assert.equal(completed[0].supplementBody, 'Supplement.');
assert.deepEqual(completed[0].assessmentItems, choices);
assert.equal(completed[0].aiResult, null);
await call(path, { token: peer, status: 404 });

assert.deepEqual((await get('/weak-points?classId=&page=1')).items.map(item => item.knowledgePointId), [b.id]);
const reviews = (await get('/reviews')).filter(row => row.versionId === versionId);
assert.equal(reviews.length, 2);
assert.ok(reviews.find(row => row.rating === 'MASTERED').due > reviews.find(row => row.rating === 'UNSURE').due);
const weak = (await get('/weak-points')).items[0];
assert.equal(weak.version, material.version);
const targeted = reviews.find(item => item.id === weak.reviewId);
assert.ok(targeted);
const recall = '/reviews/' + targeted.id + '/recall';
await call(recall, {token: peer, status: 404});
assert.equal((await get(recall)).point, b.pointText);
const practice = {attemptId:crypto.randomUUID(), rating:'MASTERED'};
await call(recall,{token:peer,method:'POST',body:practice,status:404});
const otherTask = reviews.find(item => item.id !== targeted.id);
const otherHistory = await get('/reviews/'+otherTask.id+'/history');
const attempts = await Promise.all([send(recall,'POST',practice),send(recall,'POST',practice)]);
assert.deepEqual(attempts[0],attempts[1]);
assert.ok(attempts[0].due > targeted.due);
assert.equal((await get('/reviews/'+targeted.id+'/history')).filter(row => row.action === 'RECALL').length, 1);
assert.equal((await get('/reviews')).find(row => row.id === targeted.id).rating, 'MASTERED');
assert.deepEqual(await get('/reviews/'+otherTask.id+'/history'),otherHistory);
assert.deepEqual((await get(path)).assessmentItems,choices);
await send(recall,'POST',{...practice,rating:'MISSED'},409);
await send('/reviews/'+otherTask.id+'/recall','POST',practice,409);
const another = await send(recall,'POST',{attemptId:crypto.randomUUID(),rating:'MISSED'});
assert.ok(another.due < targeted.due);
assert.equal((await get('/reviews/'+targeted.id+'/history')).filter(row => row.action === 'RECALL').length,2);

const atomic = await send('/recitations','POST',{versionId,mode:'HINT',flow,body:'An atomic answer'},201);
const atomicPath = '/recitations/'+atomic.id;
const evaluation = await send(atomicPath+'/evaluate','POST',{flow,revision:atomic.revision});
const before = await get(atomicPath+'/assessments');
await send(atomicPath+'/complete','POST',{revision:evaluation.revision,items:choices.slice(0,1)},409);
await send(atomicPath+'/complete','POST',{revision:evaluation.revision,items:[choices[0],choices[0]]},400);
await send(atomicPath+'/complete','POST',{revision:evaluation.revision,items:[choices[0],{...choices[1],knowledgePointId:crypto.randomUUID()}]},400);
await send(atomicPath+'/complete','POST',{revision:evaluation.revision-1,items:choices},409);
assert.deepEqual(await get(atomicPath+'/assessments'),before);
assert.equal((await get(atomicPath)).stage,'ASSESS');
const submitted = {revision:evaluation.revision,items:choices};
const finished = await Promise.all([send(atomicPath+'/complete','POST',submitted),send(atomicPath+'/complete','POST',submitted)]);
assert.deepEqual(finished[0].assessmentItems,choices);
assert.deepEqual(finished[0],finished[1]);
await send(atomicPath+'/complete','POST',{...submitted,items:[{...choices[0],result:'MISSED'},choices[1]]},409);
for (const task of reviews) assert.equal((await get('/reviews/'+task.id+'/history')).filter(row=>row.recitationId===atomic.id).length,1);
const legacy = await send('/recitations', 'POST', { versionId, mode: 'HINT', body: 'Old client text.' }, 201);
assert.equal(legacy.flow, undefined);
assert.equal((await get('/recitations/drafts')).items.some(item => item.id === legacy.id), true);
assert.equal((await get('/recitations')).some(item => item.id === draft.id), true);
assert.deepEqual(await get(path + '/share-targets'), []);
const exported = await get(path + '/export');
assert.equal(exported.supplementBody, 'Supplement.');
assert.deepEqual(exported.assessmentItems, choices);

if (process.env.TEST_CLASS_JOIN_CODE) {
  const joined = await send('/classes/join', 'POST', { joinCode: process.env.TEST_CLASS_JOIN_CODE });
  const classId = joined.class.id;
  assert.deepEqual((await get('/weak-points?classId=' + classId)).items.map(item => item.knowledgePointId), [b.id]);
  assert.deepEqual(await get(path + '/share-targets'), [joined.class]);
  const post = await send('/posts', 'POST', {
    kind: 'RECITATION', recordId: draft.id, classId, text: 'My learning result.', tags: [], images: []
  });
  assert.equal(post.classId, classId);
  assert.equal(post.text, 'My learning result.');
  assert.equal(post.body, undefined);
  assert.equal(post.aiResult, undefined);
  const postPath = '/posts/' + post.id;
  // 未加入任何班级的同学先被要求选择班级（400 MISSING_CLASS_ID），读不到帖子
  await call(postPath, { token: peer, status: 400 });
  if (process.env.TEST_TEACHER_ACCOUNT) {
    await call('/classes/join', { token: peer, method: 'POST', body: { joinCode: process.env.TEST_CLASS_JOIN_CODE } });
    const teacher = (await call('/auth/login', { method: 'POST', body: {
      account: process.env.TEST_TEACHER_ACCOUNT, password: process.env.TEST_TEACHER_PASSWORD
    } })).accessToken;
    const original = await call('/admin/settings', { token: teacher, classId });
    const changeVisibility = publishEnabled => call('/admin/settings', { token: teacher, classId,
      method: 'PUT', body: { ...original, publishEnabled, reason: 'F3 visibility fixture' } });
    const comment = { id: crypto.randomUUID(), text: 'Peer feedback' };
    await call(postPath + '/bookmark', { token: peer, classId, method: 'PUT', body: { enabled: true } });
    await call(postPath + '/comments', { token: peer, classId, method: 'POST', body: comment });
    try {
      await changeVisibility(false);
      assert.deepEqual(await get(path + '/share-targets'), []);
      assert.equal((await call(postPath, { token, classId })).comments.length, 0);
      assert.equal((await call(postPath, { token, classId })).commentCount, 0);
      for (const url of ['/posts', '/posts?bookmarked=true']) {
        assert.ok(!(await call(url, { token: peer, classId })).some(item => item.id === post.id));
      }
      await call(postPath, { token: peer, classId, status: 404 });
      await call(postPath + '/likes', { token: peer, classId, method: 'PUT', body: { enabled: true }, status: 404 });
      assert.equal((await call('/admin' + postPath, { token: teacher, classId })).comments[0].id, comment.id);
    } finally {
      await changeVisibility(original.publishEnabled);
    }
    assert.ok((await call('/posts?bookmarked=true', { token: peer, classId })).some(item => item.id === post.id));
    assert.equal((await call(postPath, { token: peer, classId })).comments[0].id, comment.id);
  }
}
await send('/materials/'+material.id+'/archive','PUT',{archived:true});
await get(recall,404);
await send(recall,'POST',{attemptId:crypto.randomUUID(),rating:'MISSED'},404);
console.log('F3 personal material, legacy draft, revisions and completion passed.');
