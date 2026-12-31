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
function fixture({pairing,stale=false,storageFailure=false}={}){
 const persisted={...(pairing===undefined?{}:{controlPairing:pairing})};
 const alarm=new Set(stale?['reconnect']:[]),counts={create:0,clear:0,pairReads:0,profileWrites:0,reloads:0,opened:0,hello:0};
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
   async set(value){if(Object.hasOwn(value,'profile_id'))counts.profileWrites++;Object.assign(persisted,structuredClone(value))}
  }},
  runtime:{id:'fixture-extension',getManifest:()=>({version:'fixture'}),getURL:name=>'chrome-extension://fixture-extension/'+name,onStartup,onMessage,reload(){counts.reloads++}},
  action:{onClicked:onAction},debugger:{onEvent:hook(),onDetach:hook()},tabs:{onRemoved:hook()},webNavigation:{onCommitted:hook()},
  alarms:{onAlarm,async create(name,opts){assert.equal(name,'reconnect');assert.equal(opts.delayInMinutes,0.5);counts.create++;alarm.add(name)},
   async clear(name){assert.equal(name,'reconnect');counts.clear++;return alarm.delete(name)}}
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
 async function savePair(){
  const response=await new Promise(resolve=>onMessage.fire({type:'bridge-pair',pairing:pair},
   {id:chrome.runtime.id,url:chrome.runtime.getURL('popup.html')},resolve));
  assert.equal(response.value?.ok,true,JSON.stringify(response));assert.deepEqual(persisted.controlPairing,pair);
  const reload=[...timers.entries()].filter(([,t])=>t.ms===150);assert.equal(reload.length,1);
  reload[0][1].fn();timers.delete(reload[0][0]);assert.equal(counts.reloads,1);
 }
 return {counts,alarm,sockets,settle,waitFor,wake,authenticate,savePair,onStartup,onAction,persisted,activityTransitions};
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
