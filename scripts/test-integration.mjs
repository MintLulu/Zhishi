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
  token, method: 'PUT', body: { items: [{ pointText: 'Cache purpose', positionNo: 1 }, { pointText: 'Stale data', positionNo: 2 }] }
});
const [point, otherPoint] = points;

const emptyLegacy = await api('/recitations', {
  token, method: 'POST', status: 201, body: { versionId, mode: 'HINT', body: '   ' }
});
const emptyPath = '/recitations/' + emptyLegacy.id;
const legacyItems = [{ knowledgePointId: point.id, result: 'MISSED' }];
assert.equal((await api(emptyPath + '/assessments', {
  token, method: 'PUT', status: 400, body: { items: legacyItems }
})).code, 'VALIDATION_ERROR');
const unchanged = await api(emptyPath, { token });
assert.equal(unchanged.stage, 'DRAFT');
assert.equal(unchanged.revision, emptyLegacy.revision);
assert.deepEqual((await api(emptyPath + '/assessments', { token })).items, []);
const legacySaved = await api(emptyPath, {
  token, method: 'PATCH', body: { revision: emptyLegacy.revision, body: 'Legacy draft text.' }
});
await api(emptyPath + '/assessments', { token, method: 'PUT', body: { items: legacyItems } });
const firstLegacyAssessment = await api(emptyPath, { token });
assert.equal(firstLegacyAssessment.stage, 'ASSESS');
assert.equal(firstLegacyAssessment.revision, legacySaved.revision + 1);
await api(emptyPath + '/assessments', { token, method: 'PUT', body: { items: legacyItems } });
assert.equal((await api(emptyPath, { token })).revision, firstLegacyAssessment.revision);
await api(emptyPath, { token, method: 'DELETE' });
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
  token, method: 'PUT', body: { items: [{ knowledgePointId: point.id, result: 'MISSED' }, { knowledgePointId: otherPoint.id, result: 'UNSURE' }] }
});
const completed = await api('/recitations/' + recitation.id + '/complete', { token, method: 'POST' });
assert.equal(completed.state, 'COMPLETED');
assert.equal((await api('/recitations/' + recitation.id + '/complete',{token,method:'POST'})).state,'COMPLETED');
await api('/recitations/' + recitation.id,{token,method:'PATCH',status:409,body:{revision:completed.revision,body:'forbidden'}});
await api('/recitations/draft',{token,method:'PUT',status:409,body:{id:recitation.id,revision:completed.revision,text:'forbidden'}});
const weaknesses = await api('/weak-points?classId=' + classId, { token });
assert.equal(weaknesses.items.find(item => item.knowledgePointId === point.id)?.latestResult, 'MISSED');
// The legacy completion remains the source of weak points until the enhanced one is confirmed.
const f3 = { flow: 'F3_V02' };
const challenge = await api('/recitations', {
  token, method: 'POST', status: 201, body: { versionId, mode: 'CHALLENGE', ...f3 }
});
const path = '/recitations/' + challenge.id;
assert.equal(challenge.flow, f3.flow);
assert.equal(challenge.stage, 'DRAFT');
assert.equal(challenge.keywords, undefined);
assert.equal(challenge.content, undefined);
await api(path + '/challenge-keywords', { token, status: 409 });
await api(path + '/challenge-keywords', { token: peer.token, status: 404 });
await api(path, { token, method: 'PATCH', status: 409, body: { revision: challenge.revision, body: '旧版写入' } });
await api(path, { token, method: 'DELETE', status: 409 });
await api(path, { token, method: 'PATCH', status: 400, body: { revision: challenge.revision, ...f3 } });
await api(path + '/seal-first', {
  token, method: 'POST', status: 400, body: { revision: challenge.revision, skipFirst: true }
});
await api(path + '/evaluate', { token, method: 'POST', status: 409, body: { revision: challenge.revision, ...f3 } });
await api(path + '/seal-first', {
  token, method: 'POST', status: 409, body: { revision: 99, body: '过期写入', skipFirst: false }
});
await api(path + '/seal-first', {
  token, method: 'POST', status: 400, body: { revision: challenge.revision, body: '不许假称空白', skipFirst: true }
});
const sealed = await api(path + '/seal-first', {
  token, method: 'POST', body: { revision: challenge.revision, body: '', skipFirst: true }
});
assert.equal(sealed.stage, 'SUPPLEMENT');
assert.equal(sealed.body, '');
assert.equal(sealed.revision, challenge.revision + 1);
assert.equal(sealed.points, undefined);
const scoped = await api('/recitations?classId=' + classId, { token });
const sealedSummary = scoped.find(item => item.id === challenge.id);
assert.equal(sealedSummary?.flow, f3.flow);
assert.equal(sealedSummary?.state, 'DRAFT');
const draftList = '/recitations/drafts?classId=' + classId;
const draftPage = await api(draftList, { token });
assert.deepEqual(draftPage, { items: [sealedSummary], nextCursor: null });
assert.deepEqual(Object.keys(draftPage.items[0]).sort(),
  ['classId', 'flow', 'id', 'mode', 'state', 'title', 'updated', 'version', 'versionId']);
assert.deepEqual(await api(draftList, { token: peer.token }), { items: [], nextCursor: null });
for (const cursor of ['', 'invalid', '2147483648000|' + challenge.id]) {
  await api(draftList + '&cursor=' + encodeURIComponent(cursor), { token, status: 400 });
}
const peerList = await api('/recitations?classId=' + classId, { token: peer.token });
assert.ok(peerList.every(item => item.id !== challenge.id));
if (otherClass) {
  await api('/recitations?classId=' + otherClass.classId, { token, status: 403 });
  await api('/recitations/drafts?classId=' + otherClass.classId, { token, status: 403 });
}
await api('/ai/recitations/' + challenge.id, { token, method: 'POST', status: 409, body: {} });
assert.deepEqual((await api(path + '/challenge-keywords', { token })).terms, ['cache']);
await api('/material-versions/' + versionId + '/my-keywords', { token, method: 'PUT', body: { terms: ['new keyword'] } });
assert.deepEqual((await api(path + '/challenge-keywords', { token })).terms, ['cache']);
await api(path, { token, method: 'PATCH', status: 409, body: { revision: sealed.revision, body: '不能回填', ...f3 } });
await api(path + '/evaluate', { token, method: 'POST', status: 400, body: { revision: sealed.revision, ...f3 } });
const supplement = await api(path, {
  token, method: 'PATCH', body: { revision: sealed.revision, supplementBody: '缓存可以复用数据。', ...f3 }
});
assert.equal((await api(path, { token })).supplementBody, '缓存可以复用数据。');
await api(path + '/evaluate', { token, method: 'POST', status: 409, body: { revision: sealed.revision, ...f3 } });
await api(path + '/evaluate', { token, method: 'POST', status: 400, body: f3 });
const enhanceAssess = await api(path + '/evaluate', { token, method: 'POST', body: { revision: supplement.revision, ...f3 } });
assert.equal(enhanceAssess.stage, 'ASSESS');
assert.deepEqual((await api(draftList, { token })).items.map(({id, state}) => ({id, state})),
  [{ id: challenge.id, state: 'ASSESS' }]);
if (process.env.TEST_F3_DIFY_MODE === 'disabled') {
  const unavailable = await api(path + '/preassessment', {
    token, method: 'POST', body: { revision: enhanceAssess.revision }
  });
  assert.equal(unavailable.available, false);
  assert.deepEqual(unavailable.items, []);
  assert.equal(unavailable.revision, enhanceAssess.revision);
  await api(path + '/preassessment', { token: peer.token, method: 'POST', status: 404, body: { revision: enhanceAssess.revision } });
  const chatUnavailable = await api(path + '/assessment-chat', {
    token, method: 'POST', body: { revision: enhanceAssess.revision, message: '把第一个改为掌握', selections: [] }
  });
  assert.equal(chatUnavailable.available, false);
  assert.equal(chatUnavailable.kind, undefined);
  assert.deepEqual((await api(path + '/assessments', { token })).items, []);
}
if (process.env.TEST_F3_DIFY_MODE === 'fixture') {
  const generation = await api(path + '/preassessment', { token, method: 'POST', body: { revision: enhanceAssess.revision } });
  assert.equal(generation.available, true);
  assert.deepEqual(generation.items, [{ knowledgePointId: point.id, result: 'UNSURE', reason: '提示后补出',
    source: 'SUPPLEMENT', quote: '缓存可以复用数据。' }]);
  const chat = (message, extras = {}, status = 200) => api(path + '/assessment-chat', {
    token, method: 'POST', status, body: {
      revision: enhanceAssess.revision, message, selections: [{ knowledgePointId: point.id, result: 'UNSURE' }], ...extras
    }
  });
  const forgedExplanation = await chat('为什么第一个是存疑？');
  assert.equal(forgedExplanation.available, false);
  assert.equal(forgedExplanation.result, undefined);
  const proposedChange = await chat('把第一个改成掌握');
  assert.equal(proposedChange.available, true);
  assert.equal(proposedChange.kind, 'CHANGE');
  assert.equal(proposedChange.result, 'MASTERED');
  assert.equal(proposedChange.knowledgePointId, point.id);
  assert.deepEqual((await api(path + '/assessments', { token })).items, []);

  const fixture = process.env.TEST_F3_DIFY_FIXTURE_URL;
  assert.ok(fixture, 'fixture mode uses an isolated stub');
  const delayed = chat('请重新看第一个，阻塞回包', {}, 409);
  let pending = false;
  try {
    for (let tries = 0; tries < 50 && !pending; tries++) {
      pending = (await (await fetch(fixture + '/pending')).json()).pending;
      if (!pending) await new Promise(resolve => setTimeout(resolve, 30));
    }
    assert.ok(pending, 'provider request reached controlled wait');
    const newer = await api(path + '/assessments', {
      token, method: 'PUT', body: { revision: enhanceAssess.revision, items: [] }
    });
    enhanceAssess.revision = newer.revision;
  } finally {
    await fetch(fixture + '/release', { method: 'POST' });
  }
  assert.equal((await delayed).code, 'REVISION_CONFLICT');
  assert.equal((await api('/weak-points?classId=' + classId, { token }))
      .items.find(item => item.knowledgePointId === point.id)?.latestResult, 'MISSED');
  console.log('Passed offline F3 Workflow request, cited results, forged explanation and stale provider rejection');
}
const selected = { knowledgePointId: point.id, result: 'MASTERED' };
await api(path + '/assessments', { token, method: 'PUT', status: 400, body: { items: [selected] } });
const partialDraft = await api(path + '/assessments', {
  token, method: 'PUT', body: { revision: enhanceAssess.revision, items: [selected] }
});
assert.equal((await api(path + '/assessments', { token })).revision, partialDraft.revision);
await api(path + '/complete', { token, method: 'POST', status: 409, body: { revision: partialDraft.revision } });
const assessedDraft = await api(path + '/assessments', {
  token, method: 'PUT', body: { revision: partialDraft.revision, items: [selected, {
    knowledgePointId: otherPoint.id, result: 'MISSED'
  }] }
});
await api(path + '/complete', {
  token, method: 'POST', status: 409, body: { revision: enhanceAssess.revision }
});
await api(path + '/complete', {
  token, method: 'POST', status: 400, body: { revision: assessedDraft.revision, ratings: ['UNSURE', 'MASTERED'] }
});
const stillWeak = await api('/weak-points?classId=' + classId, { token });
assert.equal(stillWeak.items.find(item => item.knowledgePointId === point.id)?.latestResult, 'MISSED');
assert.equal(stillWeak.items.find(item => item.knowledgePointId === otherPoint.id)?.latestResult, 'UNSURE');
const enhancedComplete = await api(path + '/complete', { token, method: 'POST', body: { revision: assessedDraft.revision } });
assert.equal(enhancedComplete.state, 'COMPLETED');
assert.equal((await api(draftList, { token })).items.some(item => item.id === challenge.id), false);
assert.equal(enhancedComplete.body, '');
assert.equal(enhancedComplete.supplementBody, '缓存可以复用数据。');
assert.equal((await api(path + '/complete', { token, method: 'POST', body: { revision: assessedDraft.revision } })).id, challenge.id);
const afterCompletion = await api('/weak-points?classId=' + classId, { token });
assert.deepEqual(afterCompletion.items.map(item => [item.knowledgePointId, item.latestResult]), [[otherPoint.id, 'MISSED']]);

const hint = await api('/recitations', {
  token, method: 'POST', status: 201, body: { versionId, mode: 'HINT', body: '缓存复用数据。', ...f3 }
});
assert.equal(hint.stage, 'DRAFT');
await api('/recitations/' + hint.id + '/seal-first', {
  token, method: 'POST', status: 409, body: { revision: hint.revision, body: '缓存复用数据。', skipFirst: false }
});
assert.equal((await api('/recitations/' + hint.id + '/evaluate', {
  token, method: 'POST', body: { revision: hint.revision, ...f3 }
})).stage, 'ASSESS');
assert.equal((await api('/recitations/' + recitation.id, { token })).body, 'Stores data for reuse.');
console.log('Passed F3 v0.2 seal, snapshot, supplement, compatibility, cross-client revision, completion and weak points');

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
