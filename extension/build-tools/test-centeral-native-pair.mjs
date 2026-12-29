// Owned synthetic account only, launched from Centeral's real encrypted pair
// harness. No live HOME, browser profile, GitHub, network endpoint or credentials.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {spawn,spawnSync} from 'node:child_process';
const source=name=>readFileSync(new URL('../'+name+'.js',import.meta.url),'utf8');
const registry=source('userscript-registry').split('const managedLive=createManagedLive(chrome,{')[0];
const scopeState={};
const ownedChrome={storage:{local:{async get(key){return {[key]:structuredClone(scopeState[key])};},async set(row){Object.assign(scopeState,structuredClone(row));}}}};
const {createUserscriptRegistry,createCenteralScriptSync,createCentralProjection,centralBytes,centralBlob,CENTERAL_SYNC_KEY}=Function('chrome',[
 source('shared/userscripts'),source('typescript-compile'),source('userscript-format'),source('managed-runtime'),
 source('platform-capabilities'),registry,source('script-sync'),source('centeral-script-sync'),
 'return {createUserscriptRegistry,createCenteralScriptSync,createCentralProjection,centralBytes,centralBlob,CENTERAL_SYNC_KEY}'
].join('\n'))(ownedChrome);
const [helper,planner,controller,desktopRuntime,mobileRuntime,account,desktop,mobile]=process.argv.slice(2);
assert.ok([helper,planner,controller,desktopRuntime,mobileRuntime].every(p=>p?.startsWith('/')));
assert.ok([account,desktop,mobile].every(id=>/^[a-f0-9]{64}$/.test(id)));
async function plan(request){
 const result=spawnSync(planner,[],{input:JSON.stringify(request),encoding:'utf8',timeout:5000});
 assert.equal(result.status,0);
 return JSON.parse(result.stdout);
}
function store(){const state={};return {state,async get(key){return {[key]:structuredClone(state[key])};},
 async set(value){Object.assign(state,structuredClone(value));}};}
function client(runtime,device){
 let child=null,reader=null,queue=Buffer.alloc(0),exit=null;
 function start(){
  assert.equal(child,null);
  child=spawn(helper,[],{env:{HOME:runtime,XDG_RUNTIME_DIR:runtime,XDG_CONFIG_HOME:runtime,XDG_DATA_HOME:runtime,PATH:'/usr/bin'},
   stdio:['pipe','pipe','ignore']});
  reader=child.stdout[Symbol.asyncIterator]();
  exit=new Promise((resolve,reject)=>{child.once('error',reject);child.once('exit',(code,signal)=>resolve({code,signal}));});
 }
 async function exact(n){
  while(queue.length<n){const item=await reader.next();if(item.done)throw Error('Owned helper EOF');queue=Buffer.concat([queue,item.value]);}
  const bytes=queue.subarray(0,n);queue=queue.subarray(n);return bytes;
 }
 async function command(request,raw=Buffer.alloc(0)){
  if(request.kind==='bind')start();
  assert.ok(child);
  const header=Buffer.from(JSON.stringify(request)),size=Buffer.alloc(4),rawSize=Buffer.alloc(4);
  size.writeUInt32BE(header.length);rawSize.writeUInt32BE(raw.length);
  child.stdin.write(Buffer.concat([size,header,rawSize,raw]));
  const len=(await exact(4)).readUInt32BE();assert.ok(len>0&&len<=12288);
  const reply=JSON.parse((await exact(len)).toString());
  const count=(await exact(4)).readUInt32BE();assert.ok(count<=49152);
  const data=Buffer.from(await exact(count));
  if(reply.kind==='error')throw Error('Owned helper: '+reply.code);
  if(request.kind==='bind')assert.deepEqual(reply,{kind:'bound',account,local_device:device,active_devices:[desktop,mobile].sort()});
  if(request.kind==='close'){child.stdin.end();assert.deepEqual(await exit,{code:0,signal:null});child=null;reader=null;exit=null;queue=Buffer.alloc(0);}
  return {reply,data};
 }
 async function native(req){
  if(req.op==='plan')return plan(req.request);
  const {reply,data}=await command({kind:req.op,...(req.op==='bind'?{expected_account:req.expected_account}:req.key?{key:req.key}:{})},
   req.op==='write'?Buffer.from(req.data,'base64'):Buffer.alloc(0));
  return reply.kind==='value'?{...reply,data:data.toString('base64')}:reply;
 }
 async function retire(){if(child){child.kill('SIGKILL');await exit.catch(()=>{});child=null;}}
 return {native,command,retire};
}
// Exact product Rust Session controller, fixed installed helper path via private
// bwrap mount. Only this test executable offers newline framing to the fixture.
function controllerClient(runtime){
 let child=null,reader=null,exit=null,queued='';
 function start(){
  child=spawn(controller,[],{env:{HOME:runtime,XDG_RUNTIME_DIR:runtime,XDG_CONFIG_HOME:runtime,XDG_DATA_HOME:runtime,PATH:'/usr/bin'},
    stdio:['pipe','pipe','ignore']});
  reader=child.stdout[Symbol.asyncIterator]();
  exit=new Promise((resolve,reject)=>{child.once('error',reject);child.once('exit',(code,signal)=>resolve({code,signal}));});
 }
 async function native(command){
  if(!child)start();
  child.stdin.write(JSON.stringify(command)+'\n');
  while(!queued.includes('\n')){const part=await reader.next();if(part.done)throw Error('Owned product controller EOF');queued+=part.value.toString();}
  const end=queued.indexOf('\n'),response=JSON.parse(queued.slice(0,end));queued=queued.slice(end+1);
  if(response.error)throw Error(response.error);
  return response.value;
 }
 async function retire(){if(child){child.stdin.end();const status=await exit;assert.deepEqual(status,{code:0,signal:null});child=null;}}
 return {native,retire};
}
const dc=controllerClient(desktopRuntime), phone=client(mobileRuntime,mobile);
const storage=store(),mobileStorage=store();
let browserSideEffects=0;
const browser={
 async getScripts(){return [];},
 async register(){browserSideEffects++;},async update(){browserSideEffects++;},async unregister(){browserSideEffects++;}
};
const managed=createUserscriptRegistry({storage,browserAPI:()=>browser,granted:async()=>{browserSideEffects++;return false;}});
const mobileRegistry=createUserscriptRegistry({storage:mobileStorage,browserAPI:()=>null,granted:async()=>false});
const pkg=(name,body,settings)=>({name,namespace:'owned-native-pair',origin:'https://fixture.invalid',runAt:'document_idle',allFrames:false,
 entry:'main.js',files:[{path:'main.js',source:'function load(){'+body+'}\nfunction unload(){}'},
 {path:'ui/settings.json',source:JSON.stringify(settings)}]});
const prior=await managed.save({package:pkg('Current desktop','/*desktop-current*/',{color:'blue',password:'local-only'})});
const androidPkg={...pkg('Android unique','/*mobile-only*/',{color:'red'}),world:'isolated'};
const unique=await mobileRegistry.save({package:androidPkg});
const sync=createCenteralScriptSync({managed,storage,alarms:{async create(){},async clear(){}},serialize:fn=>fn(),admit:async()=>{},
 native:dc.native,pauseLegacy:async()=>{}});
const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
async function until(work){
 const end=Date.now()+45000;
 while(Date.now()<end){const found=await work();if(found)return found;await sleep(250);}
 throw Error('Owned replication did not settle');
}
async function readIndex(c,writer){
 const {reply,data}=await c.command({kind:'read',key:'writer/'+writer+'/index'});
 if(!reply.found)return null;
 const head=await plan({op:'decode_head',account,writer,text:data.toString()});
 assert.equal(head.body.kind,'inline');return head.body.value;
}
async function write(c,key,data){const {reply}=await c.command({kind:'write',key},Buffer.from(data));assert.deepEqual(reply,{kind:'written',status:'applied'});}
try{
 const seeded=await sync.enable();assert.equal(seeded.error,'');
 const exactDesktop=storage.state[CENTERAL_SYNC_KEY].writers[desktop].index;
 await phone.command({kind:'bind',expected_account:account});
 const admitted=await until(()=>readIndex(phone,desktop));
 assert.deepEqual(admitted,exactDesktop);
 const desktopRef=admitted.records['script/'+prior.id+'/package'].value.value;
 const received=await until(async()=>{const {reply,data}=await phone.command({kind:'read',key:'writer/'+desktop+'/blob/'+desktopRef.sha256+'/0'});return reply.found?data:null;});
 assert.ok(JSON.parse(received.toString()).package.files[0].source.includes('desktop-current'));
 assert.ok(!received.toString().includes('local-only'));
 const projected=await createCentralProjection(mobileRegistry,plan);
 const androidRaw=centralBytes(JSON.stringify({id:unique.id,package:{...androidPkg,files:androidPkg.files.map(f=>f.path==='ui/settings.json'?{...f,source:'{}'}:f)},assets:{'ui/settings.json':'{}'},factory:'(api,preflight)=>{if(preflight)return;function load(){/*mobile-only*/}function unload(){}return {load,unload};}'}));
 const reference=await centralBlob(androidRaw);
 projected.records['script/'+unique.id+'/package']={kind:'package',value:reference};projected.payloads.set(reference.sha256,androidRaw);
 projected.records['script/'+unique.id+'/enabled']={kind:'enabled',value:true};
 let own=await plan({op:'empty',account,writer:mobile});
 own=(await plan({op:'author_batch',index:own,indexes:[admitted],edits:projected.records})).index;
 for(const [hash,bytes] of projected.payloads)for(let at=0;at<bytes.length;at+=49152)
  await write(phone,'writer/'+mobile+'/blob/'+hash+'/'+(at/49152),bytes.subarray(at,at+49152));
 const encoded=await plan({op:'encode_index',index:own});assert.equal(encoded.blob,null);
 await write(phone,'writer/'+mobile+'/index',Buffer.from(encoded.head));
 assert.deepEqual(await readIndex(phone,mobile),own);
 await phone.command({kind:'close'});
 await until(async()=>{await sync.flush();const [rows]=await managed.syncRecords();return rows.has(unique.id)?true:null;});
 const [rows]=await managed.syncRecords();assert.equal(rows.get(unique.id).enabled,false);
 assert.ok(rows.get(unique.id).payload.package.files[0].source.includes('mobile-only'));
 assert.ok(rows.get(prior.id).payload.package.files[1].source.includes('local-only'));
 assert.equal(storage.state[CENTERAL_SYNC_KEY].portablePreferences['script/'+unique.id+'/enabled'].value,true);
 assert.equal(browserSideEffects,0);
 console.log('CONTROL_ACTUAL_PAIRED_NATIVE_SYNC_PASS desktop_to_mobile=yes mobile_to_desktop=yes import_disabled=yes local_only_preserved=yes browser_side_effects=0');
}finally{await dc.retire();await phone.retire();}
