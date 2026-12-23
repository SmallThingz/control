#!/usr/bin/env node
import { open } from 'node:fs/promises';
import { setTimeout as delay } from 'node:timers/promises';

const operations = ['providers', 'discover', 'tools', 'call', 'batch', 'js'];
const version = '2026-07-28';

// Provider values can contain 64-bit identifiers. Preserve number tokens across shell pipelines.
function parseData(text) {
  return JSON.parse(text, (_key, value, context) =>
    typeof value === 'number' ? JSON.rawJSON(context.source) : value);
}

async function readStdin() {
  const chunks = [];
  let size = 0;
  for await (const chunk of process.stdin) {
    size += chunk.length;
    if (size > 64 * 1024) throw new Error('Input exceeds 64 KiB');
    chunks.push(chunk);
  }
  return Buffer.concat(chunks).toString('utf8');
}

function readArguments(raw) {
  const input = raw.trim();
  if (!input) return {};
  let value;
  try { value = parseData(input); } catch { throw new Error('Expected valid JSON on stdin'); }
  if (!value || Object.getPrototypeOf(value) !== Object.prototype) throw new Error('Expected a JSON object on stdin');
  return value;
}

async function run(operation, args) {
  const endpoint = new URL(process.env.CONTROL_MCP_URL ?? 'http://127.0.0.1:8766/mcp');
  const loopback = ['127.0.0.1', '[::1]', 'localhost'].includes(endpoint.hostname);
  if (endpoint.username || endpoint.password || endpoint.search || endpoint.hash ||
      !(endpoint.protocol === 'https:' || (endpoint.protocol === 'http:' && loopback))) {
    throw new Error('Use an HTTPS MCP URL or a loopback HTTP URL without embedded credentials, query, or fragment');
  }
  const token = process.env.RC_MCP_TOKEN;
  if (!token) throw new Error('Set RC_MCP_TOKEN to the bearer for this MCP endpoint');
  const headers = {
    Authorization: 'Bearer ' + token,
    Accept: 'application/json, text/event-stream',
    'Content-Type': 'application/json',
    'MCP-Protocol-Version': version,
  };
  const signal = AbortSignal.timeout(120_000);
  let sequence = 0;
  const metadata = {
    'io.modelcontextprotocol/protocolVersion': version,
    'io.modelcontextprotocol/clientInfo': { name: 'control-mcp', version: '0.1.0' },
    'io.modelcontextprotocol/clientCapabilities': {},
  };
  async function request(method, params = {}) {
    const message = { jsonrpc: '2.0', id: ++sequence, method, params: { ...params, _meta: metadata } };
    const routing = { 'Mcp-Method': method };
    if (params.name) routing['Mcp-Name'] = params.name;
    const response = await fetch(endpoint, {
      method: 'POST', headers: { ...headers, ...routing }, signal, redirect: 'error', body: JSON.stringify(message),
    });
    if (response.status !== 200) {
      await response.body?.cancel();
      throw new Error('MCP ' + method + ' returned HTTP ' + response.status);
    }
    const body = await response.json();
    if (body?.id !== message.id || body?.jsonrpc !== '2.0' || body.error || !body.result) {
      throw new Error('Invalid or failed MCP reply to ' + method);
    }
    return body.result;
  }

  async function tool(name, parameters) {
    const result = await request('tools/call', { name, arguments: parameters });
    const text = result.content?.[0]?.text;
    if (result.isError) throw new Error('Control rejected ' + name + (text ? ' — ' + text : ''));
    if (typeof text !== 'string') throw new Error('Missing Control tool result');
    return parseData(text);
  }

  const discovery = await request('server/discover');
  if (!discovery.supportedVersions?.includes(version)) throw new Error('MCP protocol mismatch');
  if (operation === 'js') {
    const value = await tool('js', args);
    process.stdout.write(JSON.stringify(value) + '\n');
    if (value.failed) process.exitCode = 1;
    return;
  }
  if (args.receipt_continuation === false) throw new Error('Receipt continuation is required to read the job');
  let receipt = await tool('mcp', { source: 'apps', tool: operation, arguments: { ...args, receipt_continuation: true } });
  const id = receipt.id;
  const proof = receipt.receipt_proof;
  if (typeof id !== 'string' || !id) throw new Error('Missing Control job ID');
  while (['queued', 'claimed'].includes(receipt.outcome)) {
    if (typeof proof !== 'string' || !proof) throw new Error('Missing Control receipt proof');
    await delay(300, undefined, { signal });
    receipt = await tool('job', { id, receipt_proof: proof });
    if (receipt.id !== id) throw new Error('Mismatched Control job ID');
  }
  if (receipt.outcome !== 'completed') throw new Error('Control job ' + id + ' ended with outcome ' + receipt.outcome);
  const report = receipt.mcp_result;
  if (report?.op !== operation) throw new Error('Mismatched Control operation');
  if (report.status === 'error') throw new Error(report.error);
  if (report.status !== 'ok' || !report.value) throw new Error('Incomplete Control result');
  process.stdout.write(JSON.stringify(report.value) + '\n');
  if (report.value.failed || report.value.isError) process.exitCode = 1;
}

async function readScript(path) {
  if (path === undefined) return readStdin();
  if (!process.stdin.isTTY) {
    for await (const chunk of process.stdin) {
      if (chunk.length) throw new Error('Choose one JavaScript source: a script file or code on stdin. Remove the extra stdin input.');
    }
  }
  const file = await open(path, 'r');
  try {
    const stat = await file.stat();
    if (!stat.isFile() || stat.size > 64 * 1024) throw new Error('Expected a script file of at most 64 KiB');
    return await file.readFile('utf8');
  } finally { await file.close(); }
}

const [operation, script, ...extra] = process.argv.slice(2);
const usage = 'Usage: node scripts/control-mcp.mjs providers|discover|tools|call|batch < arguments.json\n' +
  '       node scripts/control-mcp.mjs js SCRIPT.js\n' +
  '       node scripts/control-mcp.mjs js < SCRIPT.js';
if (operation === '--help' && !script && !extra.length) console.log(usage);
else if (operation === 'js' && extra.length) {
  console.error('js accepts a single script file or code on stdin. Remove the extra arguments.');
  process.exitCode = 2;
} else if (!operations.includes(operation) || extra.length || (script && operation !== 'js')) {
  console.error(usage);
  process.exitCode = 2;
} else {
  try {
    if (operation === 'js') {
      const code = await readScript(script);
      if (!code.trim()) throw new Error('Supply a JavaScript function body');
      await run(operation, { code });
    } else {
      await run(operation, readArguments(process.stdin.isTTY ? '' : await readStdin()));
    }
  } catch (error) { console.error(error.message); process.exitCode = 1; }
}
