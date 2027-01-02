// Actual whole worker.js with actual connection.js and userscript-controls.js.
// Other imports and Chrome API scheduling are modeled, not live Chromium.
// Real WebCrypto HMAC and synthetic peer messages; no socket or network.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {createContext,runInContext} from 'node:vm';
import {webcrypto} from 'node:crypto';
import {setImmediate} from 'node:timers/promises';
import {test} from 'node:test';
const read=name=>readFileSync(new URL('../'+name,import.meta.url),'utf8');
const key='fixture-key-'.repeat(4),pair={port:4123,key};
const challenge='fixture-challenge';
const enc=s=>new TextEncoder().encode(s);
const b64=b=>Buffer.from(b).toString('base64');
function event(){const handlers=[];return {addListener(f){handlers.push(f)},fire(...args){for(const fn of handlers)fn(...args)}}}
function fixture({pairing,stale=false,storageFailure=false,past=false,pauseGet=false,alarmReadFailure=false,pauseCreate=false,pauseClear=false,clearFailAt=0,pairSaveFailure=false}={}){
 const persisted={...(pairing===undefined?{}:{controlPairing:pairing})};
 const alarm=new Set(stale?['reconnect']:[]),counts={create:0,clear:0,get:0,pairReads:0,pairWrites:0,profileWrites:0,reloads:0,opened:0,hello:0};
 let scheduledTime=Date.now()+(past?-30000:30000),resumeGet,resumeCreate,resumeClear;
 const getGate=pauseGet?new Promise(resolve=>resumeGet=resolve):null;
 const createGate=pauseCreate?new Promise(resolve=>resumeCreate=resolve):null;
 const clearGate=pauseClear?new Promise(resolve=>resumeClear=resolve):null;
 let failRead=storageFailure,context,clockId=0;
 const timers=new Map(),sockets=[],activityTransitions=[];
 const onAlarm=event(),onStartup=event(),onAction=event(),onMessage=event(),hook=()=>event();
 class FakeSocket {
  static OPEN=1;
  constructor(url){assert.equal(url,'ws://127.0.0.1:4123/control');this.readyState=FakeSocket.OPEN;sockets.push(this);counts.opened++}
  async receive(v){assert.equal(this.readyState,FakeSocket.OPEN);await this.onmessage({data:JSON.stringify(v)})}
  close(){if(this.readyState===FakeSocket.OPEN){this.readyState=3;this.onclose?.()}}
  send(s){const v=JSON.parse(s);if(v.nonce&&v.proof){this.auth=v;return}
   if(v.hello){counts.hello++;assert.equal(typeof v.profile_id,'string');return}
   if(v.heartbeat===true)return;
   throw Error('Unexpected fixture socket frame');
  }
 }
 const chrome={
  storage:{local:{
   async get(name){if(name==='controlPairing'){counts.pairReads++;if(failRead){failRead=false;throw Error('fixture storage unavailable')}}
    assert(['controlPairing','profile_id'].includes(name));return Object.hasOwn(persisted,name)?{[name]:structuredClone(persisted[name])}:{}},
   async set(value){if(Object.hasOwn(value,'controlPairing')){counts.pairWrites++;if(pairSaveFailure)throw Error('fixture pairing save unavailable')}if(Object.hasOwn(value,'profile_id'))counts.profileWrites++;Object.assign(persisted,structuredClone(value))}
  }},
  runtime:{id:'fixture-extension',getManifest:()=>({version:'fixture'}),getURL:name=>'chrome-extension://fixture-extension/'+name,onStartup,onMessage,reload(){counts.reloads++}},
  action:{onClicked:onAction},debugger:{onEvent:hook(),onDetach:hook()},tabs:{onRemoved:hook()},webNavigation:{onCommitted:hook()},
  alarms:{onAlarm,async create(name,opts){assert.equal(name,'reconnect');assert.equal(opts.delayInMinutes,0.5);counts.create++;if(createGate)await createGate;scheduledTime=Date.now()+30000;alarm.add(name)},
   async get(name){assert.equal(name,'reconnect');counts.get++;if(alarmReadFailure)throw Error('fixture alarm read unavailable');if(getGate)await getGate;return alarm.has(name)?{name,scheduledTime}:undefined},
   async clear(name){assert.equal(name,'reconnect');counts.clear++;if(counts.clear===clearFailAt)throw Error('fixture alarm clear unavailable');if(clearGate)await clearGate;return alarm.delete(name)}}
 };
 const globals={chrome,crypto:webcrypto,WebSocket:FakeSocket,TextEncoder,URL,btoa,atob,console,
  BezierEasing:()=>x=>x,createRecoveryGate:()=>({ready:Promise.resolve(),state:()=>({restricted:false})}),
  createBridgeActivity:()=>({ready:Promise.resolve(),state:()=>({current:null}),connection:v=>activityTransitions.push(v)}),
  actionLifecycleState:()=>({active:[],pending_closes:[],blocked:false}),bridgePlatformBusy:()=>false,
  managedUserScripts:{prepareExtensionReload:async()=>{},resumeExtensionReload:async()=>{}},
  tabTests:{active:async()=>false},
  evaluationQuarantines:new Map(), // evaluation.js exact modeled empty idle state
  setTimeout(fn,ms){const id=++clockId;timers.set(id,{fn,ms});return id},
  clearTimeout(id){timers.delete(id)},setInterval(){return ++clockId},clearInterval(){},
  importScripts(...names){for(const name of names)if(name==='connection.js'||name==='userscript-controls.js')
    runInContext(read(name),context,{filename:name})}
 };
 context=createContext(globals);
 runInContext(read('worker.js'),context,{filename:'worker.js'});
 const settle=async()=>{for(let i=0;i<6;i++)await setImmediate()};
 async function waitFor(predicate){for(let i=0;i<80;i++){if(predicate())return;await setImmediate();}assert(predicate(),'fixture asynchronous boundary unobserved')}
 async function wake(){assert(alarm.delete('reconnect'),'expected real scheduled one-shot');onAlarm.fire({name:'reconnect'});await settle()}
 async function authenticate(socket){
  await socket.receive({challenge});assert(socket.auth);
  const secret=await webcrypto.subtle.importKey('raw',enc(key),{name:'HMAC',hash:'SHA-256'},false,['sign','verify']);
  assert(await webcrypto.subtle.verify('HMAC',secret,Buffer.from(socket.auth.proof,'base64'),enc('extension:'+challenge+':'+socket.auth.nonce)));
  const proof=b64(await webcrypto.subtle.sign('HMAC',secret,enc('cli:'+challenge+':'+socket.auth.nonce)));
  await socket.receive({proof});await waitFor(()=>counts.hello>0);
 }
 function requestPair(type='bridge-pair',value=pair){
  return new Promise(resolve=>onMessage.fire({type,...(type==='bridge-pair'?{pairing:value}:{})},
   {id:chrome.runtime.id,url:chrome.runtime.getURL('popup.html')},resolve));
 }
 async function savePair(type='bridge-pair'){
  const response=await requestPair(type);
  assert.equal(response.value?.ok,true,JSON.stringify(response));assert.deepEqual(persisted.controlPairing,pair);
  const reload=[...timers.entries()].filter(([,t])=>t.ms===150);assert.equal(reload.length,1);
  reload[0][1].fn();timers.delete(reload[0][0]);assert.equal(counts.reloads,1);
 }
 return {counts,alarm,sockets,settle,waitFor,wake,authenticate,savePair,requestPair,onStartup,onAction,persisted,activityTransitions,resumeGet,resumeCreate,resumeClear};
}
test('unpaired boot clears stale reconnect and no periodic or profile work',async()=>{
 const f=fixture({stale:true});await f.settle();
 assert.equal(f.counts.create,0);assert.equal(f.counts.opened,0);assert.equal(f.counts.profileWrites,0);
 assert.equal(f.alarm.has('reconnect'),false);assert.equal(f.counts.pairReads,1);
 f.onStartup.fire();await f.settle();assert.equal(f.counts.pairReads,2);
 f.onAction.fire();await f.settle();assert.equal(f.counts.pairReads,3);
 assert.equal(f.counts.create,0);assert.equal(f.counts.opened,0);
});
test('malformed saved pairing is same settled prerequisite',async()=>{
 for(const pairing of [{port:0,key},{port:4123,key:'short'},{port:'4123',key}]){
  const f=fixture({pairing,stale:true});await f.settle();
  assert.equal(f.counts.create,0);assert.equal(f.counts.opened,0);assert.equal(f.alarm.size,0);
  assert.equal(f.counts.profileWrites,0);
 }
});
test('transient pairing storage error retains ordinary retry and recovers',async()=>{
 const f=fixture({pairing:pair,storageFailure:true});await f.settle();
 assert.equal(f.counts.create,1);assert.equal(f.counts.opened,0);
 await f.wake();await f.waitFor(()=>f.sockets.length===1);await f.authenticate(f.sockets[0]);
 assert.equal(f.counts.profileWrites,1);assert.equal(f.counts.hello,1);assert.equal(f.alarm.size,0);
});
test('paired unreachable transport retries and original disconnect re-arms',async()=>{
 const f=fixture({pairing:pair});await f.waitFor(()=>f.sockets.length===1);
 f.sockets[0].close();await f.settle();assert.equal(f.counts.create,1);
 await f.wake();await f.waitFor(()=>f.sockets.length===2);await f.authenticate(f.sockets[1]);
 assert.equal(f.counts.hello,1);assert.equal(f.alarm.size,0);assert.equal(f.counts.profileWrites,1);
 f.sockets[1].close();await f.settle();assert.equal(f.counts.create,2);assert(f.alarm.has('reconnect'));
});
test('actual authorized popup pairing save reloads worker and connects',async()=>{
 const old=fixture();await old.settle();assert.equal(old.alarm.size,0);
 await old.savePair();
 // A new MV3 worker boots from the exact saved pairing.
 const next=fixture({pairing:old.persisted.controlPairing});await next.waitFor(()=>next.sockets.length===1);
 await next.authenticate(next.sockets[0]);assert.equal(next.counts.hello,1);
 assert.equal(next.counts.create,0);assert.equal(next.alarm.size,0);
});
test('autonomous worker boots retain future retry with zero extra connection or profile work',async()=>{
 const boots=[];
 for(let i=0;i<8;i++){const f=fixture({pairing:pair,stale:true});await f.settle();boots.push(f);}
 // A host absent for the entire retry window closes each attempted socket.
 for(const f of boots){for(const socket of f.sockets)socket.close();await f.settle();}
 const opened=boots.reduce((n,f)=>n+f.counts.opened,0),created=boots.reduce((n,f)=>n+f.counts.create,0);
 console.log('autonomous pending-alarm boots='+boots.length+' synthetic_socket_opens='+opened+' alarm_replacements='+created);
 assert.equal(opened,0);assert.equal(created,0);
 for(const f of boots){assert.equal(f.counts.profileWrites,0);assert(f.alarm.has('reconnect'));}
 const f=boots[7];await f.wake();await f.waitFor(()=>f.sockets.length===1);await f.authenticate(f.sockets[0]);
 assert.equal(f.counts.hello,1);assert.equal(f.alarm.size,0);
});
test('future-alarm boot does not delay explicit startup, action or due during the pending lookup',async()=>{
 for(const trigger of ['startup','action','due']){
  const f=fixture({pairing:pair,stale:true,pauseGet:true});await f.waitFor(()=>f.counts.get===1);
  if(trigger==='startup')f.onStartup.fire();else if(trigger==='action')f.onAction.fire();else await f.wake();
  f.resumeGet();await f.waitFor(()=>f.sockets.length===1);await f.authenticate(f.sockets[0]);
  assert.equal(f.counts.hello,1);assert.equal(f.alarm.size,0);assert.equal(f.counts.create,0);
 }
});
test('past or unreadable retry alarm does not suppress current admission',async()=>{
 for(const extra of [{past:true},{alarmReadFailure:true}]){
  const f=fixture({pairing:pair,stale:true,...extra});await f.waitFor(()=>f.sockets.length===1);await f.authenticate(f.sockets[0]);
  assert.equal(f.counts.hello,1);
  assert.equal(f.alarm.size,0);
 }
});
test('authorized pairing save and reload retire the old retry before a replacement boot',async()=>{
 for(const type of ['bridge-pair','bridge-reload']){
  const f=fixture({pairing:pair,stale:true});await f.settle();assert.equal(f.counts.opened,0);
  await f.savePair(type);assert.equal(f.alarm.size,0);
  const next=fixture({pairing:f.persisted.controlPairing});await next.waitFor(()=>next.sockets.length===1);await next.authenticate(next.sockets[0]);
  assert.equal(next.counts.hello,1);
 }
});
test('accepted reload clears earlier in-flight alarm mutation and suppresses late retry',async()=>{
 const f=fixture({pairing:pair,pauseCreate:true});await f.waitFor(()=>f.sockets.length===1);f.sockets[0].close();await f.waitFor(()=>f.counts.create===1);
 const reload=f.savePair('bridge-reload');await f.settle();assert.equal(f.counts.reloads,0);
 f.resumeCreate();await reload;assert.equal(f.alarm.size,0);assert.equal(f.counts.reloads,1);
 f.onStartup.fire();await f.settle();assert.equal(f.counts.opened,1);
});
test('explicit handshake retains old retry until hello and later disconnect wins over pending clear',async()=>{
 const f=fixture({pairing:pair,stale:true,pauseClear:true});await f.settle();assert.equal(f.counts.opened,0);
 f.onAction.fire();await f.waitFor(()=>f.sockets.length===1);
 assert(f.alarm.has('reconnect'));assert.equal(f.counts.clear,0);assert.equal(f.counts.hello,0);
 await f.authenticate(f.sockets[0]);await f.waitFor(()=>f.counts.clear===1);
 assert(f.alarm.has('reconnect')); // actual pending API completion, not a missing owner
 f.sockets[0].close();await f.settle();assert.equal(f.counts.create,0);
 f.resumeClear();await f.waitFor(()=>f.counts.create===1);
 assert(f.alarm.has('reconnect'));assert.equal(f.counts.opened,1);
});
test('clear rejection rejects explicit pairing/reload before mutation and restores old retry owner',async()=>{
 for(const type of ['bridge-pair','bridge-reload']){
  const f=fixture({pairing:pair,stale:true,clearFailAt:1});await f.settle();assert.equal(f.counts.opened,0);
  const result=await f.requestPair(type,{port:pair.port,key:'replacement-key-'.repeat(4)});
  assert.match(result.error,/Could not clear the reconnect schedule/);assert.equal(result.value,undefined);
  assert.equal(f.counts.pairWrites,0);assert.equal(f.counts.reloads,0);assert.deepEqual(f.persisted.controlPairing,pair);
  await f.waitFor(()=>f.sockets.length===1);assert(f.alarm.has('reconnect'));
  await f.authenticate(f.sockets[0]);assert.equal(f.counts.hello,1);assert.equal(f.alarm.size,0);
 }
 const unpaired=fixture({clearFailAt:2});await unpaired.settle();assert.equal(unpaired.counts.clear,1);
 const result=await unpaired.requestPair();assert.match(result.error,/Could not clear the reconnect schedule/);await unpaired.settle();
 assert.equal(unpaired.counts.pairWrites,0);assert.equal(unpaired.counts.opened,0);assert.equal(unpaired.counts.create,0);assert.equal(unpaired.counts.reloads,0);assert.equal(unpaired.alarm.size,0);
});
test('pairing save failure after alarm clearance cancels reload and recovers former paired or unpaired state',async()=>{
 const f=fixture({pairing:pair,stale:true,pairSaveFailure:true});await f.settle();
 const result=await f.requestPair('bridge-pair',{port:pair.port,key:'replacement-key-'.repeat(4)});
 assert.match(result.error,/Could not save pairing settings/);assert.equal(f.counts.pairWrites,1);assert.equal(f.counts.reloads,0);assert.deepEqual(f.persisted.controlPairing,pair);
 await f.waitFor(()=>f.sockets.length===1);f.sockets[0].close();await f.waitFor(()=>f.counts.create===1);assert(f.alarm.has('reconnect'));
 const unpaired=fixture({pairSaveFailure:true});await unpaired.settle();const failed=await unpaired.requestPair();assert.match(failed.error,/Could not save pairing settings/);await unpaired.settle();
 assert.equal(unpaired.counts.pairWrites,1);assert.equal(unpaired.counts.opened,0);assert.equal(unpaired.counts.create,0);assert.equal(unpaired.counts.reloads,0);assert.equal(unpaired.alarm.size,0);
});
