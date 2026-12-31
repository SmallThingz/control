import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {indexedDB,IDBKeyRange} from 'fake-indexeddb';

const source = name => readFileSync(new URL('../'+name+'.js',import.meta.url),'utf8');
const build = Function('fetch','setTimeout','clearTimeout',[
 source('shared/userscripts'),source('typescript-compile'),source('userscript-format'),source('managed-runtime'),
 source('platform-storage'),source('backup-zip'),source('script-sync'),source('centeral-script-sync'),source('platform-controls'),
 'return {createBridgePlatform,scriptSnapshot,createPlatformStorage,prepareManagedPackage}'
].join('\n'));
const origin='https://example.org',settings='{"name":"private setting"}';
const centralKey='control.centeral.scripts.v1',oldAlarm='control.git.flush',centralAlarm='control.centeral.scripts.refresh';
const oldProfile=Object.freeze({repo:'fixture/retired',token:'owned-test-placeholder',share:true});
// Production manager dispatch, startup retirement and the exact event methods
// called by platform-start.js; fake clock and native test boundary only.
for(const mode of ['absent','old','selected']){
 let fetches=0,legacyReads=0,nativeCalls=[],timers=new Map(),nextTimer=0,creates=[];
 const scheduled=new Set(mode==='absent'?[]:[oldAlarm]);
 const legacy=new Proxy(mode==='absent'?{}:{'control.git':oldProfile},{get(){legacyReads++;throw Error('retired session read');}});
 const state=mode==='selected'?{[centralKey]:{enabled:true}}:{};
 const {createBridgePlatform,scriptSnapshot}=build(()=>{fetches++;throw Error('unexpected external fetch');},
  (fn,delay)=>{const id=++nextTimer;timers.set(id,{fn,delay});return id;},id=>timers.delete(id));
 const platform=createBridgePlatform({managed:{},storage:{},session:legacy,
  centralStorage:{async get(key){return {[key]:structuredClone(state[key])};},async set(row){Object.assign(state,structuredClone(row));}},
  alarms:{async create(name,value){creates.push([name,value]);scheduled.add(name);},async clear(name){scheduled.delete(name);}},
  admit:async()=>{},centralNative:async req=>{nativeCalls.push(req.op);throw Error('Centeral sync helper unavailable');}});
 await platform.retirementReady;
 assert.equal(scheduled.has(oldAlarm),false);
 for(const op of ['git.enable','git.status','git.disable']){
  await assert.rejects(platform.dispatch({op,args:oldProfile},{human:true}),/Unsupported/);
  await assert.rejects(platform.dispatch({op,args:oldProfile}),/manager/);
 }
 await platform.onAlarm({name:oldAlarm});await platform.onAlarm({name:'unrelated'});
 assert.equal(timers.size,0);assert.deepEqual(nativeCalls,[]);assert.deepEqual(creates,[]);
 await platform.catalogChanged();await platform.catalogChanged();
 if(mode==='selected'){
  assert.equal(timers.size,1);assert.equal([...timers.values()][0].delay,1500);
  // Fire the exact scheduled catalog-change callback, then drain the JS
  // microtask queue before exercising the independent current MySync alarm.
  [...timers.values()][0].fn();await new Promise(resolve=>setImmediate(resolve));
  assert.equal(timers.size,0);assert.deepEqual(nativeCalls,['bind']);
  await platform.onAlarm({name:centralAlarm});assert.deepEqual(nativeCalls,['bind','bind']);
 }else{
  assert.equal(timers.size,0);await platform.onAlarm({name:centralAlarm});assert.deepEqual(nativeCalls,[]);
 }
 assert.equal(fetches,0);assert.equal(legacyReads,0);assert.deepEqual(creates,[]);
 const status=await platform.dispatch({op:'centeral.status'},{human:true});
 assert.equal(status.enabled,mode==='selected');
 await assert.rejects(scriptSnapshot(new Map([['fixture',{payload:{}}]]),false),/legacy/);
}

// The execution host owns platform identity, including inside isolated adapters.
{
 const runtime=Function('globalThis','document','addEventListener',source('shared/userscripts')+
  ';return {managedPageRuntime,webViewUserscript}')({location:{origin}},{readyState:'complete'},()=>{});
 const observed=[];
 const hooks=()=>({load(api){observed.push([api.platform,Object.isFrozen(api)]);},unload(){}});
 const base={origin,assets:{},sha256:'0'.repeat(64),op:'load',runAt:'document_start'};
 await runtime.managedPageRuntime({...base,id:'test-desktop'},hooks);
 runtime.webViewUserscript({...base,id:'test-android'},hooks,{});
 await new Promise(resolve=>setTimeout(resolve,10));
 assert.deepEqual(observed,[['desktop',true],['android',true]]);
}


// Exercise the real package builder, isolated storage and MySync projection.
// Chrome's IndexedDB backend is substituted; storage stays outside projection.
{
 const {createPlatformStorage,prepareManagedPackage,scriptSnapshot}=build(()=>assert.fail('Unexpected network access'),setTimeout,clearTimeout);
 const capability='s'.repeat(43);
 const pkg={name:'Fixture',namespace:'test',origin,world:'isolated',runAt:'document_end',allFrames:false,
  entry:'entry.js',files:[{path:'entry.js',source:'function load(){} function unload(){}'},
   {path:'ui/settings.json',source:settings}]};
 const payload=await prepareManagedPackage(pkg,undefined,undefined,{storageCapability:capability});
 const owner=payload.script.id;
 const db=createPlatformStorage({indexedDB,keyRange:IDBKeyRange,database:'test-script-sync',
  authorizeOwner:(_,key)=>key===owner});
 try{
  const scoped=db.scope('userscript',owner);
  await scoped.files.put('note.txt','Private 🍀','utf8');
  await scoped.files.put('file.bin','AAEC','base64');
  await scoped.kv.put('number',0);
  await scoped.indexedDB.put('collection','flag',false);
  const storage=await db.exportBackup([{kind:'userscript',id:owner}]);
  const {catalog}=await scriptSnapshot(new Map([[owner,{payload,enabled:true}]]),false);
  assert.equal(catalog.scripts[0].id,owner);
  assert.doesNotMatch(JSON.stringify(catalog),/private setting|note\.txt|file\.bin|number|flag/);
  assert.ok(!JSON.stringify(catalog).includes(capability));
  const entries=Object.fromEntries(storage.entries.map(row=>[row.key,row]));
  assert.equal(entries['note.txt'].value,Buffer.from('Private 🍀').toString('base64'));
  assert.equal(entries['file.bin'].value,'AAEC');
  assert.equal(entries.number.value,0);
  assert.equal(entries.flag.value,false);
  assert.equal(entries.flag.collection,'collection');
  assert.equal(payload.lifecycle.assets['ui/settings.json'],settings);
  assert.equal(payload.package.files[1].source,settings);
  assert.equal(typeof Function('return '+catalog.scripts[0].factory)()().load,'function');
 }finally{await db.close();}
}
// Explicit local export/import remains the actual manager route and real
// ZIP serializer. Synthetic providers assert the round-trip, no wire calls.
{
 const {createBridgePlatform}=build(()=>assert.fail('Unexpected network access'),setTimeout,clearTimeout);
 const syntheticStorage={version:1,entries:[]},syntheticScripts=[],localState={};
 let restored=false,applied=false,preferencesApplied=false;
 const platform=createBridgePlatform({
  managed:{async summary(){return {items:[],globalEnabled:false};},async scopedOwners(){return [];},
   async exportWorkspace(){return {userscripts:syntheticScripts,autoRun:false};},
   async prepareRestore(rows){assert.deepEqual(rows,syntheticScripts);return {storageIds:[],async apply(){restored=true;return {added:0};}};}},
  storage:{async exportBackup(owners){assert.deepEqual(owners,[]);return syntheticStorage;},
   async planBackup(value,allowed){assert.deepEqual(value,syntheticStorage);assert.deepEqual(allowed,[]);return value;},
   async applyBackup(plan){assert.deepEqual(plan,syntheticStorage);applied=true;return {addedOwners:0};}},
  preferences:{async read(){return {paused:true,popupTab:'userscripts'};},async apply(value){assert.deepEqual(value,{paused:true,popupTab:'userscripts'});preferencesApplied=true;}},
  centralStorage:{async get(key){return {[key]:localState[key]};},async set(row){Object.assign(localState,row);}},
  alarms:{async clear(){},async create(){assert.fail('Unexpected automatic alarm');}},admit:async()=>{},
  centralNative:async()=>assert.fail('Unexpected native sync')});
 const {archive}=await platform.dispatch({op:'backup.export'},{human:true});
 assert.ok(archive.length>0);
 const receipt=await platform.dispatch({op:'backup.restore',archive},{human:true});
 assert.equal(receipt.status,'restored');assert.deepEqual(receipt.completed,['userscripts','storage','settings']);
 assert.ok(restored&&applied&&preferencesApplied);
}
console.log('Control sole MySync transport and script projection privacy passed');
