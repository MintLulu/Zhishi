// Node built-ins only. Importing this module never starts services.
import { readFile, writeFile, stat } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import { createServer } from 'node:net';
import { spawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { dirname, resolve, join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

export function parseEnv(text) {
  const values = {};
  for (const [index, raw] of text.replace(/^\uFEFF/, '').split(/\r?\n/).entries()) {
    const line = raw.trim();
    if (!line || line.startsWith('#')) continue;
    const match = /^([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$/.exec(line);
    const invalid = () => new Error(`.env 第 ${index + 1} 行格式错误，请检查 KEY=VALUE 与引号。`);
    if (!match) throw invalid();
    let value = match[2];
    if (value.startsWith('"') || value.startsWith("'")) {
      const end = value.indexOf(value[0], 1);
      if (end < 0 || !/^\s*(#.*)?$/.test(value.slice(end + 1))) throw invalid();
      value = value.slice(1, end);
    } else value = value.replace(/\s+#.*$/, '').trim();
    values[match[1]] = value;
  }
  return values;
}

export function mergeEnv(file, external) { return { ...file, ...external }; }

export function redact(text, env) {
  let output = String(text);
  const secrets = Object.entries(env).filter(([key, value]) => value && /PASSWORD|SECRET|TOKEN|(?:^|_)KEY$/.test(key.toUpperCase())).map(([, value]) => String(value));
  for (const value of secrets.sort((a, b) => b.length - a.length)) output = output.split(value).join('[已隐藏]');
  return output.replace(/((?:password|passwd|pwd|api_key|token)\s*[=:]\s*)[^\s&;]+/gi, '$1[已隐藏]')
    .replace(/(\/\/[^\s/:]+:)[^\s@]+@/g, '$1[已隐藏]@');
}

export async function dependencyState(root, app) {
  const directory = join(root, app, 'node_modules');
  const marker = join(directory, '.zhishi-lock-sha256');
  const hash = createHash('sha256').update(await readFile(join(root, app, 'package-lock.json'))).digest('hex');
  let saved = '';
  try { if ((await stat(directory)).isDirectory()) saved = (await readFile(marker, 'utf8')).trim(); }
  catch (error) { if (error.code !== 'ENOENT') throw error; }
  return { hash, marker, needed: saved !== hash };
}

// All callers use fixed command/argument literals; no .env value enters cmd syntax.
export function commandSpec(command, args, platform = process.platform) {
  if (platform !== 'win32') return { command, args, options: {} };
  if (![command, ...args].every(value => /^[A-Za-z0-9_./:-]+$/.test(value))) throw new Error('不安全的命令参数');
  return { command: process.env.ComSpec || 'cmd.exe', args: ['/d', '/s', '/c', `"${command} ${args.join(' ')}"`], options: { windowsVerbatimArguments: true } };
}

export function openCommandSpec(url, platform = process.platform) {
  if (platform === 'win32') {
    return { command: process.env.ComSpec || 'cmd.exe', args: ['/d', '/s', '/c', `"start "" "${url}""`], options: { windowsHide: true, windowsVerbatimArguments: true } };
  }
  return { command: platform === 'darwin' ? 'open' : 'xdg-open', args: [url], options: {} };
}

export async function ensurePortFree(port) {
  for (const host of ['127.0.0.1', '0.0.0.0', '::1', '::']) await new Promise((ok, fail) => {
    const server = createServer();
    server.once('error', error => {
      if (host.includes(':') && ['EAFNOSUPPORT', 'EADDRNOTAVAIL'].includes(error.code)) ok();
      else fail(new Error(`端口 ${port} 已被占用或不可用，请关闭旧服务或调整端口。`));
    });
    server.listen({ port, host, exclusive: true }, () => server.close(ok));
  });
}

export async function main({ root = resolve(dirname(fileURLToPath(import.meta.url)), '..'), argv = process.argv.slice(2), env: external = process.env, log = console.log } = {}) {
  let env = external;
  const children = new Set();
  let stopping = false;
  let cleanupPromise;
  let failure;
  const say = message => log(redact(message, env));
  const cleanup = () => {
    if (cleanupPromise) return cleanupPromise;
    stopping = true;
    cleanupPromise = Promise.all([...children].map(async child => {
      if (!child.pid) return;
      if (process.platform === 'win32') {
        await new Promise(done => {
          const killer = spawn('taskkill', ['/pid', String(child.pid), '/T', '/F'], { windowsHide: true, stdio: 'ignore' });
          killer.once('error', done); killer.once('exit', done);
        });
      } else {
        try { process.kill(-child.pid, 'SIGTERM'); } catch (error) { if (error.code !== 'ESRCH') throw error; }
        await delay(500);
        try { process.kill(-child.pid, 'SIGKILL'); } catch (error) { if (error.code !== 'ESRCH') throw error; }
      }
    }));
    return cleanupPromise;
  };
  const onSignal = signal => { failure ||= new Error(`收到 ${signal}，正在停止全部服务。`); void cleanup(); };
  const onInt = () => onSignal('SIGINT');
  const onTerm = () => onSignal('SIGTERM');
  process.on('SIGINT', onInt); process.on('SIGTERM', onTerm);
  function start(command, args, label, core = false, quiet = false) {
    if (stopping) throw failure || new Error('启动已取消');
    const spec = commandSpec(command, args);
    const child = spawn(spec.command, spec.args, { cwd: root, env, detached: process.platform !== 'win32', windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'], ...spec.options });
    children.add(child);
    for (const stream of [child.stdout, child.stderr]) {
      const lines = createInterface({ input: stream });
      lines.on('line', line => { if (!quiet) say(`[${label}] ${line}`); });
    }
    const completed = new Promise(resolveDone => {
      child.once('error', () => resolveDone(-1));
      child.once(core ? 'exit' : 'close', code => resolveDone(code ?? -1));
    });
    void completed.then(code => {
      if (!core) children.delete(child);
      if (core && !stopping) {
        failure = new Error(`[${label}] 服务已退出（${code}），请查看上方日志。`);
        void cleanup();
      }
    });
    return { child, completed };
  }
  async function run(command, args, label, quiet = false) {
    const code = await start(command, args, label, false, quiet).completed;
    if (code !== 0 || stopping) throw failure || new Error(`[${label}] 命令失败，请检查安装和网络配置。`);
  }
  async function ready(url) {
    try { const response = await fetch(url, { signal: AbortSignal.timeout(1500) }); await response.body?.cancel(); return response.ok; }
    catch { return false; }
  }
  try {
    const [nodeMajor, nodeMinor] = process.versions.node.split('.').map(Number);
    if (nodeMajor < 22 || (nodeMajor === 22 && nodeMinor < 13)) throw new Error('请安装 Node.js 22.13 或更新版本。');
    if (argv.some(arg => !['--check', '--open'].includes(arg))) throw new Error('支持参数：--check（只读自检）、--open（打开浏览器）。');
    let file;
    try { file = await readFile(join(root, '.env'), 'utf8'); }
    catch (error) {
      if (error.code !== 'ENOENT') throw error;
      throw new Error('未找到根目录 .env。请复制 .env.example 为 .env，填写 DB_PASSWORD，确认 MySQL 已启动后重试。');
    }
    env = mergeEnv(parseEnv(file), external);
    const port = Number(env.PORT || 8080);
    if (!Number.isInteger(port) || port < 1 || port > 65535 || [5173, 5174].includes(port)) throw new Error('PORT 必须为 1–65535，且不能与 5173、5174 重复。');
    // Vite must follow a changed backend port unless explicitly overridden.
    env = { ...env, API_PROXY_TARGET: env.API_PROXY_TARGET || `http://127.0.0.1:${port}` };
    for (const [command, args] of [['java', ['-version']], ['mvn', ['-version']], ['npm', ['--version']]]) {
      await run(command, args, command, true);
      say(`[check] ${command} 可用`);
    }
    const states = [];
    for (const app of ['student-web', 'admin-web']) {
      const state = await dependencyState(root, app);
      states.push({ app, ...state });
      say(`[check] ${app}：${state.needed ? '需要 npm ci（依赖缺失或锁文件变化）' : '依赖指纹一致，跳过安装'}`);
    }
    if (argv.includes('--check')) { say('[check] 自检通过，未安装依赖、未检查占用端口、未启动服务。'); return 0; }
    for (const value of [port, 5173, 5174]) await ensurePortFree(value);
    for (const state of states) if (state.needed) {
      await run('npm', ['--prefix', state.app, 'ci'], state.app);
      await writeFile(state.marker, `${state.hash}\n`);
    }
    start('mvn', ['-f', 'server/pom.xml', 'spring-boot:run'], 'server', true);
    start('npm', ['--prefix', 'student-web', 'run', 'dev'], 'student', true);
    start('npm', ['--prefix', 'admin-web', 'run', 'dev'], 'admin', true);
    say('[launcher] 等待后端与两个 Web 就绪，首次 Maven 下载可能需要几分钟。');
    const urls = [`http://127.0.0.1:${port}/api/v1/health`, 'http://127.0.0.1:5173', 'http://127.0.0.1:5174/admin/'];
    const deadline = Date.now() + 180_000;
    while (!(await Promise.all(urls.map(ready))).every(Boolean)) {
      if (failure) throw failure;
      if (Date.now() > deadline) throw new Error('启动等待超时，请检查 MySQL 是否运行、DB_PASSWORD 是否正确，以及 Maven 网络和上方日志。');
      await delay(500);
    }
    if (failure) throw failure;
    say('\n========== 智识有方已就绪 ==========');
    say(`学生端：${urls[1]}\n管理/教师端：${urls[2]}`);
    if (env.DEMO_JOIN_CODE) say(`班级邀请码：${env.DEMO_JOIN_CODE}`);
    if (env.DEMO_ADMIN_ACCOUNT) say(`演示管理员账号：${env.DEMO_ADMIN_ACCOUNT}`);
    say('请保持此窗口打开，按 Ctrl+C 统一停止服务。');
    if (argv.includes('--open')) for (const url of urls.slice(1)) {
      // URLs are generated constants, never interpolated from user input.
      const spec = openCommandSpec(url);
      const browser = spawn(spec.command, spec.args, { stdio: 'ignore', ...spec.options });
      browser.on('error', () => say('[launcher] 无法自动打开浏览器，请点击上方链接。'));
      browser.on('exit', code => { if (code) say('[launcher] 请手动打开上方链接。'); });
    }
    while (!stopping) await delay(250);
    if (failure) throw failure;
    return 0;
  } catch (error) {
    say(`[launcher] ${error.code === 'ENOENT' ? '所需文件或命令不存在，请检查环境与仓库是否完整。' : error.message}`);
    return failure?.message.startsWith('收到 SIGINT') ? 130 : failure?.message.startsWith('收到 SIGTERM') ? 143 : 1;
  } finally {
    await cleanup();
    process.off('SIGINT', onInt); process.off('SIGTERM', onTerm);
  }
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) process.exitCode = await main();
