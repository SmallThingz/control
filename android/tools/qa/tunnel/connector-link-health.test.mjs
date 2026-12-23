// Set RC_QA_TUNNEL_RUNTIME to the extracted official v0.0.21 Linux amd64 runtime.
// node --test tools/qa/tunnel/connector-link-health.test.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { once } from 'node:events';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';

const binary = process.env.RC_QA_TUNNEL_RUNTIME;
const options = { skip: binary ? false : 'requires RC_QA_TUNNEL_RUNTIME' };
const tunnelId = 'tunnel_' + 'a'.repeat(32);
const pollPath = '/v1/tunnels/' + tunnelId + '/poll';

async function until(check, description) {
  const deadline = performance.now() + 15_000;
  while (performance.now() < deadline) {
    if (await check()) return;
    await delay(100);
  }
  assert.fail(description);
}

async function start(t, { polling, mcp }) {
  const hash = createHash('sha256').update(await readFile(binary)).digest('hex');
  assert.equal(hash, 'd82fa113e4bc7ab896ff143120b725e588c2f244935e6d315ccea4ee90c03647');
  const directory = await mkdtemp(join(tmpdir(), 'control-link-health-'));
  const state = { polling, mcp, failures: 0, successes: 0 };
  const server = createServer(async (req, res) => {
    const { pathname } = new URL(req.url, 'http://127.0.0.1');
    const body = [];
    for await (const bytes of req) body.push(bytes);
    const reply = (status, data) => {
      res.writeHead(status, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(data));
    };
    if (pathname === pollPath) {
      await delay(100);
      if (state.polling) {
        state.successes++;
        reply(200, { commands: [] });
      } else {
        state.failures++;
        reply(503, { error: { message: 'fixture offline' } });
      }
    } else if (pathname === '/mcp' && req.method === 'POST') {
      if (!state.mcp) return reply(503, {});
      const raw = Buffer.concat(body);
      if (raw.length === 0) return reply(400, {});
      const message = JSON.parse(raw);
      if (message.method === 'initialize') {
        reply(200, { jsonrpc: '2.0', id: message.id, result: {
          protocolVersion: message.params.protocolVersion, capabilities: {},
          serverInfo: { name: 'fixture', version: '1' },
        } });
      } else if (message.id == null) {
        res.writeHead(202).end();
      } else {
        reply(200, { jsonrpc: '2.0', id: message.id, error: { code: -32601, message: 'Unknown method' } });
      }
    } else {
      reply(404, {});
    }
  });
  t.after(async () => {
    server.closeAllConnections();
    await new Promise(resolve => server.close(resolve));
    await rm(directory, { recursive: true, force: true });
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const origin = 'http://127.0.0.1:' + server.address().port;
  const file = join(directory, 'health.url');
  const child = spawn(binary, ['run',
    '--control-plane.base-url', origin, '--control-plane.tunnel-id', tunnelId,
    '--control-plane.api-key', 'env:FIXTURE_KEY', '--mcp.server-url', origin + '/mcp',
    '--mcp.startup-wait-timeout', '2s', '--health.listen-addr', '127.0.0.1:0', '--health.url-file', file,
  ], { cwd: directory, env: { HOME: directory, TMPDIR: directory, FIXTURE_KEY: 'fixture' }, stdio: 'ignore' });
  const closed = once(child, 'close');
  t.after(async () => {
    if (child.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
    await closed;
  });
  let health;
  await until(async () => {
    assert.equal(child.exitCode, null, 'runtime exited during startup');
    try { health = (await readFile(file, 'utf8')).trim(); }
    catch (error) { if (error.code !== 'ENOENT') throw error; }
    return health;
  }, 'runtime did not publish a health endpoint');
  assert.match(health, /^http:\/\/127\.0\.0\.1:\d+$/);
  const get = path => fetch(new URL(path, health), { redirect: 'error', signal: AbortSignal.timeout(2000) });
  async function lastPoll() {
    const response = await get('/metrics');
    assert.equal(response.status, 200);
    const match = /^commands_poll_last_successful_timestamp_seconds(?:\{[^\n]*\})?\s+([\d.e+-]+)$/m.exec(await response.text());
    assert.ok(match, 'missing poll success metric');
    return Number(match[1]);
  }
  return { state, child, get, lastPoll };
}

test('a single connector recovers its first successful poll after a minute of remote failures', options, async t => {
  const { state, child, get, lastPoll } = await start(t, { polling: false, mcp: true });
  await until(async () => state.failures > 0 && (await get('/readyz')).ok, 'expected ready MCP and a failed poll');
  const pid = child.pid;
  assert.equal(await lastPoll(), 0);
  // Cross the Android supervisor's former 60-second composite health timeout in real time.
  await delay(61_000);
  assert.ok(state.failures > 1);
  assert.ok((await get('/healthz')).ok);
  assert.ok((await get('/readyz')).ok);
  assert.equal(await lastPoll(), 0);
  await until(async () => {
    const snapshot = await (await get('/health/control-plane')).json();
    if (snapshot.state !== 'backoff') return false;
    assert.equal(snapshot.schema_version, 1);
    assert.equal(snapshot.component, 'control-plane');
    assert.ok(snapshot.details.consecutive_failures > 0);
    assert.ok(Date.parse(snapshot.observed_at) <= Date.parse(snapshot.snapshot_at));
    assert.ok(Date.parse(snapshot.details.next_retry) >= Date.parse(snapshot.snapshot_at));
    return true;
  }, 'no current backoff snapshot while remote polls were failing');
  state.polling = true;
  await until(async () => state.successes > 0 && (await lastPoll()) > 0, 'connector did not resume polling');
  assert.equal(child.exitCode, null);
  assert.equal(child.signalCode, null);
  t.diagnostic('One child PID ' + pid + ' survived the outage and recorded a successful poll');
});

test('a failed local startup probe stays unready even when remote polls are succeeding', options, async t => {
  const { state, get, lastPoll } = await start(t, { polling: true, mcp: false });
  await until(async () => (await lastPoll()) > 0, 'polling did not start after the probe timed out');
  state.mcp = true;
  const before = await lastPoll();
  await until(async () => (await lastPoll()) > before, 'no later successful poll');
  assert.ok((await get('/healthz')).ok);
  const readiness = await get('/readyz');
  assert.equal(readiness.status, 503);
  assert.match(await readiness.text(), /mcp startup wait failed/i);
});

test('an established connector resumes polling in the same process after a link interruption', options, async t => {
  const { state, child, get, lastPoll } = await start(t, { polling: true, mcp: true });
  await until(async () => (await lastPoll()) > 0 && (await get('/readyz')).ok, 'expected an established link');
  state.polling = false;
  await until(async () => state.failures >= 2, 'connector did not retry the interrupted link');
  await until(async () => {
    const response = await get('/health/control-plane');
    if (!response.ok) return false;
    const health = await response.json();
    return health.schema_version === 1 && health.component === 'control-plane' &&
      health.state === 'backoff' && health.details?.consecutive_failures > 0;
  }, 'the live connector did not report active backoff');
  const before = await lastPoll();
  await delay(1100); // Metric values have whole-second resolution.
  assert.equal(await lastPoll(), before);
  assert.ok((await get('/readyz')).ok);
  state.polling = true;
  await until(async () => (await lastPoll()) > before, 'same connector did not record a later poll');
  assert.equal(child.exitCode, null);
  assert.equal(child.signalCode, null);
  t.diagnostic('Observed active backoff, local readiness, and successful polling without a child exit');
});
