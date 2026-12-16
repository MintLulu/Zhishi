// F3 迭代三黑盒测试：课程备考对话 + 掌握评估（未配置 AI 时走模板与手动评定）。
// 只对隔离的回环 API 运行：TEST_URL=http://127.0.0.1:15348/api/v1 node scripts/test-f3-exam.mjs
import assert from 'node:assert/strict';

const base = process.env.TEST_URL ?? 'http://127.0.0.1:15348/api/v1';
assert.equal(new URL(base).hostname, '127.0.0.1', 'F3 fixtures require an isolated loopback API');
const suffix = crypto.randomUUID();
const results = [];
async function step(id, title, run) {
  try {
    await run();
    results.push({ id, title, ok: true });
    console.log(`PASS ${id} ${title}`);
  } catch (error) {
    results.push({ id, title, ok: false, error: error.message });
    console.log(`FAIL ${id} ${title}\n  ${error.message}`);
    throw error;
  }
}
async function call(path, { token, method = 'GET', body, status = 200 } = {}) {
  const response = await fetch(base + path, {
    method,
    headers: {
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
      ...(token ? { Authorization: 'Bearer ' + token } : {})
    },
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  const result = await response.json();
  assert.equal(response.status, status, `${method} ${path} → ${response.status} ${JSON.stringify(result).slice(0, 300)}`);
  return result.data ?? result;
}
async function register(name) {
  const account = name + '-' + suffix;
  const password = 'F3-fixture-no-secrets-7!';
  await call('/auth/register', { method: 'POST', status: 201, body: { account, displayName: name, password } });
  return (await call('/auth/login', { method: 'POST', body: { account, password } })).accessToken;
}
const token = await register('f3-exam');
const peer = await register('f3-exam-peer');
const get = (path, status = 200) => call(path, { token, status });
const send = (path, method, body, status = 200) => call(path, { token, method, body, status });
const uuid = () => crypto.randomUUID();

const shared = 'TCP 通过三次握手建立连接';
const a = await send('/materials', 'POST', {
  title: '传输层（上）', content: '传输层讲义。TCP 通过三次握手建立连接，确保双方收发能力正常。UDP 不建立连接。',
  points: [shared, 'UDP 是无连接的传输协议']
}, 201);
const b = await send('/materials', 'POST', {
  title: '传输层（下）', content: '复习讲义。TCP 通过三次握手建立连接。TCP 通过四次挥手释放连接。',
  points: [shared, 'TCP 通过四次挥手释放连接']
}, 201);
const peerMaterial = await call('/materials', { token: peer, method: 'POST', status: 201,
  body: { title: '别人的材料', content: '不应出现', points: ['他人知识点'] } });
const course = await send('/library/courses', 'POST', { title: '计算机网络期末' });
const empty = await send('/library/courses', 'POST', { title: '空课程' });
const chapter = await send(`/library/courses/${course.id}/chapters`, 'POST', { title: '第五章 传输层' });
await send(`/library/chapters/${chapter.id}/materials/${a.id ?? a.materialId}`, 'PUT');
await send(`/library/chapters/${chapter.id}/materials/${b.id ?? b.materialId}`, 'PUT');
await send(`/library/chapters/${chapter.id}/materials/${peerMaterial.id ?? peerMaterial.materialId}`, 'PUT', undefined, 404);

let session;
const path = () => '/exam-sessions/' + session.id;

await step('EX-01', '空课程：范围预览不可开始，创建返回 422', async () => {
  const scope = await get('/exam-sessions/scope?courseId=' + empty.id);
  assert.equal(scope.ready, false);
  assert.equal(scope.pointCount, 0);
  await send('/exam-sessions', 'POST', { courseId: empty.id, requestId: uuid() }, 422);
});

await step('EX-02', '范围预览：两份材料、逐字相同知识点合并后共 3 题', async () => {
  const scope = await get('/exam-sessions/scope?courseId=' + course.id);
  assert.equal(scope.materials.length, 2);
  assert.equal(scope.totalPoints, 3);
  assert.equal(scope.truncated, false);
  assert.equal(scope.ready, true);
  await call('/exam-sessions/scope?courseId=' + course.id, { token: peer, status: 404 });
});

await step('EX-03', '开始备考：同一 requestId 幂等，进行中不泄露未答知识点原文', async () => {
  const requestId = uuid();
  session = await send('/exam-sessions', 'POST', { courseId: course.id, requestId });
  const again = await send('/exam-sessions', 'POST', { courseId: course.id, requestId });
  assert.equal(again.id, session.id);
  assert.equal(session.state, 'IN_PROGRESS');
  assert.equal(session.pointCount, 3);
  assert.equal(session.currentSeq, 1);
  assert.deepEqual(session.points.map(p => p.state), ['ASKED', 'PENDING', 'PENDING']);
  assert.ok(session.points.every(p => p.pointText === undefined));
  const { items } = await get(path() + '/messages');
  assert.equal(items.length, 1);
  assert.equal(items[0].role, 'TUTOR');
  assert.equal(items[0].kind, 'QUESTION');
  assert.equal(items[0].ai, false, '未配置 AI 时使用模板出题');
  assert.ok(!items[0].content.includes(shared), '题目不原样泄露知识点');
});

await step('EX-04', '他人无法读取或操作本人会话', async () => {
  await call(path(), { token: peer, status: 404 });
  await call(path() + '/turns', { token: peer, method: 'POST', status: 404,
    body: { requestId: uuid(), action: 'ANSWER', content: 'x' } });
});

await step('EX-05', '追问澄清 / 要提示：留在当前题，提示逐次变长', async () => {
  const clarify = await send(path() + '/turns', 'POST', { requestId: uuid(), action: 'CLARIFY', content: '这题问的是什么？' });
  assert.deepEqual(clarify.messages.map(m => [m.role, m.kind]), [['STUDENT', 'CLARIFY'], ['TUTOR', 'REPLY']]);
  const hint1 = await send(path() + '/turns', 'POST', { requestId: uuid(), action: 'HINT', content: '' });
  const hint2 = await send(path() + '/turns', 'POST', { requestId: uuid(), action: 'HINT', content: '' });
  assert.equal(hint1.messages[1].kind, 'HINT');
  assert.ok(hint2.messages[1].content.length > hint1.messages[1].content.length);
  assert.equal(hint2.session.currentSeq, 1);
});

await step('EX-06', '作答进入下一题；同一 requestId 重发不重复写消息', async () => {
  const requestId = uuid();
  const body = { requestId, action: 'ANSWER', content: '三次握手：SYN、SYN+ACK、ACK，用来确认双方收发正常。' };
  const first = await send(path() + '/turns', 'POST', body);
  const count = (await get(path() + '/messages?limit=100')).items.length;
  const replay = await send(path() + '/turns', 'POST', body);
  assert.deepEqual(replay.messages, first.messages);
  assert.equal((await get(path() + '/messages?limit=100')).items.length, count);
  assert.deepEqual(first.messages.map(m => [m.role, m.kind, m.pointSeq]), [['STUDENT', 'ANSWER', 1], ['TUTOR', 'QUESTION', 2]]);
  assert.equal(first.session.currentSeq, 2);
  assert.equal(first.session.points[0].pointText, shared, '答完的题可显示原文');
  assert.equal(first.session.points[1].pointText, undefined);
});

await step('EX-07', '空回答被拒绝（400）', async () => {
  await send(path() + '/turns', 'POST', { requestId: uuid(), action: 'ANSWER', content: '   ' }, 400);
  await send(path() + '/turns', 'POST', { requestId: uuid(), action: 'GRADE', content: 'x' }, 400);
});

await step('EX-08', '跳过第 2 题、答完第 3 题后自动结束', async () => {
  await send(path() + '/turns', 'POST', { requestId: uuid(), action: 'SKIP', content: '' });
  const last = await send(path() + '/turns', 'POST', { requestId: uuid(), action: 'ANSWER', content: '不太记得了，好像是四次' });
  assert.equal(last.session.state, 'ENDED');
  assert.equal(last.messages.at(-1).kind, 'END');
  assert.deepEqual(last.session.points.map(p => p.state), ['ANSWERED', 'SKIPPED', 'ANSWERED']);
  await send(path() + '/turns', 'POST', { requestId: uuid(), action: 'ANSWER', content: 'x' }, 409);
});

await step('EX-09', '消息分页：after/limit 连续且有序', async () => {
  const page1 = await get(path() + '/messages?limit=3');
  assert.equal(page1.items.length, 3);
  assert.equal(page1.hasMore, true);
  const page2 = await get(path() + '/messages?after=' + page1.items.at(-1).seq + '&limit=100');
  assert.equal(page2.items[0].seq, page1.items.at(-1).seq + 1);
  assert.equal(page2.hasMore, false);
});

let evaluated;
await step('EX-10', '未配置 AI 时评估：跳过题建议 MISSED，其余留待手动评定', async () => {
  evaluated = await send(path() + '/evaluate', 'POST', {});
  assert.equal(evaluated.state, 'EVALUATING');
  assert.match(evaluated.notice, /手动/);
  assert.equal(evaluated.points[1].aiResult, 'MISSED');
  assert.equal(evaluated.points[1].aiConfidence, 'HIGH');
  assert.equal(evaluated.points[0].aiResult, null);
  const repeat = await send(path() + '/evaluate', 'POST', {});
  assert.equal(repeat.revision, evaluated.revision, '重复评估不改变状态');
});

let saved;
await step('EX-11', '保存修正：过期 revision 返回 409，正确 revision 保存草稿', async () => {
  const items = [{ seq: 1, result: 'MASTERED' }];
  await send(path() + '/assessment', 'PUT', { revision: evaluated.revision - 1, items }, 409);
  saved = await send(path() + '/assessment', 'PUT', { revision: evaluated.revision, items });
  assert.equal(saved.points[0].finalResult, 'MASTERED');
  assert.equal(saved.state, 'EVALUATING');
});

await step('EX-12', '确认：缺项 422；完整确认后写入复习排期，重复确认幂等、改判冲突 409', async () => {
  await send(path() + '/confirm', 'POST', { revision: saved.revision, items: [{ seq: 1, result: 'MASTERED' }] }, 422);
  const items = [{ seq: 1, result: 'MASTERED' }, { seq: 2, result: 'MISSED' }, { seq: 3, result: 'UNSURE' }];
  const done = await send(path() + '/confirm', 'POST', { revision: saved.revision, items });
  assert.equal(done.state, 'COMPLETED');
  assert.deepEqual(done.points.map(p => p.finalResult), ['MASTERED', 'MISSED', 'UNSURE']);
  const again = await send(path() + '/confirm', 'POST', { revision: saved.revision, items });
  assert.equal(again.revision, done.revision);
  await send(path() + '/confirm', 'POST', { revision: saved.revision,
    items: [{ seq: 1, result: 'MISSED' }, { seq: 2, result: 'MISSED' }, { seq: 3, result: 'UNSURE' }] }, 409);
});

await step('EX-13', '最终结果进入复习计划与薄弱点；合并题的两个来源都排期；普通复述列表不出现备考记录', async () => {
  const versions = [a.versionId, b.versionId];
  const reviews = (await get('/reviews')).filter(row => versions.includes(row.versionId));
  assert.equal(reviews.length, 4, '共享知识点在两份材料中各排一次，加上两条独有知识点');
  assert.equal(reviews.filter(row => row.rating === 'MASTERED').length, 2);
  const weak = (await get('/weak-points')).items.map(item => item.pointText ?? item.text);
  assert.ok(weak.length >= 2);
  const recitations = await get('/recitations');
  assert.ok(!recitations.some(row => row.mode === 'EXAM'));
  const list = await get('/exam-sessions?courseId=' + course.id);
  assert.equal(list.items[0].id, session.id);
  assert.equal(list.items[0].state, 'COMPLETED');
});

await step('EX-14', '提前结束：只评估已作答的题', async () => {
  const early = await send('/exam-sessions', 'POST', { courseId: course.id, requestId: uuid() });
  const p = '/exam-sessions/' + early.id;
  await send(p + '/turns', 'POST', { requestId: uuid(), action: 'ANSWER', content: '握手三次' });
  const ended = await send(p + '/end', 'POST');
  assert.equal(ended.state, 'ENDED');
  assert.deepEqual(ended.points.map(x => x.state), ['ANSWERED', 'ASKED', 'PENDING']);
  const evaluatedEarly = await send(p + '/evaluate', 'POST', {});
  await send(p + '/confirm', 'POST', { revision: evaluatedEarly.revision,
    items: [{ seq: 1, result: 'UNSURE' }, { seq: 2, result: 'MISSED' }] }, 400);
  const done = await send(p + '/confirm', 'POST', { revision: evaluatedEarly.revision, items: [{ seq: 1, result: 'UNSURE' }] });
  assert.equal(done.state, 'COMPLETED');
});

await step('EX-15', '未作答就结束：评估返回 422', async () => {
  const idle = await send('/exam-sessions', 'POST', { courseId: course.id, requestId: uuid() });
  await send('/exam-sessions/' + idle.id + '/end', 'POST');
  await send('/exam-sessions/' + idle.id + '/evaluate', 'POST', {}, 422);
});

await step('EX-16', '删除会话：列表不再出现，详情 404，已确认的复习保留', async () => {
  const before = (await get('/reviews')).length;
  await send(path(), 'DELETE');
  await get(path(), 404);
  assert.ok(!(await get('/exam-sessions')).items.some(item => item.id === session.id));
  assert.equal((await get('/reviews')).length, before);
});

await step('EX-17', 'AI 来源接口可用（未配置时个人来源不可用）', async () => {
  const fresh = await send('/exam-sessions', 'POST', { courseId: course.id, requestId: uuid() });
  const source = await get('/exam-sessions/' + fresh.id + '/ai-source');
  assert.ok(Array.isArray(source.options));
  assert.equal(source.options.find(o => o.source === 'PERSONAL').enabled, false);
});

console.log(`\n${results.filter(r => r.ok).length}/${results.length} passed`);
