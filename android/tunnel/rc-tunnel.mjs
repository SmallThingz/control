#!/usr/bin/env node
/** Install and run the official runtime for control's MCP listener. */
import * as fs from 'node:fs';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { homedir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { pipeline } from 'node:stream/promises';
import { setTimeout as sleep } from 'node:timers/promises';
import { performance } from 'node:perf_hooks';
import { inflateRawSync, crc32 } from 'node:zlib';
import * as https from 'node:https';
import * as http from 'node:http';
import * as net from 'node:net';

export const VERSION = '0.0.12';
export const DIGESTS = Object.freeze({
  amd64: '31e9ece3f54f87126813fb206d465fd86b23462cc71734a787927b818f60d931',
  arm64: 'f02bc770367e328f21614841eb27393d7f023256224a6dde31c8aa4d6dc763f5',
});
const RUNTIME = 'tunnel-client-runtime';
export function paths(home = homedir()) {
  const state = join(home, '.local', 'share', 'rc-tunnel');
  const install = join(state, VERSION);
  return { state, install, binary: join(install, RUNTIME), health: join(state, 'health-url') };
}

export function prepareState({ state }) {
  fs.mkdirSync(state, { recursive: true, mode: 0o700 });
  const info = fs.lstatSync(state);
  if (!info.isDirectory() || info.uid !== process.getuid() || (info.mode & 0o077)) {
    throw new Error('The rc tunnel state directory must be owner-private.');
  }
}

async function sha256(file) {
  const hash = createHash('sha256');
  for await (const chunk of fs.createReadStream(file)) hash.update(chunk);
  return hash.digest('hex');
}

export async function downloadArchive(url, file, redirects = 0) {
  if (new URL(url).protocol !== 'https:' || redirects > 10) throw new Error('Unexpected release redirect.');
  const response = await new Promise((resolveResponse, reject) => {
    const request = https.get(url, resolveResponse);
    request.setTimeout(45_000, () => request.destroy(new Error('Release download timed out.')));
    request.on('error', reject);
  });
  if ([301, 302, 303, 307, 308].includes(response.statusCode) && response.headers.location) {
    response.resume();
    return downloadArchive(new URL(response.headers.location, url), file, redirects + 1);
  }
  if (response.statusCode !== 200) {
    response.resume();
    throw new Error(`Release download returned HTTP ${response.statusCode}.`);
  }
  await pipeline(response, fs.createWriteStream(file, { flags: 'wx', mode: 0o600 }));
}

// Read the standard ZIP central directory, then extract only the five pinned
// release members. Never interpret archive names as filesystem destinations.
export function extractRelease(archive, payload, stem) {
  const wanted = [RUNTIME, 'LICENSE', 'NOTICE', `${stem}-licenses.txt`, `${stem}.spdx.json`];
  const bad = () => { throw new Error('Invalid official release ZIP archive.'); };
  let end = archive.length - 22;
  for (; end >= Math.max(0, archive.length - 65557); end--) {
    if (archive.readUInt32LE(end) === 0x06054b50 && end + 22 + archive.readUInt16LE(end + 20) === archive.length) break;
  }
  if (end < 0 || archive.length < 22 || archive.readUInt32LE(end) !== 0x06054b50) bad();
  if (archive.readUInt16LE(end + 4) || archive.readUInt16LE(end + 6)) bad();
  const count = archive.readUInt16LE(end + 10);
  let offset = archive.readUInt32LE(end + 16);
  const centralEnd = offset + archive.readUInt32LE(end + 12);
  if (count === 0xffff || count !== archive.readUInt16LE(end + 8) || centralEnd > end) bad();
  const members = new Map();
  for (let i = 0; i < count; i++) {
    if (offset + 46 > centralEnd || archive.readUInt32LE(offset) !== 0x02014b50) bad();
    const nameSize = archive.readUInt16LE(offset + 28);
    const next = offset + 46 + nameSize + archive.readUInt16LE(offset + 30) + archive.readUInt16LE(offset + 32);
    if (next > centralEnd) bad();
    const name = archive.subarray(offset + 46, offset + 46 + nameSize).toString('utf8');
    if (wanted.includes(name)) {
      const flags = archive.readUInt16LE(offset + 8);
      const method = archive.readUInt16LE(offset + 10);
      const checksum = archive.readUInt32LE(offset + 16);
      const size = archive.readUInt32LE(offset + 20);
      const unpacked = archive.readUInt32LE(offset + 24);
      const local = archive.readUInt32LE(offset + 42);
      if ((flags & 1) || ![0, 8].includes(method) || local + 30 > offset ||
          archive.readUInt32LE(local) !== 0x04034b50) bad();
      const localNameSize = archive.readUInt16LE(local + 26);
      const start = local + 30 + localNameSize + archive.readUInt16LE(local + 28);
      if (start + size > archive.readUInt32LE(end + 16) ||
          archive.subarray(local + 30, local + 30 + localNameSize).toString('utf8') !== name ||
          archive.readUInt16LE(local + 8) !== method) bad();
      const compressed = archive.subarray(start, start + size);
      const content = method === 0 ? compressed : inflateRawSync(compressed, { maxOutputLength: Math.max(1, unpacked) });
      if (content.length !== unpacked || crc32(content) !== checksum) bad();
      members.set(name, content);
    }
    offset = next;
  }
  if (offset !== centralEnd || wanted.some(name => !members.has(name))) bad();
  for (const name of wanted) fs.writeFileSync(join(payload, name), members.get(name), { flag: 'wx', mode: 0o600 });
  fs.chmodSync(join(payload, RUNTIME), 0o700);
}

export async function install(archive, location = paths(), {
  arch = process.arch, platform = process.platform, download = downloadArchive, log = console.log,
} = {}) {
  const architecture = { x64: 'amd64', arm64: 'arm64' }[arch];
  if (!architecture || !['linux', 'android'].includes(platform)) {
    throw new Error('This installer has pins for Linux amd64 and arm64 only.');
  }
  const stem = `${RUNTIME}-v${VERSION}-linux-${architecture}`;
  const url = `https://github.com/openai/tunnel-client/releases/download/v${VERSION}/${stem}.zip`;
  if (fs.existsSync(location.install)) throw new Error(`An installation already exists at ${location.install}.`);
  const work = fs.mkdtempSync(join(location.state, '.install-'));
  try {
    if (archive === undefined) {
      archive = join(work, 'release.zip');
      await download(url, archive);
    }
    if (await sha256(archive) !== DIGESTS[architecture]) throw new Error('Official release archive SHA-256 mismatch.');
    const payload = join(work, 'payload');
    fs.mkdirSync(payload, { mode: 0o700 });
    extractRelease(fs.readFileSync(archive), payload, stem);
    fs.renameSync(payload, location.install);
  } finally {
    fs.rmSync(work, { recursive: true, force: true });
  }
  log(`Installed OpenAI runtime ${VERSION} at ${location.binary}`);
}

export function readSecret(prompt, input = process.stdin, output = process.stderr) {
  return new Promise((resolveSecret, reject) => {
    const wasRaw = Boolean(input.isRaw);
    let value = '';
    const finish = (error) => {
      input.off('data', onData);
      input.off('end', onEnd);
      input.off('error', finish);
      input.setRawMode(wasRaw);
      input.pause();
      output.write('\n');
      if (error) reject(error); else resolveSecret(value);
    };
    const onEnd = () => finish(new Error('Secret input ended.'));
    const onData = chunk => {
      for (const char of chunk.toString('utf8')) {
        if (char === '\r' || char === '\n') { finish(); return; }
        if (char === '\x03' || char === '\x04') { finish(new Error('Secret input cancelled.')); return; }
        if (char === '\x7f' || char === '\b') value = value.slice(0, -1);
        else value += char;
      }
    };
    output.write(prompt);
    input.setRawMode(true);
    input.on('data', onData).once('end', onEnd).once('error', finish);
    input.resume();
  });
}

export async function secret(name, prompt, { env = process.env, input = process.stdin, read = readSecret } = {}) {
  let value = env[name];
  if (value === undefined) {
    if (!input.isTTY) throw new Error(`Set ${name} through a private environment or use an interactive terminal.`);
    value = await read(prompt, input);
  }
  if (!value || /[^\x21-\x7e]/.test(value)) throw new Error(`Invalid ${name}.`);
  return value;
}

export function loopbackPort(raw) {
  if (!/^[0-9]{1,5}$/.test(raw) || raw.endsWith('\n') || Number(raw) < 1 || Number(raw) > 65535) {
    throw new Error('expected a TCP port between 1 and 65535');
  }
  return Number(raw);
}

export function connectLoopback(port, connect = net.createConnection) {
  return new Promise((resolveConnection, reject) => {
    const socket = connect({ host: '127.0.0.1', port });
    socket.setTimeout(1000, () => socket.destroy(new Error('Local MCP connection timed out.')));
    socket.once('connect', () => { socket.destroy(); resolveConnection(); });
    socket.once('error', reject);
  });
}

export async function waitForRc(port, timeout = 180_000, {
  connect = connectLoopback, now = () => performance.now(), delay = sleep, log = console.log,
} = {}) {
  log('Return to control and start the prepared session within three minutes.');
  const deadline = now() + timeout;
  while (now() < deadline) {
    try { await connect(port); return; }
    catch (error) { if (error.code !== 'ECONNREFUSED') throw error; }
    await delay(250);
  }
  throw new Error('control did not open its local MCP listener in time.');
}

export async function androidBinary(bundle) {
  const folder = fs.realpathSync(bundle);
  const runtime = join(folder, RUNTIME);
  const manifest = join(folder, 'SHA256SUMS.txt');
  for (const path of [folder, runtime, manifest]) {
    const info = fs.lstatSync(path);
    if (info.isSymbolicLink() || info.uid !== process.getuid() || (info.mode & 0o022)) {
      throw new Error('The Android runtime bundle must be owned and writable only by you.');
    }
  }
  if (!fs.statSync(manifest).isFile() || fs.statSync(manifest).size !== 88) {
    throw new Error('The Android runtime bundle needs its original checksum manifest.');
  }
  const checksum = /^([0-9a-f]{64})  tunnel-client-runtime\n$/.exec(fs.readFileSync(manifest, 'utf8'));
  let executable = true;
  try { fs.accessSync(runtime, fs.constants.X_OK); } catch { executable = false; }
  if (!fs.statSync(runtime).isFile() || !executable || !checksum || await sha256(runtime) !== checksum[1]) {
    throw new Error('The Android runtime bundle checksum or executable mode did not verify.');
  }
  return runtime;
}

export function findFlock() {
  for (const directory of (process.env.PATH ?? '/usr/bin:/bin').split(':')) {
    const file = resolve(directory, 'flock');
    try {
      if (!fs.statSync(file).isFile()) continue;
      fs.accessSync(file, fs.constants.X_OK);
      return file;
    } catch { /* Try the next PATH entry. */ }
  }
  throw new Error('The system flock command with --no-fork support is required.');
}

export function acquireRunLock({ state }, flock = findFlock()) {
  // flock(1) acts on the inherited open file description. Closing its copy
  // leaves our descriptor holding the same kernel flock used by the old CLI.
  const fd = fs.openSync(join(state, 'run.lock'), fs.constants.O_CREAT | fs.constants.O_RDWR, 0o600);
  try {
    const result = spawnSync(flock, ['--exclusive', '--nonblock', '--conflict-exit-code', '75', '3'], {
      stdio: ['ignore', 'pipe', 'pipe', fd], env: {}, encoding: 'utf8',
    });
    if (result.error) throw result.error;
    if (result.status === 75) throw new Error('A control tunnel runtime is already running.');
    if (result.status !== 0) throw new Error('Could not acquire the control tunnel runtime flock.');
  } catch (error) {
    fs.closeSync(fd);
    throw error;
  }
  let closed = false;
  return () => {
    if (!closed) { fs.closeSync(fd); closed = true; }
  };
}

export async function run(tunnelId, { wait = false, upstreamPort = 8766, androidRuntime } = {}, location = paths(), {
  env = process.env, getSecret = secret, waitFor = waitForRc, execve = process.execve,
} = {}) {
  if (!/^tunnel_[a-zA-Z0-9_-]+$/.test(tunnelId) || tunnelId.endsWith('\n')) throw new Error('Expected a rc tunnel ID starting with tunnel_.');
  const runtime = androidRuntime !== undefined ? await androidBinary(androidRuntime) : location.binary;
  if (!fs.existsSync(runtime) || !fs.statSync(runtime).isFile()) throw new Error('Install the official runtime first.');
  if (typeof execve !== 'function') throw new Error('Node.js 24 or newer with process.execve is required.');
  const flock = findFlock();
  const release = acquireRunLock(location, flock);
  try {
    const token = await getSecret('RC_MCP_TOKEN', 'control MCP token: ', { env });
    if (!/^[0-9a-f]{64}$/.test(token)) throw new Error('Expected the 64-character control MCP token.');
    const runtimeEnv = {};
    for (const key of ['HOME', 'PATH', 'SSL_CERT_FILE', 'SSL_CERT_DIR', 'TMPDIR']) {
      if (env[key] !== undefined) runtimeEnv[key] = env[key];
    }
    if (androidRuntime !== undefined) runtimeEnv.GODEBUG = 'netdns=cgo';
    runtimeEnv.RC_RUNTIME_KEY = await getSecret('RC_RUNTIME_KEY', 'Dedicated OpenAI RC runtime key: ', { env });
    runtimeEnv.RC_MCP_AUTH = `Bearer ${token}`;
    fs.rmSync(location.health, { force: true });
    if (wait) await waitFor(upstreamPort);
    // Node marks its descriptors close-on-exec. Native flock must reacquire the
    // shared lock before execing the runtime; a competing launcher may win this
    // handoff, in which case we fail closed (75), never run without the lock.
    // Only exec the already-tested system helper from Node: flock handles actual
    // runtime exec errors normally instead of Node's fatal OS-error/SIGABRT path.
    execve(flock, [flock, '--exclusive', '--nonblock', '--conflict-exit-code', '75', '--no-fork',
      join(location.state, 'run.lock'), runtime, 'run', '--control-plane.tunnel-id', tunnelId,
      '--control-plane.api-key', 'env:RC_RUNTIME_KEY',
      '--mcp.server-url', `http://127.0.0.1:${upstreamPort}/mcp`,
      '--mcp.extra-headers', 'Authorization: env:RC_MCP_AUTH',
      '--mcp.discovery-extra-headers', 'Authorization: env:RC_MCP_AUTH',
      '--health.listen-addr', '127.0.0.1:0', '--health.url-file', location.health], runtimeEnv);
  } finally {
    // On handoff the OS closes this descriptor. Native flock/runtime owns the
    // new lock until it exits. Never unlink run.lock: old and new CLIs share it.
    release();
  }
}

export function healthGet(port, path, { get = http.get, agent = false } = {}) {
  return new Promise((resolveResponse, reject) => {
    const request = get({ host: '127.0.0.1', port, path, agent }, response => {
      const chunks = [];
      let length = 0;
      let finished = false;
      const finish = () => {
        if (finished) return;
        finished = true;
        resolveResponse({ status: response.statusCode, body: Buffer.concat(chunks) });
      };
      response.on('data', chunk => {
        const part = chunk.subarray(0, 4 * 1024 * 1024 - length);
        chunks.push(part);
        length += part.length;
        if (length === 4 * 1024 * 1024) { finish(); response.destroy(); }
      });
      response.once('end', finish);
      response.once('error', reject);
    });
    request.setTimeout(3000, () => request.destroy(new Error('Runtime health request timed out.')));
    request.once('error', reject);
  });
}

export async function status(location = paths(), { get, log = console.log } = {}) {
  const match = /^http:\/\/127\.0\.0\.1:([0-9]+)\/?$/.exec(fs.readFileSync(location.health, 'utf8').trim());
  if (!match || Number(match[1]) > 65535) throw new Error('Unexpected runtime health address.');
  const agent = get ? undefined : new http.Agent({ keepAlive: true, maxSockets: 1 });
  const request = get ?? ((port, path) => healthGet(port, path, { agent }));
  let body;
  try {
    for (const path of ['/readyz', '/metrics']) {
      const response = await request(Number(match[1]), path);
      if (response.status !== 200) throw new Error(`${path} returned HTTP ${response.status}.`);
      body = response.body;
    }
  } finally {
    agent?.destroy();
  }
  const metric = /^commands_poll_last_successful_timestamp_seconds(?:\{[^\n]*\})?\s+(\S+)/gm;
  let polled = false;
  for (const [, value] of body.toString('utf8').matchAll(metric)) {
    // Prometheus uses decimal floats, NaN and +/-Inf; Number('')/hex coercions
    // must not turn malformed samples into successful control-plane polls.
    if (!/^[+-]?(?:(?:\d+(?:\.\d*)?|\.\d+)(?:e[+-]?\d+)?|inf(?:inity)?|nan)$/i.test(value)) {
      throw new Error('Invalid control-plane poll timestamp.');
    }
    const number = /^[+]?inf(?:inity)?$/i.test(value) ? Infinity : Number(value);
    if (number > 0) { polled = true; break; }
  }
  if (!polled) throw new Error('Waiting for a successful control-plane poll.');
  log('control runtime ready. A successful OpenAI control-plane poll was recorded.');
}

export const HELP = `Install and run the official runtime for control's MCP listener.

Usage: node tunnel/rc-tunnel.mjs install [--archive PATH]
       node tunnel/rc-tunnel.mjs run TUNNEL_ID [--upstream-port PORT] [--wait-for-rc] [--android-runtime PATH]
       node tunnel/rc-tunnel.mjs status

--upstream-port PORT    Local TCP port of the RC MCP listener or dedicated forward (default: 8766).
--wait-for-rc           Prompt first, then wait for the RC session to open its local port.
--android-runtime PATH Use an Android-native bundle built by build-android-runtime.sh.
--archive PATH         Install an already downloaded, pinned official Linux release ZIP.
`;

export function parseArgs(argv) {
  if (argv.includes('--help') || argv.includes('-h')) return { help: true };
  const [command, ...rest] = argv;
  if (!['install', 'run', 'status'].includes(command)) throw new Error('Expected install, run, or status.');
  const result = { command, upstreamPort: 8766, wait: false };
  let positional = false;
  for (let i = 0; i < rest.length; i++) {
    const arg = rest[i];
    if (command === 'run' && arg === '--' && !positional) { positional = true; continue; }
    if (!positional && command === 'run' && arg === '--wait-for-rc') { result.wait = true; continue; }
    const [name, ...inline] = arg.split('=');
    const options = command === 'install' ? { '--archive': 'archive' } : command === 'run' ? {
      '--upstream-port': 'upstreamPort', '--android-runtime': 'androidRuntime',
    } : {};
    if (!positional && Object.hasOwn(options, name)) {
      const value = inline.length ? inline.join('=') : rest[++i];
      if (value === undefined || (!inline.length && value.startsWith('--'))) throw new Error(`Expected a value for ${name}.`);
      result[options[name]] = name === '--upstream-port' ? loopbackPort(value) : value;
    } else if (command === 'run' && (!arg.startsWith('-') || positional) && result.tunnelId === undefined) {
      result.tunnelId = arg;
    } else throw new Error(`Unexpected argument: ${arg}`);
  }
  if (command === 'run' && result.tunnelId === undefined) throw new Error('Expected a tunnel ID.');
  return result;
}

export async function main(argv = process.argv.slice(2)) {
  let args;
  try { args = parseArgs(argv); }
  catch (error) { error.exitCode = 2; throw error; }
  if (args.help) { console.log(HELP); return; }
  process.umask(0o077);
  const location = paths();
  prepareState(location);
  if (args.command === 'install') await install(args.archive, location);
  else if (args.command === 'run') await run(args.tunnelId, args, location);
  else await status(location);
}

function isCliEntry() {
  if (!process.argv[1]) return false;
  try {
    return fs.realpathSync(process.argv[1]) === fs.realpathSync(fileURLToPath(import.meta.url));
  } catch {
    // Imports from eval/stdin or synthetic entry paths must remain side-effect free.
    return false;
  }
}

if (isCliEntry()) {
  main().catch(error => { console.error(error.message); process.exitCode = error.exitCode ?? 1; });
}
