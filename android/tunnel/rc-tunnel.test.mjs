import test from 'node:test';
import assert from 'node:assert/strict';
import * as fs from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { createHash } from 'node:crypto';
import { crc32, deflateRawSync } from 'node:zlib';
import { EventEmitter, once } from 'node:events';
import { spawn, spawnSync } from 'node:child_process';
import {
  VERSION, DIGESTS, paths, prepareState, parseArgs, loopbackPort, secret, readSecret,
  androidBinary, extractRelease, install, findFlock, acquireRunLock, run, connectLoopback, waitForRc, healthGet, status,
} from './rc-tunnel.mjs';

const cli = fileURLToPath(new URL('./rc-tunnel.mjs', import.meta.url));
const token = 'a'.repeat(64);
const credentials = { RC_MCP_TOKEN: token, RC_RUNTIME_KEY: 'fixture-runtime-key' };
function fixture(t) {
  const home = fs.mkdtempSync(join(tmpdir(), 'rc-tunnel-test-'));
  fs.chmodSync(home, 0o700);
  t.after(() => fs.rmSync(home, { recursive: true, force: true }));
  const location = paths(home);
  prepareState(location);
  return { home, location };
}
function runtime(location, content = '#!/bin/sh\nexit 0\n') {
  fs.mkdirSync(location.install, { mode: 0o700 });
  fs.writeFileSync(location.binary, content, { mode: 0o700 });
}
function bundle(home) {
  const folder = join(home, 'android');
  fs.mkdirSync(folder, { mode: 0o700 });
  const binary = join(folder, 'tunnel-client-runtime');
  fs.writeFileSync(binary, '#!/bin/sh\nexit 0\n', { mode: 0o700 });
  const digest = createHash('sha256').update(fs.readFileSync(binary)).digest('hex');
  const manifest = join(folder, 'SHA256SUMS.txt');
  fs.writeFileSync(manifest, `${digest}  tunnel-client-runtime\n`, { mode: 0o600 });
  return { folder, binary, manifest };
}

test('CLI preserves commands, defaults, options before/after ID, equals values and port bounds', () => {
  assert.deepEqual(parseArgs(['run', 'tunnel_fixture']), { command: 'run', tunnelId: 'tunnel_fixture', upstreamPort: 8766, wait: false });
  assert.deepEqual(parseArgs(['run', '--wait-for-rc', '--upstream-port=12345', 'tunnel_fixture', '--android-runtime', '/private/bundle']), {
    command: 'run', wait: true, upstreamPort: 12345, tunnelId: 'tunnel_fixture', androidRuntime: '/private/bundle',
  });
  assert.equal(parseArgs(['install', '--archive', 'release.zip']).archive, 'release.zip');
  assert.equal(parseArgs(['status']).command, 'status');
  assert.equal(parseArgs(['run', '--help']).help, true);
  for (const value of ['1', '00001', '65535']) assert.equal(loopbackPort(value), Number(value));
  for (const value of ['0', '65536', '-1', '+1', ' 1', '1\n', '1.0', '8080/tcp', '000001', '']) {
    assert.throws(() => loopbackPort(value), /TCP port/);
  }
  for (const argv of [[], ['run'], ['status', 'extra'], ['install', '--wait-for-rc'], ['run', 'x', 'y'], ['run', 'x', '--upstream-port'], ['run', 'x', '--upstream-port', '--wait-for-rc']]) {
    assert.throws(() => parseArgs(argv));
  }
});

test('CLI help and usage failures do not create state', t => {
  const { home, location } = fixture(t);
  fs.rmSync(location.state, { recursive: true });
  const help = spawnSync(process.execPath, [cli, '--help'], { env: { HOME: home }, encoding: 'utf8' });
  assert.equal(help.status, 0);
  assert.match(help.stdout, /--android-runtime/);
  const invalid = spawnSync(process.execPath, [cli, 'run', 'tunnel_fixture', '--upstream-port=65536'], { env: { HOME: home }, encoding: 'utf8' });
  assert.equal(invalid.status, 2);
  assert.match(invalid.stderr, /TCP port/);
  assert.equal(fs.existsSync(location.state), false);
});

test('CLI entry guard follows script and checkout symlinks', t => {
  const { home, location } = fixture(t);
  fs.rmSync(location.state, { recursive: true });
  const scriptLink = join(home, 'launcher.mjs');
  const checkoutLink = join(home, 'checkout');
  fs.symlinkSync(cli, scriptLink);
  fs.symlinkSync(dirname(dirname(cli)), checkoutLink);
  for (const entry of [scriptLink, join(checkoutLink, 'tunnel', 'rc-tunnel.mjs')]) {
    for (const flags of [[], ['--preserve-symlinks-main']]) {
      const result = spawnSync(process.execPath, [...flags, entry, 'run', 'tunnel_fixture', '--upstream-port=65536'], {
        env: { HOME: home }, encoding: 'utf8', timeout: 5000,
      });
      assert.ifError(result.error);
      assert.equal(result.status, 2, `${entry} ${flags}: ${result.stderr}`);
      assert.match(result.stderr, /expected a TCP port between 1 and 65535/);
      assert.equal(result.stdout, '');
      assert.equal(fs.existsSync(location.state), false);
    }
  }
});

test('CLI entry guard leaves imports inert with absent, synthetic, or other entry paths', t => {
  const { home, location } = fixture(t);
  fs.rmSync(location.state, { recursive: true });
  const source = `await import(${JSON.stringify(pathToFileURL(cli).href)}); process.stdout.write('imported\\n');`;
  const importer = join(home, 'importer.mjs');
  fs.writeFileSync(importer, source);
  for (const args of [
    ['--input-type=module', '--eval', source],
    ['--input-type=module', '--eval', source, '-'],
    ['--input-type=module', '--eval', source, join(home, 'missing-entry.mjs')],
    [importer],
  ]) {
    const result = spawnSync(process.execPath, args, { env: { HOME: home }, encoding: 'utf8', timeout: 5000 });
    assert.ifError(result.error);
    assert.equal(result.status, 0, result.stderr);
    assert.equal(result.stdout, 'imported\n');
    assert.equal(result.stderr, '');
    assert.equal(fs.existsSync(location.state), false);
  }
});

test('state directory must be owner-private and not a symlink', t => {
  const { home, location } = fixture(t);
  fs.chmodSync(location.state, 0o750);
  assert.throws(() => prepareState(location), /owner-private/);
  fs.chmodSync(location.state, 0o700);
  const link = join(home, 'state-link');
  fs.symlinkSync(location.state, link);
  assert.throws(() => prepareState({ state: link }), /owner-private/);
});

test('secrets require printable non-space ASCII and never read redirected stdin', async () => {
  assert.equal(await secret('KEY', 'prompt', { env: { KEY: 'valid-!~' } }), 'valid-!~');
  for (const value of ['', 'with space', 'tab\t', 'newline\n', '\x7f', 'é']) {
    await assert.rejects(secret('KEY', 'prompt', { env: { KEY: value } }), /Invalid KEY/);
  }
  await assert.rejects(secret('KEY', 'prompt', { env: {}, input: { isTTY: false }, read: () => assert.fail('must not read') }), /private environment/);
  assert.equal(await secret('KEY', 'prompt', { env: {}, input: { isTTY: true }, read: async prompt => {
    assert.equal(prompt, 'prompt'); return 'interactive-key';
  } }), 'interactive-key');
});

test('interactive secret input hides text, supports erase, and restores terminal on finish/cancel', async () => {
  for (const cancel of [false, true]) {
    const input = new EventEmitter();
    input.isRaw = false;
    input.setRawMode = value => { input.isRaw = value; };
    input.resume = () => {};
    input.pause = () => {};
    let output = '';
    const pending = readSecret('secret: ', input, { write: value => { output += value; } });
    assert.equal(input.isRaw, true);
    input.emit('data', Buffer.from(cancel ? 'private\x03' : 'secrex\x7ft\r'));
    if (cancel) await assert.rejects(pending, /cancelled/);
    else assert.equal(await pending, 'secret');
    assert.equal(output, 'secret: \n');
    assert.equal(input.isRaw, false);
    assert.equal(input.listenerCount('data'), 0);
  }
});

test('Android bundles enforce manifest, hash, executable mode, ownership permissions and member symlinks', async t => {
  const { home } = fixture(t);
  const { folder, binary, manifest } = bundle(home);
  assert.equal(await androidBinary(folder), binary);
  fs.chmodSync(folder, 0o720);
  await assert.rejects(androidBinary(folder), /owned and writable only by you/);
  fs.chmodSync(folder, 0o700);
  fs.chmodSync(binary, 0o600);
  await assert.rejects(androidBinary(folder), /checksum or executable/);
  fs.chmodSync(binary, 0o700);
  fs.appendFileSync(binary, '# changed\n');
  await assert.rejects(androidBinary(folder), /checksum or executable/);
  fs.writeFileSync(manifest, 'bad');
  await assert.rejects(androidBinary(folder), /original checksum manifest/);
  fs.unlinkSync(manifest);
  fs.symlinkSync(binary, manifest);
  await assert.rejects(androidBinary(folder), /owned and writable only by you/);
});

// Minimal independent ZIP fixture writer; tests both release compression methods
// without an archive package, external zip utility, network, or checked-in binary.
function zip(entries, compressed = false) {
  const files = [], directory = [];
  let offset = 0;
  for (const [name, text] of entries) {
    const filename = Buffer.from(name), content = Buffer.from(text);
    const encoded = compressed ? deflateRawSync(content) : content;
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50);
    local.writeUInt16LE(20, 4);
    local.writeUInt16LE(compressed ? 8 : 0, 8);
    local.writeUInt32LE(crc32(content), 14);
    local.writeUInt32LE(encoded.length, 18);
    local.writeUInt32LE(content.length, 22);
    local.writeUInt16LE(filename.length, 26);
    const central = Buffer.alloc(46);
    central.writeUInt32LE(0x02014b50);
    central.writeUInt16LE(20, 6);
    central.writeUInt16LE(compressed ? 8 : 0, 10);
    central.writeUInt32LE(crc32(content), 16);
    central.writeUInt32LE(encoded.length, 20);
    central.writeUInt32LE(content.length, 24);
    central.writeUInt16LE(filename.length, 28);
    central.writeUInt32LE(offset, 42);
    files.push(local, filename, encoded);
    directory.push(central, filename);
    offset += local.length + filename.length + encoded.length;
  }
  const central = Buffer.concat(directory), end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50);
  end.writeUInt16LE(entries.length, 8);
  end.writeUInt16LE(entries.length, 10);
  end.writeUInt32LE(central.length, 12);
  end.writeUInt32LE(offset, 16);
  return Buffer.concat([...files, central, end]);
}
const stem = `tunnel-client-runtime-v${VERSION}-linux-amd64`;
const entries = [['tunnel-client-runtime', 'fixture runtime'], ['LICENSE', 'license'], ['NOTICE', 'notice'], [`${stem}-licenses.txt`, 'licenses'], [`${stem}.spdx.json`, '{}']];

test('ZIP extraction retains runtime and all notices, checks CRC, ignores unrelated paths', t => {
  const { home } = fixture(t);
  for (const compressed of [false, true]) {
    const payload = join(home, `payload-${compressed}`);
    fs.mkdirSync(payload);
    extractRelease(zip([...entries, ['../escape', 'ignored']], compressed), payload, stem);
    assert.deepEqual(fs.readdirSync(payload).sort(), entries.map(([name]) => name).sort());
    for (const [name, content] of entries) assert.equal(fs.readFileSync(join(payload, name), 'utf8'), content);
    assert.equal(fs.statSync(join(payload, 'tunnel-client-runtime')).mode & 0o777, 0o700);
    assert.equal(fs.existsSync(join(home, 'escape')), false);
  }
  const payload = join(home, 'invalid');
  fs.mkdirSync(payload);
  const corrupt = zip(entries);
  corrupt[30 + Buffer.byteLength(entries[0][0])] ^= 1;
  for (const archive of [Buffer.alloc(0), Buffer.alloc(70_000), zip(entries.slice(1)), corrupt, zip(entries).subarray(0, -10)]) {
    assert.throws(() => extractRelease(archive, payload, stem));
    assert.deepEqual(fs.readdirSync(payload), []);
  }
});

test('installer keeps exact pins, rejects bad local archives and cleans partial downloads', async t => {
  const { home, location } = fixture(t);
  assert.equal(VERSION, '0.0.12');
  assert.equal(DIGESTS.amd64, '31e9ece3f54f87126813fb206d465fd86b23462cc71734a787927b818f60d931');
  assert.equal(DIGESTS.arm64, 'f02bc770367e328f21614841eb27393d7f023256224a6dde31c8aa4d6dc763f5');
  const archive = join(home, 'release.zip');
  fs.writeFileSync(archive, zip(entries));
  for (const arch of ['x64', 'arm64']) {
    await assert.rejects(install(archive, location, { arch, platform: 'linux', download: () => assert.fail('local archive must not download') }), /SHA-256 mismatch/);
  }
  await assert.rejects(install(archive, location, { arch: 'ia32' }), /Linux amd64 and arm64/);
  await assert.rejects(install(archive, location, { arch: 'x64', platform: 'darwin' }), /Linux amd64 and arm64/);
  await assert.rejects(install(undefined, location, { arch: 'x64', platform: 'linux', download: async (url, file) => {
    assert.equal(url, `https://github.com/openai/tunnel-client/releases/download/v${VERSION}/${stem}.zip`);
    fs.writeFileSync(file, 'partial');
    throw new Error('fixture download failure');
  } }), /fixture download failure/);
  assert.deepEqual(fs.readdirSync(location.state), []);
  runtime(location);
  await assert.rejects(install(archive, location), /already exists/);
});

test('run passes exact transport/auth flags, sanitized environment, clears health before waiting', async t => {
  const { location } = fixture(t);
  runtime(location);
  fs.writeFileSync(location.health, 'old address');
  const order = [];
  const env = { ...credentials, HOME: '/fixture/home', PATH: '/fixture/bin', SSL_CERT_FILE: '/cert', SSL_CERT_DIR: '/certs', TMPDIR: '/tmp', NODE_OPTIONS: '--inspect', HTTPS_PROXY: 'do-not-forward', GODEBUG: 'do-not-forward' };
  await run('tunnel_fixture-1', { wait: true, upstreamPort: 18766 }, location, {
    env,
    getSecret: async (name, prompt, options) => { order.push(name); return secret(name, prompt, options); },
    waitFor: async port => {
      order.push('wait'); assert.equal(port, 18766);
      assert.equal(fs.existsSync(location.health), false);
      assert.throws(() => acquireRunLock(location), /already running/);
    },
    execve: (file, args, childEnv) => {
      order.push('exec');
      assert.equal(file, findFlock());
      assert.deepEqual(args, [file, '--exclusive', '--nonblock', '--conflict-exit-code', '75', '--no-fork',
        join(location.state, 'run.lock'), location.binary, 'run', '--control-plane.tunnel-id', 'tunnel_fixture-1',
        '--control-plane.api-key', 'env:RC_RUNTIME_KEY', '--mcp.server-url', 'http://127.0.0.1:18766/mcp',
        '--mcp.extra-headers', 'Authorization: env:RC_MCP_AUTH', '--mcp.discovery-extra-headers', 'Authorization: env:RC_MCP_AUTH',
        '--health.listen-addr', '127.0.0.1:0', '--health.url-file', location.health]);
      assert.deepEqual(childEnv, { HOME: env.HOME, PATH: env.PATH, SSL_CERT_FILE: '/cert', SSL_CERT_DIR: '/certs', TMPDIR: '/tmp', RC_RUNTIME_KEY: credentials.RC_RUNTIME_KEY, RC_MCP_AUTH: `Bearer ${token}` });
      assert.equal(args.some(arg => arg.includes(token) || arg.includes(credentials.RC_RUNTIME_KEY)), false);
    },
  });
  assert.deepEqual(order, ['RC_MCP_TOKEN', 'RC_RUNTIME_KEY', 'wait', 'exec']);
  assert.equal(fs.existsSync(join(location.state, 'run.lock.d')), false);
});

test('Android launch retains native resolver; rejected IDs and tokens release the preparation flock', async t => {
  const { home, location } = fixture(t);
  const { folder, binary } = bundle(home);
  await run('tunnel_android', { androidRuntime: folder }, location, { env: credentials, execve: (file, args, env) => {
    assert.equal(file, findFlock()); assert.equal(args[7], binary); assert.equal(env.GODEBUG, 'netdns=cgo');
    assert.equal(args[args.indexOf('--mcp.server-url') + 1], 'http://127.0.0.1:8766/mcp');
  } });
  for (const id of ['bad', 'tunnel_', 'tunnel_a\n', 'tunnel_a/b', 'tunnel_é']) {
    await assert.rejects(run(id, {}, location), /tunnel ID/);
  }
  runtime(location);
  for (const badToken of ['A'.repeat(64), 'a'.repeat(63), 'g'.repeat(64)]) {
    await assert.rejects(run('tunnel_fixture', {}, location, { env: { ...credentials, RC_MCP_TOKEN: badToken } }), /64-character/);
    acquireRunLock(location)();
  }
});

// Use the standard flock syscall protocol directly, without the Node lock helper.
// This is the same kernel lock/inode used by the old Python fcntl.flock launcher.
function legacyTryLock(location) {
  const fd = fs.openSync(join(location.state, 'run.lock'), fs.constants.O_CREAT | fs.constants.O_RDWR, 0o600);
  try {
    const result = spawnSync(findFlock(), ['-x', '-n', '3'], { stdio: ['ignore', 'pipe', 'pipe', fd], env: {} });
    assert.ifError(result.error);
    assert.equal(result.signal, null);
    return result.status;
  } finally { fs.closeSync(fd); }
}

test('preparation flock excludes legacy lockers and preserves the shared inode', t => {
  const { location } = fixture(t);
  const lock = join(location.state, 'run.lock');
  const release = acquireRunLock(location);
  const inode = fs.statSync(lock).ino;
  assert.throws(() => acquireRunLock(location), /already running/);
  assert.equal(legacyTryLock(location), 1);
  assert.equal(fs.statSync(lock).mode & 0o777, 0o600);
  release();
  assert.equal(legacyTryLock(location), 0);
  assert.equal(fs.statSync(lock).ino, inode);
  assert.deepEqual(fs.readdirSync(location.state), ['run.lock']);
});

test('wait retries refusal every 250ms for 180 seconds and propagates other errors', async () => {
  let clock = 0, attempts = 0;
  const refused = Object.assign(new Error('refused'), { code: 'ECONNREFUSED' });
  await assert.rejects(waitForRc(18766, undefined, {
    now: () => clock, log: () => {}, delay: async ms => { assert.equal(ms, 250); clock += ms; },
    connect: async port => { assert.equal(port, 18766); attempts++; throw refused; },
  }), /did not open/);
  assert.equal(clock, 180_000); assert.equal(attempts, 720);
  await waitForRc(18766, 1000, { now: () => 0, log: () => {}, connect: async () => {} });
  await assert.rejects(waitForRc(18766, 1000, { now: () => 0, log: () => {}, connect: async () => { throw new Error('timeout'); }, delay: () => assert.fail('must not retry') }), /timeout/);
});

test('connection and health adapters retain literal loopback, timeouts and the 4 MiB read limit without sockets', async () => {
  const socket = new EventEmitter();
  let destroyed = false, connectionTimeout;
  socket.setTimeout = (ms, callback) => { assert.equal(ms, 1000); connectionTimeout = callback; };
  socket.destroy = error => { destroyed = true; if (error) socket.emit('error', error); };
  const connect = options => { assert.deepEqual(options, { host: '127.0.0.1', port: 18766 }); return socket; };
  const connected = connectLoopback(18766, connect);
  socket.emit('connect');
  await connected;
  assert.equal(destroyed, true);
  const timedOut = connectLoopback(18766, connect);
  connectionTimeout();
  await assert.rejects(timedOut, /timed out/);

  const response = new EventEmitter();
  response.statusCode = 200;
  let responseDestroyed = false;
  response.destroy = () => { responseDestroyed = true; };
  const request = new EventEmitter();
  let healthTimeout, respond;
  request.setTimeout = (ms, callback) => { assert.equal(ms, 3000); healthTimeout = callback; };
  request.destroy = error => request.emit('error', error);
  const get = (options, callback) => {
    assert.deepEqual(options, { host: '127.0.0.1', port: 12345, path: '/metrics', agent: false });
    respond = callback;
    return request;
  };
  const health = healthGet(12345, '/metrics', { get });
  respond(response);
  response.emit('data', Buffer.alloc(4 * 1024 * 1024 + 7, 65));
  const result = await health;
  assert.equal(result.status, 200);
  assert.equal(result.body.length, 4 * 1024 * 1024);
  assert.equal(responseDestroyed, true);
  const healthFailure = healthGet(12345, '/metrics', { get });
  healthTimeout();
  await assert.rejects(healthFailure, /timed out/);
});

test('status only queries literal IPv4 loopback, readiness then metrics, and requires a successful poll', async t => {
  const { location } = fixture(t);
  for (const address of ['http://localhost:1234', 'https://127.0.0.1:1234', 'http://127.0.0.1:1234/else', 'http://127.0.0.1:1234@else', 'http://127.0.0.2:1234', 'http://127.0.0.1:99999']) {
    fs.writeFileSync(location.health, address);
    await assert.rejects(status(location, { get: () => assert.fail('must not request') }), /Unexpected runtime health address/);
  }
  fs.writeFileSync(location.health, ' http://127.0.0.1:12345/\n');
  for (const sample of ['0', '-1', 'NaN', 'nonsense', '0x10', '']) {
    await assert.rejects(status(location, { log: () => assert.fail('not ready'), get: async () => ({ status: 200, body: Buffer.from(`commands_poll_last_successful_timestamp_seconds ${sample}\n`) }) }));
  }
  for (const sample of ['1', '1.75e9', '+Inf']) {
    const calls = [], logs = [];
    await status(location, { log: message => logs.push(message), get: async (port, path) => {
      calls.push([port, path]);
      return { status: 200, body: Buffer.from(`commands_poll_last_successful_timestamp_seconds{worker="fixture"} ${sample}\n`) };
    } });
    assert.deepEqual(calls, [[12345, '/readyz'], [12345, '/metrics']]);
    assert.match(logs[0], /successful OpenAI control-plane poll/);
  }
  for (const failedPath of ['/readyz', '/metrics']) {
    const calls = [];
    await assert.rejects(status(location, { get: async (_port, path) => {
      calls.push(path); return { status: path === failedPath ? 503 : 200, body: Buffer.alloc(0) };
    } }), /returned HTTP 503/);
    assert.equal(calls.at(-1), failedPath);
  }
});

function lineFrom(child) {
  return new Promise((resolveLine, reject) => {
    let output = '';
    const cleanup = () => {
      child.stdout.off('data', onData);
      child.stdout.off('end', onEnd);
      child.stdout.off('error', onError);
    };
    const onData = chunk => {
      output += chunk;
      if (output.includes('\n')) { cleanup(); resolveLine(output.split('\n')[0]); }
    };
    const onEnd = () => { cleanup(); reject(new Error(`Fixture exited without a line: ${output}`)); };
    const onError = error => { cleanup(); reject(error); };
    child.stdout.on('data', onData).once('end', onEnd).once('error', onError);
  });
}

function reapAfter(t, child) {
  t.after(async () => {
    if (child.exitCode === null && child.signalCode === null) {
      const closed = once(child, 'close');
      child.kill('SIGKILL');
      await closed;
    }
  });
}

test('native flock handoff preserves PID, stdio, exit status and signals with no surviving process', { timeout: 10_000 }, async t => {
  const { home, location } = fixture(t);
  runtime(location, `#!${process.execPath}
process.stdout.write('PID:' + process.pid + '\\n');
process.stdin.resume().once('data', data => {
  process.stdout.write('STDIN:' + data.toString());
  process.stderr.write('runtime-stderr\\n');
  process.exitCode = 23;
  process.stdin.pause();
});
`);
  for (const signal of [null, 'SIGTERM', 'SIGINT', 'SIGKILL']) {
    const child = spawn(process.execPath, [cli, 'run', 'tunnel_fixture'], { env: { HOME: home, ...credentials }, stdio: ['pipe', 'pipe', 'pipe'] });
    reapAfter(t, child);
    const exited = once(child, 'close');
    let stdout = '', stderr = '';
    child.stdout.on('data', chunk => { stdout += chunk; });
    child.stderr.on('data', chunk => { stderr += chunk; });
    assert.equal(await lineFrom(child), `PID:${child.pid}`);
    assert.throws(() => acquireRunLock(location), /already running/);
    assert.equal(legacyTryLock(location), 1, 'a legacy launcher must not start after the Node runtime');
    const collision = spawnSync(process.execPath, [cli, 'run', 'tunnel_fixture'], { env: { HOME: home, ...credentials }, encoding: 'utf8', timeout: 2000 });
    assert.equal(collision.status, 1);
    assert.match(collision.stderr, /already running/);
    assert.equal(collision.stderr.includes(token), false);
    if (signal) child.kill(signal); else child.stdin.end('finish\n');
    const [code, actualSignal] = await exited;
    assert.equal(code, signal ? null : 23);
    assert.equal(actualSignal, signal);
    assert.throws(() => process.kill(child.pid, 0), { code: 'ESRCH' });
    if (!signal) {
      assert.match(stdout, /STDIN:finish\n/);
      assert.match(stderr, /runtime-stderr\n/);
    }
    assert.equal(stdout.includes(token) || stderr.includes(token) || stderr.includes(credentials.RC_RUNTIME_KEY), false);
    assert.equal(legacyTryLock(location), 0, 'the kernel must release the lock immediately on exit');
    acquireRunLock(location)();
    assert.equal(fs.existsSync(join(location.state, 'run.lock.d')), false);
  }
});

test('a legacy flock acquired first blocks the Node CLI before credential input', { timeout: 10_000 }, async t => {
  const { home, location } = fixture(t);
  runtime(location);
  const owner = spawn(findFlock(), ['-x', '-n', '-F', join(location.state, 'run.lock'), process.execPath,
    '--eval', "console.log('held'); process.stdin.resume();"], { stdio: ['pipe', 'pipe', 'pipe'] });
  reapAfter(t, owner);
  const exited = once(owner, 'close');
  assert.equal(await lineFrom(owner), 'held');
  const result = spawnSync(process.execPath, [cli, 'run', 'tunnel_fixture'], {
    env: { HOME: home }, encoding: 'utf8', timeout: 2000,
  });
  assert.ifError(result.error);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /already running/);
  assert.doesNotMatch(result.stderr, /Set RC_MCP_TOKEN/);
  owner.kill('SIGTERM');
  await exited;
  acquireRunLock(location)();
});

test('actual runtime EACCES and missing-interpreter exec failures exit normally and release the flock', t => {
  const { home, location } = fixture(t);
  runtime(location);
  for (const [content, mode, message] of [
    ['#!/bin/sh\nexit 0\n', 0o600, /Permission denied/],
    [`#!${join(home, 'missing-interpreter')}\n`, 0o700, /No such file or directory/],
  ]) {
    fs.writeFileSync(location.binary, content);
    fs.chmodSync(location.binary, mode);
    const result = spawnSync(process.execPath, [cli, 'run', 'tunnel_fixture'], {
      env: { HOME: home, ...credentials, LC_ALL: 'C' }, encoding: 'utf8', timeout: 3000,
    });
    assert.ifError(result.error);
    assert.equal(result.signal, null, 'an OS exec failure must not SIGABRT');
    assert.notEqual(result.status, 0);
    assert.match(result.stderr, message);
    assert.doesNotMatch(result.stderr, /Assertion failed|SIGABRT|core dumped/);
    assert.equal(result.stdout, '');
    assert.equal(result.stderr.includes(token) || result.stderr.includes(credentials.RC_RUNTIME_KEY), false);
    assert.throws(() => process.kill(result.pid, 0), { code: 'ESRCH' });
    assert.equal(legacyTryLock(location), 0);
    assert.deepEqual(fs.readdirSync(location.state).sort(), [VERSION, 'run.lock'].sort());
    fs.writeFileSync(location.binary, `#!${process.execPath}\nprocess.stdout.write('restarted\\n');\n`);
    fs.chmodSync(location.binary, 0o700);
    const retry = spawnSync(process.execPath, [cli, 'run', 'tunnel_fixture'], {
      env: { HOME: home, ...credentials }, encoding: 'utf8', timeout: 3000,
    });
    assert.ifError(retry.error);
    assert.equal(retry.status, 0, retry.stderr);
    assert.equal(retry.signal, null);
    assert.equal(retry.stdout, 'restarted\n');
    assert.equal(legacyTryLock(location), 0);
  }
});

test('a legacy locker winning the native handoff prevents the second runtime from starting', { timeout: 10_000 }, async t => {
  const { home, location } = fixture(t);
  runtime(location, `#!${process.execPath}\nprocess.stdout.write('must-not-start\\n');\n`);
  const helperDir = join(home, 'helpers');
  fs.mkdirSync(helperDir);
  // Stop the final native stage before it reacquires the lock. The initial fd
  // acquisition still uses the real flock syscall with descriptor 3 inherited.
  const flock = findFlock();
  const quotedFlock = `'${flock.replaceAll("'", "'\\''")}'`;
  fs.writeFileSync(join(helperDir, 'flock'), `#!/bin/sh
if [ "$5" = '--no-fork' ]; then
  printf 'handoff\\n'
  kill -STOP "$$"
fi
exec ${quotedFlock} "$@"
`, { mode: 0o700 });
  const child = spawn(process.execPath, [cli, 'run', 'tunnel_fixture'], {
    env: { HOME: home, ...credentials, PATH: helperDir }, stdio: ['pipe', 'pipe', 'pipe'],
  });
  reapAfter(t, child);
  const exited = once(child, 'close');
  let stdout = '', stderr = '';
  child.stdout.on('data', chunk => { stdout += chunk; });
  child.stderr.on('data', chunk => { stderr += chunk; });
  assert.equal(await lineFrom(child), 'handoff');
  let stopped = false;
  for (let attempt = 0; attempt < 100; attempt++) {
    const stat = fs.readFileSync(`/proc/${child.pid}/stat`, 'utf8');
    if (stat.slice(stat.lastIndexOf(')') + 2).startsWith('T ')) { stopped = true; break; }
    await new Promise(resolve => setTimeout(resolve, 5));
  }
  assert.equal(stopped, true, 'fixture must stop precisely before the final flock');
  const owner = spawn(flock, ['-x', '-n', '-F', join(location.state, 'run.lock'), process.execPath,
    '--eval', "console.log('held'); process.stdin.resume();"], { stdio: ['pipe', 'pipe', 'pipe'] });
  reapAfter(t, owner);
  const ownerExited = once(owner, 'close');
  assert.equal(await lineFrom(owner), 'held');
  child.kill('SIGCONT');
  const [code, signal] = await exited;
  assert.equal(code, 75);
  assert.equal(signal, null);
  assert.equal(stdout, 'handoff\n');
  assert.doesNotMatch(stderr, /SIGABRT|core dumped/);
  assert.equal(stderr.includes(token) || stderr.includes(credentials.RC_RUNTIME_KEY), false);
  assert.equal(legacyTryLock(location), 1, 'failed contender must not release the winning owner lock');
  owner.kill('SIGTERM');
  await ownerExited;
  assert.equal(legacyTryLock(location), 0);
});

test('concurrent Node and legacy flock contenders elect exactly one live owner', { timeout: 10_000 }, async t => {
  const { location } = fixture(t);
  const source = `import {acquireRunLock} from ${JSON.stringify(new URL('./rc-tunnel.mjs', import.meta.url).href)};
try { acquireRunLock({state:process.argv[1]}); console.log('held'); process.stdin.resume(); }
catch (error) { console.error(error.message); process.exitCode=1; }`;
  const children = Array.from({ length: 8 }, (_, i) => i % 2
    ? spawn(process.execPath, ['--input-type=module', '--eval', source, location.state], { stdio: ['pipe', 'pipe', 'pipe'] })
    : spawn(findFlock(), ['-x', '-n', '-F', join(location.state, 'run.lock'), process.execPath, '--eval', "console.log('held'); process.stdin.resume();"], { stdio: ['pipe', 'pipe', 'pipe'] }));
  children.forEach(child => reapAfter(t, child));
  const results = await Promise.all(children.map(async child => {
    const exited = once(child, 'close');
    try { return await lineFrom(child); }
    catch {
      const [code, signal] = await exited;
      assert.equal(code, 1);
      assert.equal(signal, null);
      return 'blocked';
    }
  }));
  assert.equal(results.filter(line => line === 'held').length, 1);
  assert.equal(results.filter(line => line === 'blocked').length, 7);
  const winner = children[results.indexOf('held')];
  const exited = once(winner, 'close');
  winner.kill('SIGKILL');
  await exited;
  assert.equal(legacyTryLock(location), 0);
  acquireRunLock(location)();
});
