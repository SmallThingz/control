/** Exercise real HTTP endpoints on ephemeral listeners owned by the Rust test (Node 22+). */
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { realpathSync } from 'node:fs';
import { writeFile, unlink, utimes } from 'node:fs/promises';
import http from 'node:http';
import { join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';
import { isDeepStrictEqual as eq } from 'node:util';

// Structural comparisons include object keys and set membership, not insertion order.
export function contains(value, key) {
  if (typeof value === 'string' || Array.isArray(value)) return value.includes(key);
  if (value instanceof Set) return value.has(key);
  return Object.hasOwn(value, key);
}
export function size(value) {
  if (typeof value === 'string') return [...value].length;
  if (Array.isArray(value) || Buffer.isBuffer(value)) return value.length;
  if (value instanceof Set) return value.size;
  return Object.keys(value).length;
}
export function truth(value) {
  return value !== null && value !== undefined &&
    (typeof value === 'object' || typeof value === 'string' ? size(value) > 0 : Boolean(value));
}
export function setOf(value = []) {
  return new Set(value[Symbol.iterator] ? value : Object.keys(value));
}
export function union(a, b) { return new Set([...a, ...b]); }
function addAll(target, values) { for (const value of values) target.add(value); }
export function get(object, key, fallback = null) {
  return Object.hasOwn(object, key) ? object[key] : fallback;
}
export function pop(object, key, ...fallback) {
  assert(Object.hasOwn(object, key) || fallback.length, `Missing key: ${key}`);
  const value = get(object, key, fallback[0]);
  delete object[key];
  return value;
}

export function parse_reply(status, headers, body) {
  if ((headers['content-type'] ?? '').startsWith('text/event-stream')) {
    const records = body.toString().split(/\r?\n/)
      .filter(line => line.startsWith('data:') && line.slice(5).trim())
      .map(line => line.slice(5).trim());
    assert.equal(records.length, 1, `Expected one SSE data record: ${records}`);
    body = records[0];
  }
  return [body.length && status === 200 ? JSON.parse(body.toString()) : null,
    headers['mcp-session-id'] ?? null];
}

export function post(address, route, data, token, client = null, expected = 200, discard_reply = false) {
  const endpoint = new URL(`http://${address}`);
  assert.equal(endpoint.hostname, '127.0.0.1', 'Transport fixtures must use IPv4 loopback');
  const headers = {
    'Content-Type': 'application/json', Accept: 'application/json, text/event-stream',
    Authorization: 'Bearer ' + token.repeat(64),
  };
  if (client) {
    const version = '2026-07-28';
    headers['MCP-Protocol-Version'] = version;
    headers['Mcp-Method'] = data.method;
    const params = data.params ?? {};
    const name = params.name ?? params.uri;
    if (name) headers['Mcp-Name'] = name;
    data = { ...data, params: { ...params, _meta: {
      'io.modelcontextprotocol/protocolVersion': version,
      'io.modelcontextprotocol/clientInfo': { name: 'host-test', version: '1' },
      'io.modelcontextprotocol/clientCapabilities': {}, ...params._meta,
    } } };
  }
  return new Promise((resolve, reject) => {
    const request = http.request(endpoint, { method: 'POST', path: route, headers, agent: false }, response => {
      response.on('error', reject);
      const statuses = Array.isArray(expected) ? expected : [expected];
      if (discard_reply) {
        // Observe headers, then drop the reply without waiting for or consuming its body.
        response.destroy();
        try {
          assert(statuses.includes(response.statusCode), `${route}: ${response.statusCode}`);
          resolve();
        } catch (error) { reject(error); }
        return;
      }
      const chunks = [];
      response.on('data', chunk => chunks.push(chunk));
      response.on('end', () => {
        const body = Buffer.concat(chunks);
        try {
          assert(statuses.includes(response.statusCode), `${route}: ${response.statusCode} ${body.subarray(0, 300)}`);
          resolve(parse_reply(response.statusCode, response.headers, body));
        } catch (error) { reject(error); }
      });
    });
    request.setTimeout(10_000, () => request.destroy(new Error(`HTTP timeout: ${route}`)));
    request.on('error', reject);
    request.end(JSON.stringify(data));
  });
}

export function module_call(source, tool, arguments_ = {}, options = {}) {
  return { name: 'mcp', arguments: { source, tool, arguments: arguments_ ?? {}, ...options } };
}
export function process_start(command, mode, job, generation = 0, options = {}) {
  return { action: 'process_start', target: mode, id: job, process_generation: generation,
    process: { ...command, yield_ms: 1000, limit: 8192, ...options } };
}
export function output_frame(runner_id, uid, text = '', options = {}) {
  return { runner_id, uid, type: 'started', text, cursor: 0, next_cursor: Buffer.byteLength(text),
    lost_before: 0, running: false, output_closed: true, exit_code: 0, signal: null,
    accepted_seq: null, delivered_seq: null, input_error: null, ...options };
}

export async function runTransport(mcp, device, store) {
  let request_id = 0;
  const process_generations = {};
  async function rpc(method, params, client) {
    const data = { jsonrpc: '2.0', method, params, id: ++request_id };
    return post(mcp, '/mcp', data, 'a', client);
  }
  async function connect() {
    // Each fixture client keeps only the capabilities returned to it.
    const client = new Map();
    const [rpcReply, sid] = await rpc('server/discover', {}, client);
    assert.equal(sid, null);
    assert.deepEqual(rpcReply.result.supportedVersions, ['2026-07-28']);
    const server = rpcReply.result._meta['io.modelcontextprotocol/serverInfo'];
    assert.equal(server.name, 'rc');
    assert.equal(server.title, 'rc');
    return client;
  }
  async function call(client, tool, args = {}, error = false) {
    args = { ...args };
    let params;
    if (tool === 'ui') params = module_call('ui', pop(args, 'action'), args);
    else if (tool === 'mcp' && Object.hasOwn(args, 'op')) params = module_call('apps', pop(args, 'op'), args);
    else if (['upload', 'download', 'cat_image'].includes(tool)) {
      const options = Object.hasOwn(args, 'file') ? { file: pop(args, 'file') } : {};
      params = module_call('files', tool === 'cat_image' ? 'image' : tool, args, options);
    } else params = { name: tool, arguments: args };
    return raw_call(client, params, error);
  }
  async function raw_call(client, params, error = false) {
    const { name, arguments: args } = params;
    // Each fixture client requests cancellation capability and retains only its own proofs.
    if (name === 'job') {
      const proof = args.op === 'cancel' ? 'cancel_proof' : 'receipt_proof';
      if (!Object.hasOwn(args, proof) && client.get(args.id)?.[proof]) {
        params = { ...params, arguments: { ...args, [proof]: client.get(args.id)[proof] } };
      }
    } else if (name === 'mcp' && args.arguments && typeof args.arguments === 'object' && !Array.isArray(args.arguments)) {
      params = { ...params, arguments: { ...args, arguments: { cancel_continuation: true, ...args.arguments } } };
    } else if (['cd', 'context', 'exec', 'interact', 'read', 'write', 'patch'].includes(name) ||
        (name === 'mcp_get' && args && Object.hasOwn(args, 'mode'))) {
      params = { ...params, arguments: { cancel_continuation: true, ...args } };
    }
    const result = (await rpc('tools/call', params, client))[0].result;
    const is_error = truth(result.isError);
    assert(error === null || is_error === error, JSON.stringify(result));
    const text = result.content[0].text;
    if (is_error) return text;
    const value = JSON.parse(text);
    if (name !== 'job' && value.id && (value.receipt_proof || value.cancel_proof)) {
      client.set(value.id, {receipt_proof: value.receipt_proof, cancel_proof: value.cancel_proof});
    }
    return value;
  }
  async function cancel(client, args, { error = false } = {}) {
    return call(client, 'job', { op: 'cancel', ...args }, error);
  }
  async function mode_status(client) {
    const result = await call(client, 'mode');
    delete result.request_scope;
    delete result.request_time;
    return result;
  }
  async function phone(route, fields = {}) {
    fields = { ...fields };
    const expected = pop(fields, 'expected', 200);
    if (route === 'result' && Object.hasOwn(process_generations, fields.id) && !Object.hasOwn(fields, 'process_generation')) {
      fields.process_generation = process_generations[fields.id];
    }
    const result = (await post(device, '/phone/' + route, fields, 'b', null, expected))[0];
    if (route === 'poll' && result?.request && Object.hasOwn(result.request, 'process_generation')) {
      process_generations[result.request.id] = result.request.process_generation;
    }
    return result;
  }
  async function snapshot_receipts(store) {
    const owner = await connect(), other = await connect();
    const pairing = (await phone('session', { targets: ['termux'] })).session;
    const snapshots = join(store, '.control-file-transfers');
    async function snapshot(tool, content) {
      const submitted = await call(owner, tool, { mode: 'termux', path: '/synthetic/attachment.bin' });
      const job = submitted.id;
      const request = (await phone('poll', { session: pairing })).request;
      assert(request.id === job && request.file.kind === tool, JSON.stringify(request));
      const transfer_id = request.file.id;
      const path = join(snapshots, transfer_id);
      await writeFile(path, content);
      await phone('claim', { session: pairing, id: job });
      await phone('result', { session: pairing, id: job, outcome: 'completed',
        file_result: { uid: 10500, op: tool, status: 'ok', transfer_id,
          sha256: createHash('sha256').update(content).digest('hex'), bytes: content.length,
          name: 'attachment.bin' } });
      return [submitted, path];
    }
    async function job_result(client, args) {
      return (await rpc('tools/call', { name: 'job', arguments: args }, client))[0].result;
    }
    async function check_error(client, submitted, tool, code, message) {
      const result = await job_result(client, { id: submitted.id, receipt_proof: submitted.receipt_proof });
      assert(result.isError === true && result.content.length === 1, JSON.stringify(result));
      assert.deepEqual(JSON.parse(result.content[0].text), { id: submitted.id, outcome: 'completed',
        file_result: { uid: 10500, op: tool, status: 'error', error: code, message } });
    }
    const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/xx0AAAAASUVORK5CYII=', 'base64');
    let [image] = await snapshot('cat_image', png);
    let result = await job_result(owner, { id: image.id, receipt_proof: image.receipt_proof });
    assert(result.isError === false && result.content[1].type === 'image', JSON.stringify(result));
    assert.equal(result.content[1].mimeType, 'image/png');
    assert.equal(result.content[1].data, png.toString('base64'));
    let path;
    [image, path] = await snapshot('cat_image', Buffer.from('unsupported bytes'));
    assert.equal(await call(other, 'job', { id: image.id }, true), 'Unknown request');
    await check_error(other, image, 'cat_image', 'wrong_file_type', 'Unsupported image. Use PNG, JPEG, GIF, BMP or WebP.');
    const expired = Date.now() / 1000 - 301;
    await utimes(path, expired, expired);
    await check_error(other, image, 'cat_image', 'expired', 'File snapshot expired.');
    const [download, downloadPath] = await snapshot('download', Buffer.from('planned download'));
    result = await job_result(owner, { id: download.id, receipt_proof: download.receipt_proof });
    assert(result.isError === false && result.content[1].type === 'resource_link', JSON.stringify(result));
    const resource = { uri: result.content[1].uri };
    result = (await rpc('resources/read', resource, owner))[0];
    assert.equal(result.result.contents[0].uri, resource.uri);
    await unlink(downloadPath);
    await check_error(owner, download, 'download', 'expired', 'File snapshot expired.');
    result = (await rpc('resources/read', resource, owner))[0];
    assert.equal(result.error.code, -32602);
  }
  if (store !== undefined) {
    await snapshot_receipts(store);
    return;
  }
  (await post(device, "/phone/session", {}, "a", undefined, 401));
  (await post(mcp, "/mcp", {}, "b", undefined, 401));
  var [one, two] = [(await connect()), (await connect())];
  function catalog_by_name(entries) {
    var named = Object.fromEntries(Array.from(entries).map((item) => [item["name"], item]));
    assert(truth(eq(size(named), size(entries))), "catalog contains duplicate tool names");
    return named;
  }
  var tools = catalog_by_name((await rpc("tools/list", {}, one))[0]["result"]["tools"]);
  assert(truth(eq(setOf(tools), new Set(["mode", "cd", "context", "exec", "interact", "read", "write", "patch", "mcp_get", "mcp", "js", "job", "skills", "memory", "messaging"]))), "Transport assertion 201");
  const jsProperties = tools.js.inputSchema.properties;
  assert.deepEqual(setOf(jsProperties), new Set(['code', 'async']));
  assert.deepEqual(tools.js.inputSchema.required, ['code']);
  assert.equal(tools.js.inputSchema.additionalProperties, false);
  assert.equal(jsProperties.code.type, 'string');
  assert.equal(jsProperties.code.maxLength, 65536);
  assert.equal(jsProperties.async.type, 'boolean');
  assert.equal(jsProperties.async.default, false);
  assert.match(tools.js.description, /QuickJS/);
  for (const detail of ['state.save', 'state.load', 'state.remove', 'state.history.get(id)', 'includeSubagents',
    'this conversation', 'authenticated conversations', '30 s', '64 KiB', 'interact', 'stdin.read()', 'reap']) {
    assert(tools.js.description.includes(detail), `Missing ${detail} in the js tool description`);
  }
  for (const detail of [
    'tools.mode()', 'tools.mcp_get', 'tools.apps.providers()', 'tools.apps.discover()', 'tools.apps.tools',
    'tools.wait(receipt)', '64 KiB', '30 s', 'console.log', 'stdin.read()', 'null at EOF',
    'state.save(k,v,ttlSeconds=900)', 'state.load(k)', 'undefined', 'state.remove(k)',
    'state.history(limit?,before?)', '{entries,next_cursor}', '24 h', 'memory',
    'state.history({includeSubagents:true', 'state.history.get(id', 'state.history.invite(label)',
    'state.history.join(token)', 'state.history.leave()',
  ]) assert(jsProperties.code.description.includes(detail), `Missing js code guidance: ${detail}`);
  const [discoveryExample] = jsProperties.code.examples;
  assert.equal(typeof discoveryExample, 'string');
  assert.ok(discoveryExample.length && tools.js.description.includes(discoveryExample),
    'The top-level discovery example must match the executable catalog example');
  const stdinExample = jsProperties.code.examples.find(code => code.includes('stdin.read('));
  const historyExample = jsProperties.code.examples.find(code => code.includes('state.history.get('));
  assert.ok(stdinExample, 'Missing interactive stdin example');
  assert.ok(historyExample, 'Missing retained call lookup example');
  assert(tools.interact.inputSchema.properties.op.enum.includes('reap'));
  assert.equal(await call(one, 'function', { code: 'return 1' }, true), 'Unknown tool');
  assert(truth(eq(tools["mcp"]["_meta"]["openai/fileParams"], ["file"])), "Transport assertion 205");
  assert(truth(tools["mcp_get"]["annotations"]["readOnlyHint"] === true), "Transport assertion 206");
  assert(truth(!truth(get(get(tools["mcp"], "annotations", {}), "readOnlyHint"))), "Transport assertion 207");
  assert(truth(eq(Array.from((await call(one, "mcp_get"))["sources"]).map((item) => item["name"]), ["files", "ui", "requests", "apps", "sites"])), "Transport assertion 208");
  var request_tools = catalog_by_name((await call(one, "mcp_get", {"name": "requests", "show_tools": true}))["tools"]);
  assert(truth(eq(setOf(request_tools), new Set(["show", "status", "cancel"]))), "Transport assertion 210");
  var continuations = new Set(["request_key", "receipt_continuation", "cancel_continuation"]);
  var request_show = request_tools["show"]["inputSchema"];
  assert(truth(eq(setOf(request_show["required"]), new Set(["title", "message", "kind"]))), "Transport assertion 213");
  assert(truth(eq(setOf(request_show["properties"]), union(continuations, new Set(["title", "message", "kind", "options", "delivery", "timeout_seconds"])))), "Transport assertion 214");
  assert(truth(eq(request_show["properties"]["kind"]["enum"], ["message", "approval", "question"])), "Transport assertion 215");
  assert.equal(request_show.properties.options.maxItems, 8);
  assert(!Object.hasOwn(request_show.properties.options, "minItems"), "Text-only questions need no choices");
  assert.deepEqual(request_show.properties.options.items.required, ["id", "label"]);
  assert.equal(request_show.properties.options.items.additionalProperties, false);
  assert(truth(eq(request_show["properties"]["delivery"]["enum"], ["notification", "overlay"])), "Transport assertion 216");
  for (var name of ["status", "cancel"]) {
    var schema = request_tools[name]["inputSchema"];
    assert(truth(eq(schema["required"], ["request_id"])), "Transport assertion 219");
    assert(truth(eq(setOf(schema["properties"]), union(continuations, new Set(["request_id"])))), "Transport assertion 220");
    assert(truth(eq(schema["properties"]["request_id"]["pattern"], "^[0-9a-f]{32}$")), "Transport assertion 221");
  }
  assert(truth(eq((await call(one, "mcp_get", {"name": "requests/approve"}, true)), "Unknown MCP tool")), "Transport assertion 222");
  var file_tools = (await call(one, "mcp_get", {"name": "files", "show_tools": true}))["tools"];
  assert(truth(eq(Array.from(file_tools).map((item) => item["name"]), ["upload", "download", "image"])), "Transport assertion 224");
  for (var item of file_tools) {
    var schema = item["inputSchema"];
    assert(truth(!contains(schema["properties"], "file")), "Transport assertion 227");
    assert(truth(!contains(schema["properties"], "detail")), "Transport assertion 228");
    assert(truth(eq(schema["oneOf"], [{"required": ["ctx"]}, {"required": ["mode"]}])), "Transport assertion 229");
  }
  var ui_tools = catalog_by_name((await call(one, "mcp_get", {"name": "ui", "show_tools": true}))["tools"]);
  assert(truth(eq(setOf(ui_tools), new Set(["show_controls", "open_termux", "browsers", "browser_open", "browser_back", "browser_forward", "browser_reload", "browser_scroll", "browser_links", "browser_follow", "browser_snapshot", "browser_click", "browser_fill", "browser_enter", "cdp_status", "cdp_open", "cdp_back", "cdp_forward", "cdp_reload", "cdp_tabs", "cdp_select", "cdp_snapshot", "cdp_click", "cdp_fill", "cdp_enter", "cdp_scroll", "windows", "snapshot", "click", "scroll_forward", "scroll_backward", "set_text", "press_enter", "back", "home", "recents"]))), "Transport assertion 231");
  var snapshot_tools = new Set(["browser_links", "browser_snapshot", "cdp_snapshot", "windows", "snapshot"]);
  var reference_tools = new Set(["browser_follow", "browser_click", "browser_fill", "browser_enter", "cdp_click", "cdp_fill", "cdp_enter", "click", "scroll_forward", "scroll_backward", "set_text", "press_enter", "back", "home", "recents"]);
  for (var [name, item] of Object.entries(ui_tools)) {
    var schema = item["inputSchema"];
    var properties = schema["properties"];
    var [required, optional] = [setOf(), setOf()];
    if (name.startsWith("browser_") || name.startsWith("cdp_")) {
      optional.add("browser");
      assert.equal(properties.browser.type, "string");
      assert.equal(properties.browser.maxLength, 255);
    }
    if (truth(contains(new Set(["browser_open", "cdp_open"]), name))) {
      required.add("url");
      assert(truth(eq(properties["url"]["maxLength"], 2048)), "Transport assertion 250");
    } else {
      if (truth(contains(new Set(["browser_scroll", "cdp_scroll"]), name))) {
        required.add("direction");
        assert(truth(eq(properties["direction"]["enum"], ["up", "down"])), "Transport assertion 253");
      } else {
        if (truth(eq(name, "cdp_select"))) {
          required.add("target_id");
          assert(truth(eq(properties["target_id"]["pattern"], "^[A-Za-z0-9_-]{1,128}$")), "Transport assertion 256");
        } else {
          if (truth(contains(snapshot_tools, name))) {
            optional.add("ref_continuation");
            assert(truth(eq(properties["ref_continuation"]["type"], "boolean")), "Transport assertion 259");
            if (truth(eq(name, "snapshot"))) {
              addAll(optional, ["window_ref", "snapshot_id", "ref_proof"]);
              assert(truth(eq(properties["window_ref"]["format"], "uuid")), "Transport assertion 262");
            }
          } else {
            if (truth(contains(reference_tools, name))) {
              required.add("ref");
              addAll(optional, ["snapshot_id", "ref_proof"]);
              if (truth(contains(new Set(["browser_fill", "cdp_fill", "set_text"]), name))) {
                required.add("text");
                assert(truth(eq(properties["text"]["maxLength"], 4096)), "Transport assertion 268");
              }
            }
          }
        }
      }
    }
    assert(truth(eq(setOf(schema["required"]), required)), "Transport assertion 269");
    assert(truth(eq(setOf(properties), union(union(name === "browsers" ? setOf() : continuations, required), optional))), "Transport assertion 270");
    var dependencies = get(schema, "dependentRequired");
    if (truth(eq(name, "snapshot"))) {
      assert(truth(eq(dependencies, {"snapshot_id": ["ref_proof", "window_ref"], "ref_proof": ["snapshot_id", "window_ref"]})), "Transport assertion 273");
    } else {
      if (truth(contains(reference_tools, name))) {
        assert(truth(eq(dependencies, {"snapshot_id": ["ref_proof"], "ref_proof": ["snapshot_id"]})), "Transport assertion 275");
      } else {
        assert(truth(dependencies === null), "Transport assertion 277");
      }
    }
  }
  for (var name of ["browser_fill", "cdp_fill", "cdp_select", "cdp_snapshot", "windows", "snapshot"]) {
    var detail = (await call(one, "mcp_get", {"name": ("ui/" + String(name))}))["tool"]["inputSchema"];
    assert(truth(eq(detail, ui_tools[name]["inputSchema"])), "Transport assertion 280");
  }
  assert(truth(eq((await call(one, "mcp_get", {"name": "files/cat_image"}, true)), "Unknown MCP tool")), "Transport assertion 281");
  assert(truth(eq(setOf(catalog_by_name((await call(one, "mcp_get", {"name": "apps"}))["tools"])), new Set(["discover", "request_enable", "request_disable", "providers", "tools", "call", "batch", "save_file"]))), "Transport assertion 282");
  {
    const { inputSchema } = (await call(one, 'mcp_get', { name: 'apps/batch' })).tool;
    assert.deepEqual(inputSchema.required, ['provider', 'route_ref', 'calls']);
    const { calls } = inputSchema.properties;
    assert.equal(calls.minItems, 1);
    assert.equal(calls.maxItems, 32);
    assert.equal(calls.items.additionalProperties, false);
    assert.deepEqual(calls.items.required, ['tool']);
    assert.deepEqual(Object.keys(calls.items.properties).sort(), ['arguments', 'bindings', 'tool']);
    const binding = calls.items.properties.bindings.additionalProperties;
    assert.deepEqual(binding.required, ['from', 'path']);
    assert.equal(binding.additionalProperties, false);
    assert.equal(binding.properties.path.maxItems, 16);
  }
  {
    const { inputSchema } = (await call(one, 'mcp_get', { name: 'apps/save_file' })).tool;
    assert.deepEqual(inputSchema.required, ['provider', 'route_ref', 'uri']);
    assert.equal(inputSchema.additionalProperties, false);
    assert.equal(inputSchema.properties.name.default, 'file');
    assert.equal(inputSchema.properties.name.maxLength, 255);
    const uri = new RegExp(inputSchema.properties.uri.pattern);
    assert(uri.test('content://notes.exports/export%20file?key=%26'));
    assert(!uri.test('content://user@notes.exports/file'));
    assert(!uri.test('content://notes.exports/file%'));
  }
  for (var name of ["ui", "upload", "download", "cat_image", "image"]) {
    assert(truth(eq((await raw_call(one, {"name": name, "arguments": {}}, true)), "Unknown tool")), "Transport assertion 286");
  }
  assert(truth(eq((await raw_call(one, module_call("ui", "show_controls", {"action": "home"}), true)), "Invalid MCP tool arguments")), "Transport assertion 287");
  assert(truth(eq((await raw_call(one, module_call("ui", "browser_open"), true)), "Missing required MCP tool argument")), "Transport assertion 288");
  assert(truth(eq((await raw_call(one, module_call("files", "image", {"path": "/tmp/image", "detail": "low"}), true)), "Invalid MCP tool arguments")), "Transport assertion 289");
  assert(truth(eq((await raw_call(one, module_call("files", "image", {"path": "/tmp/image"}, {"file": {}}), true)), "Only files/upload accepts a native file attachment")), "Transport assertion 292");
  assert(truth(eq((await raw_call(one, module_call("files", "upload", {"path": "/tmp/file"}), true)), "A native file attachment is required")), "Transport assertion 295");
  assert(truth(eq((await raw_call(one, module_call("files", "upload", {"path": "/tmp/file", "file": {}}), true)), "Invalid MCP tool arguments")), "Transport assertion 298");
  assert(truth(eq(setOf(tools["skills"]["inputSchema"]["properties"]), new Set(["name", "resource", "offset", "limit"]))), "Transport assertion 301");
  assert(truth(eq(setOf(tools["memory"]["inputSchema"]["properties"]), new Set(["key", "value"]))), "Transport assertion 302");
  assert(truth(eq(tools["messaging"]["inputSchema"]["properties"]["action"]["enum"], ["create", "list", "subscribe", "unsubscribe", "send", "read", "inbox", "ack", "configure", "gc", "claim", "release", "renew"])), "Transport assertion 303");
  // The CLI exposes the immutable skill and handles request metadata without an Android app store.
  var skills_result = (await rpc("tools/call", {"name": "skills", "arguments": {}}, one))[0]["result"];
  assert(truth(skills_result["isError"] === false), "Transport assertion 310");
  assert(truth(eq(skills_result["structuredContent"]["content"], skills_result["content"][0]["text"])), "Transport assertion 311");
  assert(truth(eq(Array.from(skills_result["structuredContent"]["skills"]).map((entry) => entry["name"]), ["create-skills"])), "Transport assertion 312");
  var guide = (await rpc("tools/call", {"name": "skills", "arguments": {"name": "create-skills"}}, one))[0]["result"];
  assert(truth((guide["isError"] === false && contains(guide["content"][0]["text"], "create-skills"))), "Transport assertion 314");
  assert(truth(!contains(guide, "structuredContent")), "Transport assertion 315");
  assert(truth(eq((await call(one, "memory", undefined, true)), "App memory requires a connected phone.")), "Transport assertion 316");
  assert(truth(eq((await call(one, "messaging", {"sender": "reported"}, true)), "Messaging requires a stable conversation identity from request metadata.")), "Transport assertion 317");
  var messaging_result = (await rpc("tools/call", {"name": "messaging", "arguments": {}, "_meta": {"openai/session": "synthetic-conversation"}}, one))[0]["result"];
  assert(truth(messaging_result["isError"] === true), "Transport assertion 324");
  assert(truth(eq(messaging_result["content"][0]["text"], "Messaging requires a connected phone.")), "Transport assertion 325");
  assert(truth(!contains(JSON.stringify(messaging_result), "synthetic-conversation")), "Transport assertion 326");
  assert(truth(eq(tools["mode"]["inputSchema"], {"type": "object", "properties": {}, "required": [], "additionalProperties": false})), "Transport assertion 327");
  assert(truth(tools["mode"]["annotations"]["readOnlyHint"] === true), "Transport assertion 330");
  assert(truth(tools["mode"]["annotations"]["idempotentHint"] === true), "Transport assertion 331");
  assert(truth(eq(setOf(tools["cd"]["inputSchema"]["required"]), new Set(["path"]))), "Transport assertion 332");
  var exec_schema = tools["exec"]["inputSchema"];
  assert(truth(eq(setOf(exec_schema["required"]), new Set(["executable", "argv"]))), "Transport assertion 334");
  assert(truth(eq(exec_schema["properties"]["agent"]["minLength"], 1)), "Transport assertion 335");
  assert(truth(eq(exec_schema["properties"]["agent"]["maxLength"], 64)), "Transport assertion 336");
  assert(truth(Array.from(Object.entries(tools)).filter(([name, tool]) => !eq(name, "exec")).map(([name, tool]) => !contains(tool["inputSchema"]["properties"], "agent")).every(truth)), "Transport assertion 337");
  for (var [name, required, optional] of [["read", new Set(["path"]), new Set(["offset", "limit"])], ["write", new Set(["path", "text", "expected_sha256"]), setOf()], ["patch", new Set(["path", "old_text", "new_text", "expected_sha256"]), setOf()]]) {
    var schema = tools[name]["inputSchema"];
    assert(truth(eq(setOf(schema["required"]), required)), "Transport assertion 345");
    assert(truth(eq(setOf(schema["properties"]), union(union(required, optional), new Set(["mode", "ctx", "request_key", "receipt_continuation", "cancel_continuation"])))), "Transport assertion 346");
    assert(truth(schema["additionalProperties"] === false), "Transport assertion 349");
  }
  assert(truth(tools["read"]["annotations"]["readOnlyHint"] === true), "Transport assertion 350");
  for (var name of ["write", "patch"]) {
    assert(truth(!truth(get(get(tools[name], "annotations", {}), "readOnlyHint"))), "Transport assertion 352");
  }
  var mcp_schema = tools["mcp"]["inputSchema"];
  assert(truth(eq(mcp_schema["required"], ["source", "tool"])), "Transport assertion 354");
  assert(truth(mcp_schema["additionalProperties"] === false), "Transport assertion 355");
  assert(truth(eq(setOf(mcp_schema["properties"]), new Set(["source", "tool", "arguments", "file"]))), "Transport assertion 356");
  assert(truth(eq(setOf(tools["job"]["inputSchema"]["properties"]), new Set(["id", "op", "receipt_proof", "cancel_proof"]))), "Transport assertion 357");
  for (var name of ["cd", "context", "exec", "interact", "read", "write", "patch"]) {
    assert(truth(eq(tools[name]["inputSchema"]["properties"]["request_key"]["type"], "string")), "Transport assertion 359");
    for (var option of ["receipt_continuation", "cancel_continuation"]) {
      assert(truth(eq(tools[name]["inputSchema"]["properties"][option]["type"], "boolean")), "Transport assertion 361");
    }
  }
  for (var old_name of ["status", "select", "invoke", "android_cua", "cancel", "request_status", "fs", "list", "ls"]) {
    assert(truth(eq((await call(one, old_name, undefined, true)), "Unknown tool")), "Transport assertion 363");
  }
  assert(truth(eq((await call(one, "mode")), {"connected": false, "allowed_modes": [], "user_requests_supported": false})), "Transport assertion 364");
  (await call(one, "ui", {"action": "open_termux"}, true));
  (await call(one, "mcp", {"op": "providers"}, true));
  // Send the caller's exact arguments, including for JS runs handled by interact.
  async function scopedTool(client, actor, name, args, expectError = false) {
    const params = { name, arguments: args };
    if (actor !== null) params._meta = { 'openai/session': actor };
    const [{ result }] = await rpc('tools/call', params, client);
    assert.equal(result.isError, expectError, JSON.stringify(result));
    return result;
  }
  async function storageJs(client, actor, code, expectError = false) {
    const result = await scopedTool(client, actor, 'js', { code }, expectError);
    const payload = result.structuredContent;
    assert.equal(payload.calls, 0, 'Local storage helpers must not dispatch public tools');
    assert.equal(Object.hasOwn(payload, 'advisory'), false, 'Ordinary calls omit the TTL advisory');
    if (expectError) assert.ok(typeof payload.error === 'string' && payload.error.length > 0);
    else return payload.result;
  }
  const storageOwner = 'snapshot-owner';
  assert.equal(await storageJs(one, null, 'return 42'), 42);
  await storageJs(one, storageOwner, "state.save('persist', 1)", true);
  for (const [args, diagnostic] of [
    [{}, /requires a string code/], [{ code: 7 }, /requires a string code/],
    [{ code: 'return 1', input: null }, /js accepts code and optional async\. Put values inside code or use state\.load\(key\)\./],
    [{ code: 'return 1', async: 'true' }, /async must be true or false/],
    [{ code: 'return 1', async: null }, /async must be true or false/],
  ]) {
    const { structuredContent: failure } = await scopedTool(one, null, 'js', args, true);
    assert.equal(failure.calls, 0);
    assert.match(failure.error, diagnostic);
  }
  {
    const { structuredContent: answer } = await scopedTool(one, null, 'js', {
      code: "console.log('first'); console.log('second')", async: false,
    });
    assert.equal(answer.result, null);
    assert.equal(answer.calls, 0);
    assert.match(answer.output, /^first\nsecond\n?$/);
  }

  var termux_pairing = (await phone("session", {"targets": ["termux"]}));
  {
    const actor = 'js-diagnostics';
    const code = [
      'await tools.mode()',
      "state.save('attempt', 17); console.log('saved')",
      "throw new Error('fixture failure')",
    ].join('\n');
    const { structuredContent: failure } = await scopedTool(one, actor, 'js', { code }, true);
    assert.match(failure.error, /fixture failure/);
    assert.match(failure.error, /(?:line\s+|:)3\b/i);
    assert.match(failure.output, /^saved\n?$/);
    assert.equal(failure.calls, 1);
    const executed = Object.fromEntries(failure.executed.map(({ tool, ...counts }) => [tool, counts]));
    assert.equal(failure.executed.length, 2);
    assert.deepEqual(executed.mode, { started: 1, completed: 1, failed: 0 });
    assert.deepEqual(executed['state.save'], { started: 1, completed: 1, failed: 0 });
    assert.equal(await storageJs(two, actor, "return state.load('attempt')"), 17);
    assert.equal(await storageJs(two, actor, "return state.remove('attempt')"), true);
  }
  {
    const actor = 'interactive-owner';
    const code = [
      "console.log('ready')",
      'const chunks = []',
      'for (let s; (s = await stdin.read()) !== null;) { chunks.push(s); console.log(s); }',
      'return chunks',
    ].join('\n');
    const start = await scopedTool(one, actor, 'js', { code, async: true });
    const { run, status } = start.structuredContent;
    assert.equal(typeof run, 'string');
    assert.ok(run.length > 0);
    assert.equal(status, 'running');
    async function runOp(args, expectError = false, caller = actor) {
      const reply = await scopedTool(two, caller, 'interact', { run, ...args }, expectError);
      if (!expectError) return reply.structuredContent;
    }
    let text = '';
    let cursor;
    async function readUntil(ready) {
      const deadline = Date.now() + 8_000;
      do {
        const frame = await runOp(cursor === undefined ? { op: 'read' } : { op: 'read', cursor });
        assert.equal(typeof frame.text, 'string');
        assert.equal(typeof frame.status, 'string');
        assert.equal(typeof frame.output_closed, 'boolean');
        assert.equal(frame.next_cursor, (cursor ?? 0) + Buffer.byteLength(frame.text));
        cursor = frame.next_cursor;
        text += frame.text;
        if (ready(frame)) return frame;
        assert.equal(frame.output_closed, false, `JS output closed early: ${JSON.stringify(frame)}`);
        await delay(20);
      } while (Date.now() < deadline);
      assert.fail(`Timed out reading JS run at cursor ${cursor}: ${text}`);
    }
    const live = await readUntil(() => text.includes('ready'));
    assert.equal(live.output_closed, false);
    assert.equal(Object.hasOwn(live, 'answer'), false);
    for (const args of [
      { op: 'read' }, { op: 'write', seq: 0, text: 'foreign' }, { op: 'eof', seq: 0 },
      { op: 'stop' }, { op: 'reap' },
    ]) await runOp(args, true, 'interactive-other');
    await runOp({ op: 'read' }, true, null);
    await runOp({ op: 'reap' }, true);
    await runOp({ op: 'write', text: 'missing seq' }, true);
    await runOp({ op: 'write', seq: 0, text: 'first' });
    await readUntil(() => text.includes('first'));
    await runOp({ op: 'write', seq: 1, text: 'café' });
    await runOp({ op: 'eof' }, true);
    await runOp({ op: 'eof', seq: 2 });
    const terminal = await readUntil(frame => frame.output_closed);
    assert.match(text, /^ready\nfirst\ncafé\n?$/);
    assert.equal(terminal.status, 'completed');
    assert.equal(terminal.is_error, false);
    assert.deepEqual(terminal.answer.result, ['first', 'café']);
    assert.equal(terminal.answer.calls, 0);
    const drained = await runOp({ op: 'read', cursor });
    assert.equal(drained.text, '');
    assert.equal(drained.output_closed, true);
    assert.equal(drained.next_cursor, cursor);
    await runOp({ op: 'reap' }, true, 'interactive-other');
    assert.equal((await runOp({ op: 'reap' })).status, 'reaped');
    await runOp({ op: 'read' }, true);
  }
  {
    const actor = 'catalog-stdin-example';
    const { structuredContent: { run, status } } = await scopedTool(one, actor, 'js', { code: stdinExample, async: true });
    assert.equal(status, 'running');
    const follow = async args => (await scopedTool(two, actor, 'interact', { run, ...args })).structuredContent;
    await follow({ op: 'write', seq: 0, text: 'catalog café' });
    await follow({ op: 'eof', seq: 1 });
    let output = '';
    let cursor = 0;
    const deadline = Date.now() + 8_000;
    for (;;) {
      const page = await follow({ op: 'read', cursor });
      assert.equal(page.next_cursor, cursor + Buffer.byteLength(page.text));
      cursor = page.next_cursor;
      output += page.text;
      if (page.output_closed && !page.text) {
        assert.equal(page.status, 'completed');
        assert.equal(page.is_error, false);
        assert.deepEqual(page.answer, { result: null, calls: 0 });
        break;
      }
      assert.ok(Date.now() < deadline, 'Timed out draining the published stdin example');
      if (!page.text) await delay(20);
    }
    assert.equal(output, 'catalog café\n');
    assert.equal((await follow({ op: 'reap' })).status, 'reaped');
  }
  {
    const ownerJs = code => storageJs(one, storageOwner, code);
    const otherJs = code => storageJs(two, 'snapshot-other', code);
    const data = { labels: ['Notes', 'Mail'], page: 2 };
    assert.equal(await ownerJs('return Object.isFrozen(state)'), true);
    assert.equal(await ownerJs(`return state.save('persist', ${JSON.stringify(data)}) === undefined`), true);
    await post(mcp, '/mcp', { jsonrpc: '2.0', id: ++request_id, method: 'tools/call',
      params: { name: 'js', arguments: { code: "remove('persist')" }, _meta: { 'openai/session': storageOwner } },
    }, 'b', one, 401);
    assert.deepEqual(await ownerJs("return load('persist')"), data); // Legacy alias reads the same state.
    assert.equal(await otherJs("return state.load('persist') === undefined"), true);
    assert.equal(await otherJs("return state.remove('persist')"), false);
    await otherJs("save('persist', 'other')");
    assert.deepEqual(await ownerJs("return state.load('persist')"), data);
    assert.equal(await otherJs("return state.remove('persist')"), true);

    await ownerJs("save('nullable', null)");
    assert.equal(await ownerJs("return load('nullable') === null"), true);
    assert.equal(await ownerJs("return remove('nullable')"), true);
    assert.equal(await ownerJs("return load('nullable') === undefined"), true);
    assert.equal(await ownerJs("return remove('nullable')"), false);

    await storageJs(one, null, "return load('persist')", true);
    for (const name of ['$save', '$load', '$remove', '$history']) {
      await storageJs(one, storageOwner, `await tools.call('${name}', {key:'persist'})`, true);
    }
    assert.equal(await ownerJs("return save('long', 0, 86400) === undefined"), true);
    const [{ result: capped }] = await rpc('tools/call', { name: 'js', _meta: { 'openai/session': storageOwner },
      arguments: { code: "state.save('long', 24, 86401); return 'other result'" },
    }, one);
    assert.equal(capped.isError, false);
    assert.equal(capped.structuredContent.result, 'other result');
    assert.equal(capped.structuredContent.calls, 0);
    const advisory = capped.structuredContent.advisory;
    assert.match(advisory, /24 hours|86400 seconds/i);
    assert.match(advisory, /memory/i);
    assert(capped.content.some(block => block.type === 'text' && block.text === advisory));
    assert.equal(await ownerJs("return load('long')"), 24);
    assert.equal(await ownerJs("return remove('long')"), true);
    assert.equal(await ownerJs("save('short', 7, 1); return load('short')"), 7);
    await delay(1100);
    assert.equal(await ownerJs("return load('short') === undefined"), true);
    assert.deepEqual(await ownerJs("return load('persist')"), data);
    assert.equal(await ownerJs("return remove('persist')"), true);
  }
  {
    const actor = 'history-owner';
    const historyJs = code => storageJs(one, actor, code);
    for (const [name, args] of [['mode', {}], ['mcp_get', { name: 'apps' }]]) {
      await raw_call(one, { name, arguments: args, _meta: { 'openai/session': actor } });
    }
    const latest = await historyJs("return state.history(1)");
    assert.equal(latest.entries.length, 1);
    assert.equal(latest.entries[0].name, 'mcp_get');
    assert.equal(latest.entries[0].success, true);
    assert.deepEqual(latest.entries[0].arguments, { name: 'apps' });
    assert(latest.entries[0].result.tools.some(tool => tool.name === 'providers'));
    assert.equal(typeof latest.next_cursor, 'string');
    const older = await historyJs(`return history(1, ${JSON.stringify(latest.next_cursor)})`);
    assert.equal(older.entries.length, 1);
    assert.equal(older.entries[0].name, 'mode');
    assert.equal(older.entries[0].result.connected, true);
    assert.notEqual(older.entries[0].id, latest.entries[0].id);
    assert.equal(older.next_cursor, null);
    assert.deepEqual(await storageJs(two, 'history-other', 'return history()'), { entries: [], next_cursor: null });
    await storageJs(two, 'history-other', `return history(1, ${JSON.stringify(latest.next_cursor)})`, true);
    const code = "return ['Notes', 'Mail'].map(label => label.toLowerCase())";
    await historyJs(code);
    const [plain] = (await historyJs("return history(1)")).entries;
    assert.deepEqual(plain.arguments, { code });
    assert.deepEqual(plain.result, { result: ['notes', 'mail'], calls: 0 });
    const [privateRead] = (await historyJs("return history(1)")).entries;
    assert.equal(privateRead.name, 'js');
    assert.equal(Object.hasOwn(privateRead, 'arguments'), false);
    assert.equal(Object.hasOwn(privateRead, 'result'), false);
    const args = { name: 'files' };
    const direct = await raw_call(one, { name: 'mcp_get', arguments: args, _meta: { 'openai/session': actor } });
    assert.deepEqual(await historyJs(historyExample), [args, direct]);
  }
  const parent = 'history-parent', alpha = 'history-a', beta = 'history-b', outsider = 'history-outsider';
  // Invitations and cursors stay in this fixture. An unexpected MCP reply may echo either.
  async function historyCall(actor, code, expectError = false) {
    try {
      return await storageJs(actor === parent ? one : two, actor, code, expectError);
    } catch {
      assert.fail('Unexpected response to private history call');
    }
  }
  const invite = label => historyCall(parent, `return state.history.invite(${JSON.stringify(label)})`);
  const joinHistory = (actor, token, error = false) =>
    historyCall(actor, `state.history.join(${JSON.stringify(token)})`, error);
  const mixed = (actor, options = {}) => historyCall(actor,
    `return state.history(${JSON.stringify({ includeSubagents: true, limit: 50, ...options })})`);
  const lookup = (actor, id, include = false) => historyCall(actor,
    `return state.history.get(${JSON.stringify(id)}${include ? ', {includeSubagents:true}' : ''})`);
  const catalogCall = (actor, name) =>
    scopedTool(actor === parent ? one : two, actor, 'mcp_get', { name });
  const catalogRows = page => page.entries.filter(entry => entry.name === 'mcp_get');
  let unusedInvite, priorPairingRowId;
  {
    await catalogCall(parent, 'apps');
    await catalogCall(alpha, 'files');
    const alphaInvite = await invite('alpha');
    assert(typeof alphaInvite === 'string' && alphaInvite.length > 0, 'Expected a private invitation');
    await catalogCall(alpha, 'ui'); // Issuing an invite alone grants no access.
    assert(catalogRows(await mixed(parent)).every(row => row.source === 'self'));
    await joinHistory(alpha, alphaInvite);
    await joinHistory(outsider, alphaInvite, true);
    const betaInvite = await invite('beta');
    await joinHistory(beta, betaInvite);
    const grandchild = 'history-grandchild';
    const nestedInvite = await historyCall(alpha, "return state.history.invite('nested')");
    await joinHistory(grandchild, nestedInvite);

    await historyCall(parent, "state.save('shared-name', 'private-parent-value')");
    assert.equal(await historyCall(alpha, "return state.load('shared-name') === undefined"), true);
    await historyCall(alpha, "state.save('shared-name', 'private-child-value'); return state.load('shared-name')");
    assert.equal(await historyCall(parent, "return state.load('shared-name') === 'private-parent-value'"), true);
    await catalogCall(outsider, 'files/upload');
    await catalogCall(grandchild, 'requests/show');
    await catalogCall(alpha, 'apps/providers');
    await catalogCall(beta, 'apps/discover');
    await catalogCall(parent, 'requests');
    await catalogCall(alpha, 'apps/tools');

    const head = await mixed(parent, { limit: 1 });
    assert(typeof head.next_cursor === 'string');
    const after = await mixed(parent, { before: head.next_cursor, limit: 1 });
    assert(after.entries.length === 1 && after.entries[0].arguments?.name === 'requests',
      'A mixed cursor must resume at the preceding call');
    const page = await mixed(parent);
    const rows = catalogRows(page);
    const ordered = rows.map(row => [row.arguments?.name, row.source, row.subagent ?? null]);
    assert(eq(ordered, [
      ['apps/tools', 'subagent', 'alpha'], ['requests', 'self', null],
      ['apps/discover', 'subagent', 'beta'], ['apps/providers', 'subagent', 'alpha'], ['apps', 'self', null],
    ]), 'Mixed history must contain only self and directly accepted calls in reverse order');
    priorPairingRowId = rows.find(row => row.subagent === 'beta').id;
    const snapshot = JSON.stringify(page);
    for (const privateValue of [alphaInvite, betaInvite, nestedInvite, 'private-child-value', 'private-parent-value']) {
      assert(!snapshot.includes(privateValue), 'Mixed history exposed private data');
    }
    const own = catalogRows(await historyCall(parent, 'return state.history(50)'));
    assert(eq(own.map(row => row.arguments?.name), ['requests', 'apps']), 'Default history is self only');
    const child = catalogRows(await mixed(alpha));
    assert(eq(child.map(row => row.arguments?.name), ['apps/tools', 'apps/providers', 'requests/show', 'ui', 'files']),
      'A child must not inherit access to its parent or sibling history');
    assert((await lookup(parent, child[2].id, true)) === null, 'Grandchild history is visible only to its direct parent');
    const childId = rows[0].id;
    const fetched = await lookup(parent, childId, true);
    assert(eq(fetched?.arguments, { name: 'apps/tools' }) && eq(fetched?.result, rows[0].result)
      && fetched?.result?.tool?.name === 'tools', 'Joined lookup must return the retained tool arguments and result');
    const self = await lookup(parent, own[0].id);
    assert(eq(self?.arguments, { name: 'requests' }) && Array.isArray(self?.result?.tools),
      'Self lookup must return the retained tool arguments and result');
    assert((await lookup(parent, childId)) === null, 'A child row requires explicit mixed lookup');
    assert((await lookup(outsider, childId, true)) === null, 'An unrelated caller must not resolve the child ID');
    assert.equal(await historyCall(alpha, 'return state.history.leave()'), true);
    assert((await lookup(parent, childId, true)) === null, 'Leave must revoke an already-issued row ID immediately');
    await historyCall(parent,
      `return state.history({includeSubagents:true, before:${JSON.stringify(head.next_cursor)}})`, true);
    await catalogCall(alpha, 'apps/providers');
    const remaining = catalogRows(await mixed(parent));
    assert(eq(remaining.map(row => row.arguments?.name), ['requests', 'apps/discover', 'apps']),
      'Leave must exclude both earlier and later child calls while preserving the other child');
    await joinHistory(alpha, await invite('alpha'));
    assert((await lookup(parent, childId, true)) === null, 'Rejoining must not restore a prior grant');
    unusedInvite = await invite('pending');
  }
  assert(truth(termux_pairing["command_admission"] === true), "Transport assertion 368");
  assert(truth((termux_pairing["cdp_backend_supported"] === true && termux_pairing["user_requests_supported"] === true)), "Transport assertion 369");
  var termux_only = termux_pairing["session"];
  assert(truth(!contains((await call(one, "mode")), "command_admission")), "Transport assertion 371");
  (await post(device, "/phone/poll", {"session": termux_only, "command_admission": "screen_locked"}, "a", undefined, 401));
  (await phone("poll", {"session": termux_only, "command_admission": "unknown", "expected": 400}));
  assert(truth(!contains((await call(one, "mode")), "command_admission")), "Transport assertion 374");
  assert(truth((await phone("poll", {"session": termux_only, "command_admission": "ready_background"}))["request"] === null), "Transport assertion 375");
  assert(truth(eq((await call(one, "mode"))["command_admission"], "ready_background")), "Transport assertion 376");
  assert(truth((await call(one, "mode"))["connected"] === true), "Transport assertion 377");
  for (var name of ["download", "cat_image"]) {
    (await call(one, name, {"mode": "android", "path": "/synthetic/file.bin"}, true));
  }
  var upload = {"mode": "termux", "path": "/synthetic/binary.bin", "file": {"file_id": "synthetic", "download_url": "https://oaiusercontent.com.invalid/signed"}};
  (await call(one, "upload", upload, true));
  upload["file"]["download_url"] = "https://files.oaiusercontent.com/synthetic";
  var receipt = (await call(one, "upload", upload))["id"];
  var queued = (await phone("poll", {"session": termux_only}))["request"];
  assert(truth((eq(queued["id"], receipt) && eq(queued["target"], "termux"))), "Transport assertion 386");
  assert(truth((eq(queued["file"]["kind"], "upload") && eq(queued["file"]["expected_sha256"], "missing"))), "Transport assertion 387");
  assert(truth(eq(queued["file"]["attachment"], upload["file"])), "Transport assertion 388");
  var cancelled = (await call(one, "job", {"id": receipt, "op": "cancel"}));
  assert(truth((eq(cancelled["outcome"], "cancelled") && !contains(cancelled, "file_result"))), "Transport assertion 390");
  assert(truth(eq((await call(one, "mcp", {"op": "providers"}, true)), "Target is not enabled for this phone session")), "Transport assertion 391");
  assert(truth((await phone("poll", {"session": termux_only}))["request"] === null), "Transport assertion 392");
  assert(truth(!contains((await call(one, "mode")), "command_admission")), "Transport assertion 393");
  // Installed browser and user request admission are each independent of Android execution.
  (await call(one, "ui", {"action": "cdp_snapshot"}, true));
  var show = module_call("requests", "show", {"title": "Fixture", "message": "Synthetic request", "kind": "message"});
  (await raw_call(one, show, true));
  var installed = {"package_name": "org.example.browser", "revision": "1".repeat(32)};
  assert(truth((await phone("poll", {"session": termux_only, "cdp_backend": installed, "user_requests_supported": true}))["request"] === null), "Transport assertion 399");
  assert(truth((await call(one, "mode"))["user_requests_supported"] === true), "Transport assertion 400");
  for (var action of ["browser_snapshot", "snapshot", "windows"]) {
    (await call(one, "ui", {"action": action}, true));
  }
  (await call(one, "exec", {"mode": "android", "executable": "/system/bin/true", "argv": [], "cwd": "/"}, true));
  var inspected = (await call(one, "ui", {"action": "cdp_snapshot", "ref_continuation": true}));
  assert(truth(eq((await phone("poll", {"session": termux_only, "cdp_backend": installed, "user_requests_supported": true}))["request"], {"id": inspected["id"], "target": "android", "action": "cdp_snapshot"})), "Transport assertion 406");
  (await phone("claim", {"session": termux_only, "id": inspected["id"]}));
  var external_ref = "01234567-89ab-4def-8123-456789abcdef";
  var external_controls = {"origin": "https://example.org", "visible_text": "Synthetic search", "truncated": false, "items": [{"ref": external_ref, "label": "Search", "actions": ["cdp_fill"]}]};
  (await phone("result", {"session": termux_only, "id": inspected["id"], "outcome": "completed", "cdp_controls": external_controls}));
  assert(truth(eq((await call(one, "job", {"id": inspected["id"]}))["cdp_controls"], external_controls)), "Transport assertion 416");
  var fill_args = {"action": "cdp_fill", "ref": external_ref, "text": "fixture"};
  (await call(one, "ui", {...fill_args, "action": "cdp_click"}, true));
  var submitted_fill = (await call(one, "ui", {...fill_args, "snapshot_id": inspected["id"], "ref_proof": inspected["ref_proof"]}));
  assert(truth(eq((await phone("poll", {"session": termux_only, "cdp_backend": installed, "user_requests_supported": true}))["request"], {...fill_args, "id": submitted_fill["id"], "target": "android"})), "Transport assertion 422");
  (await phone("claim", {"session": termux_only, "id": submitted_fill["id"]}));
  (await phone("result", {"session": termux_only, "id": submitted_fill["id"], "outcome": "completed"}));
  assert(truth(eq((await call(one, "job", {"id": submitted_fill["id"]}))["outcome"], "completed")), "Transport assertion 427");
  var request_id_from_tool = (await raw_call(one, show))["id"];
  var wire = (await phone("poll", {"session": termux_only, "cdp_backend": installed, "user_requests_supported": true}))["request"];
  assert(truth((eq(wire["id"], request_id_from_tool) && eq(wire["target"], "android") && eq(wire["action"], "user_request"))), "Transport assertion 431");
  (await phone("claim", {"session": termux_only, "id": request_id_from_tool}));
  var denied_notification = {"op": "show", "status": "error", "error": "notification_denied"};
  (await phone("result", {"session": termux_only, "id": request_id_from_tool, "outcome": "completed", "mcp_result": denied_notification}));
  assert(truth(eq((await call(one, "job", {"id": request_id_from_tool}))["mcp_result"], denied_notification)), "Transport assertion 435");
  // Questions permit a typed answer whether choices are present or the UI is text-only.
  for (const [index, options] of [[{id: "first", label: "First choice"}], []].entries()) {
    const question = {title: "Fixture question", message: "Choose or type", kind: "question", options};
    const submitted = await raw_call(one, module_call("requests", "show", question));
    const offered = (await phone("poll", {session: termux_only,
      cdp_backend: installed, user_requests_supported: true})).request;
    assert.equal(offered.id, submitted.id);
    assert.equal(offered.action, "user_request");
    assert.equal(offered.user_request.kind, "question");
    assert.deepEqual(offered.user_request.options, options);
    await phone("claim", {session: termux_only, id: submitted.id});
    const questionId = (index === 0 ? "a" : "b").repeat(32);
    const pending = {op: "show", status: "ok", value: {request_id: questionId, state: "pending", delivery: "overlay"}};
    await phone("result", {session: termux_only, id: submitted.id, outcome: "completed", mcp_result: pending});
    assert.deepEqual((await call(one, "job", {id: submitted.id})).mcp_result, pending);
    const status = await raw_call(one, module_call("requests", "status", {request_id: questionId}));
    assert.equal((await phone("poll", {session: termux_only,
      cdp_backend: installed, user_requests_supported: true})).request.id, status.id);
    await phone("claim", {session: termux_only, id: status.id});
    const answered = {op: "status", status: "ok", value: {
      request_id: questionId, state: "answered", delivery: "overlay", answer: {text: "Typed answer 多言語"}}};
    await phone("result", {session: termux_only, id: status.id, outcome: "completed", mcp_result: answered});
    assert.deepEqual((await call(one, "job", {id: status.id})).mcp_result, answered);
  }
  assert(truth((await phone("poll", {"session": termux_only, "cdp_backend": {"package_name": "", "revision": "2".repeat(32)}}))["request"] === null), "Transport assertion 436");
  assert(truth((await call(one, "mode"))["user_requests_supported"] === false), "Transport assertion 438");
  (await call(one, "ui", {"action": "cdp_snapshot"}, true));
  (await raw_call(one, show, true));
  (await phone("admit_app_control", {"session": termux_only, "expected": 409}));
  (await post(device, "/phone/admit_app_control", {"session": termux_only, "app_control_epoch": 1}, "a", undefined, 401));
  assert(truth(eq((await phone("admit_app_control", {"session": termux_only, "app_control_epoch": 1})), {"app_control": false, "app_control_epoch": 1})), "Transport assertion 444");
  (await call(one, "ui", {"action": "snapshot"}, true));
  assert(truth(eq((await phone("resume_app_control", {"session": termux_only, "app_control_epoch": 1})), {"app_control": true, "app_control_epoch": 2})), "Transport assertion 448");
  var before_explicit_revoke = (await call(one, "mode"));
  assert(truth(eq(before_explicit_revoke["allowed_modes"], ["termux"])), "Transport assertion 452");
  assert(truth(before_explicit_revoke["app_control"] === true), "Transport assertion 453");
  (await call(one, "cd", {"mode": "android", "path": "/"}, true));
  var old_accessibility_request = (await call(one, "ui", {"action": "snapshot"}));
  assert(truth(eq((await phone("poll", {"session": termux_only}))["request"]["id"], old_accessibility_request["id"])), "Transport assertion 456");
  assert(truth(eq((await phone("revoke_app_control", {"session": termux_only})), {"app_control": false, "app_control_epoch": 2})), "Transport assertion 457");
  assert(truth(!contains((await call(one, "mode")), "app_control")), "Transport assertion 460");
  (await phone("admit_app_control", {"session": termux_only, "app_control_epoch": 1, "expected": 409}));
  assert(truth(eq((await phone("admit_app_control", {"session": termux_only, "app_control_epoch": 3})), {"app_control": false, "app_control_epoch": 3})), "Transport assertion 462");
  (await phone("resume_app_control", {"session": termux_only, "app_control_epoch": 2, "expected": 409}));
  (await phone("resume_app_control", {"session": termux_only, "app_control_epoch": 3}));
  (await phone("claim", {"session": termux_only, "id": old_accessibility_request["id"], "expected": 409}));
  var after_explicit_regrant = (await call(one, "mode"));
  for (var field of ["allowed_modes", "process_modes", "request_scope"]) {
    assert(truth(eq(get(after_explicit_regrant, field), get(before_explicit_revoke, field))), "Transport assertion 470");
  }
  var fresh_accessibility_request = (await call(one, "ui", {"action": "snapshot"}));
  (await cancel(one, {"id": fresh_accessibility_request["id"]}));
  assert.equal(await storageJs(one, storageOwner, "save('pairing', 'old'); return load('pairing')"), 'old');
  (await phone("disconnect", {"session": termux_only}));
  var late_pairing = (await phone("session", {"targets": ["android", "termux"]}))["session"];
  assert.equal(await storageJs(one, storageOwner, "return load('pairing') === undefined"), true,
    'A new pairing must start with empty script storage');
  assert.deepEqual(await storageJs(one, 'history-owner', 'return history()'), { entries: [], next_cursor: null });
  await joinHistory(outsider, unusedInvite, true);
  await catalogCall(beta, 'apps/discover');
  assert.equal((await mixed(parent)).entries.length, 0, 'A fresh pairing clears previous invitations and joins');
  assert((await lookup(parent, priorPairingRowId, true)) === null, 'Previous pairing row IDs must not resolve');
  (await post(device, "/phone/admit_app_control", {"session": late_pairing}, "a", undefined, 401));
  (await phone("resume_app_control", {"session": late_pairing, "app_control_epoch": 1, "expected": 409}));
  var dormant = {"app_control": false, "app_control_epoch": 1};
  assert(truth(eq((await phone("admit_app_control", {"session": late_pairing})), dormant)), "Transport assertion 479");
  assert(truth(eq((await phone("admit_app_control", {"session": late_pairing})), dormant)), "Transport assertion 480");
  (await call(one, "ui", {"action": "snapshot"}, true));
  var browser = (await call(one, "ui", {"action": "browser_reload"}));
  (await cancel(one, {"id": browser["id"]}));
  assert(truth(eq((await phone("resume_app_control", {"session": late_pairing, "app_control_epoch": 1})), {"app_control": true, "app_control_epoch": 2})), "Transport assertion 484");
  var late_snapshot = (await call(one, "ui", {"action": "snapshot"}));
  (await phone("revoke_app_control", {"session": late_pairing}));
  assert(truth(eq((await call(one, "job", {"id": late_snapshot["id"]}))["outcome"], "cancelled")), "Transport assertion 489");
  (await phone("admit_app_control", {"session": late_pairing, "expected": 409}));
  (await phone("poll", {"session": late_pairing, "process_observations": [], "expected": 400}));
  (await phone("poll", {"session": late_pairing, "process_generation": 0, "process_observations": [{"id": "0".repeat(32), "state": "forged"}], "expected": 400}));
  assert(truth((await phone("poll", {"session": late_pairing, "process_generation": 0, "process_observations": [{"id": "0".repeat(32), "state": "retired"}]}))["request"] === null), "Transport assertion 494");
  (await phone("disconnect", {"session": late_pairing}));
  // The phone polls for provider consent independently of ordinary Android commands.
  {
    const pairing = await phone('session', { targets: ['android'], app_control: true, app_control_suspended: true });
    const session = pairing.session;
    const provider = 'example.provider/example.provider.Service';
    const enable = { op: 'request_enable', provider };
    assert.equal(await call(one, 'mcp', { ...enable, approval_continuation: true }, true), 'Invalid MCP tool arguments');
    const status = await call(one, 'mode');
    const keyedEnable = { ...enable, request_key: [status.request_scope, status.request_time, randomBytes(32).toString('hex')].join('.') };
    const pending = await call(one, 'mcp', keyedEnable);
    const same = await call(one, 'mcp', keyedEnable);
    assert.equal(same.id, pending.id);
    assert.equal(same.receipt_proof, pending.receipt_proof);
    assert(!Object.hasOwn(pending, 'approval_proof'));
    assert.equal(await call(two, 'mcp', enable, true), 'Another provider consent request is pending');

    const discovery = await call(one, 'mcp', { op: 'discover' });
    await post(device, '/phone/poll', { session }, 'a', undefined, 401);
    const first = await phone('poll', { session });
    const offer = first.provider_consent_offer;
    assert.deepEqual(Object.keys(offer).sort(), ['remaining_ms', 'request']);
    assert.deepEqual(offer.request, { id: pending.id, target: 'android', action: 'mcp_provider', provider_request: enable });
    assert(Number.isInteger(offer.remaining_ms) && offer.remaining_ms > 0 && offer.remaining_ms <= 120000);
    assert(!Object.hasOwn(first, 'integration_offer'));
    assert.equal(first.request.id, discovery.id);
    // The pairing is valid, but App Control is suspended. Discovery can still finish.
    await phone('claim', { session, id: pending.id, expected: 409 });
    await phone('claim', { session, id: discovery.id });
    const catalog = { op: 'discover', status: 'ok', value: { providers: [{ id: provider, label: 'Example', description: '', enabled: false }] } };
    await phone('result', { session, id: discovery.id, outcome: 'completed', mcp_result: catalog });
    assert.deepEqual((await call(one, 'job', { id: discovery.id })).mcp_result, catalog);

    await phone('resume_app_control', { session, app_control_epoch: pairing.app_control_epoch });
    for (const decision of ['accept', 'reject']) {
      for (const caller of [one, two]) {
        const error = await call(caller, 'mcp', { op: 'respond_enable', id: pending.id, decision }, true);
        assert.equal(error, 'Unknown MCP tool');
      }
    }
    assert.deepEqual(await call(one, 'job', { id: pending.id }), { id: pending.id, outcome: 'awaiting_provider_consent' });
    const repeat = await phone('poll', { session });
    assert.equal(repeat.request, null);
    assert.deepEqual(repeat.provider_consent_offer.request, offer.request);
    assert(repeat.provider_consent_offer.remaining_ms > 0 && repeat.provider_consent_offer.remaining_ms <= offer.remaining_ms);
    assert.equal(await cancel(two, { id: pending.id }, { error: true }), 'Unknown request');
    const cancelled = { id: pending.id, outcome: 'cancelled' };
    assert.deepEqual(await cancel(one, { id: pending.id }), cancelled);
    assert.deepEqual(await phone('poll', { session }), { request: null });
    await phone('claim', { session, id: pending.id, expected: 409 });
    assert.deepEqual(await call(two, 'job', { id: pending.id, receipt_proof: same.receipt_proof }), cancelled);

    // Exercise both provider replies through claimed jobs. A denied job stays terminal.
    const success = { op: 'request_enable', status: 'ok', value: { provider, enabled: true } };
    const denial = { op: 'request_enable', status: 'error', error: 'provider_denied' };
    for (const reply of [denial, success]) {
      const job = await call(one, 'mcp', enable);
      const next = (await phone('poll', { session })).provider_consent_offer;
      assert.equal(next.request.id, job.id);
      const claimed = await phone('claim', { session, id: job.id });
      assert.equal(claimed.ok, true);
      assert(Number.isInteger(claimed.remaining_ms) && claimed.remaining_ms > 0 && claimed.remaining_ms <= next.remaining_ms);
      assert.deepEqual(await phone('poll', { session }), { request: null });
      assert.equal(await cancel(one, { id: job.id }, { error: true }), 'Action already claimed; await outcome');
      const result = { session, id: job.id, outcome: 'completed', mcp_result: reply };
      if (reply === success) {
        const wrongProvider = { ...success, value: { provider: 'other.provider/Other', enabled: true } };
        await phone('result', { ...result, mcp_result: wrongProvider, expected: 400 });
      }
      await phone('result', result);
      if (reply === denial) {
        await phone('result', result);
        await phone('result', { ...result, mcp_result: success, expected: 409 });
      }
      assert.deepEqual((await call(one, 'job', { id: job.id })).mcp_result, reply);
    }
    const disable = { op: 'request_disable', provider, route_ref: 'a'.repeat(32) };
    const mode = await call(one, 'mode');
    const keyedDisable = { ...disable, request_key: [mode.request_scope, mode.request_time, 'd'.repeat(64)].join('.') };
    const off = await call(one, 'mcp', keyedDisable);
    assert.equal(await call(one, 'mcp', disable, true), 'Another provider consent request is pending');
    assert.equal((await call(one, 'mcp', keyedDisable)).id, off.id);
    assert.equal(await call(one, 'mcp', enable, true), 'Another provider consent request is pending');
    const offPoll = await phone('poll', { session });
    assert.equal(offPoll.request, null);
    assert.deepEqual(offPoll.provider_consent_offer.request.provider_request, disable);
    await phone('claim', { session, id: off.id });
    const offResult = { session, id: off.id, outcome: 'completed' };
    await phone('result', { ...offResult, mcp_result: success, expected: 400 });
    const disabled = { op: disable.op, status: 'ok', value: { provider, enabled: false } };
    await phone('result', { ...offResult, mcp_result: disabled });
    await phone('result', { ...offResult, mcp_result: disabled });
    await phone('result', { ...offResult, mcp_result: { op: disable.op, status: 'error', error: 'provider_denied' }, expected: 409 });
    const confirmed = { id: off.id, outcome: 'completed', mcp_result: disabled };
    assert.deepEqual(await call(one, 'job', { id: off.id }), confirmed);
    assert.deepEqual(await call(two, 'job', { id: off.id, receipt_proof: off.receipt_proof }), confirmed);
    assert.deepEqual(await call(one, 'mcp', keyedDisable), off);
    assert.deepEqual(await phone('poll', { session }), { request: null });
    await phone('disconnect', { session });
  }
  // The phone fixture publishes a provider link; only the direct save route consumes it.
  {
    const route = { provider: 'example.notes/Service', route_ref: 'a'.repeat(32) };
    const uri = 'content://example.notes.exports/export%2Freport?revision=1';
    const save = (args, error = false) => raw_call(one, module_call('apps', 'save_file', args), error);
    const args = { ...route, uri };
    const termux = (await phone('session', { targets: ['termux'] })).session;
    await save(args, true);
    assert.deepEqual(await phone('poll', { session: termux }), { request: null });
    await phone('disconnect', { session: termux });

    const { session } = await phone('session', { targets: ['android'] });
    for (const bad of [{ ...args, path: '/tmp/escape' }, { ...args, name: '../escape' },
      { ...args, name: null }, { ...args, uri: 'file:///tmp/example' }, { ...args, uri: uri + '%' }]) {
      await save(bad, true);
    }
    const js = await scopedTool(one, null, 'js', {
      code: "return await tools.mcp('apps', 'save_file', " + JSON.stringify(args) + ")",
    }, true);
    assert.equal(js.structuredContent.calls, 0);
    assert.deepEqual(await phone('poll', { session }), { request: null });

    const exported = await raw_call(one, module_call('apps', 'call', { ...route, tool: 'export' }));
    assert.equal((await phone('poll', { session })).request.id, exported.id);
    await phone('claim', { session, id: exported.id });
    const link = { type: 'resource_link', uri, name: 'résumé.bin' };
    await phone('result', { session, id: exported.id, outcome: 'completed',
      mcp_result: { op: 'call', status: 'ok', value: { resultType: 'complete', content: [link] } } });
    const receipt = await call(two, 'job', { id: exported.id, receipt_proof: exported.receipt_proof });
    const resource = receipt.mcp_result.value.content[0];
    const mode = await call(one, 'mode');
    const key = [mode.request_scope, mode.request_time, randomBytes(32).toString('hex')].join('.');
    const packet = { ...route, uri: resource.uri, name: resource.name };
    const keyed = { ...packet, request_key: key };
    const { id, receipt_proof } = await save(keyed);
    assert.deepEqual((await phone('poll', { session })).request,
      { id, target: 'android', action: 'mcp_provider', provider_request: { op: 'save_file', ...packet } });
    await phone('claim', { session, id });
    await phone('claim', { session, id, expected: 409 });
    const bytes = Buffer.from([0, 0xff, 0x80, 10]);
    const path = '/data/user/0/app.smallthingz.control/files/integration-files/01234567-89ab-4cde-8123-456789abcdef/' + resource.name;
    const value = { path, bytes: bytes.length, sha256: createHash('sha256').update(bytes).digest('hex') };
    const result = { session, id, outcome: 'completed', mcp_result: { op: 'save_file', status: 'ok', value } };
    for (const malformed of [{ ...value, bytes: 104857601 }, { ...value, path: path + '.other' },
      { ...value, sha256: value.sha256.toUpperCase() }]) {
      await phone('result', { ...result, mcp_result: { ...result.mcp_result, value: malformed }, expected: 400 });
    }
    await phone('result', result);
    assert.deepEqual((await call(two, 'job', { id, receipt_proof })).mcp_result, result.mcp_result);
    assert.equal((await save(keyed)).id, id);
    assert.deepEqual(await phone('poll', { session }), { request: null });

    const denied = await save(args);
    assert.deepEqual((await phone('poll', { session })).request.provider_request, { op: 'save_file', ...args });
    await phone('claim', { session, id: denied.id });
    const failure = { op: 'save_file', status: 'error', error: 'provider_denied' };
    await phone('result', { session, id: denied.id, outcome: 'completed', mcp_result: failure });
    assert.deepEqual((await call(one, 'job', { id: denied.id })).mcp_result, failure);
    await phone('disconnect', { session });
  }
  // Exercise advertised plugin discovery through the public MCP and phone endpoints.
  // The phone below is a synthetic host fixture, not an Android authorization test.
  var discovery_schema = tools["mcp_get"]["inputSchema"]["properties"];
  assert(truth(eq(discovery_schema["mode"]["enum"], ["active", "inactive"])), "Transport assertion 549");
  var discovery_defaults = Object.fromEntries(Array.from(Object.entries(discovery_schema)).filter(([name, schema]) => contains(schema, "default")).map(([name, schema]) => [name, schema["default"]]));
  assert(truth(eq((await call(one, "mcp_get", discovery_defaults)), (await call(one, "mcp_get")))), "Transport assertion 552");
  var discovery_session = (await phone("session", {"targets": ["android"]}))["session"];
  {
    const session = discovery_session;
    const providers = ['Notes', 'Photos'].map((label, i) => ({
      id: 'example.' + label.toLowerCase() + '/Service', label, description: '', route_ref: String(i).repeat(32),
    }));
    async function answerProviders() {
      const deadline = Date.now() + 8_000;
      while (Date.now() < deadline) {
        const { request } = await phone('poll', { session });
        if (!request) { await delay(20); continue; }
        assert.deepEqual(request, { id: request.id, target: 'android', action: 'mcp_provider',
          provider_request: { op: 'providers' } });
        await phone('claim', { session, id: request.id });
        await phone('result', { session, id: request.id, outcome: 'completed',
          mcp_result: { op: 'providers', status: 'ok', value: { providers } } });
        return;
      }
      assert.fail('The published discovery example did not submit apps/providers');
    }
    const [reply] = await Promise.all([
      scopedTool(one, 'catalog-discovery-example', 'js', { code: discoveryExample }), answerProviders(),
    ]);
    assert.deepEqual(reply.structuredContent.result, providers.map(provider => provider.label));
    assert.ok(reply.structuredContent.calls >= 2, 'Discovery submits once and reads its receipt');
  }
  for (var [arguments_, expected_error] of [[{"mode": "active", "name": "apps"}, "MCP discovery name and mode cannot be combined"], [{"mode": "inactive", "show_tools": true}, "Inactive plugins cannot include tools"], [{"mode": null}, "Invalid plugin mode"]]) {
    assert(truth(eq((await call(one, "mcp_get", arguments_, true)), expected_error)), "Transport assertion 559");
    assert(truth(eq((await phone("poll", {"session": discovery_session})), {"request": null})), "Transport assertion 560");
  }
  var plugin_metadata = {"id": "example.notes/example.notes.Service", "label": "Notes", "description": "Read notes you choose to share — café."};
  for (var arguments_ of [{"mode": "active"}, {"mode": "active", "show_tools": true}, {"mode": "inactive", "receipt_continuation": false}]) {
    var mode = arguments_["mode"];
    var show_tools = get(arguments_, "show_tools", false);
    var submitted = (await call(one, "mcp_get", arguments_));
    var discovery_id = submitted["id"];
    assert(truth(eq(submitted["outcome"], "queued")), "Transport assertion 573");
    assert(truth(eq(contains(submitted, "receipt_proof"), get(arguments_, "receipt_continuation", true))), "Transport assertion 574");
    assert(truth(eq((await phone("poll", {"session": discovery_session})), {"request": {"id": discovery_id, "target": "android", "action": "mcp_provider", "provider_request": {"op": "plugins", "mode": mode, "show_tools": show_tools}}})), "Transport assertion 575");
    assert(truth(eq((await call(two, "job", {"id": discovery_id}, true)), "Unknown request")), "Transport assertion 579");
    (await phone("claim", {"session": discovery_session, "id": discovery_id}));
    var row = {...plugin_metadata};
    if (truth(eq(mode, "active"))) {
      row["route_ref"] = randomBytes(16).toString("hex");
    }
    if (truth(show_tools)) {
      row["tools"] = {"tools": [{"name": "get_notes", "description": "Read approved notes.", "inputSchema": {"type": "object"}}], "nextCursor": "next-notes"};
    }
    var result = {"op": "plugins", "status": "ok", "value": {"mode": mode, "providers": [row]}};
    // Rejected reports must leave the claimed request available for a valid result.
    var wrong_mode = {...result, "value": {"mode": (eq(mode, "active") ? "inactive" : "active"), "providers": []}};
    (await phone("result", {"session": discovery_session, "id": discovery_id, "outcome": "completed", "mcp_result": wrong_mode, "expected": 400}));
    var malformed_row = {...row};
    if (truth(eq(mode, "inactive"))) {
      malformed_row["route_ref"] = randomBytes(16).toString("hex");
    } else {
      if (truth(show_tools)) {
        pop(malformed_row, "tools");
      } else {
        pop(malformed_row, "description");
      }
    }
    (await phone("result", {"session": discovery_session, "id": discovery_id, "outcome": "completed", "mcp_result": {...result, "value": {"mode": mode, "providers": [malformed_row]}}, "expected": 400}));
    if (submitted.receipt_proof) {
      assert.deepEqual(await call(one, 'job', { id: discovery_id }), { id: discovery_id, outcome: 'claimed' });
    } else {
      assert.equal(await call(one, 'job', { id: discovery_id }, true), 'Unknown request');
    }
    (await phone("result", {"session": discovery_session, "id": discovery_id, "outcome": "completed", "mcp_result": result}));
    var expected = {"id": discovery_id, "outcome": "completed", "mcp_result": result};
    if (truth(contains(submitted, "receipt_proof"))) {
      assert(truth(eq((await call(two, "job", {"id": discovery_id, "receipt_proof": submitted["receipt_proof"]})), expected)), "Transport assertion 607");
    } else {
      assert(truth(eq((await call(two, "job", {"id": discovery_id}, true)), "Unknown request")), "Transport assertion 609");
    }
    assert(truth(eq((await phone("poll", {"session": discovery_session})), {"request": null})), "Transport assertion 610");
  }
  (await phone("disconnect", {"session": discovery_session}));
  {
    const { session } = await phone('session', { targets: ['android'] });
    const route = { provider: 'example.provider/Service', route_ref: 'a'.repeat(32) };
    const calls = [
      { tool: 'read' },
      { tool: 'echo', bindings: { text: { from: 0, path: ['content', 0, 'text'] } } },
    ];
    const batch = { ...route, calls };
    const submit = (client, args, error = false) => raw_call(client, module_call('apps', 'batch', args), error);
    for (const invalid of [
      { ...batch, calls: [] },
      { ...batch, calls: [calls[1]] },
      { ...batch, calls: [calls[0], { ...calls[1], arguments: { text: null } }] },
      { ...batch, calls: [calls[0], { tool: 'echo', route_ref: 'b'.repeat(32) }] },
    ]) {
      await submit(one, invalid, true);
    }
    assert.deepEqual(await phone('poll', { session }), { request: null });

    const success = { resultType: 'complete', content: [{ type: 'text', text: 'hello' }] };
    const full = { op: 'batch', status: 'ok', value: { results: [success, success] } };
    const partial = { op: 'batch', status: 'ok', value: { results: [success], failed: { index: 1, error: 'tool_error' } } };
    const mode = await call(one, 'mode');
    for (const report of [full, partial, null]) {
      const request_key = [mode.request_scope, mode.request_time, randomBytes(32).toString('hex')].join('.');
      const args = { ...batch, request_key };
      const job = await submit(one, args);
      const { id, receipt_proof } = job;
      assert.deepEqual(await submit(two, args), job);
      assert.equal(await submit(two, { ...args, calls: [calls[0]] }, true), 'Request key was used with different arguments or tool');
      const packet = { id, target: 'android', action: 'mcp_provider', provider_request: { op: 'batch', ...batch } };
      assert.deepEqual((await phone('poll', { session })).request, packet);
      const outcome = report ? 'completed' : 'unknown';
      const result = { session, id, outcome, ...(report && { mcp_result: report }) };
      await phone('result', { ...result, expected: 409 });
      await phone('claim', { session, id });
      await phone('claim', { session, id, expected: 409 });
      if (report) {
        for (const bad of [
          { op: 'call', status: 'ok', value: success },
          { ...partial, value: { results: [success], failed: { index: 0, error: 'tool_error' } } },
          { ...full, value: { results: [success] } },
        ]) {
          await phone('result', { ...result, mcp_result: bad, expected: 400 });
        }
      }
      await phone('result', result);
      await phone('result', result);
      assert.deepEqual(await call(two, 'job', { id, receipt_proof }), { id, outcome, ...(report && { mcp_result: report }) });
      assert.deepEqual(await submit(one, args), job);
      assert.deepEqual(await phone('poll', { session }), { request: null });
    }
    await phone('disconnect', { session });
  }
  var pairing = (await phone("session", {"targets": ["termux", "android"], "process_modes": ["android"]}));
  assert.equal(pairing.process_output_end_v1, true);
  assert(truth(pairing["workspace_unknown"] === true), "Transport assertion 614");
  assert(truth(pairing["root_shell"] === true), "Transport assertion 615");
  var session = pairing["session"];
  (await phone("session", {"expected": 409}));
  var initial_status = {"connected": true, "allowed_modes": ["termux", "android"], "process_modes": ["android"], "user_requests_supported": false};
  assert(truth(eq((await mode_status(one)), initial_status)), "Transport assertion 622");
  assert(truth(eq((await call(one, "mode", {"mode": "android"}, true)), "Mode takes no arguments")), "Transport assertion 623");
  assert(truth(eq((await mode_status(two)), initial_status)), "Transport assertion 624");
  // The authenticated phone fixture stands in for the on-device provider client.
  var provider = "example.provider/example.provider.Service";
  var route_ref = randomBytes(16).toString("hex");
  var provider_route = {"provider": provider, "route_ref": route_ref};
  (await call(one, "mcp", {"op": "call", "provider": provider, "tool": "get_status"}, true));
  (await call(one, "mcp", {"op": "providers", "target": "android"}, true));
  (await call(one, "ui", {"action": "mcp_provider"}, true));
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 633");
  var provider_job = (await call(one, "mcp", {"op": "providers"}));
  var provider_job_id = provider_job["id"];
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {"id": provider_job_id, "target": "android", "action": "mcp_provider", "provider_request": {"op": "providers"}})), "Transport assertion 637");
  (await phone("claim", {"session": session, "id": provider_job_id}));
  var catalog = {"op": "providers", "status": "ok", "value": {"providers": [{"id": provider, "label": "Example Provider", "description": "", "route_ref": route_ref}]}};
  (await phone("result", {"session": session, "id": provider_job_id, "outcome": "completed", "mcp_result": catalog}));
  (await call(two, "job", {"id": provider_job_id}, true));
  assert(truth(eq((await call(two, "job", {"id": provider_job_id, "receipt_proof": provider_job["receipt_proof"]}))["mcp_result"], catalog)), "Transport assertion 647");
  var page_request = {"op": "tools", ...provider_route, "cursor": "next-page"};
  var tools_job = (await call(one, "mcp", {...page_request, "cancel_continuation": true}));
  var tools_job_id = tools_job["id"];
  assert(truth(eq((await phone("poll", {"session": session}))["request"]["provider_request"], page_request)), "Transport assertion 652");
  (await cancel(two, {"id": tools_job_id}, {"error": true}));
  assert(truth(eq((await cancel(two, {"id": tools_job_id, "cancel_proof": tools_job["cancel_proof"]})), {"id": tools_job_id, "outcome": "cancelled"})), "Transport assertion 654");
  (await phone("claim", {"session": session, "id": tools_job_id, "expected": 409}));
  var invoke = {"op": "call", ...provider_route, "tool": "get_status", "arguments": {"label": "é"}};
  var call_job = (await call(one, "mcp", invoke));
  var call_job_id = call_job["id"];
  assert(truth(eq((await phone("poll", {"session": session}))["request"]["provider_request"], invoke)), "Transport assertion 662");
  (await phone("claim", {"session": session, "id": call_job_id}));
  (await cancel(one, {"id": call_job_id}, {"error": true}));
  (await phone("result", {"session": session, "id": call_job_id, "outcome": "completed", "mcp_result": {"op": "tools", "status": "error", "error": "provider_denied"}, "expected": 400}));
  var tool_result = {"op": "call", "status": "ok", "value": {"resultType": "complete", "content": [{"type": "text", "text": "synthetic result"}], "structuredContent": {"label": "é"}}};
  (await phone("result", {"session": session, "id": call_job_id, "outcome": "completed", "mcp_result": tool_result}));
  assert(truth(eq((await call(one, "job", {"id": call_job_id}))["mcp_result"], tool_result)), "Transport assertion 672");
  var command = {"executable": "/system/bin/id", "argv": ["-u"], "cwd": "/"};
  (await call(one, "exec", command, true));
  (await call(one, "exec", {...command, "mode": "root"}, true));
  (await call(one, "exec", {...command, "mode": "android", "unexpected": true}, true));
  (await call(one, "exec", {...command, "mode": "android", "cancel_continuation": "yes"}, true));
  var job = (await call(one, "exec", {...command, "mode": "android", "receipt_continuation": true, "cancel_continuation": true}));
  var portable_exec = {"id": job["id"], "receipt_proof": job["receipt_proof"]};
  var portable_cancel = {"id": job["id"], "cancel_proof": job["cancel_proof"]};
  assert(truth((eq(size(job["cancel_proof"]), 64) && !eq(job["cancel_proof"], job["receipt_proof"]))), "Transport assertion 681");
  assert(truth(eq((await call(two, "job", portable_exec)), {"id": job["id"], "outcome": "queued"})), "Transport assertion 682");
  (await call(two, "job", {"op": "get", ...portable_cancel}, true));
  (await call(two, "job", {...portable_exec, "receipt_proof": "0".repeat(64)}, true));
  assert(truth(eq((await call(two, "job", {...portable_exec, "receipt_proof": job["cancel_proof"]}, true)), "Unknown request")), "Transport assertion 685");
  (await post(mcp, "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "job", "arguments": {"op": "cancel", ...portable_cancel}}}, "c", two, 401));
  assert(truth(eq((await phone("poll", {"session": session}))["request"], process_start(command, "android", job["id"]))), "Transport assertion 688");
  (await phone("claim", {"session": session, "id": job["id"]}));
  var late_shizuku = {"session": session, "targets": ["shizuku"], "process_modes": ["shizuku"]};
  (await post(device, "/phone/targets", late_shizuku, "a", undefined, 401));
  (await phone("targets", {"session": session, "targets": ["shizuku", "shizuku"], "expected": 400}));
  assert(truth(eq((await call(one, "mode"))["allowed_modes"], ["termux", "android"])), "Transport assertion 693");
  (await post(device, "/phone/targets", late_shizuku, "b", undefined, undefined, true));
  assert(truth(eq((await phone("targets", {...late_shizuku})), {"session": session, "targets": ["termux", "android", "shizuku"], "process_modes": ["android", "shizuku"]})), "Transport assertion 695");
  assert(truth(eq((await call(one, "mode"))["allowed_modes"], ["termux", "android", "shizuku"])), "Transport assertion 696");
  assert(truth(eq((await call(two, "job", portable_exec)), {"id": job["id"], "outcome": "claimed"})), "Transport assertion 697");
  var initial_receipt = output_frame(job["id"], 10238, "10238\n");
  assert(truth(eq((await cancel(two, portable_cancel, {"error": true})), "Action already claimed; await outcome")), "Transport assertion 699");
  assert(truth(eq((await call(two, "job", portable_exec))["outcome"], "claimed")), "Transport assertion 700");
  (await phone("result", {"session": session, "id": job["id"], "outcome": "completed", "process_result": initial_receipt}));
  assert(truth(eq((await call(one, "job", {"id": job["id"]}))["process_result"], initial_receipt)), "Transport assertion 702");
  assert(truth(eq((await call(two, "job", portable_exec))["process_result"], initial_receipt)), "Transport assertion 703");
  var late_job = (await call(one, "exec", {...command, "mode": "shizuku"}))["id"];
  assert(truth(eq((await phone("poll", {"session": session}))["request"], process_start(command, "shizuku", late_job))), "Transport assertion 705");
  assert(truth(eq((await cancel(one, {"id": late_job}))["outcome"], "cancelled")), "Transport assertion 706");
  assert(truth(eq((await cancel(two, portable_cancel)), {"id": job["id"], "outcome": "completed"})), "Transport assertion 707");
  var android_request = (await call(two, "ui", {"action": "browser_reload", "cancel_continuation": true}));
  var cancel_android = {"id": android_request["id"], "cancel_proof": android_request["cancel_proof"]};
  var wrong_cancel = ((!eq(cancel_android["cancel_proof"][0], "a") ? "a" : "b") + cancel_android["cancel_proof"].slice(1));
  assert(truth(eq((await cancel(one, {"id": android_request["id"]}, {"error": true})), "Unknown request")), "Transport assertion 711");
  assert(truth(eq((await cancel(one, {...cancel_android, "cancel_proof": wrong_cancel}, {"error": true})), "Unknown request")), "Transport assertion 712");
  assert(truth(eq((await cancel(one, {...cancel_android, "cancel_proof": portable_cancel["cancel_proof"]}, {"error": true})), "Unknown request")), "Transport assertion 713");
  assert(truth(eq((await call(two, "job", {"id": android_request["id"]}))["outcome"], "queued")), "Transport assertion 714");
  for (var _ of Array.from({length: 2}, (_, i) => i)) {
    assert(truth(eq((await cancel(one, cancel_android)), {"id": android_request["id"], "outcome": "cancelled"})), "Transport assertion 716");
  }
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 717");
  (await phone("claim", {"session": session, "id": android_request["id"], "expected": 409}));
  for (var args of [{"action": "status"}, {"action": "workspace_status"}, {"action": "browser_open", "url": "file:///etc/passwd"}, {"action": "show_controls", "script": "invalid"}, {"action": "snapshot"}]) {
    (await call(one, "ui", args, true));
  }
  var owner_only_job = await call(one, "ui", {action: "show_controls", receipt_continuation: false, cancel_continuation: false});
  assert.deepEqual(Object.keys(owner_only_job).sort(), ["id", "outcome"]);
  var job = owner_only_job.id;
  for (const client of [one, two]) {
    assert.equal(await call(client, "job", {id: job}, true), "Unknown request");
    assert.equal(await cancel(client, {id: job}, {error: true}), "Unknown request");
  }
  assert.equal((await phone("poll", {session})).request.id, job);
  await phone("claim", {session, id: job});
  await phone("result", {session, id: job, outcome: "completed"});
  assert.equal(await call(one, "job", {id: job}, true), "Unknown request");
  assert.deepEqual(await phone("poll", {session}), {request: null});
  // Start a phone claim and a reconnecting client's cancellation of the same pending ID together.
  var race = (await call(one, "ui", {"action": "browser_reload", "cancel_continuation": true}));
  assert(truth(eq((await phone("poll", {"session": session}))["request"]["id"], race["id"])), "Transport assertion 735");
  async function claim_pending() {
    return (await phone("claim", {"session": session, "id": race["id"], "expected": [200, 409]}));
  }
  async function cancel_pending() {
    return (await cancel(two, {"id": race["id"], "cancel_proof": race["cancel_proof"]}, {"error": null}));
  }
  // Launch both HTTP operations before awaiting either response.
  var [claim_result, cancel_result] = await Promise.all([claim_pending(), cancel_pending()]);
  if (truth(claim_result === null)) {
    assert(truth(eq(cancel_result, {"id": race["id"], "outcome": "cancelled"})), "Transport assertion 755");
    (await phone("result", {"session": session, "id": race["id"], "outcome": "completed", "expected": 409}));
  } else {
    assert(truth(claim_result["ok"] === true), "Transport assertion 758");
    assert(truth(eq(cancel_result, "Action already claimed; await outcome")), "Transport assertion 759");
    (await phone("result", {"session": session, "id": race["id"], "outcome": "completed"}));
  }
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 761");
  var args = {"action": "browser_open", "url": "https://example.org/"};
  var job = (await call(one, "ui", args))["id"];
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {...args, "id": job, "target": "android"})), "Transport assertion 765");
  (await phone("result", {"session": session, "id": job, "outcome": "completed", "expected": 409}));
  (await delay(0.03 * 1000));
  var claim = (await phone("claim", {"session": session, "id": job}));
  assert(truth((claim["ok"] && (0 < claim["remaining_ms"] && claim["remaining_ms"] <= 119970))), JSON.stringify(claim));
  (await cancel(one, {"id": job}, {"error": true}));
  (await phone("claim", {"session": session, "id": job, "expected": 409}));
  for (var _ of Array.from({length: 2}, (_, i) => i)) {
    (await phone("result", {"session": session, "id": job, "outcome": "completed"}));
  }
  assert(truth(eq((await call(one, "job", {"id": job}))["outcome"], "completed")), "Transport assertion 774");
  var printf_command = {"executable": "/system/bin/printf", "argv": ["%s\n", "fixture with spaces", ""], "cwd": "/data/local/tmp"};
  (await call(one, "ui", {"action": "process_start", "process": printf_command}, true));
  (await call(one, "exec", {...printf_command, "mode": "android", "cwd": "relative"}, true));
  var job = (await call(one, "exec", {...printf_command, "mode": "android"}))["id"];
  assert(truth(eq((await phone("poll", {"session": session}))["request"], process_start(printf_command, "android", job))), "Transport assertion 781");
  (await phone("claim", {"session": session, "id": job}));
  (await phone("result", {"session": session, "id": job, "outcome": "completed", "expected": 400}));
  var observation = output_frame(job, 10123, "fixture with spaces\n", {"exit_code": 2});
  (await phone("result", {"session": session, "id": job, "outcome": "completed", "process_result": {...observation, "uid": 0}, "expected": 400}));
  (await phone("result", {"session": session, "id": job, "outcome": "completed", "process_result": observation}));
  assert(truth(eq((await call(one, "job", {"id": job}))["process_result"], observation)), "Transport assertion 787");
  var job = (await call(one, "exec", {...printf_command, "mode": "android"}))["id"];
  (await phone("poll", {"session": session}));
  (await phone("claim", {"session": session, "id": job}));
  (await phone("result", {"session": session, "id": job, "outcome": "unknown"}));
  assert(truth(eq((await call(one, "job", {"id": job}))["outcome"], "unknown")), "Transport assertion 792");
  (await phone("result", {"session": session, "id": job, "outcome": "completed", "process_result": {...observation, "runner_id": job}, "expected": 409}));
  // The file request and result stay typed through the ordinary claim and receipt routes.
  var path = "/data/local/tmp/fixture.txt";
  var text = "hello\n";
  var digest = createHash("sha256").update(Buffer.from(text)).digest("hex");
  var read = {"path": path, "offset": 0, "limit": 4};
  var write = {"path": path, "text": text, "expected_sha256": "missing"};
  var patch = {"path": path, "old_text": "hello", "new_text": "world", "expected_sha256": digest};
  for (var [tool, invalid] of [["read", read], ["read", {...read, "mode": "root"}], ["read", {...read, "mode": "android", "path": "relative"}], ["read", {...read, "mode": "android", "limit": 3}], ["read", {...read, "mode": "android", "limit": 16385}], ["read", {...read, "mode": "android", "text": text}], ["read", {...read, "mode": "android", "op": "read"}], ["read", {...write, "mode": "android", "op": "write"}], ["write", {"path": path, "mode": "android", "text": text}], ["write", {"path": path, "mode": "android", "op": "list"}], ["patch", {"path": path, "mode": "android", "old_text": "hello", "new_text": "world"}], ["patch", {...patch, "mode": "android", "expected_sha256": "missing"}], ["patch", {...read, "mode": "android", "op": "read"}]]) {
    (await call(one, tool, invalid, true));
  }
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 818");
  var file_cases = [["read", read, {"text": "hell", "sha256": digest, "next_offset": 4}], ["read", {...read, "limit": 16384}, {"text": "x".repeat(16384), "sha256": createHash("sha256").update(Buffer.from("x".repeat(16384))).digest("hex")}], ["write", write, {"sha256": digest}], ["patch", patch, {"sha256": createHash("sha256").update(Buffer.from("world\n")).digest("hex")}]];
  for (var [tool, arguments_, report] of file_cases) {
    var issued_file = (await call(one, tool, {...arguments_, "mode": "android"}));
    var file_id = issued_file["id"];
    assert(truth(eq((await phone("poll", {"session": session}))["request"], {"action": "file_op", "target": "android", "id": file_id, "file": {"op": tool, ...arguments_}})), "Transport assertion 829");
    (await phone("claim", {"session": session, "id": file_id}));
    var file_result = {"uid": 10238, "op": tool, "status": "ok", ...report};
    var invalid_results = [{...file_result, "uid": 0}, {...file_result, "op": "not_requested"}];
    if (truth((eq(tool, "write") || (eq(tool, "read") && !contains(report, "next_offset"))))) {
      invalid_results.push({...file_result, "sha256": "a".repeat(64)});
    }
    for (var invalid of invalid_results) {
      (await phone("result", {"session": session, "id": file_id, "outcome": "completed", "file_result": invalid, "expected": 400}));
    }
    (await phone("result", {"session": session, "id": file_id, "outcome": "completed", "file_result": file_result}));
    assert(truth(eq((await call(two, "job", {"id": file_id, "receipt_proof": issued_file["receipt_proof"]})), {"id": file_id, "outcome": "completed", "file_result": file_result})), "Transport assertion 840");
  }
  var missing = {"path": "/data/local/tmp/missing.txt"};
  var file_id = (await call(one, "read", {...missing, "mode": "android"}))["id"];
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {"action": "file_op", "target": "android", "id": file_id, "file": {"op": "read", ...missing}})), "Transport assertion 845");
  (await phone("claim", {"session": session, "id": file_id}));
  var missing_result = {"uid": 10238, "op": "read", "status": "error", "error": "not_found"};
  (await phone("result", {"session": session, "id": file_id, "outcome": "completed", "file_result": missing_result}));
  assert(truth(eq((await call(one, "job", {"id": file_id})), {"id": file_id, "outcome": "completed", "file_result": missing_result})), "Transport assertion 851");
  var ref = "01234567-89ab-4def-8123-456789abcdef";
  var follow = {"action": "browser_follow", "ref": ref};
  (await call(one, "ui", follow, true));
  (await call(one, "ui", {"action": "browser_links", "receipt_continuation": "yes"}, true));
  (await call(one, "ui", {"action": "browser_reload", "ref_continuation": true}, true));
  var issued = (await call(one, "ui", {"action": "browser_links", "receipt_continuation": true, "cancel_continuation": true, "ref_continuation": true}));
  var [job, proof] = [issued["id"], issued["receipt_proof"]];
  assert(truth((eq(size(proof), 64) && Array.from(proof).map((char) => contains("0123456789abcdef", char)).every(truth))), "Transport assertion 865");
  assert(truth(eq(size(new Set([proof, issued["ref_proof"], issued["cancel_proof"]])), 3)), "Transport assertion 866");
  var portable = {"id": job, "receipt_proof": proof};
  var continued_follow = {...follow, "snapshot_id": job, "ref_proof": issued["ref_proof"]};
  assert(truth(eq((await call(two, "job", {"id": job}, true)), "Unknown request")), "Transport assertion 869");
  assert(truth(eq((await call(two, "job", {...portable, "id": owner_only_job["id"]}, true)), "Unknown request")), "Transport assertion 870");
  var wrong_proof = ((!eq(proof[0], "a") ? "a" : "b") + proof.slice(1));
  assert(truth(eq((await call(two, "job", {...portable, "receipt_proof": wrong_proof}, true)), "Unknown request")), "Transport assertion 872");
  (await post(mcp, "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "job", "arguments": portable}}, "c", two, 401));
  (await cancel(two, portable, {"error": true}));
  assert(truth(eq((await cancel(two, {"id": job, "cancel_proof": proof}, {"error": true})), "Unknown request")), "Transport assertion 876");
  assert(truth(eq((await cancel(two, {"id": job}, {"error": true})), "Unknown request")), "Transport assertion 877");
  assert(truth(eq((await call(two, "job", portable)), {"id": job, "outcome": "queued"})), "Transport assertion 878");
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {"action": "browser_links", "id": job, "target": "android"})), "Transport assertion 879");
  (await phone("claim", {"session": session, "id": job}));
  var snapshot = {"origin": "https://example.org", "can_go_back": true, "can_go_forward": false, "ad_blocking": true, "links": [{"ref": ref, "label": "About"}]};
  for (var invalid of [{...snapshot, "origin": "https://example.org/private?secret"}, {...snapshot, "password": "invalid"}, {...snapshot, "links": (snapshot["links"] * 13)}]) {
    (await phone("result", {"session": session, "id": job, "outcome": "completed", "snapshot": invalid, "expected": 400}));
  }
  (await phone("result", {"session": session, "id": job, "outcome": "completed", "snapshot": snapshot}));
  var receipt = {"id": job, "outcome": "completed", "snapshot": snapshot};
  assert(truth(eq((await call(one, "job", {"id": job})), receipt)), "Transport assertion 888");
  assert(truth(eq((await call(two, "job", portable)), receipt)), "Transport assertion 889");
  for (var invalid of [follow, {...follow, "snapshot_id": job}, {...follow, "ref_proof": issued["ref_proof"]}, {...continued_follow, "ref": "11234567-89ab-4def-8123-456789abcdef"}, {...continued_follow, "snapshot_id": owner_only_job["id"]}, {...continued_follow, "ref_proof": "0".repeat(64)}, {...continued_follow, "ref_proof": proof}, {...continued_follow, "ref_proof": issued["cancel_proof"]}]) {
    (await call(two, "ui", invalid, true));
  }
  (await call(one, "ui", {...continued_follow, "ref_proof": proof}, true));
  (await call(two, "job", {"id": job, "receipt_proof": issued["ref_proof"]}, true));
  (await cancel(two, {"id": job, "cancel_proof": issued["ref_proof"]}, {"error": true}));
  assert.equal(await call(one, "ui", follow, true), "Unknown or stale browser link");
  var job = (await call(two, "ui", continued_follow))["id"];
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {...follow, "id": job, "target": "android"})), "Transport assertion 901");
  (await phone("claim", {"session": session, "id": job}));
  (await phone("result", {"session": session, "id": job, "outcome": "unavailable"}));
  (await call(one, "ui", follow, true));
  (await call(two, "ui", continued_follow, true));
  var job = (await call(two, "ui", {"action": "open_termux"}))["id"];
  (await phone("poll", {"session": session}));
  (await phone("claim", {"session": session, "id": job}));
  (await phone("disconnect", {"session": session}));
  assert.equal(await call(two, "job", {"id": job}, true), "Unknown request");
  (await phone("poll", {"session": session, "expected": 401}));
  (await phone("targets", {"expected": 401, ...late_shizuku}));
  assert(truth(!truth((await call(one, "mode"))["connected"])), "Transport assertion 913");
  assert(truth(eq((await call(two, "job", portable, true)), "Unknown request")), "Transport assertion 914");
  assert(truth(eq((await cancel(two, portable_cancel, {"error": true})), "Unknown request")), "Transport assertion 915");
  (await call(two, "ui", continued_follow, true));
  assert.equal(await call(one, "job", {"id": portable["id"]}, true), "Unknown request");
  for (var invalid of [[], ["android", "android"], ["unknown"], ["root", "root"]]) {
    (await phone("session", {"targets": invalid, "expected": 400}));
  }
  var before_pair = (await connect());
  var session = (await phone("session", {"targets": ["android"], "process_modes": ["android"]}))["session"];
  assert(truth(eq((await cancel(two, portable_cancel, {"error": true})), "Unknown request")), "Transport assertion 923");
  var after_pair = (await connect());
  for (var client of [before_pair, after_pair]) {
    assert(truth(eq((await mode_status(client)), {"connected": true, "allowed_modes": ["android"], "process_modes": ["android"], "user_requests_supported": false})), "Transport assertion 926");
    var job = (await call(client, "exec", {...command, "mode": "android"}))["id"];
    assert(truth(eq((await phone("poll", {"session": session}))["request"]["target"], "android")), "Transport assertion 930");
    assert(truth(eq((await cancel(client, {"id": job}))["outcome"], "cancelled")), "Transport assertion 931");
  }
  assert(truth(eq((await mode_status(one)), {"connected": true, "allowed_modes": ["android"], "process_modes": ["android"], "user_requests_supported": false})), "Transport assertion 932");
  (await call(one, "exec", command, true));
  (await call(two, "ui", {"action": "open_termux"}, true));
  (await phone("disconnect", {"session": session}));
  var session = (await phone("session", {"targets": ["shizuku"]}))["session"];
  for (var client of [after_pair, (await connect())]) {
    assert(truth(eq((await mode_status(client)), {"connected": true, "allowed_modes": ["shizuku"], "user_requests_supported": false})), "Transport assertion 940");
  }
  (await call(after_pair, "exec", command, true));
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 942");
  (await phone("disconnect", {"session": session}));
  var session = (await phone("session", {"targets": ["shizuku", "android"], "process_modes": ["shizuku"]}))["session"];
  assert(truth(eq((await call(one, "mode"))["allowed_modes"], ["shizuku", "android"])), "Transport assertion 945");
  async function approved(action) {
    var job = (await call(one, "ui", {"action": action}))["id"];
    assert(truth(eq((await phone("poll", {"session": session}))["request"]["action"], action)), "Transport assertion 950");
    (await phone("claim", {"session": session, "id": job}));
    return job;
  }
  var job = (await approved("cdp_status"));
  var detail = {"adapter": "rc_webview", "enabled": false, "ready": false};
  (await phone("result", {"session": session, "id": job, "outcome": "completed", "detail": {...detail, "ready": true}, "expected": 400}));
  (await phone("result", {"session": session, "id": job, "outcome": "completed", "detail": detail}));
  assert(truth(eq((await call(one, "job", {"id": job}))["detail"], detail)), "Transport assertion 959");
  for (var args of [{"action": "cdp_open", "port": 9222, "url": "https://example.org/"}, {"action": "cdp_open", "url": "ws://localhost/"}, {"action": "shell_identity", "command": "any"}]) {
    (await call(one, "ui", args, true));
  }
  for (var action of ["cdp_open", "cdp_back", "cdp_forward", "cdp_reload"]) {
    var args = {"action": action};
    if (truth(eq(action, "cdp_open"))) {
      args["url"] = "https://example.org/";
    }
    var job = (await call(one, "ui", args))["id"];
    assert(truth(eq((await phone("poll", {"session": session}))["request"], {...args, "target": "android", "id": job})), "Transport assertion 968");
    (await phone("claim", {"session": session, "id": job}));
    (await phone("result", {"session": session, "id": job, "outcome": "unavailable"}));
    assert(truth(eq((await call(one, "job", {"id": job}))["outcome"], "unavailable")), "Transport assertion 971");
  }
  for (var uid of [2000, 0]) {
    var job = (await call(one, "exec", {...command, "mode": "shizuku"}))["id"];
    assert(truth(eq((await phone("poll", {"session": session}))["request"], process_start(command, "shizuku", job))), "Transport assertion 974");
    (await phone("claim", {"session": session, "id": job}));
    var shizuku_observation = output_frame(job, uid, (String(uid) + "\n"));
    for (var invalid_uid of [1000, 10001]) {
      (await phone("result", {"session": session, "id": job, "outcome": "completed", "process_result": {...shizuku_observation, "uid": invalid_uid}, "expected": 400}));
    }
    (await phone("result", {"session": session, "id": job, "outcome": "completed", "process_result": shizuku_observation}));
    assert(truth(eq((await call(one, "job", {"id": job})), {"id": job, "outcome": "completed", "process_result": shizuku_observation})), "Transport assertion 981");
  }
  var fresh = (await connect());
  assert(truth(eq((await mode_status(fresh)), (await mode_status(one)))), "Transport assertion 985");
  (await call(fresh, "exec", {...command, "mode": "termux"}, true));
  (await call(fresh, "exec", {...command, "mode": true}, true));
  var job = (await call(fresh, "exec", {...printf_command, "mode": "shizuku"}))["id"];
  assert(truth(eq((await phone("poll", {"session": session}))["request"], process_start(printf_command, "shizuku", job))), "Transport assertion 989");
  assert(truth(eq((await cancel(fresh, {"id": job}))["outcome"], "cancelled")), "Transport assertion 990");
  (await phone("disconnect", {"session": session}));
  var session = (await phone("session", {"targets": ["root"], "process_modes": ["root"]}))["session"];
  var root_client = (await connect());
  assert(truth(eq((await call(root_client, "mode"))["allowed_modes"], ["root"])), "Transport assertion 995");
  for (var action of ["show_controls", "execution_status", "workspace_status", "snapshot"]) {
    (await call(root_client, "ui", {"action": action}, true));
  }
  var job = (await call(root_client, "exec", {...command, "mode": "root"}))["id"];
  (await phone("poll", {"session": session}));
  (await phone("claim", {"session": session, "id": job}));
  var observation = output_frame(job, 0, "0\n");
  (await phone("result", {"session": session, "id": job, "outcome": "completed", "process_result": {...observation, "uid": 2000}, "expected": 400}));
  (await phone("result", {"session": session, "id": job, "outcome": "completed", "process_result": observation}));
  assert(truth(eq((await call(root_client, "job", {"id": job}))["process_result"], observation)), "Transport assertion 1004");
  (await phone("disconnect", {"session": session}));
  (await phone("session", {"targets": ["termux"], "app_control": true, "expected": 400}));
  (await phone("session", {"targets": ["android"], "app_control": "true", "expected": 400}));
  (await phone("session", {"targets": ["android"], "cross_app_package": "app.example.controls", "expected": 400}));
  var scope = (await phone("session", {"targets": ["android", "termux"], "app_control": true, "process_modes": ["android"]}));
  assert(truth(scope["app_control"] === true), "Transport assertion 1011");
  var session = scope["session"];
  assert(truth(eq((await mode_status(one)), {"connected": true, "allowed_modes": ["android", "termux"], "app_control": true, "process_modes": ["android"], "user_requests_supported": false})), "Transport assertion 1013");
  var ordinary = (await call(one, "exec", {...printf_command, "mode": "android"}))["id"];
  (await phone("poll", {"session": session}));
  (await phone("claim", {"session": session, "id": ordinary}));
  (await phone("result", {"session": session, "id": ordinary, "outcome": "unavailable"}));
  var ordinary = (await call(one, "ui", {"action": "browser_reload"}))["id"];
  (await phone("poll", {"session": session}));
  (await phone("claim", {"session": session, "id": ordinary}));
  (await phone("result", {"session": session, "id": ordinary, "outcome": "completed"}));
  var action = {"action": "snapshot"};
  var issued_snapshot = (await call(one, "ui", {...action, "receipt_continuation": true, "ref_continuation": true}));
  var job = issued_snapshot["id"];
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {...action, "id": job, "target": "android"})), "Transport assertion 1028");
  (await phone("claim", {"session": session, "id": job}));
  var item = {"ref": ref, "label": "Open fixture", "actions": ["click"]};
  (await phone("result", {"session": session, "id": job, "outcome": "completed", "cross_app_snapshot": {"items": [item, item]}, "expected": 400}));
  var snapshot = {"items": [item]};
  (await phone("result", {"session": session, "id": job, "outcome": "completed", "cross_app_snapshot": snapshot}));
  assert(truth(eq((await call(one, "job", {"id": job}))["cross_app_snapshot"], snapshot)), "Transport assertion 1034");
  var click = {"action": "click", "ref": ref};
  (await call(two, "ui", click, true));
  (await call(one, "ui", {"action": "scroll_forward", "ref": ref}, true));
  var continued_click = {...click, "snapshot_id": job, "ref_proof": issued_snapshot["ref_proof"]};
  (await call(two, "ui", {...continued_click, "action": "scroll_forward"}, true));
  (await call(two, "ui", {...continued_click, "action": "browser_follow"}, true));
  var replacement = (await call(one, "ui", {...action, "ref_continuation": true}));
  assert(truth(eq((await phone("poll", {"session": session}))["request"]["id"], replacement["id"])), "Transport assertion 1042");
  (await phone("claim", {"session": session, "id": replacement["id"]}));
  (await phone("result", {"session": session, "id": replacement["id"], "outcome": "completed", "cross_app_snapshot": snapshot}));
  (await call(two, "ui", continued_click, true));
  var continued_click = {...click, "snapshot_id": replacement["id"], "ref_proof": replacement["ref_proof"]};
  var job = (await call(two, "ui", continued_click))["id"];
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {...click, "id": job, "target": "android"})), "Transport assertion 1048");
  (await phone("claim", {"session": session, "id": job}));
  (await phone("result", {"session": session, "id": job, "outcome": "unknown"}));
  assert(truth(eq((await call(two, "job", {"id": job}))["outcome"], "unknown")), "Transport assertion 1051");
  (await call(one, "ui", click, true));
  (await call(two, "ui", continued_click, true));
  (await phone("disconnect", {"session": session}));
  // Recreating the pairing does not make an original proof valid again.
  var session = (await phone("session", {"targets": ["android"]}))["session"];
  assert(truth(eq((await call(two, "job", portable, true)), "Unknown request")), "Transport assertion 1058");
  assert.equal(await call(one, "job", {"id": portable["id"]}, true), "Unknown request");
  (await call(two, "ui", continued_follow, true));
  // Simulate an interrupted caller after the server accepts the request. It never reads the response body.
  (await post(mcp, "/mcp", {"jsonrpc": "2.0", "id": 10000, "method": "tools/call", "params": {...module_call("ui", "show_controls", {"receipt_continuation": true})}}, "a", one, undefined, true));
  var job = (await phone("poll", {"session": session}))["request"]["id"];
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {"action": "show_controls", "id": job, "target": "android"})), "Transport assertion 1067");
  assert(truth(eq((await call(two, "job", {"id": job}, true)), "Unknown request")), "Transport assertion 1068");
  var queued = (await call(one, "ui", {"action": "show_controls", "receipt_continuation": true}));
  assert(truth(eq(queued["outcome"], "queued")), "Transport assertion 1070");
  assert.equal(await call(one, "job", {"id": job}, true), "Unknown request");
  assert(truth(eq((await phone("poll", {"session": session}))["request"]["id"], job)), "Transport assertion 1072");
  assert.equal(await cancel(one, {"id": job}, {error: true}), "Unknown request");
  await phone("claim", {session, id: job});
  await phone("result", {session, id: job, outcome: "completed"});
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {"action": "show_controls", "id": queued["id"], "target": "android"})), "Transport assertion 1074");
  assert(truth(eq((await cancel(one, {"id": queued["id"]})), {"id": queued["id"], "outcome": "cancelled"})), "Transport assertion 1077");
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 1078");
  (await phone("disconnect", {"session": session}));
  // An authorized receipt reader learns the physical path, but only submission returns ctx.
  var session = (await phone("session", {"targets": ["android", "termux"], "process_modes": ["android"]}))["session"];
  (await call(one, "cd", {"mode": "android", "path": "relative"}, true));
  (await call(one, "read", {"mode": "android", "op": "cd", "path": "/", "cwd": "/"}, true));
  var selected = (await call(one, "cd", {"mode": "android", "path": "/alias"}));
  var ctx = selected["ctx"];
  var receipt_access = Object.fromEntries(Array.from(["id", "receipt_proof"]).map((k) => [k, selected[k]]));
  var relative_file = {"path": "notes.txt"};
  assert(truth((eq(size(ctx), 64) && !eq(ctx, receipt_access["receipt_proof"]))), "Transport assertion 1089");
  (await call(two, "read", {...relative_file, "ctx": ctx}, true));
  (await call(two, "job", {"id": selected["id"]}, true));
  assert(truth(eq((await call(two, "job", receipt_access)), {"id": selected["id"], "outcome": "queued"})), "Transport assertion 1092");
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {"action": "file_op", "id": selected["id"], "target": "android", "file": {"op": "cd", "path": "/alias", "cwd": "/"}})), "Transport assertion 1093");
  (await phone("claim", {"session": session, "id": selected["id"]}));
  var cwd = "/data/user/0/control/files";
  var report = {"uid": 10238, "op": "cd", "status": "ok", "cwd": cwd};
  (await phone("result", {"session": session, "id": selected["id"], "outcome": "completed", "file_result": {...report, "cwd": "relative"}, "expected": 400}));
  (await phone("result", {"session": session, "id": selected["id"], "outcome": "completed", "file_result": report}));
  assert(truth(eq((await call(two, "job", receipt_access)), {"id": selected["id"], "outcome": "completed", "file_result": report})), "Transport assertion 1102");
  (await call(two, "read", {...relative_file, "ctx": selected["receipt_proof"]}, true));
  (await call(two, "read", {...relative_file, "ctx": ctx, "mode": "termux"}, true));
  (await call(two, "exec", {...command, "ctx": ctx}, true));
  for (var [tool, arguments_] of [["read", {}], ["write", write], ["patch", patch]]) {
    var using_file = (await call(two, tool, {...arguments_, ...relative_file, "ctx": ctx}));
    assert(truth(eq((await phone("poll", {"session": session}))["request"], {"action": "file_op", "id": using_file["id"], "target": "android", "expected_uid": 10238, "file": {"op": tool, ...arguments_, "path": (cwd + "/notes.txt")}})), "Transport assertion 1108");
    (await cancel(two, {"id": using_file["id"]}));
  }
  (await call(two, "context", {"mode": "android"}, true));
  (await call(two, "context", {"ctx": ctx, "mode": "termux"}, true));
  (await call(two, "context", {"ctx": selected["receipt_proof"]}, true));
  (await call(two, "context", {"ctx": ctx, "path": "/different"}, true));
  (await call(two, "context", {"ctx": ctx, "offset": 5}, true));
  var context_hash = "a".repeat(64);
  const firstPage = await call(one, "context", {ctx, limit: 5});
  assert.equal((await phone("poll", {session})).request.id, firstPage.id);
  await phone("claim", {session, id: firstPage.id});
  await phone("result", {session, id: firstPage.id, outcome: "completed", file_result: {
    uid: 10238, op: "context", status: "ok", text: "first", sha256: context_hash, next_offset: 5,
  }});
  const {file_result: pageInfo} = await call(two, "job", {id: firstPage.id, receipt_proof: firstPage.receipt_proof});
  var discovery = await call(two, "context", {ctx, offset: pageInfo.next_offset, limit: 4, expected_sha256: pageInfo.sha256});
  assert.equal(await call(one, "job", {id: discovery.id, receipt_proof: firstPage.receipt_proof}, true), "Unknown request");
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {"action": "file_op", "id": discovery["id"], "target": "android", "expected_uid": 10238, "file": {"op": "context", "path": cwd, "offset": 5, "limit": 4, "expected_sha256": context_hash}})), "Transport assertion 1121");
  (await phone("claim", {"session": session, "id": discovery["id"]}));
  var page = {"uid": 10238, "op": "context", "status": "ok", "text": "test", "sha256": context_hash, "next_offset": 9};
  for (var invalid of [{...page, "uid": 10239}, {...page, "sha256": "b".repeat(64)}, {...page, "next_offset": 10}]) {
    (await phone("result", {"session": session, "id": discovery["id"], "outcome": "completed", "file_result": invalid, "expected": 400}));
  }
  (await phone("result", {"session": session, "id": discovery["id"], "outcome": "completed", "file_result": page}));
  assert(truth(eq((await call(two, "job", {"id": discovery["id"]}))["file_result"], page)), "Transport assertion 1130");
  var relative_cd = (await call(two, "cd", {"ctx": ctx, "path": "missing"}));
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {"action": "file_op", "id": relative_cd["id"], "target": "android", "expected_uid": 10238, "file": {"op": "cd", "path": "missing", "cwd": cwd}})), "Transport assertion 1133");
  (await phone("claim", {"session": session, "id": relative_cd["id"]}));
  (await phone("result", {"session": session, "id": relative_cd["id"], "outcome": "completed", "file_result": {"uid": 10238, "op": "cd", "status": "error", "error": "not_found"}}));
  (await call(one, "read", {...relative_file, "ctx": relative_cd["ctx"]}, true));
  var using_exec = (await call(two, "exec", {"executable": command["executable"], "argv": command["argv"], "ctx": ctx}));
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {...process_start({...command, "cwd": cwd}, "android", using_exec["id"]), "expected_uid": 10238})), "Transport assertion 1143");
  (await phone("claim", {"session": session, "id": using_exec["id"]}));
  (await phone("result", {"session": session, "id": using_exec["id"], "outcome": "completed", "process_result": output_frame(using_exec["id"], 10239), "expected": 400}));
  (await phone("result", {"session": session, "id": using_exec["id"], "outcome": "completed", "process_result": output_frame(using_exec["id"], 10238)}));
  var using_file = (await call(two, "read", {...relative_file, "ctx": ctx}));
  (await phone("poll", {"session": session}));
  (await phone("claim", {"session": session, "id": using_file["id"]}));
  (await phone("result", {"session": session, "id": using_file["id"], "outcome": "unavailable"}));
  (await call(two, "read", {...relative_file, "ctx": ctx}, true));
  var fresh = (await call(one, "cd", {"mode": "android", "path": "/"}));
  (await phone("poll", {"session": session}));
  (await phone("claim", {"session": session, "id": fresh["id"]}));
  (await phone("result", {"session": session, "id": fresh["id"], "outcome": "completed", "file_result": {...report, "cwd": "/"}}));
  (await phone("disconnect", {"session": session}));
  var session = (await phone("session", {"targets": ["android"]}))["session"];
  (await call(two, "read", {...relative_file, "ctx": fresh["ctx"]}, true));
  (await phone("disconnect", {"session": session}));
  // Independent running processes remain reachable over a new MCP session without publishing their keys.
  (await phone("session", {"targets": ["android"], "process_modes": ["termux"], "expected": 400}));
  (await phone("session", {"targets": ["android"], "process_modes": ["android", "android"], "expected": 400}));
  var session = (await phone("session", {"targets": ["android", "termux"], "process_modes": ["android"]}))["session"];
  (await call(one, "exec", {...command, "mode": "termux"}, true));
  (await call(one, "exec", {...command, "mode": "android", "yield_ms": 5001}, true));
  (await call(one, "exec", {...command, "mode": "android", "limit": 0}, true));
  async function begin(mode = "android", options = {}) {
    return (await call(one, "exec", {...command, "mode": mode, "receipt_continuation": true, ...options}));
  }
  async function interact(client, process_, op, options = {}) {
    return (await call(client, "interact", {"run": process_["run"], "op": op, ...options}));
  }
  async function claim_process_io(job, started, op, input_fields = {}) {
    assert(truth(eq((await phone("poll", {"session": session}))["request"], {"id": job["id"], "target": "android", "action": "process_io", "expected_uid": 10238, "process_generation": process_generations[started["id"]], "process": {"runner_id": started["id"], "op": op, ...input_fields}})), "Transport assertion 1184");
    (await phone("claim", {"session": session, "id": job["id"]}));
  }
  var pending = (await begin());
  assert(truth(eq((await interact(two, pending, "read", {"cursor": 0})), {"id": pending["id"], "outcome": "queued"})), "Transport assertion 1193");
  assert(truth(eq((await interact(two, pending, "stop")), {"id": pending["id"], "outcome": "cancelled"})), "Transport assertion 1194");
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 1195");
  (await call(two, "interact", {"run": pending["run"], "op": "read", "cursor": 0}, true));
  for (var [claimed, reported, expected_phase] of [[false, null, "before_claim"], [true, null, "after_claim_before_start"], [true, "worker_handshake_unavailable", "worker_handshake_unavailable"]]) {
    var rejected = (await begin());
    var request = (await phone("poll", {"session": session}))["request"];
    assert(truth((eq(request["id"], rejected["id"]) && eq(request["action"], "process_start"))), "Transport assertion 1205");
    var job = rejected["id"];
    if (truth(claimed)) {
      (await phone("claim", {"session": session, "id": job}));
      (await phone("result", {"session": session, "id": job, "outcome": "unavailable", "process_start_failure": "arbitrary exception payload", "expected": 400}));
      (await phone("result", {"session": session, "id": job, "outcome": "unavailable", "process_start_failure": "termux_service_state_rejected", "expected": 400}));
      for (var outcome of ["completed", "unknown"]) {
        (await phone("result", {"session": session, "id": job, "outcome": outcome, "process_start_failure": "worker_handshake_unavailable", "expected": 400}));
      }
    } else {
      (await phone("result", {"session": session, "id": job, "outcome": "unavailable", "process_start_failure": "worker_launch_rejected", "expected": 400}));
    }
    var fields = (reported === null ? {} : {"process_start_failure": reported});
    (await phone("result", {"session": session, "id": job, "outcome": "unavailable", ...fields}));
    (await phone("result", {"session": session, "id": job, "outcome": "unavailable", ...fields}));
    if (truth(reported !== null)) {
      (await phone("result", {"session": session, "id": job, "outcome": "unavailable", "expected": 409}));
      (await phone("result", {"session": session, "id": job, "outcome": "unavailable", "process_start_failure": "worker_launch_rejected", "expected": 409}));
    }
    var receipt = (await call(two, "job", {"id": job, "receipt_proof": rejected["receipt_proof"]}));
    assert(truth(eq(receipt, {"id": job, "outcome": "unavailable", "process_start_failure": expected_phase})), "Transport assertion 1227");
  }
  var [first, second] = [null, null];
  for (var options of [{"yield_ms": 5, "limit": 16}, {}]) {
    var started = (await begin(undefined, {...options}));
    var proof = started["receipt_proof"];
    assert(truth((eq(size(started["run"]), 64) && !eq(started["run"], proof))), "Transport assertion 1235");
    (await call(two, "interact", {"run": proof, "op": "read", "cursor": 0}, true));
    (await call(two, "interact", {"run": started["run"], "op": "write", "seq": 0, "text": "input"}, true));
    assert(truth(eq((await phone("poll", {"session": session}))["request"], process_start(command, "android", started["id"], undefined, {...options}))), "Transport assertion 1238");
    (await phone("claim", {"session": session, "id": started["id"]}));
    var frame = output_frame(started["id"], 10238, "partial", {"running": true, "output_closed": false, "exit_code": null});
    (await phone("result", {"session": session, "id": started["id"], "outcome": "completed", "process_result": {...frame, "runner_id": "0".repeat(32)}, "expected": 400}));
    (await phone("result", {"session": session, "id": started["id"], "outcome": "completed", "process_result": frame}));
    var receipt_access = {"id": started["id"], "receipt_proof": proof};
    assert(truth(eq((await call(two, "job", receipt_access)), {"id": started["id"], "outcome": "completed", "process_result": frame})), "Transport assertion 1244");
    if (truth(first === null)) {
      var first = started;
    } else {
      var second = started;
    }
  }
  var write_job = (await interact(two, first, "write", {"seq": 0, "text": "hi\n", "receipt_continuation": true}));
  (await claim_process_io(write_job, first, "write", {"seq": 0, "text": "hi\n"}));
  (await phone("result", {"session": session, "id": write_job["id"], "outcome": "unavailable", "process_start_failure": "worker_handshake_unavailable", "expected": 400}));
  var ack = {"runner_id": first["id"], "uid": 10238, "type": "ack", "seq": 0};
  (await phone("result", {"session": session, "id": write_job["id"], "outcome": "completed", "process_result": {...ack, "seq": 1}, "expected": 400}));
  (await phone("result", {"session": session, "id": write_job["id"], "outcome": "completed", "process_result": {...ack, "uid": 10239}, "expected": 400}));
  (await phone("result", {"session": session, "id": write_job["id"], "outcome": "completed", "process_result": ack}));
  assert(truth(eq((await call(one, "job", Object.fromEntries(Array.from(["id", "receipt_proof"]).map((key) => [key, write_job[key]]))))["process_result"], ack)), "Transport assertion 1258");
  var read_job = (await interact(two, second, "read", {"cursor": 4, "limit": 4}));
  (await claim_process_io(read_job, second, "read", {"cursor": 4, "limit": 4}));
  var page = output_frame(second["id"], 10238, "rest",
    {"type": "read", "cursor": 4, "next_cursor": 8, "output_end": "read_error"});
  (await phone("result", {"session": session, "id": read_job["id"], "outcome": "completed", "process_result": {...page, "cursor": 3}, "expected": 400}));
  for (const output_end of [null, {eof: null}, {read_error: null}]) {
    (await phone("result", {"session": session, "id": read_job["id"], "outcome": "completed",
      "process_result": {...page, output_end}, "expected": 400}));
  }
  (await phone("result", {"session": session, "id": read_job["id"], "outcome": "completed", "process_result": page}));
  assert.deepEqual((await call(two, "job", {"id": read_job["id"]})).process_result, page);
  (await call(two, "interact", {"run": second["run"], "op": "write", "seq": 0, "text": "too late"}, true));
  var close_job = (await interact(one, first, "eof", {"seq": 1}));
  (await claim_process_io(close_job, first, "eof", {"seq": 1}));
  (await phone("result", {"session": session, "id": close_job["id"], "outcome": "completed", "process_result": {...ack, "seq": 1}}));
  var stop_job = (await interact(two, first, "stop"));
  (await claim_process_io(stop_job, first, "stop"));
  var stop = {"runner_id": first["id"], "uid": 10238, "type": "stopped", "exit_code": null, "signal": 15};
  (await phone("result", {"session": session, "id": stop_job["id"], "outcome": "completed", "process_result": {...stop, "signal": null}, "expected": 400}));
  (await phone("result", {"session": session, "id": stop_job["id"], "outcome": "completed", "process_result": stop}));
  assert(truth(eq((await call(two, "job", {"id": stop_job["id"]}))["process_result"], stop)), "Transport assertion 1275");
  (await call(two, "interact", {"run": first["run"], "op": "read", "cursor": 0}, true));
  var lost = (await begin());
  (await phone("poll", {"session": session}));
  (await phone("claim", {"session": session, "id": lost["id"]}));
  var frame = output_frame(lost["id"], 10238, undefined, {"running": true, "output_closed": false, "exit_code": null});
  (await phone("result", {"session": session, "id": lost["id"], "outcome": "completed", "process_result": frame}));
  var write_job = (await interact(two, lost, "write", {"seq": 0, "text": "input"}));
  (await claim_process_io(write_job, lost, "write", {"seq": 0, "text": "input"}));
  var busy = {"runner_id": lost["id"], "uid": 10238, "type": "error", "error": "input_busy"};
  (await phone("result", {"session": session, "id": write_job["id"], "outcome": "completed", "process_result": busy}));
  var read_job = (await interact(two, lost, "read", {"cursor": 0}));
  (await claim_process_io(read_job, lost, "read", {"cursor": 0}));
  (await phone("result", {"session": session, "id": read_job["id"], "outcome": "unknown", "process_result": frame, "expected": 400}));
  (await phone("result", {"session": session, "id": read_job["id"], "outcome": "completed", "process_result": {...frame, "type": "read"}}));
  var read_job = (await interact(two, lost, "read", {"cursor": 0}));
  (await claim_process_io(read_job, lost, "read", {"cursor": 0}));
  (await phone("result", {"session": session, "id": read_job["id"], "outcome": "unknown"}));
  assert(truth(eq((await call(two, "job", {"id": read_job["id"]})), {"id": read_job["id"], "outcome": "unknown"})), "Transport assertion 1294");
  (await call(two, "interact", {"run": lost["run"], "op": "read", "cursor": 0}, true));
  (await phone("disconnect", {"session": session}));
  var session = (await phone("session", {"targets": ["android"], "process_modes": ["android"]}))["session"];
  (await call(two, "interact", {"run": second["run"], "op": "read", "cursor": 0}, true));
  (await phone("disconnect", {"session": session}));
  // A phone-reported ownership change retires the entire old process scope, including jobs in flight.
  (await phone("session", {"targets": ["android"], "process_modes": ["android"], "process_generation": false, "expected": 400}));
  var session = (await phone("session", {"targets": ["android"], "process_modes": ["android"], "process_generation": 4}))["session"];
  var runs = [];
  for (var _ of Array.from({length: 40}, (_, i) => i)) {
    var started = (await begin());
    assert(truth(eq((await phone("poll", {"session": session, "process_generation": 4}))["request"], process_start(command, "android", started["id"], 4))), "Transport assertion 1308");
    (await phone("claim", {"session": session, "id": started["id"]}));
    var frame = output_frame(started["id"], 10238, undefined, {"running": true, "output_closed": false, "exit_code": null});
    (await phone("result", {"session": session, "id": started["id"], "outcome": "completed", "process_result": frame}));
    runs.push(started);
  }
  var older = (await interact(two, runs[0], "read", {"cursor": 0}));
  // Preserve the integer boundary exactly on the wire, beyond Number precision.
  for (var invalid_generation of [null, false, (-1), "5", JSON.rawJSON('9223372036854775808')]) {
    (await phone("poll", {"session": session, "process_generation": invalid_generation, "expected": 400}));
  }
  (await post(device, "/phone/poll", {"session": session, "process_generation": 5}, "a", undefined, 401));
  (await phone("poll", {"session": session, "process_generation": 5, "extra": true, "expected": 400}));
  assert(truth(eq((await phone("poll", {"session": session, "process_generation": 4}))["request"]["id"], older["id"])), "Transport assertion 1318");
  (await phone("claim", {"session": session, "id": older["id"]}));
  var older_page = output_frame(runs[0]["id"], 10238, undefined, {"type": "read", "running": true, "output_closed": false, "exit_code": null});
  (await phone("result", {"session": session, "id": older["id"], "outcome": "completed", "process_generation": 5, "process_result": older_page, "expected": 409}));
  assert(truth(eq((await call(two, "job", {"id": older["id"]}))["outcome"], "claimed")), "Transport assertion 1322");
  assert(truth((await phone("poll", {"session": session, "process_generation": 5}))["request"] === null), "Transport assertion 1323");
  assert(truth(eq((await call(two, "job", {"id": older["id"]})), {"id": older["id"], "outcome": "unknown"})), "Transport assertion 1324");
  (await phone("result", {"session": session, "id": older["id"], "outcome": "completed", "process_result": older_page, "expected": 409}));
  assert(truth(eq((await call(two, "job", {"id": older["id"]}))["outcome"], "unknown")), "Transport assertion 1326");
  for (var run of runs) {
    (await call(two, "interact", {"run": run["run"], "op": "read", "cursor": 0}, true));
  }
  assert(truth((await call(one, "job", {"id": runs.at(-1)["id"]}))["process_result"]["running"] === true), "Transport assertion 1329");
  var start = (await begin());
  assert(truth(eq((await phone("poll", {"session": session, "process_generation": 5}))["request"], process_start(command, "android", start["id"], 5))), "Transport assertion 1332");
  (await phone("claim", {"session": session, "id": start["id"]}));
  assert(truth((await phone("poll", {"session": session, "process_generation": 6}))["request"] === null), "Transport assertion 1334");
  var late_start = output_frame(start["id"], 10238, undefined, {"running": true, "output_closed": false, "exit_code": null});
  (await phone("result", {"session": session, "id": start["id"], "outcome": "completed", "process_result": late_start, "expected": 409}));
  assert(truth(eq((await call(one, "job", {"id": start["id"]}))["outcome"], "unknown")), "Transport assertion 1337");
  (await call(two, "interact", {"run": start["run"], "op": "read", "cursor": 0}, true));
  var queued = (await begin());
  assert(truth((await phone("poll", {"session": session, "process_generation": 7}))["request"] === null), "Transport assertion 1341");
  assert(truth(eq((await call(one, "job", {"id": queued["id"]}))["outcome"], "cancelled")), "Transport assertion 1342");
  (await phone("poll", {"session": session, "process_generation": 6, "expected": 409}));
  var nonprocess = (await call(one, "ui", {"action": "show_controls"}))["id"];
  assert(truth(eq((await phone("poll", {"session": session, "process_generation": 8}))["request"], {"id": nonprocess, "action": "show_controls", "target": "android"})), "Transport assertion 1345");
  (await phone("claim", {"session": session, "id": nonprocess}));
  (await phone("result", {"session": session, "id": nonprocess, "outcome": "completed", "process_generation": 8, "expected": 400}));
  (await phone("result", {"session": session, "id": nonprocess, "outcome": "completed"}));
  var start = (await begin());
  assert(truth(eq((await phone("poll", {"session": session, "process_generation": 8}))["request"], process_start(command, "android", start["id"], 8))), "Transport assertion 1352");
  (await phone("claim", {"session": session, "id": start["id"]}));
  var new_frame = output_frame(start["id"], 10238);
  (await post(device, "/phone/result", {"session": session, "id": start["id"], "outcome": "completed", "process_result": new_frame}, "b", undefined, 400));
  (await phone("result", {"session": session, "id": start["id"], "outcome": "completed", "process_result": new_frame}));
  assert(truth(eq((await call(one, "job", {"id": start["id"]}))["process_result"], new_frame)), "Transport assertion 1357");
  (await phone("disconnect", {"session": session}));
  // Window inventory authority is distinct from node refs and never grants shell access.
  var session = (await phone("session", {"targets": ["android"]}))["session"];
  (await call(one, "ui", {"action": "windows"}, true));
  (await phone("disconnect", {"session": session}));
  var session = (await phone("session", {"targets": ["android"], "app_control": true}))["session"];
  var window_ref = "61234567-89ab-4def-8123-456789abcdef";
  var window_node_ref = "71234567-89ab-4def-8123-456789abcdef";
  var targeted_args = {"action": "snapshot", "window_ref": window_ref};
  (await call(one, "ui", {"action": "snapshot", "window_ref": null}, true));
  (await call(one, "ui", targeted_args, true));
  for (var action of ["windows", "back", "home", "recents", "cdp_snapshot", "browser_snapshot"]) {
    (await call(one, "ui", {"action": action, "window_ref": window_ref}, true));
  }
  var inventory_job = (await call(one, "ui", {"action": "windows", "ref_continuation": true}));
  assert(truth(eq(size(inventory_job["ref_proof"]), 64)), "Transport assertion 1374");
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {"id": inventory_job["id"], "target": "android", "action": "windows"})), "Transport assertion 1375");
  (await phone("claim", {"session": session, "id": inventory_job["id"]}));
  var window_item = {"window_ref": window_ref, "package_name": "org.example.notes", "display_id": 0, "focused": true};
  for (var invalid_windows of [[{...window_item, "title": "Not part of the contract"}], [{...window_item, "display_id": (-1)}], [window_item, window_item]]) {
    (await phone("result", {"session": session, "id": inventory_job["id"], "outcome": "completed", "window_inventory": {"windows": invalid_windows}, "expected": 400}));
  }
  var inventory = {"windows": [window_item]};
  (await phone("result", {"session": session, "id": inventory_job["id"], "outcome": "completed", "window_inventory": inventory}));
  // Reference proofs exist only in the initial tool reply, never later job receipts.
  var inventory_receipt = (await call(one, "job", {"id": inventory_job["id"]}));
  assert(truth(eq(inventory_receipt["window_inventory"], inventory)), "Transport assertion 1391");
  assert(truth(!contains(inventory_receipt, "ref_proof")), "Transport assertion 1392");
  var window_authority = {"snapshot_id": inventory_job["id"], "ref_proof": inventory_job["ref_proof"]};
  (await call(two, "ui", targeted_args, true));
  (await call(two, "ui", {...targeted_args, ...window_authority, "ref_proof": "0".repeat(64)}, true));
  (await call(one, "ui", {"action": "click", "ref": window_ref}, true));
  (await call(one, "ui", {"action": "snapshot", ...window_authority}, true));
  var targeted = await call(two, "ui", {...targeted_args, ...window_authority, ref_continuation: true});
  const nodeAuthority = {snapshot_id: targeted.id, ref_proof: targeted.ref_proof};
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {...targeted_args, "id": targeted["id"], "target": "android"})), "Transport assertion 1399");
  (await phone("claim", {"session": session, "id": targeted["id"]}));
  for (var navigation of ["back", "home", "recents"]) {
    (await phone("result", {"session": session, "id": targeted["id"], "outcome": "completed", "expected": 400, "cross_app_snapshot": {"items": [{"ref": window_node_ref, "label": "Navigation", "actions": [navigation]}]}}));
  }
  var targeted_report = {"items": [{"ref": window_node_ref, "label": "Target button", "actions": ["click"]}]};
  (await phone("result", {"session": session, "id": targeted["id"], "outcome": "completed", "cross_app_snapshot": targeted_report}));
  assert(truth(eq((await call(two, "job", {"id": targeted["id"]}))["cross_app_snapshot"], targeted_report)), "Transport assertion 1408");
  (await call(one, "ui", {...targeted_args, ...window_authority}, true));
  for (var navigation of ["back", "home", "recents"]) {
    (await call(two, "ui", {"action": navigation, "ref": window_node_ref, ...nodeAuthority}, true));
  }
  await call(two, "ui", {action: "click", ref: window_node_ref}, true);
  var clicked = await call(two, "ui", {action: "click", ref: window_node_ref, ...nodeAuthority});
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {"action": "click", "ref": window_node_ref, "id": clicked["id"], "target": "android"})), "Transport assertion 1413");
  (await phone("claim", {"session": session, "id": clicked["id"]}));
  (await phone("result", {"session": session, "id": clicked["id"], "outcome": "unknown"}));
  (await call(two, "ui", {"action": "click", "ref": window_node_ref, ...nodeAuthority}, true));
  (await phone("revoke_app_control", {"session": session}));
  (await call(one, "ui", {"action": "windows"}, true));
  (await phone("disconnect", {"session": session}));
  // Ordinary text/key actions require their own advertised refs and the current authorization.
  var session = (await phone("session", {"targets": ["android"]}))["session"];
  var control_ref = "21234567-89ab-4def-8123-456789abcdef";
  var button_ref = "31234567-89ab-4def-8123-456789abcdef";
  (await call(one, "ui", {"action": "set_text", "ref": control_ref, "text": "owned fixture"}, true));
  (await call(one, "ui", {"action": "browser_fill", "ref": control_ref}, true));
  (await call(one, "ui", {"action": "browser_enter", "ref": control_ref, "text": "unexpected"}, true));
  async function share_controls(action, report_key, report) {
    var issued = (await call(one, "ui", {"action": action, "receipt_continuation": true, "ref_continuation": true}));
    (await phone("poll", {"session": session}));
    (await phone("claim", {"session": session, "id": issued["id"]}));
    (await phone("result", {"session": session, "id": issued["id"], "outcome": "completed", ...{[report_key]: report}}));
    return {"snapshot_id": issued["id"], "ref_proof": issued["ref_proof"]};
  }
  var browser_report = {"origin": "https://fixture.example", "items": [{"ref": control_ref, "label": "Fixture search", "actions": ["browser_fill", "browser_enter"]}, {"ref": button_ref, "label": "Fixture button", "actions": ["browser_click"]}]};
  var authority = (await share_controls("browser_snapshot", "browser_controls", browser_report));
  (await call(two, "ui", {"action": "browser_click", "ref": control_ref, ...authority}, true));
  (await call(two, "ui", {"action": "browser_fill", "ref": control_ref, "text": "bad\u0000text", ...authority}, true));
  (await call(two, "ui", {"action": "set_text", "ref": control_ref, "text": "fixture", ...authority}, true));
  var fill = {"action": "browser_fill", "ref": control_ref, "text": "owned \"fixture\"\ntext"};
  var issued = (await call(two, "ui", {...fill, ...authority}));
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {...fill, "id": issued["id"], "target": "android"})), "Transport assertion 1450");
  (await phone("claim", {"session": session, "id": issued["id"]}));
  (await phone("result", {"session": session, "id": issued["id"], "outcome": "unknown"}));
  (await call(two, "ui", {"action": "browser_enter", "ref": control_ref, ...authority}, true));
  var authority = (await share_controls("browser_snapshot", "browser_controls", browser_report));
  var enter = (await call(two, "ui", {"action": "browser_enter", "ref": control_ref, ...authority}));
  (await phone("poll", {"session": session}));
  (await phone("claim", {"session": session, "id": enter["id"]}));
  (await phone("result", {"session": session, "id": enter["id"], "outcome": "completed"}));
  (await phone("disconnect", {"session": session}));
  var session = (await phone("session", {"targets": ["android"], "app_control": true}))["session"];
  var app_report = {"items": [{"ref": control_ref, "label": "Owned note", "actions": ["set_text", "press_enter"]}]};
  var authority = (await share_controls("snapshot", "cross_app_snapshot", app_report));
  (await call(two, "ui", {"action": "click", "ref": control_ref, ...authority}, true));
  (await call(two, "ui", {"action": "set_text", "ref": control_ref, ...authority}, true));
  (await call(two, "ui", {"action": "set_text", "ref": control_ref, "text": "x".repeat(4097), ...authority}, true));
  var text_action = {"action": "set_text", "ref": control_ref, "text": "owned note"};
  var issued = (await call(two, "ui", {...text_action, ...authority}));
  assert(truth(eq((await phone("poll", {"session": session}))["request"], {...text_action, "target": "android", "id": issued["id"]})), "Transport assertion 1469");
  (await phone("claim", {"session": session, "id": issued["id"]}));
  (await phone("result", {"session": session, "id": issued["id"], "outcome": "completed"}));
  (await call(two, "ui", {"action": "press_enter", "ref": control_ref, ...authority}, true));
  var authority = (await share_controls("snapshot", "cross_app_snapshot", app_report));
  var issued = (await call(two, "ui", {"action": "press_enter", "ref": control_ref, ...authority}));
  (await phone("poll", {"session": session}));
  (await phone("claim", {"session": session, "id": issued["id"]}));
  (await phone("result", {"session": session, "id": issued["id"], "outcome": "completed"}));
  (await phone("disconnect", {"session": session}));
  (await call(two, "ui", {"action": "set_text", "ref": control_ref, "text": "revoked", ...authority}, true));
  // Global navigation is separately advertised on an untargeted navigation-node ref, never an inventory window_ref.
  var session = (await phone("session", {"targets": ["android"], "app_control": true}))["session"];
  var nav_ref = "41234567-89ab-4def-8123-456789abcdef";
  var nav_report = {"items": [{"ref": nav_ref, "label": "System navigation", "actions": ["back", "home", "recents"]}]};
  for (var navigation of ["back", "home", "recents"]) {
    var authority = (await share_controls("snapshot", "cross_app_snapshot", nav_report));
    (await call(two, "ui", {"action": "set_text", "ref": nav_ref, "text": "not a field", ...authority}, true));
    var issued = (await call(two, "ui", {"action": navigation, "ref": nav_ref, ...authority}));
    assert(truth(eq((await phone("poll", {"session": session}))["request"], {"action": navigation, "ref": nav_ref, "target": "android", "id": issued["id"]})), "Transport assertion 1489");
    (await phone("claim", {"session": session, "id": issued["id"]}));
    (await phone("result", {"session": session, "id": issued["id"], "outcome": "completed"}));
    (await call(two, "ui", {"action": navigation, "ref": nav_ref, ...authority}, true));
  }
  (await phone("disconnect", {"session": session}));
  // Permanent withdrawal retires old visible work without changing non-UI authority.
  for (var [ui_action, claimed] of [["snapshot", false], ["snapshot", true], ["browser_links", true]]) {
    var session = (await phone("session", {"targets": ["android"], "process_modes": ["android"], "app_control": true}))["session"];
    var before = (await call(one, "mode"));
    var selected = (await call(one, "cd", {"mode": "android", "path": "/"}));
    (await phone("poll", {"session": session}));
    (await phone("claim", {"session": session, "id": selected["id"]}));
    (await phone("result", {"session": session, "id": selected["id"], "outcome": "completed", "file_result": {"uid": 10238, "op": "cd", "status": "ok", "cwd": "/"}}));
    var run = (await call(one, "exec", {"mode": "android", ...command}));
    (await phone("poll", {"session": session}));
    (await phone("claim", {"session": session, "id": run["id"]}));
    (await phone("result", {"session": session, "id": run["id"], "outcome": "completed", "process_result": output_frame(run["id"], 10238, undefined, {"running": true, "output_closed": false, "exit_code": null})}));
    var old_refs = (await share_controls("browser_snapshot", "browser_controls", browser_report));
    var ui_args = {"action": ui_action, "request_key": (String(before["request_scope"]) + "." + String(before["request_time"]) + "." + String("a".repeat(64)))};
    var issued = (await call(one, "ui", ui_args));
    (await phone("poll", {"session": session}));
    if (truth(claimed)) {
      (await phone("claim", {"session": session, "id": issued["id"]}));
    }
    (await post(device, "/phone/revoke_app_control", {"session": session}, "a", undefined, 401));
    (await phone("revoke_app_control", {"session": "0".repeat(32), "expected": 401}));
    (await phone("revoke_app_control", {"session": session, "app_control": true, "expected": 400}));
    assert(truth(eq((await phone("revoke_app_control", {"session": session})), {"app_control": false, "app_control_epoch": 1})), "Transport assertion 1518");
    assert(truth(eq((await call(two, "ui", ui_args)), issued)), "Transport assertion 1521");
    assert(truth(eq((await call(two, "job", Object.fromEntries(Array.from(["id", "receipt_proof"]).map((key) => [key, issued[key]]))))["outcome"], (claimed ? "unknown" : "cancelled"))), "Transport assertion 1522");
    (await phone("claim", {"session": session, "id": issued["id"], "expected": 409}));
    (await phone("result", {"session": session, "id": issued["id"], "outcome": "unavailable", "expected": 409}));
    (await phone("result", {"session": session, "id": issued["id"], "outcome": (claimed ? "unknown" : "cancelled"), "expected": 409}));
    var after = (await call(one, "mode"));
    assert(truth((!contains(after, "app_control") && eq(after["request_scope"], before["request_scope"]))), "Transport assertion 1527");
    assert(truth((eq(after["allowed_modes"], before["allowed_modes"]) && eq(after["process_modes"], before["process_modes"]))), "Transport assertion 1528");
    (await call(one, "ui", {"action": "snapshot"}, true));
    (await call(two, "ui", {"action": "browser_click", "ref": button_ref, ...old_refs}, true));
    for (var [tool, args] of [["read", {"path": "notes.txt", "ctx": selected["ctx"]}], ["interact", {"op": "read", "cursor": 0, "run": run["run"]}], ["ui", {"action": "browser_links"}]]) {
      var fresh = (await call(two, tool, args));
      (await phone("revoke_app_control", {"session": session}));
      assert(truth(eq((await phone("poll", {"session": session}))["request"]["id"], fresh["id"])), "Transport assertion 1536");
      (await cancel(two, {"id": fresh["id"]}));
    }
    (await phone("disconnect", {"session": session}));
  }
  // Screen-off temporarily disables only a pairing that already admitted App control.
  var pairing = (await phone("session", {"targets": ["android", "termux"], "process_modes": ["android"], "app_control": true}));
  var session = pairing["session"];
  var epoch = pairing["app_control_epoch"];
  assert(truth((pairing["app_control"] === true && eq(epoch, 1))), "Transport assertion 1544");
  var before = (await call(one, "mode"));
  assert(truth(!contains(before, "app_control_epoch")), "Transport assertion 1546");
  var selected = (await call(one, "cd", {"mode": "android", "path": "/"}));
  (await phone("poll", {"session": session}));
  (await phone("claim", {"session": session, "id": selected["id"]}));
  (await phone("result", {"session": session, "id": selected["id"], "outcome": "completed", "file_result": {"uid": 10238, "op": "cd", "status": "ok", "cwd": "/"}}));
  var run = (await call(one, "exec", {"mode": "android", ...command}));
  (await phone("poll", {"session": session}));
  (await phone("claim", {"session": session, "id": run["id"]}));
  (await phone("result", {"session": session, "id": run["id"], "outcome": "completed", "process_result": output_frame(run["id"], 10238, undefined, {"running": true, "output_closed": false, "exit_code": null})}));
  (await phone("resume_app_control", {"session": session, "app_control_epoch": epoch, "expected": 409}));
  for (var route of ["suspend_app_control", "resume_app_control"]) {
    (await post(device, ("/phone/" + route), {"session": session, "app_control_epoch": epoch}, "a", undefined, 401));
    (await phone(route, {"session": "0".repeat(32), "app_control_epoch": epoch, "expected": 401}));
    (await phone(route, {"session": session, "expected": 400}));
    // Keep the floating-point token distinct from the integer token accepted by the endpoint.
    for (var malformed_epoch of [0, (-1), JSON.rawJSON('9223372036854775808'), true, JSON.rawJSON('1.0'), "1"]) {
      (await phone(route, {"session": session, "app_control_epoch": malformed_epoch, "expected": 400}));
    }
    (await phone(route, {"session": session, "app_control_epoch": epoch, "app_control": true, "expected": 400}));
  }
  for (var [ui_action, stage] of [["snapshot", "queued"], ["browser_links", "polled"], ["snapshot", "claimed"]]) {
    var old_refs = (await share_controls("browser_snapshot", "browser_controls", browser_report));
    var ui_args = {"action": ui_action, "request_key": (String(before["request_scope"]) + "." + String(before["request_time"]) + "." + String(randomBytes(32).toString("hex")))};
    var issued = (await call(one, "ui", ui_args));
    if (truth(!eq(stage, "queued"))) {
      (await phone("poll", {"session": session}));
    }
    if (truth(eq(stage, "claimed"))) {
      (await phone("claim", {"session": session, "id": issued["id"]}));
    }
    if (truth(epoch > 1)) {
      // A previous suspend cannot withdraw a newly resumed epoch or its current job.
      (await phone("suspend_app_control", {"session": session, "app_control_epoch": (epoch - 2), "expected": 409}));
    }
    var suspended = {"app_control": false, "app_control_epoch": (epoch + 1)};
    (await post(device, "/phone/suspend_app_control", {"session": session, "app_control_epoch": epoch}, "b", undefined, undefined, true));
    assert(truth(eq((await phone("suspend_app_control", {"session": session, "app_control_epoch": epoch})), suspended)), "Transport assertion 1580");
    (await phone("resume_app_control", {"session": session, "app_control_epoch": epoch, "expected": 409}));
    if (truth(epoch > 1)) {
      (await phone("resume_app_control", {"session": session, "app_control_epoch": (epoch - 1), "expected": 409}));
    }
    (await phone("suspend_app_control", {"session": session, "app_control_epoch": (epoch + 1), "expected": 409}));
    assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 1585");
    assert(truth(eq((await call(two, "ui", ui_args)), issued)), "Transport assertion 1586");
    var terminal = (eq(stage, "claimed") ? "unknown" : "cancelled");
    var proof = Object.fromEntries(Array.from(["id", "receipt_proof"]).map((key) => [key, issued[key]]));
    assert(truth(eq((await call(two, "job", proof))["outcome"], terminal)), "Transport assertion 1589");
    (await phone("claim", {"session": session, "id": issued["id"], "expected": 409}));
    (await phone("result", {"session": session, "id": issued["id"], "outcome": terminal, "expected": 409}));
    (await phone("result", {"session": session, "id": old_refs["snapshot_id"], "outcome": "completed", "browser_controls": browser_report, "expected": 409}));
    assert(truth(eq((await call(one, "job", {"id": old_refs["snapshot_id"]}))["outcome"], "completed")), "Transport assertion 1593");
    for (var action of ["snapshot", "browser_links", "cdp_status", "open_termux", "show_controls"]) {
      (await call(one, "ui", {"action": action}, true));
    }
    var after = (await call(one, "mode"));
    assert(truth((!contains(after, "app_control") && eq(after["request_scope"], before["request_scope"]))), "Transport assertion 1597");
    assert(truth((eq(after["allowed_modes"], before["allowed_modes"]) && eq(after["process_modes"], before["process_modes"]))), "Transport assertion 1598");
    for (var [tool, args] of [["read", {"path": "notes.txt", "ctx": selected["ctx"]}], ["interact", {"op": "read", "cursor": 0, "run": run["run"]}]]) {
      var shell_job = (await call(two, tool, args));
      assert(truth(eq((await phone("poll", {"session": session}))["request"]["id"], shell_job["id"])), "Transport assertion 1602");
      (await cancel(two, {"id": shell_job["id"]}));
    }
    var resumed = {"app_control": true, "app_control_epoch": (epoch + 2)};
    (await post(device, "/phone/resume_app_control", {"session": session, "app_control_epoch": (epoch + 1)}, "b", undefined, undefined, true));
    assert(truth(eq((await phone("resume_app_control", {"session": session, "app_control_epoch": (epoch + 1)})), resumed)), "Transport assertion 1607");
    assert(truth((await call(one, "mode"))["app_control"] === true), "Transport assertion 1608");
    (await phone("suspend_app_control", {"session": session, "app_control_epoch": epoch, "expected": 409}));
    (await phone("claim", {"session": session, "id": issued["id"], "expected": 409}));
    (await phone("result", {"session": session, "id": issued["id"], "outcome": "completed", "expected": 409}));
    (await phone("result", {"session": session, "id": old_refs["snapshot_id"], "outcome": "completed", "browser_controls": browser_report, "expected": 409}));
    assert(truth((eq((await call(two, "ui", ui_args)), issued) && eq((await call(two, "job", proof))["outcome"], terminal))), "Transport assertion 1613");
    (await call(two, "ui", {"action": "browser_click", "ref": button_ref, ...old_refs}, true));
    var fresh_refs = (await share_controls("snapshot", "cross_app_snapshot", app_report));
    var fresh = (await call(two, "ui", {...text_action, ...fresh_refs}));
    assert(truth(eq((await phone("poll", {"session": session}))["request"]["id"], fresh["id"])), "Transport assertion 1617");
    (await phone("claim", {"session": session, "id": fresh["id"]}));
    (await phone("result", {"session": session, "id": fresh["id"], "outcome": "completed"}));
    epoch += 2;
  }
  // Permanent revoke and Stop also win if a resume request arrives afterward.
  assert(truth((await phone("suspend_app_control", {"session": session, "app_control_epoch": epoch}))["app_control"] === false), "Transport assertion 1623");
  assert(truth(eq((await phone("revoke_app_control", {"session": session})), {"app_control": false, "app_control_epoch": (epoch + 1)})), "Transport assertion 1624");
  (await phone("resume_app_control", {"session": session, "app_control_epoch": (epoch + 1), "expected": 409}));
  (await phone("suspend_app_control", {"session": session, "app_control_epoch": epoch, "expected": 409}));
  assert(truth(!contains((await call(one, "mode")), "app_control")), "Transport assertion 1629");
  (await phone("disconnect", {"session": session}));
  for (var resume_first of [false, true]) {
    var stopped_pairing = (await phone("session", {"targets": ["android"], "app_control": true}));
    var stopped_session = stopped_pairing["session"];
    var sleeping = (await phone("suspend_app_control", {"session": stopped_session, "app_control_epoch": stopped_pairing["app_control_epoch"]}));
    if (truth(resume_first)) {
      assert(truth((await phone("resume_app_control", {"session": stopped_session, "app_control_epoch": sleeping["app_control_epoch"]}))["app_control"] === true), "Transport assertion 1636");
    }
    (await phone("disconnect", {"session": stopped_session}));
    (await phone("resume_app_control", {"session": stopped_session, "app_control_epoch": sleeping["app_control_epoch"], "expected": 401}));
    assert(truth(eq((await call(one, "mode")), {"connected": false, "allowed_modes": [], "user_requests_supported": false})), "Transport assertion 1639");
  }
  var unadmitted = (await phone("session", {"targets": ["android"], "app_control": false}));
  var session = unadmitted["session"];
  assert(truth((unadmitted["app_control"] === false && !contains(unadmitted, "app_control_epoch"))), "Transport assertion 1642");
  (await phone("resume_app_control", {"session": stopped_session, "app_control_epoch": sleeping["app_control_epoch"], "expected": 401}));
  (await phone("resume_app_control", {"session": session, "app_control_epoch": sleeping["app_control_epoch"], "expected": 409}));
  (await phone("suspend_app_control", {"session": session, "app_control_epoch": 1, "expected": 409}));
  assert(truth(!contains((await call(one, "mode")), "app_control")), "Transport assertion 1646");
  (await phone("disconnect", {"session": session}));
  // Recovered prior authorization can open dormant while the OS service rebinds.
  (await phone("session", {"targets": ["android"], "app_control_suspended": true, "expected": 400}));
  (await phone("session", {"targets": ["android"], "app_control": false, "app_control_suspended": true, "expected": 400}));
  (await phone("session", {"targets": ["termux"], "app_control": true, "app_control_suspended": true, "expected": 400}));
  for (var invalid of [null, 1, "true"]) {
    (await phone("session", {"targets": ["android"], "app_control": true, "app_control_suspended": invalid, "expected": 400}));
  }
  (await post(device, "/phone/session", {"targets": ["android"], "app_control": true, "app_control_suspended": true}, "a", undefined, 401));
  assert(truth(eq((await call(one, "mode")), {"connected": false, "allowed_modes": [], "user_requests_supported": false})), "Transport assertion 1656");
  var pairing = (await phone("session", {"targets": ["android"], "app_control": true, "app_control_suspended": true}));
  var session = pairing["session"];
  assert(truth((pairing["app_control"] === false && eq(pairing["app_control_epoch"], 1))), "Transport assertion 1659");
  var before = (await call(one, "mode"));
  assert(truth(!contains(before, "app_control")), "Transport assertion 1661");
  (await call(one, "ui", {"action": "snapshot"}, true));
  (await call(one, "ui", {"action": "browser_open", "url": "https://fixture.example"}, true));
  (await phone("suspend_app_control", {"session": session, "app_control_epoch": 1, "expected": 409}));
  var selected = (await call(one, "cd", {"mode": "android", "path": "/"}));
  assert(truth(eq((await phone("poll", {"session": session}))["request"]["id"], selected["id"])), "Transport assertion 1666");
  (await phone("claim", {"session": session, "id": selected["id"]}));
  (await phone("result", {"session": session, "id": selected["id"], "outcome": "completed", "file_result": {"uid": 10238, "op": "cd", "status": "ok", "cwd": "/"}}));
  var resumed = {"app_control": true, "app_control_epoch": 2};
  assert(truth(eq((await phone("resume_app_control", {"session": session, "app_control_epoch": 1})), resumed)), "Transport assertion 1671");
  assert(truth(eq((await phone("resume_app_control", {"session": session, "app_control_epoch": 1})), resumed)), "Transport assertion 1672");
  var after = (await call(one, "mode"));
  assert(truth((after["app_control"] === true && eq(after["request_scope"], before["request_scope"]))), "Transport assertion 1674");
  var relative = (await call(two, "read", {"path": "notes.txt", "ctx": selected["ctx"]}));
  assert(truth(eq((await phone("poll", {"session": session}))["request"]["id"], relative["id"])), "Transport assertion 1676");
  (await cancel(two, {"id": relative["id"]}));
  (await share_controls("snapshot", "cross_app_snapshot", app_report));
  (await phone("disconnect", {"session": session}));
  // A lost submission reply is recovered through a fresh MCP session without starting another process.
  var session = (await phone("session", {"targets": ["android"], "process_modes": ["android"]}))["session"];
  var metadata = (await call(one, "mode"));
  var [scope, issued_at] = [metadata["request_scope"], metadata["request_time"]];
  assert(truth((Number.isInteger(issued_at) && eq(size(scope), 32) && !eq(scope, session))), "Transport assertion 1685");
  function request_key(timestamp = issued_at) {
    return [scope, String(timestamp), randomBytes(32).toString("hex")].join(".");
  }
  var agent = "/root/council_state-4";
  for (var invalid_agent of [null, false, "", " padded", "padded ", "bad\nlabel", "bad‮label", "x".repeat(65)]) {
    (await call(one, "exec", {...command, "mode": "android", "agent": invalid_agent}, true));
  }
  assert(truth(eq((await call(one, "exec", {...command, "mode": "root", "agent": "root"}, true)), "Target is not enabled for this phone session")), "Transport assertion 1695");
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 1696");
  var key = request_key();
  var args = {...command, "mode": "android", "agent": agent, "request_key": key, "cancel_continuation": true};
  (await post(mcp, "/mcp", {"jsonrpc": "2.0", "id": 11000, "method": "tools/call", "params": {"name": "exec", "arguments": args}}, "a", one, undefined, true));
  var queued = (await phone("poll", {"session": session}))["request"];
  var expected = process_start(command, "android", queued["id"]);
  expected["process"]["agent"] = agent;
  assert(truth(eq(queued, expected)), "Transport assertion 1706");
  var new_client = (await connect());
  assert(truth(eq((await call(new_client, "job", {"id": queued["id"]}, true)), "Unknown request")), "Transport assertion 1708");
  var recovered = (await call(new_client, "exec", {...Object.fromEntries(Array.from(Object.entries(args)).reverse())}));
  assert(truth((eq(recovered["id"], queued["id"]) && eq(recovered["outcome"], "queued"))), "Transport assertion 1710");
  assert(truth(eq(setOf(recovered), new Set(["id", "outcome", "run", "receipt_proof", "cancel_proof"]))), "Transport assertion 1711");
  assert(truth(eq((await call(new_client, "exec", args)), recovered)), "Transport assertion 1712");
  assert(truth(eq((await call(new_client, "exec", {...args, "argv": ["different"]}, true)), "Request key was used with different arguments or tool")), "Transport assertion 1713");
  assert(truth(eq((await call(new_client, "exec", {...args, "agent": "Other Agent"}, true)), "Request key was used with different arguments or tool")), "Transport assertion 1714");
  assert(truth(eq((await call(new_client, "exec", {...args, "cancel_continuation": false}, true)), "Request key was used with different arguments or tool")), "Transport assertion 1715");
  (await call(new_client, "cd", {"mode": "android", "path": "/", "request_key": key}, true));
  (await phone("claim", {"session": session, "id": queued["id"]}));
  var frame = output_frame(queued["id"], 10238, undefined, {"running": true, "output_closed": false, "exit_code": null});
  (await phone("result", {"session": session, "id": queued["id"], "outcome": "completed", "process_result": frame}));
  assert(truth(eq((await call(new_client, "exec", args)), recovered)), "Transport assertion 1720");
  assert(truth(eq((await call(new_client, "job", {"id": recovered["id"], "receipt_proof": recovered["receipt_proof"]})), {"id": queued["id"], "outcome": "completed", "process_result": frame})), "Transport assertion 1721");
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 1724");
  assert(truth(!contains((await call(new_client, "mode")), "request_key")), "Transport assertion 1725");
  var other = (await call(new_client, "exec", {...command, "mode": "android", "agent": "Other Agent"}));
  assert(truth(eq((await call(one, "job", {"id": other["id"]}, true)), "Unknown request")), "Transport assertion 1728");
  var expected_other = process_start(command, "android", other["id"]);
  expected_other["process"]["agent"] = "Other Agent";
  assert(truth(eq((await phone("poll", {"session": session}))["request"], expected_other)), "Transport assertion 1731");
  assert(truth(eq((await cancel(new_client, {"id": other["id"]}))["outcome"], "cancelled")), "Transport assertion 1732");
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 1733");
  for (var [tool, parameters] of [["cd", {"mode": "android", "path": "/"}], ["interact", {"run": recovered["run"], "op": "read", "cursor": 0}], ["read", {...read, "mode": "android"}], ["write", {...write, "mode": "android"}], ["patch", {...patch, "mode": "android"}], ["ui", {"action": "show_controls"}]]) {
    var parameters = {...parameters, "request_key": request_key(), "cancel_continuation": true};
    var original = (await call(one, tool, parameters));
    assert(truth(eq((await call(new_client, tool, parameters)), original)), "Transport assertion 1745");
    if (truth(eq(tool, "read"))) {
      assert(truth(eq((await call(new_client, "write", {...write, "mode": "android", "request_key": parameters["request_key"]}, true)), "Request key was used with different arguments or tool")), "Transport assertion 1747");
    }
    var pending = (await phone("poll", {"session": session}))["request"];
    assert(truth((eq(pending["id"], original["id"]) && !contains(JSON.stringify(pending), parameters["request_key"]))), "Transport assertion 1750");
    assert(truth(eq((await cancel(new_client, Object.fromEntries(Array.from(["id", "cancel_proof"]).map((field) => [field, original[field]]))))["outcome"], "cancelled")), "Transport assertion 1751");
    assert(truth(eq((await call(new_client, tool, parameters)), original)), "Transport assertion 1752");
    assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 1753");
  }
  for (var stamp of [(issued_at - 300), (issued_at + 60)]) {
    assert(truth(eq((await call(new_client, "exec", {...args, "request_key": request_key(stamp)}, true)), "Request key has expired or is from the future")), "Transport assertion 1756");
  }
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 1757");
  (await phone("disconnect", {"session": session}));
  assert(truth(!contains((await call(new_client, "mode")), "request_scope")), "Transport assertion 1759");
  (await call(new_client, "exec", args, true));
  var session = (await phone("session", {"targets": ["android"], "process_modes": ["android"]}))["session"];
  assert(truth(!eq((await call(new_client, "mode"))["request_scope"], scope)), "Transport assertion 1762");
  assert(truth(eq((await call(new_client, "exec", args, true)), "Request key belongs to another phone pairing")), "Transport assertion 1763");
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 1764");
  (await phone("disconnect", {"session": session}));
  // Device-side recovery may retry polls and exact results, never an ambiguous claim.
  var session = (await phone("session", {"targets": ["android"], "process_modes": ["android"]}))["session"];
  var recovery_command = {"executable": "/system/bin/sh", "argv": ["-c", "echo synthetic"], "cwd": "/"};
  var lost_claim = (await call(one, "exec", {...recovery_command, "mode": "android"}));
  (await post(device, "/phone/poll", {"session": session}, "b", undefined, undefined, true));
  var offer = (await phone("poll", {"session": session}))["request"];
  assert(truth(eq(offer["id"], lost_claim["id"])), "Transport assertion 1773");
  assert(truth(eq((await phone("poll", {"session": session}))["request"], offer)), "Transport assertion 1774");
  (await post(device, "/phone/claim", {"session": session, "id": lost_claim["id"]}, "b", undefined, undefined, true));
  (await phone("claim", {"session": session, "id": lost_claim["id"], "expected": 409}));
  // No dispatch acknowledgement reached the app; authenticated cancellation settles the claim.
  var cancel_receipt = {"session": session, "id": lost_claim["id"], "outcome": "cancelled", "process_generation": offer["process_generation"]};
  (await post(device, "/phone/result", cancel_receipt, "b", undefined, undefined, true));
  (await phone("result", {...cancel_receipt}));
  assert(truth(eq((await call(one, "job", {"id": lost_claim["id"]}))["outcome"], "cancelled")), "Transport assertion 1782");
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 1783");
  var lost_result = (await call(one, "exec", {...recovery_command, "mode": "android"}));
  var offer = (await phone("poll", {"session": session}))["request"];
  assert(truth(eq(offer["id"], lost_result["id"])), "Transport assertion 1787");
  (await phone("claim", {"session": session, "id": lost_result["id"]}));
  var frame = output_frame(lost_result["id"], 10238, "one execution");
  var receipt = {"session": session, "id": lost_result["id"], "outcome": "completed", "process_generation": offer["process_generation"], "process_result": frame};
  (await post(device, "/phone/result", receipt, "b", undefined, undefined, true));
  (await phone("result", {...receipt}));
  var changed = {...receipt, "process_result": output_frame(lost_result["id"], 10238, "different result")};
  (await phone("result", {"expected": 409, ...changed}));
  (await post(device, "/phone/result", receipt, "a", undefined, 401));
  assert(truth(eq((await call(one, "job", {"id": lost_result["id"]}))["process_result"], frame)), "Transport assertion 1797");
  assert(truth((await phone("poll", {"session": session}))["request"] === null), "Transport assertion 1798");
  (await phone("disconnect", {"session": session}));
  // Termux I/O diagnostics cross only the authenticated result and receipt routes.
  var session = (await phone("session", {"targets": ["termux"], "process_modes": ["termux"]}))["session"];
  async function claimed_termux_read() {
    var started = (await begin("termux"));
    assert(truth(eq((await phone("poll", {"session": session}))["request"]["id"], started["id"])), "Transport assertion 1807");
    (await phone("claim", {"session": session, "id": started["id"]}));
    var frame = output_frame(started["id"], 10533, undefined, {"running": true, "output_closed": false, "exit_code": null});
    (await phone("result", {"session": session, "id": started["id"], "outcome": "completed", "process_result": frame}));
    var read = (await interact(one, started, "read", {"cursor": 0, "receipt_continuation": true}));
    assert(truth(eq((await phone("poll", {"session": session}))["request"]["id"], read["id"])), "Transport assertion 1812");
    (await phone("claim", {"session": session, "id": read["id"]}));
    return [started, read];
  }
  var [pending_run, pending_read] = (await claimed_termux_read());
  var pending_result = {"runner_id": pending_run["id"], "uid": 10533, "type": "error", "error": "read_pending"};
  (await phone("result", {"session": session, "id": pending_read["id"], "outcome": "completed", "process_result": pending_result}));
  assert(truth(eq((await call(one, "job", {"id": pending_read["id"]})), {"id": pending_read["id"], "outcome": "completed", "process_result": pending_result})), "Transport assertion 1820");
  var resumed = (await interact(one, pending_run, "read", {"cursor": 0, "receipt_continuation": true}));
  assert(truth(eq((await phone("poll", {"session": session}))["request"]["id"], resumed["id"])), "Transport assertion 1824");
  (await phone("claim", {"session": session, "id": resumed["id"]}));
  var resumed_result = output_frame(pending_run["id"], 10533, "actual", {"type": "read", "running": true, "output_closed": false, "exit_code": null});
  (await phone("result", {"session": session, "id": resumed["id"], "outcome": "completed", "process_result": resumed_result}));
  assert(truth(eq((await call(one, "job", {"id": resumed["id"]}))["process_result"], resumed_result)), "Transport assertion 1829");
  var [_, errored] = (await claimed_termux_read());
  var [_, retired] = (await claimed_termux_read());
  var diagnostic = {"source": "phone", "phase": "read_header", "cause": "deadline", "elapsed_ms": 2000};
  var report = {"session": session, "id": errored["id"], "outcome": "unknown", "process_generation": 0, "process_io_failure": diagnostic};
  (await post(device, "/phone/result", report, "a", undefined, 401));
  (await phone("result", {"expected": 400, ...{...report, "process_io_failure": {"source": "generation_advanced"}}}));
  (await phone("result", {"expected": 400, ...{...report, "process_io_failure": {...diagnostic, "extra": true}}}));
  (await post(device, "/phone/result", report, "b", undefined, undefined, true));
  (await phone("result", {...report}));
  (await phone("result", {"expected": 409, ...{...report, "process_io_failure": {...diagnostic, "elapsed_ms": 1999}}}));
  (await phone("result", {"expected": 409, ...Object.fromEntries(Array.from(Object.entries(report)).filter(([key, value]) => !eq(key, "process_io_failure")).map(([key, value]) => [key, value]))}));
  (await call(two, "job", {"id": errored["id"]}, true));
  (await call(two, "job", {"id": errored["id"], "receipt_proof": "f".repeat(64)}, true));
  assert(truth(eq((await call(two, "job", {"id": errored["id"], "receipt_proof": errored["receipt_proof"]})), {"id": errored["id"], "outcome": "unknown", "process_io_failure": diagnostic})), "Transport assertion 1845");
  assert(truth((await phone("poll", {"session": session, "process_generation": 1}))["request"] === null), "Transport assertion 1848");
  (await phone("result", {"expected": 409, ...{...report, "id": retired["id"]}}));
  assert(truth(eq((await call(one, "job", {"id": retired["id"]})), {"id": retired["id"], "outcome": "unknown", "process_io_failure": {"source": "generation_advanced"}})), "Transport assertion 1850");
  (await phone("disconnect", {"session": session}));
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
  assert(process.argv.length === 4 || process.argv.length === 5,
    'Usage: node transport.mjs MCP_LOOPBACK_ADDRESS PHONE_LOOPBACK_ADDRESS [STORE]');
  await runTransport(...process.argv.slice(2));
}
