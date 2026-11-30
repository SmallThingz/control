import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createServer } from 'node:http';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const cli = fileURLToPath(new URL('./control-mcp.mjs', import.meta.url));
const version = '2026-07-28';
const bearer = 'example-local-token';

async function invoke(url, operation, input = '', ...args) {
  const child = spawn(process.execPath, [cli, operation, ...args], {
    env: { ...process.env, CONTROL_MCP_URL: url, RC_MCP_TOKEN: bearer },
    stdio: ['pipe', 'pipe', 'pipe'],
  });
  let out = '', err = '';
  child.stdout.setEncoding('utf8').on('data', chunk => { out += chunk; });
  child.stderr.setEncoding('utf8').on('data', chunk => { err += chunk; });
  child.stdin.end(input);
  const [code] = await once(child, 'close');
  return { out, err, code };
}

async function endpoint(t, complete, serverVersion = version) {
  const requests = [];
  const inner = value => ({ content: [{ type: 'text', text: JSON.stringify(value) }] });
  const server = createServer(async (req, res) => {
    try {
      assert.equal(req.headers.authorization, 'Bearer ' + bearer);
      assert.equal(req.headers['mcp-protocol-version'], version);
      let raw = '';
      for await (const chunk of req) raw += chunk;
      const message = JSON.parse(raw);
      requests.push({ ...message, raw });
      let result;
      assert.equal(req.headers['mcp-method'], message.method);
      assert.equal(message.params._meta['io.modelcontextprotocol/protocolVersion'], version);
      if (message.method === 'server/discover') result = { supportedVersions: [serverVersion] };
      else {
        assert.equal(message.method, 'tools/call');
        assert.equal(req.headers['mcp-name'], message.params.name);
        if (message.params.name === 'js') {
          result = inner(complete);
        } else if (message.params.name === 'mcp') {
          assert.equal(message.params.arguments.arguments.receipt_continuation, true);
          result = inner({ id: 'one', outcome: 'queued', receipt_proof: 'example-private-proof' });
        } else {
          assert.equal(message.params.name, 'job');
          assert.deepEqual(message.params.arguments, { id: 'one', receipt_proof: 'example-private-proof' });
          result = inner(complete);
        }
      }
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ jsonrpc: '2.0', id: message.id, result }));
    } catch (err) { res.writeHead(500).end(); t.diagnostic(String(err)); }
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => new Promise(resolve => server.close(resolve)));
  return { url: 'http://127.0.0.1:' + server.address().port + '/mcp', requests };
}

test('submits one batch, keeps shell text and 64-bit IDs intact in both directions', async t => {
  const note = "'\n$(printf secret) $HOME `echo no`";
  const payload = { results: [{ content: [{ text: note }], structuredContent: { id: JSON.rawJSON('9223372036854775807') } }] };
  const { url, requests } = await endpoint(t, { id: 'one', outcome: 'completed', mcp_result: { op: 'batch', status: 'ok', value: payload } });
  const input = '{"provider":"p","route_ref":"r","calls":[{"tool":"read","arguments":{"id":9223372036854775807}}]}';
  assert.deepEqual(await invoke(url, 'batch', input), { code: 0, out: JSON.stringify(payload) + '\n', err: '' });
  const tools = requests.filter(r => r.method === 'tools/call');
  assert.equal(tools.length, 2);
  assert.equal(tools[0].params.arguments.source, 'apps');
  assert.equal(tools[0].params.arguments.tool, 'batch');
  assert.match(tools[0].raw, /"id":9223372036854775807/);
});

test('returns the completed prefix on step failure and never resubmits', async t => {
  const value = { results: [{ content: [] }], failed: { index: 1, error: 'invalid_binding' } };
  const { url, requests } = await endpoint(t, { id: 'one', outcome: 'completed', mcp_result: { op: 'batch', status: 'ok', value } });
  assert.deepEqual(await invoke(url, 'batch', '{}'), { code: 1, out: JSON.stringify(value) + '\n', err: '' });
  assert.equal(requests.filter(r => r.params?.name === 'mcp').length, 1);
});

test('unknown receipt stops without reissuing the app operation', async t => {
  const { url, requests } = await endpoint(t, { id: 'one', outcome: 'unknown' });
  const result = await invoke(url, 'call', '{}');
  assert.equal(result.code, 1);
  assert.match(result.err, /unknown/);
  assert.equal(result.out, '');
  assert.equal(requests.filter(r => r.params?.name === 'mcp').length, 1);
});

test('js reads the program file separately from JSON input and calls the public tool once', async t => {
  const dir = await mkdtemp(join(tmpdir(), 'control-js-cli-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const path = join(dir, 'select.js');
  const code = 'return input.filter(item => item.enabled).map(item => item.label);';
  await writeFile(path, code);
  const complete = { result: ['one'], calls: 0 };
  const { url, requests } = await endpoint(t, complete);
  const input = [{ enabled: true, label: 'one' }, { enabled: false, label: 'two' }];
  const result = await invoke(url, 'js', JSON.stringify(input), path);
  assert.deepEqual(result, { code: 0, out: JSON.stringify(complete) + '\n', err: '' });
  const calls = requests.filter(r => r.method === 'tools/call');
  assert.equal(calls.length, 1);
  assert.equal(calls[0].params.name, 'js');
  assert.deepEqual(calls[0].params.arguments, { code, input });
});

test('an older server cannot receive the app request', async t => {
  const { url, requests } = await endpoint(t, {}, '2025-03-26');
  assert.equal((await invoke(url, 'providers')).code, 1);
  assert.deepEqual(requests.map(r => r.method), ['server/discover']);
});

test('rejects invalid input and non-loopback plaintext endpoints before contact', async () => {
  assert.match((await invoke('http://example.invalid/mcp', 'providers')).err, /HTTPS/);
  assert.match((await invoke('https://example.invalid/mcp', 'batch', '[]')).err, /object on stdin/);
});
