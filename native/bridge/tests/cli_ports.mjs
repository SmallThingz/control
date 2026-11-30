/** Exercise the installed host entry point on two non-default IPv4 loopback ports. */
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { realpathSync } from 'node:fs';
import http from 'node:http';
import net from 'node:net';
import { setTimeout as delay } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';

async function reserve(port = 0) {
  const socket = net.createServer();
  socket.listen(port, '127.0.0.1');
  await once(socket, 'listening');
  return socket;
}
async function close(socket) {
  if (socket.listening) await new Promise((resolve, reject) => socket.close(error => error ? reject(error) : resolve()));
}
async function run(binary, env) {
  const child = spawn(binary, [], { env, stdio: ['ignore', 'pipe', 'pipe'] });
  let stderr = '';
  child.stdout.resume();
  child.stderr.setEncoding('utf8').on('data', chunk => { stderr += chunk; });
  const [code] = await once(child, 'close');
  return { code, stderr };
}
async function waitForPort(port, server, spawnError) {
  const deadline = Date.now() + 10_000;
  while (true) {
    if (spawnError()) throw spawnError();
    assert(server.exitCode === null && server.signalCode === null,
      'Host bridge exited before both ports were available');
    const socket = net.createConnection({ host: '127.0.0.1', port });
    try {
      await once(socket, 'connect');
      return;
    } catch (error) {
      if (error.code !== 'ECONNREFUSED') throw error;
      assert(Date.now() < deadline, 'Host bridge did not make both ports available');
      await delay(20);
    } finally { socket.destroy(); }
  }
}
function post(port, path, data, token, protocolHeaders = {}) {
  return new Promise((resolve, reject) => {
    const request = http.request({ host: '127.0.0.1', port, path, method: 'POST', agent: false,
      headers: { Authorization: 'Bearer ' + token, Accept: 'application/json, text/event-stream',
        'Content-Type': 'application/json', ...protocolHeaders } }, response => {
      const chunks = [];
      response.on('data', chunk => chunks.push(chunk));
      response.on('error', reject);
      response.on('end', () => resolve([response.statusCode, Buffer.concat(chunks)]));
    });
    request.setTimeout(10_000, () => request.destroy(new Error(`HTTP timeout: ${path}`)));
    request.on('error', reject);
    request.end(JSON.stringify(data));
  });
}
// Exercise the shipped shell client and native bridge together. Only the handset is simulated.
async function checkClients(mcpPort, pairPort, session, env) {
  const script = fileURLToPath(new URL('../../../scripts/control-mcp.mjs', import.meta.url));
  async function phone(route, fields = {}) {
    const [status, body] = await post(pairPort, '/phone/' + route, { session, ...fields }, env.RC_PAIR_TOKEN);
    assert.equal(status, 200);
    return JSON.parse(body);
  }
  async function invoke(operation, input, expectedRequest, value) {
    const client = spawn(process.execPath, [script, operation], {
      env: { ...env, CONTROL_MCP_URL: 'http://127.0.0.1:' + mcpPort + '/mcp' },
      stdio: ['pipe', 'pipe', 'pipe'], timeout: 15_000,
    });
    let stdout = '', stderr = '';
    client.stdout.setEncoding('utf8').on('data', text => { stdout += text; });
    client.stderr.setEncoding('utf8').on('data', text => { stderr += text; });
    const closed = once(client, 'close');
    client.stdin.end(input);
    try {
      let request;
      const deadline = Date.now() + 10_000;
      while (!request) {
        assert(client.exitCode === null && Date.now() < deadline, operation + ' did not submit its request: ' + stderr);
        request = (await phone('poll')).request;
        if (!request) await delay(25);
      }
      assert.deepEqual(request.provider_request, expectedRequest);
      await phone('claim', { id: request.id });
      await phone('result', { id: request.id, outcome: 'completed',
        mcp_result: { op: expectedRequest.op, status: 'ok', value } });
      assert.deepEqual(await closed, [0, null], stderr);
      return JSON.parse(stdout);
    } finally {
      if (client.exitCode === null && client.signalCode === null) client.kill();
      await closed;
    }
  }

  const route = { provider: 'example.notes/example.notes.Service', route_ref: '3'.repeat(32) };
  const args = { ...route,
    calls: [{ tool: 'find' }, { tool: 'read', bindings: { title: { from: 0, path: ['content', 0, 'text'] } } }] };
  const results = ['Shopping', 'Coffee'].map(text => ({ resultType: 'complete', content: [{ type: 'text', text }] }));
  const batch = await invoke('batch', JSON.stringify(args), { op: 'batch', ...args }, { results });
  assert.deepEqual(batch, { results });

  const provider = { id: route.provider, route_ref: route.route_ref, label: 'Notes', description: 'Example notes' };
  const program = `
    let checks = 0;
    while (checks < 36 && (await tools.call("mode", {})).connected) checks++;
    const receipt = await tools.wait(await tools.mcp("apps", "providers", {}));
    return { checks, apps: receipt.mcp_result.value.providers.map(p => p.label) };
  `;
  const output = await invoke('js', program, { op: 'providers' }, { providers: [provider] });
  assert.deepEqual(output.result, { checks: 36, apps: ['Notes'] });
  assert(output.calls >= 37);
}

export async function runCliPorts(binary) {
  const env = { ...process.env, RC_MCP_TOKEN: randomBytes(32).toString('hex'),
    RC_PAIR_TOKEN: randomBytes(32).toString('hex') };
  async function reject(mcp_port, pair_port, message) {
    const result = await run(binary, { ...env, RC_MCP_PORT: mcp_port, RC_PAIR_PORT: pair_port });
    assert(result.code !== 0 && result.stderr.includes(message), JSON.stringify(result));
  }
  for (const bad of ['0', '65536', '8080/tcp', '-1', '']) {
    await reject(bad, '8765', 'RC_MCP_PORT must');
  }
  await reject('8766', '+8765', 'RC_PAIR_PORT must');
  await reject('65535', '65535', 'must be distinct');
  await reject('1', '1', 'must be distinct');

  const sockets = [];
  let ports, listener_env;
  try {
    sockets.push(await reserve());
    sockets.push(await reserve());
    ports = sockets.map(socket => socket.address().port);
    assert(!ports.some(port => port === 8765 || port === 8766));
    listener_env = { ...env, RC_MCP_PORT: String(ports[0]), RC_PAIR_PORT: String(ports[1]) };
    // Reserve the pairing port so startup fails after binding the MCP port.
    await close(sockets[0]);
    const collision = await run(binary, listener_env);
    assert(collision.code !== 0 && collision.stderr.includes('AddrInUse'), JSON.stringify(collision));
    const rebound = await reserve(ports[0]);
    await close(rebound);
  } finally {
    await Promise.all(sockets.map(close));
  }

  const server = spawn(binary, [], { env: listener_env, stdio: 'ignore' });
  let spawnError = null;
  server.on('error', error => { spawnError = error; });
  const exited = new Promise(resolve => server.once('close', resolve));
  try {
    for (const port of ports) await waitForPort(port, server, () => spawnError);
    const [mcp, pair] = ports;
    assert.equal((await post(mcp, '/mcp', {}, env.RC_PAIR_TOKEN))[0], 401);
    assert.equal((await post(pair, '/phone/session', {}, env.RC_MCP_TOKEN))[0], 401);
    // Each request owns its connection; rejection may close it before draining the body.
    let [code, body] = await post(pair, '/phone/session', { targets: ['android'] }, env.RC_PAIR_TOKEN);
    assert(code === 200 && JSON.parse(body).session);
    await checkClients(mcp, pair, JSON.parse(body).session, env);
    const version = '2026-07-28';
    [code, body] = await post(mcp, '/mcp', { jsonrpc: '2.0', id: 1, method: 'server/discover', params: {
      _meta: { 'io.modelcontextprotocol/protocolVersion': version, 'io.modelcontextprotocol/clientCapabilities': {},
        'io.modelcontextprotocol/clientInfo': { name: 'rc-port-test', version: '0.1.0' } },
    } }, env.RC_MCP_TOKEN, { 'MCP-Protocol-Version': version, 'Mcp-Method': 'server/discover' });
    assert.equal(code, 200);
    assert.equal(JSON.parse(body).result._meta['io.modelcontextprotocol/serverInfo'].name, 'rc');
  } finally {
    if (server.exitCode === null && server.signalCode === null) server.kill('SIGTERM');
    await exited;
  }
}

function isMainModule() {
  if (!process.argv[1]) return false;
  try {
    return realpathSync(process.argv[1]) === realpathSync(fileURLToPath(import.meta.url));
  } catch {
    // Imports from stdin/eval may have an argv[1] that is not a filesystem path.
    return false;
  }
}

if (isMainModule()) {
  assert.equal(process.argv.length, 3, 'Usage: node cli_ports.mjs BRIDGE_BINARY');
  await runCliPorts(process.argv[2]);
}
