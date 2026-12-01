// Run against the independent, authenticated ephemeral listeners from transport.rs.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';
import { post } from './transport.mjs';

const [mcp, device] = process.argv.slice(2);
let rpcId = 0;
async function tool(name, args, error = false) {
  const [reply] = await post(mcp, '/mcp', { jsonrpc: '2.0', id: ++rpcId, method: 'tools/call',
    params: { name, arguments: args } }, 'a', true);
  assert.equal(reply.result.isError === true, error, reply.result.content[0].text.slice(0, 256));
  return error ? reply.result.content[0].text : JSON.parse(reply.result.content[0].text);
}
const send = (op, args = {}, error = false) => tool('mcp', {source:'sites', tool:op, arguments:args}, error);
const endpoint = async (path, payload, status = 200) =>
  (await post(device, '/phone/' + path, payload, 'b', null, status))[0];

const catalog = await tool('mcp_get', {name:'sites', show_tools:true});
assert.deepEqual(catalog.tools.map(t => t.name), ['list','read','put','remove']);
assert.match(await send('list', {}, true), /disconnect/i);
let session = (await endpoint('session', {targets:['termux']})).session;
assert.match(await send('list', {}, true), /target is not enabled/i);
assert.equal((await endpoint('poll', {session})).request, null);
await endpoint('disconnect', {session});
session = (await endpoint('session', {targets:['android']})).session;

const id = 'example';
const origin = 'https://' + '5'.repeat(32) + '-control-app.invalid';
const title = '"'.repeat(256);
const html = '\0'.repeat(32768);
const sha256 = createHash('sha256').update(html).digest('hex');
assert.match(await send('put', {id,title,html:html+'x'}, true), /32768/);
assert.match(await send('put', {id:'../example',title,html:'x'}, true), /mini-site ID/);
assert.match(await send('read', {id,offset:1.5}, true), /Invalid/);
assert.match(await send('list', {after:null}, true), /null/);
assert.match(await send('remove', {id,url:'https://example.org'}, true), /Invalid/);
assert.equal((await endpoint('poll', {session})).request, null);

async function roundTrip(op, args, result, invalid = []) {
  const ticket = await send(op, args);
  const req = (await endpoint('poll', {session})).request;
  const wire = op === 'read' ? {offset:0, ...args} : args;
  assert.deepEqual(req, {id:ticket.id, target:'android', action:'site_request', site_request:{op,...wire}});
  assert(Buffer.byteLength(JSON.stringify({request:req})) <= 256 * 1024);
  const base = {session,id:ticket.id,outcome:'completed'};
  await endpoint('result', {...base,site_result:result}, 409);
  await endpoint('claim', {session,id:ticket.id});
  for (const bad of invalid) await endpoint('result', {...base,site_result:bad}, 400);
  const packet = {...base,site_result:result};
  assert(Buffer.byteLength(JSON.stringify(packet)) <= 32 * 1024);
  await endpoint('result', packet);
  await endpoint('result', packet);
  const receipt = await tool('job', {id:ticket.id, receipt_proof:ticket.receipt_proof});
  assert.deepEqual(receipt.site_result, result);
}

await roundTrip('put', {id,title,html}, {op:'put',id,title}, [{op:'put',id:'different',title}]);
const rows = Array.from({length:16}, (_, i) => ({id:'site-'+String(i).padStart(2,'0'),title}));
const list = {op:'list',sites:rows,next_after:'site-15'};
await roundTrip('list', {}, list, [{...list, next_after:'elsewhere'}, {...list,sites:[...rows, rows[0]]}]);
await roundTrip('list', {after:'site-15'}, {op:'list',sites:[{id:'site-16',title}],next_after:null},
  [{op:'list',sites:[rows[15]],next_after:null}]);
const first = {op:'read',id,title,html:html.slice(0,4096),sha256,origin,offset:0,total_bytes:32768,next_offset:4096};
await roundTrip('read', {id}, first, [{...first,origin:'https://elsewhere.invalid'},
  {...first,origin:origin+'/'}, {...first,html:first.html+'x',next_offset:4097}, {...first,next_offset:4095}]);
await roundTrip('read', {id,offset:28672}, {...first,offset:28672,next_offset:null}, [first]);
await roundTrip('remove', {id}, {op:'remove',id,removed:true});
await roundTrip('read', {id}, {op:'error',error:'not_found'});

const script = tool('js', {code:`
  const receipts = [];
  for (const submit of [
    () => tools.sites.put({id:"example",title:"Demo",html:"<p>Hello</p>"}),
    () => tools.sites.list(), () => tools.sites.read({id:"example"}), () => tools.sites.remove({id:"example"})
  ]) receipts.push((await tools.wait(await submit())).site_result);
  return receipts;
`});
const expected = [
  {op:'put',id,title:'Demo'},
  {op:'list',sites:[{id,title:'Demo'}],next_after:null},
  {...first,title:'Demo',html:'<p>Hello</p>',total_bytes:12,next_offset:null,
    sha256:createHash('sha256').update('<p>Hello</p>').digest('hex')},
  {op:'remove',id,removed:true},
];
const phone = async () => {
  for (const result of expected) {
    const deadline = Date.now() + 8000;
    let req;
    while (!(req = (await endpoint('poll', {session})).request)) {
      assert(Date.now() < deadline, 'Timed out waiting for scripted site operation');
      await delay(10);
    }
    assert.equal(req.site_request.op,result.op);
    await endpoint('claim', {session,id:req.id});
    await endpoint('result', {session,id:req.id,outcome:'completed',site_result:result});
  }
};
const [answer] = await Promise.all([script, phone()]);
assert.deepEqual(answer.result, expected);
await endpoint('disconnect', {session});

// A plain bearer caller has no conversation metadata. Keep its synchronous script alive
// across a pairing replacement; the old script must not write to the new phone.
session = (await endpoint('session', {targets:['android']})).session;
const stale = tool('js', {code:`
  const old = (await tools.mode()).request_scope;
  const queued = await tools.sites.list();
  try { await tools.wait(queued); } catch (_) {}
  let current;
  do { current = await tools.mode(); } while (!current.connected || current.request_scope === old);
  return await tools.sites.put({id:"late",title:"Late",html:"x"});
`}, true);
const replace = async () => {
  const deadline = Date.now() + 8000;
  while (!(await endpoint('poll', {session})).request) {
    assert(Date.now() < deadline, 'Timed out waiting for the old script');
    await delay(10);
  }
  await endpoint('disconnect', {session});
  session = (await endpoint('session', {targets:['android']})).session;
};
const [failure] = await Promise.all([stale, replace()]);
assert.match(failure, /phone pairing.*ended/i);
assert.equal((await endpoint('poll', {session})).request, null);
await endpoint('disconnect', {session});
