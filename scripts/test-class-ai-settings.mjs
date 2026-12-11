import assert from 'node:assert/strict';
import { constants, createCipheriv, createPublicKey, publicEncrypt, randomBytes, randomUUID } from 'node:crypto';

const base = process.env.TEST_URL;
assert.ok(base && new URL(base).hostname === '127.0.0.1', 'Isolated loopback TEST_URL is required');
for (const name of ['TEST_CLASS_JOIN_CODE', 'TEST_OTHER_CLASS_JOIN_CODE']) assert.ok(process.env[name], name);
const syntheticKey = 'fixture-class-provider-' + randomUUID() + 'a'.repeat(400);
const personalKey = 'fixture-personal-provider-' + randomUUID();
const openai = {
  protocol: 'OPENAI_CHAT_COMPLETIONS', endpoint: 'https://api.openai.com/v1/chat/completions',
  model: 'gpt-fixture', enabled: true,
};
const anthropic = {
  protocol: 'ANTHROPIC_MESSAGES', endpoint: 'https://api.anthropic.com/v1/messages',
  model: 'claude-fixture', enabled: true,
};

async function request(path, { token, method = 'GET', body, status = 200, classId } = {}) {
  const headers = {
    ...(token ? { Authorization: 'Bearer ' + token } : {}),
    ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
    ...(classId ? { 'X-Class-Id': classId } : {}),
  };
  const response = await fetch(base + path, {
    method, headers, redirect: 'error', body: body === undefined ? undefined : JSON.stringify(body),
  });
  assert.equal(response.status, status, method + ' ' + path);
  const raw = await response.text();
  assert.ok(!raw.includes(syntheticKey) && !raw.includes(personalKey), 'sensitive response redaction');
  const result = JSON.parse(raw);
  if (response.ok && path.includes('/ai/settings')) {
    assert.equal(response.headers.get('cache-control'), 'no-store');
    for (const field of ['apiKey', 'key_ciphertext', 'provider_user_id']) {
      assert.equal(Object.hasOwn(result.data, field), false, 'no credentials in response');
    }
  }
  if (response.ok && path.startsWith('/ai?recitationId=')) assert.match(response.headers.get('cache-control'), /no-store/);
  return result.data;
}

function wrap(challenge, body) {
  const b64 = value => Buffer.from(value).toString('base64url');
  const protectedHeader = b64(JSON.stringify({ alg: 'RSA-OAEP-256', enc: 'A256GCM', kid: challenge.kid }));
  const key = randomBytes(32);
  const iv = randomBytes(12);
  const rsa = createPublicKey({ key: { kty: 'RSA', n: challenge.n, e: challenge.e }, format: 'jwk' });
  const wrapped = publicEncrypt({ key: rsa, oaepHash: 'sha256', padding: constants.RSA_PKCS1_OAEP_PADDING }, key);
  const gcm = createCipheriv('aes-256-gcm', key, iv);
  gcm.setAAD(Buffer.from(protectedHeader, 'ascii'));
  const ciphertext = Buffer.concat([gcm.update(JSON.stringify(body), 'utf8'), gcm.final()]);
  return { envelope: [protectedHeader, b64(wrapped), b64(iv), b64(ciphertext), b64(gcm.getAuthTag())].join('.') };
}

async function issue(path, token) {
  return request(path + '/transport', { method: 'POST', token });
}
async function save(path, token, body, options = {}) {
  const ticket = await issue(path, token);
  return request(path + '/transport', { method: 'PUT', token, body: wrap(ticket, body), ...options });
}
async function login(prefix) {
  assert.ok(process.env[prefix + '_ACCOUNT'] && process.env[prefix + '_PASSWORD'], prefix);
  return (await request('/auth/login', {
    method: 'POST', body: { account: process.env[prefix + '_ACCOUNT'], password: process.env[prefix + '_PASSWORD'] },
  })).accessToken;
}

const teacher = await login('TEST_TEACHER');
const otherTeacher = await login('TEST_FOREIGN_TEACHER');
const peerTeacher = await login(process.env.TEST_COTEACHER_ACCOUNT ? 'TEST_COTEACHER' : 'TEST_ADMIN');
const studentAccount = 'class-ai-fixture-' + randomUUID()
const studentPassword = 'Synthetic-Class-AI7!'
await request('/auth/register', {
  method: 'POST', status: 201, body: {
    account: studentAccount, password: studentPassword, displayName: 'Synthetic class AI student',
  },
})
const student = (await request('/auth/login', {
  method: 'POST', body: { account: studentAccount, password: studentPassword },
})).accessToken;
async function join(key) {
  return (await request('/classes/join', {
    method: 'POST', token: student, body: { joinCode: process.env[key] },
  })).class.id;
}
const first = await join('TEST_CLASS_JOIN_CODE');
const second = await join('TEST_OTHER_CLASS_JOIN_CODE');
assert.notEqual(first, second);
const management = id => '/admin/classes/' + id + '/ai/settings';
const studentAccess = id => '/admin/classes/' + id + '/ai/student-access';
const firstSettings = management(first), secondSettings = management(second);
const personalSettings = '/ai/settings';

async function record(classId) {
  const material = await request('/materials', {
    method: 'POST', token: student, classId, status: 201,
    body: { classId, title: 'Synthetic Cache', content: 'A cache stores reusable data.', points: ['A cache stores reusable data.'] },
  });
  return (await request('/recitations', {
    method: 'POST', token: student, classId, status: 201,
    body: { versionId: material.currentVersionId, mode: 'HINT', body: 'A cache stores reusable data.' },
  })).id;
}
const firstRecord = await record(first);
const secondRecord = await record(second);
const sources = (recordId, classId) => request('/ai?recitationId=' + recordId, { token: student, classId });
assert.equal((await sources(firstRecord, second)).source, 'NONE');

try {
  assert.equal((await request(firstSettings, { token: teacher })).enabled, false);
  await request(firstSettings, { token: student, status: 403 });
  await request(secondSettings, { token: teacher, status: 403 });
  await request(firstSettings, { token: otherTeacher, status: 403 });
  await save(firstSettings, teacher, { ...openai, apiKey: syntheticKey, endpoint: 'https://llm-gateway.example.com/v1/chat/completions' }, { status: 400 });
  const a = await save(firstSettings, teacher, { ...openai, apiKey: syntheticKey });
  assert.equal(a.enabled, true);
  assert.equal(a.usable, false, 'saving a shared key does not grant students access');
  assert.equal((await request(studentAccess(first), { token: teacher })).studentApiEnabled, false);
  await request(studentAccess(first), { token: student, method: 'PUT', body: { studentApiEnabled: true }, status: 403 });
  await request(studentAccess(first), { token: teacher, method: 'PUT', body: { studentApiEnabled: true } });
  assert.equal((await request(firstSettings, { token: teacher })).usable, a.workflowReady);
  assert.equal(a.canRetainKey, true);
  assert.equal((await request(firstSettings, { token: peerTeacher })).canRetainKey, false);
  await save(firstSettings, peerTeacher, openai, { status: 400 });
  await save(secondSettings, otherTeacher, { ...anthropic, apiKey: syntheticKey });
  await request(studentAccess(second), { token: otherTeacher, method: 'PUT', body: { studentApiEnabled: true } });
  const firstSource = await sources(firstRecord, second);
  assert.equal(firstSource.source, 'CLASS');
  assert.equal(firstSource.provider, 'OPENAI');
  assert.equal(Object.hasOwn(firstSource, 'endpoint'), false);
  assert.equal((await sources(secondRecord, first)).provider, 'ANTHROPIC');

  const stale = await issue(firstSettings, teacher);
  await request(firstSettings, { method: 'PATCH', token: peerTeacher, body: { enabled: false } });
  await request(firstSettings + '/transport', {
    method: 'PUT', token: teacher, body: wrap(stale, openai), status: 409,
  });
  assert.equal((await sources(firstRecord, second)).source, 'NONE');
  await save(firstSettings, teacher, openai);
  assert.equal((await sources(firstRecord, second)).provider, 'OPENAI');

  await save(personalSettings, student, {
    protocol: openai.protocol, endpoint: openai.endpoint, model: openai.model, apiKey: personalKey,
  });
  assert.equal((await sources(firstRecord, second)).source, 'PERSONAL');
  assert.equal((await sources(secondRecord, first)).source, 'PERSONAL');
  await request(personalSettings, { method: 'DELETE', token: student });

  const crossTarget = await issue(firstSettings, teacher);
  await request(secondSettings + '/transport', {
    method: 'PUT', token: otherTeacher, body: wrap(crossTarget, anthropic), status: 409,
  });
  await request(firstSettings, { method: 'DELETE', token: peerTeacher });
  assert.equal((await sources(firstRecord, second)).source, 'NONE');
  assert.equal((await sources(secondRecord, first)).provider, 'ANTHROPIC');
  console.log('Passed real MySQL class AI permissions, official targets, JWE scope and invalidation, and per-record precedence.');
} finally {
  await request(studentAccess(first), { token: teacher, method: 'PUT', body: { studentApiEnabled: false } });
  await request(studentAccess(second), { token: otherTeacher, method: 'PUT', body: { studentApiEnabled: false } });
  await request(firstSettings, { method: 'DELETE', token: teacher });
  await request(secondSettings, { method: 'DELETE', token: otherTeacher });
}
