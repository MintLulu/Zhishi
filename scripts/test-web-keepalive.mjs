import assert from 'node:assert/strict';
import ts from '../student-web/node_modules/typescript/lib/typescript.js';
import { readFile } from 'node:fs/promises';

const source = await readFile(new URL('../packages/web-api/index.ts', import.meta.url), 'utf8');
const compiled = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 },
}).outputText;
const { createClient } = await import('data:text/javascript;base64,' + Buffer.from(compiled).toString('base64'));
const requests = [];
const original = globalThis.fetch;
globalThis.fetch = async (url, init) => {
  requests.push({ url, init });
  return new Response('{}');
};
try {
  const state = { token: 'access', refreshToken: '', classId: 'class-a', classes: [] };
  const client = createClient(state, 'test', 'https://api.example.test/');
  await client.keepalive('/studies/session/events', 'POST', { seq: 8, action: 'INTERRUPT' });
  const [{ url, init }] = requests;
  assert.equal(url, 'https://api.example.test/api/v1/studies/session/events');
  assert.equal(init.keepalive, true);
  assert.equal(init.headers.get('Authorization'), 'Bearer access');
  assert.equal(init.headers.get('X-Class-Id'), 'class-a');
  assert.deepEqual(JSON.parse(init.body), { seq: 8, action: 'INTERRUPT' });
  assert.equal(requests.length, 1);
  console.log('Configured-origin keepalive sends one authenticated, class-scoped event.');
} finally {
  globalThis.fetch = original;
}
