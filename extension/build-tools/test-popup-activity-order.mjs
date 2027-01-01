// Exact production activity and popup scripts in deterministic native Node VMs.
// Port and one-off delivery orders are independently controlled; no live browser,
// connection, profile, credentials or network. Not a Chromium layout fixture.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';
import {test} from 'node:test';
import {setImmediate} from 'node:timers/promises';
const read=name=>readFileSync(new URL('../'+name,import.meta.url),'utf8');
const settle=async()=>{for(let i=0;i<5;i++)await setImmediate();};
function hook(){const listeners=[];return {addListener(f){listeners.push(f);},fire(...args){return listeners.map(f=>f(...args));}};}
function deferred(){let resolve,reject;const promise=new Promise((ok,no)=>{resolve=ok;reject=no;});return {promise,resolve,reject};}
function bgFixture(){
 const prefs=deferred(),restoration=deferred(),messages=hook(),connections=hook();
 const counts={badge:0,state:0,writes:0};
 const sender={id:'fixture-extension',url:'chrome-extension://fixture-extension/popup.html'};
 const chrome={
  storage:{local:{get:()=>prefs.promise,set:async()=>{counts.writes++;}}},
  runtime:{id:sender.id,getURL:n=>'chrome-extension://fixture-extension/'+n,onMessage:messages,onConnect:connections},
  commands:{onCommand:hook()},
  action:Object.fromEntries(['setBadgeText','setBadgeBackgroundColor','setTitle'].map(name=>[name,()=>{counts.badge++;}]))
 };
 const recovery={ready:restoration.promise,state(){counts.state++;return {restricted:false};}};
 const result=runInNewContext(read('activity.js')+"\ncreateBridgeActivity({owner:'worker-a',isAttached:()=>false,connect:async()=>{}});",{chrome,recovery,console});
 function viewer(){const rows=[],v={name:'activity-view',sender,onDisconnect:hook(),postMessage(x){rows.push(structuredClone(x));}};
  connections.fire(v);return {rows,disconnect:()=>v.onDisconnect.fire()};}
 function request(type,extra={}){
  return new Promise(resolve=>{assert.deepEqual(messages.fire({type,...extra},sender,resolve),[true]);});
 }
 return {prefs,restoration,result,counts,viewer,request};
}
test('one viewer-local initial snapshot and actual publication revision; no badge churn or duplicate reads',async()=>{
 const f=bgFixture(),early=f.viewer();
 f.result.connection(true);
 assert.equal(f.counts.badge,0);assert.equal(early.rows.length,0);
 f.prefs.resolve({control_paused:true,activity_epoch:7});await settle();
 assert.equal(early.rows.length,0);
 f.restoration.resolve();await f.result.ready;await settle();
 assert.equal(f.counts.badge,3);assert.equal(f.counts.writes,1);assert.equal(early.rows.length,1);
 assert.equal(early.rows[0].paused,true);assert.equal(early.rows[0].connected,true);assert.equal(early.rows[0].viewOwner,'worker-a');
 const earlyRevision=early.rows[0].viewRevision;
 const reads=f.counts.state,late=f.viewer();await settle();
 assert.equal(f.counts.badge,3);assert.equal(f.counts.state,reads+1);assert.equal(late.rows.length,1);assert.equal(early.rows.length,1);
 assert.equal(late.rows[0].viewRevision,earlyRevision);
 const before=f.counts.state;f.result.connection(false);
 assert.equal(f.counts.badge,6);assert.equal(f.counts.state,before+1);assert.equal(late.rows.length,2);assert.equal(early.rows.length,2);
 assert.equal(late.rows[1].viewRevision,earlyRevision+1);
 assert.deepEqual(late.rows[1],early.rows[1]);
 late.disconnect();f.result.connection(true);assert.equal(late.rows.length,2);assert.equal(early.rows.length,3);
 const reply=await f.request('activity-pause',{paused:false});
 assert.equal(reply.value.paused,false);assert.equal(reply.value.viewOwner,'worker-a');assert.equal(reply.value.viewRevision,early.rows.at(-1).viewRevision);
 assert.equal(f.counts.writes,2);
});
function popupFixture(){
 const handlers=new WeakMap();
 function element(){
  return {hidden:false,disabled:false,value:'',dataset:{},attributes:{},textContent:'',
   setAttribute(k,v){this.attributes[k]=v;},addEventListener(t,fn){const h=handlers.get(this)??new Map();h.set(t,[...(h.get(t)??[]),fn]);handlers.set(this,h);},
   replaceChildren(){},focus(){}};
 }
 const elements=new Map([...read('popup.html').matchAll(/\bid="([^"]+)"/g)].map(([,id])=>[id,element()]));
 const get=id=>{const e=elements.get(id);assert(e,id);return e;};
 const document=element(),header=element(),summary=element(),port={onMessage:hook(),onDisconnect:hook()};
 get('pair-settings').querySelector=()=>summary;get('pair-settings').open=true;get('custom-popup').hidden=true;
 document.getElementById=get;document.querySelector=()=>header;
 const pending=[],requests=[],never=new Promise(()=>{});
 const connectionRequests=new Map();
 const chrome={storage:{local:{get:()=>never,set:async()=>{}},onChanged:hook()},runtime:{getManifest:()=>({version:'fixture'}),connect:()=>port,sendMessage(msg){
  requests.push(msg);
  if(msg.type==='activity-pause'){const result=deferred();pending.push(result);return result.promise;}
  if(['bridge-pairing-info','bridge-pair','bridge-reload'].includes(msg.type)){const result=deferred();connectionRequests.set(msg.type,result);return result.promise;}
  if(msg.type==='userscript-manager')return never;
  throw Error('Unexpected popup request: '+msg.type);
 }}};
 runInNewContext(read('popup.js'),{chrome,document,localStorage:{getItem(){throw Error('unexpected fallback');}},console});
 function fire(id,type='click'){const item=get(id);for(const f of handlers.get(item)?.get(type)??[])f({preventDefault(){}});}
 function state(viewRevision,paused,connected,viewOwner='worker-a'){return {viewRevision,viewOwner,paused,connected,recovery:{restricted:false}};}
 return {get,port,requests,pending,connectionRequests,fire,state};
}
test('newer original port state cannot be overwritten by stale, duplicate, foreign or disconnected pause reply',async()=>{
 const f=popupFixture(),g=f.get,send=(...a)=>f.port.onMessage.fire(f.state(...a));
 assert.equal(f.requests.filter(x=>x.type==='activity-state').length,0);
 send(1,false,false);assert.equal(g('connection').textContent,'Disconnected');
 send(0,true,true);assert.equal(g('connection').textContent,'Disconnected');assert.equal(g('control').attributes['aria-checked'],'true');
 send(2,false,true);assert.equal(g('connection').textContent,'Connected');
 f.fire('control');assert.equal(g('control').disabled,true);assert.equal(f.pending.length,1);assert.equal(f.requests.at(-1).paused,true);
 send(3,true,true);send(4,true,false);
 f.pending[0].resolve({value:f.state(3,true,true)});await settle();
 assert.equal(g('connection').textContent,'Disconnected');assert.equal(g('control').attributes['aria-checked'],'false');assert.equal(g('control').disabled,false);
 send(4,false,true);send(99,false,true,'worker-foreign');assert.equal(g('connection').textContent,'Disconnected');
 f.fire('control');assert.equal(f.requests.at(-1).paused,false);assert.equal(g('control').disabled,true);
 f.pending[1].resolve({value:f.state(100,false,true,'worker-foreign')});await settle();
 assert.equal(g('connection').textContent,'Disconnected');assert.equal(g('control').attributes['aria-checked'],'false');
 f.fire('control');f.port.onDisconnect.fire();f.pending[2].resolve({value:f.state(101,false,true)});await settle();
 assert.equal(g('connection').textContent,'Disconnected');assert.equal(g('control').disabled,true);
 assert.equal(g('connection-error').textContent,'Connection view disconnected. Reopen this popup to reconnect.');
});

// Pair/reload and metadata one-off replies are not activity-view ownership.
async function connectedPopup(){
 const f=popupFixture();f.port.onMessage.fire(f.state(1,false,true));
 f.connectionRequests.get('bridge-pairing-info').resolve({value:{port:4123,paired:true}});await settle();
 f.get('cli-port').valueAsNumber=4123;return f;
}
function disconnected(f){
 assert.equal(f.get('connection').textContent,'Disconnected');
 assert.equal(f.get('connection').dataset.problem,'true');
 assert.equal(f.get('connection-error').textContent,'Connection view disconnected. Reopen this popup to reconnect.');
 for(const id of ['control','cli-port','cli-key','pair-submit','bridge-reload'])assert.equal(f.get(id).disabled,true);
}
for(const operation of ['bridge-pair','bridge-reload']){
 for(const result of ['ok','error'])test(`${operation} ${result} cannot overwrite retired connection owner`,async()=>{
  const f=await connectedPopup();
  if(operation==='bridge-pair')f.fire('pair-control','submit');else f.fire('bridge-reload');
  const pending=f.connectionRequests.get(operation);assert(pending);
  f.port.onDisconnect.fire();disconnected(f);
  if(result==='ok')pending.resolve({value:{ok:true}});else pending.reject(Error('synthetic late error'));
  await settle();disconnected(f);
 });
 test(`${operation} exact success on live owner retains reload state`,async()=>{
  const f=await connectedPopup();
  if(operation==='bridge-pair')f.fire('pair-control','submit');else f.fire('bridge-reload');
  f.connectionRequests.get(operation).resolve({value:{ok:true}});await settle();
  assert.equal(f.get('connection').textContent,operation==='bridge-pair'?'Reconnecting…':'Reloading…');
  assert.equal(f.get('pair-submit').disabled,true);
 });
}
for(const result of ['ok','error'])test(`late metadata ${result} cannot rewrite disconnected view`,async()=>{
 const f=popupFixture();const before=f.get('cli-port').value;
 f.port.onDisconnect.fire();disconnected(f);
 const pending=f.connectionRequests.get('bridge-pairing-info');
 if(result==='ok')pending.resolve({value:{port:4123,paired:true}});else pending.reject(Error('synthetic late error'));
 await settle();disconnected(f);assert.equal(f.get('cli-port').value,before);
});
for(const response of [{}, {value:{}}, null])test(`malformed reload response ${JSON.stringify(response)} never claims success`,async()=>{
 const f=await connectedPopup();f.fire('bridge-reload');f.connectionRequests.get('bridge-reload').resolve(response);await settle();
 assert.equal(f.get('connection').textContent,'Connected');assert.equal(f.get('bridge-reload').disabled,false);
 assert.equal(f.get('pair-submit').disabled,false);
 assert.equal(f.get('connection-error').textContent,'No reload confirmation. Check the Bridge before trying again.');
});

// A retained persistence error in the final owner snapshot must not replace
// the terminal disconnect notice after an in-flight pause settles.
for(const outcome of ['ok','error'])test(`late pause ${outcome} with retained storage error preserves disconnect`,async()=>{
 const f=await connectedPopup();f.fire('control');assert.equal(f.pending.length,1);
 f.port.onMessage.fire({...f.state(2,true,true),storageError:true});
 assert.equal(f.get('connection-error').textContent,'Could not persist the pause setting.');
 f.port.onDisconnect.fire();disconnected(f);
 if(outcome==='ok')f.pending[0].resolve({value:{...f.state(3,true,true),storageError:true}});
 else f.pending[0].reject(Error('synthetic late pause failure'));
 await settle();disconnected(f);
});
test('active pause persistence error remains truthful',async()=>{
 const f=await connectedPopup();f.fire('control');
 f.pending[0].resolve({value:{...f.state(2,true,true),storageError:true}});await settle();
 assert.equal(f.get('connection').textContent,'Paused');
 assert.equal(f.get('connection-error').textContent,'Could not persist the pause setting.');
 assert.equal(f.get('control').disabled,false);
});
