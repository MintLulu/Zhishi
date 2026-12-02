import assert from 'node:assert/strict';
import { test } from 'node:test';
import { mkdtemp, mkdir, writeFile, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { existsSync } from 'node:fs';

assert.ok(existsSync(new URL('./dev.mjs', import.meta.url)), '本机启动器必须存在');
const { parseEnv, mergeEnv, redact, dependencyState, commandSpec, openCommandSpec, ensurePortFree, main } = await import('./dev.mjs');

test('env 支持 BOM、CRLF、注释、空行、单双引号与值内等号', () => {
  assert.deepEqual(parseEnv('\uFEFF# 注释\r\n\r\nA=one # 注释\r\nB="a # b=c" # 后注释\nC=\'中文 # 文本\'\nEMPTY=\nURL=https://x/#hash'), {
    A:'one', B:'a # b=c', C:'中文 # 文本', EMPTY:'', URL:'https://x/#hash',
  });
});
test('外部环境变量包括空字符串优先，不污染输入', () => {
  const external={ A:'outside', EMPTY:'' };
  assert.deepEqual(mergeEnv({A:'inside',EMPTY:'value',B:'file'},external),{A:'outside',EMPTY:'',B:'file'});
  assert.deepEqual(external,{A:'outside',EMPTY:''});
});
test('非法行与未闭合引号给出不包含值的错误', () => {
  for (const text of ['broken secret-value','A="secret-value','A=\'secret-value\' junk']) {
    assert.throws(() => parseEnv(text), error => !error.message.includes('secret-value') && /行/.test(error.message));
  }
});
test('密码、密钥、令牌及 JDBC 内嵌密码脱敏，普通提示保留', () => {
  const env={DB_PASSWORD:'db-secret',DEMO_ADMIN_PASSWORD:'admin-secret',AI_KEY:'ai-secret',ACCESS_TOKEN:'token-secret',DB_URL:'jdbc:mysql://x/db?password=url-secret',DEMO_JOIN_CODE:'JOIN',DEMO_ADMIN_ACCOUNT:'admin'};
  const output=redact(Object.values(env).join(' '),env);
  for (const secret of ['db-secret','admin-secret','ai-secret','token-secret','url-secret']) assert.ok(!output.includes(secret));
  assert.ok(output.includes('JOIN') && output.includes('admin'));
});
test('依赖缺失、相同指纹、锁变更分别判定，检查无写入', async () => {
  const root=await mkdtemp(join(tmpdir(),'zhishi-launcher-'));
  try {
    const app=join(root,'student-web'); await mkdir(app);
    await writeFile(join(app,'package-lock.json'),'one');
    const first=await dependencyState(root,'student-web'); assert.equal(first.needed,true);
    await mkdir(join(app,'node_modules'));
    await writeFile(first.marker, first.hash+'\n');
    assert.equal((await dependencyState(root,'student-web')).needed,false);
    await writeFile(join(app,'package-lock.json'),'two');
    assert.equal((await dependencyState(root,'student-web')).needed,true);
    assert.equal((await readFile(first.marker,'utf8')).trim(),first.hash);
  } finally { await rm(root,{recursive:true,force:true}); }
});
test('Windows cmd 包装与 Unix 直接执行', () => {
  const spec=commandSpec('npm',['--prefix','student-web','ci'],'win32');
  assert.match(spec.command,/cmd(?:\.exe)?$/i);
  assert.ok(spec.args.includes('/c'));
  assert.ok(spec.args.at(-1).includes('npm --prefix student-web ci'));
  assert.deepEqual(commandSpec('mvn',['-version'],'linux'),{command:'mvn',args:['-version'],options:{}});
  const openWin=openCommandSpec('http://127.0.0.1:5173','win32');
  assert.match(openWin.command,/cmd(?:\.exe)?$/i);
  assert.equal(openWin.options.windowsVerbatimArguments,true);
  assert.equal(openWin.args.at(-1),'"start "" "http://127.0.0.1:5173""');
  assert.deepEqual(openCommandSpec('http://127.0.0.1:5173','darwin'),{command:'open',args:['http://127.0.0.1:5173'],options:{}});
  assert.deepEqual(openCommandSpec('http://127.0.0.1:5173','linux'),{command:'xdg-open',args:['http://127.0.0.1:5173'],options:{}});
});
test('缺少 env 时优雅退出，无堆栈、无命令执行', async () => {
  const root=await mkdtemp(join(tmpdir(),'zhishi-launcher-')); const lines=[];
  try {
    assert.equal(await main({root,argv:['--check'],env:{},log:line=>lines.push(line)}),1);
    assert.match(lines.join('\n'),/\.env.example/); assert.ok(!lines.join('\n').includes(' at '));
  } finally { await rm(root,{recursive:true,force:true}); }
});
test('占用端口返回具体冲突提示', async () => {
  const { createServer }=await import('node:net'); const server=createServer();
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  try { await assert.rejects(ensurePortFree(server.address().port),/端口.*占用/); }
  finally { await new Promise(resolve=>server.close(resolve)); }
});
test('--check 真正执行命令体检，但不安装依赖、不启动服务、不修改 env', async () => {
  const root=await mkdtemp(join(tmpdir(),'zhishi-launcher-')); const lines=[];
  try {
    const bin=join(root,'bin'); await mkdir(bin);
    for (const command of ['java','mvn','npm']) {
      const windows=process.platform==='win32';
      await writeFile(join(bin,command+(windows?'.cmd':'')),windows?'@echo off\r\necho fixture-command\r\nexit /b 0\r\n':'#!/bin/sh\necho fixture-command\nexit 0\n',{mode:0o755});
    }
    const original='DB_PASSWORD="private-test-password"\nDEMO_ADMIN_PASSWORD=private-admin-password\n';
    await writeFile(join(root,'.env'),original);
    for (const app of ['student-web','admin-web']) {
      await mkdir(join(root,app)); await writeFile(join(root,app,'package-lock.json'),'{}');
    }
    const env={...process.env}; const pathKey=Object.keys(env).find(key=>key.toLowerCase()==='path') || 'PATH';
    env[pathKey]=bin+(process.platform==='win32'?';':':')+env[pathKey];
    assert.equal(await main({root,argv:['--check'],env,log:line=>lines.push(line)}),0);
    assert.equal(await readFile(join(root,'.env'),'utf8'),original);
    assert.ok(!existsSync(join(root,'student-web','node_modules')));
    assert.ok(!existsSync(join(root,'admin-web','node_modules')));
    const output=lines.join('\n');
    assert.match(output,/自检通过/); assert.ok(!output.includes('private-'));
    for (const command of ['java','mvn','npm']) assert.ok(output.includes(command+' 可用'));
  } finally { await rm(root,{recursive:true,force:true}); }
});
