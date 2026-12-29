import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {spawnSync} from 'node:child_process';
const source=name=>readFileSync(new URL('../'+name+'.js',import.meta.url),'utf8');
const planner=process.env.CONTROL_PORTABLE_PLAN_BIN;
assert.ok(planner,'Set CONTROL_PORTABLE_PLAN_BIN to the exact owned portable_sync plan driver');
const registry=source('userscript-registry').split('const managedLive=createManagedLive(chrome,{')[0];
const scopeState={};
const ownedChrome={storage:{local:{async get(key){return {[key]:structuredClone(scopeState[key])};},async set(row){Object.assign(scopeState,structuredClone(row));}}}};
const {createUserscriptRegistry,createCenteralScriptSync,createCentralProjection,centralBytes,centralBlob,CENTERAL_SYNC_KEY}=Function('chrome',[
 source('shared/userscripts'),source('typescript-compile'),source('userscript-format'),source('managed-runtime'),
 source('platform-capabilities'),registry,source('script-sync'),source('centeral-script-sync'),
 'return {createUserscriptRegistry,createCenteralScriptSync,createCentralProjection,centralBytes,centralBlob,CENTERAL_SYNC_KEY}'
].join('\n'))(ownedChrome);
const plan=async request=>{
 const run=spawnSync(planner,[],{input:JSON.stringify(request),encoding:'utf8'});
 assert.equal(run.status,0,run.stderr);
 return JSON.parse(run.stdout);
};
const store=()=>{
 const state={};
 return {state,async get(key){return {[key]:structuredClone(state[key])};},
  async set(rows){Object.assign(state,structuredClone(rows));}};
};
const storage=store(), remote=new Map(), browserRows=new Map();
let grants=0,registrations=0,updates=0,unregistrations=0,live=0,legacy=0;
const browserAPI={
 async getScripts(query){return [...browserRows.values()].filter(r=>!query?.ids||query.ids.includes(r.id));},
 async register(rows){registrations+=rows.length;for(const row of rows)browserRows.set(row.id,row);},
 async update(rows){updates+=rows.length;for(const row of rows)browserRows.set(row.id,row);},
 async unregister({ids}){unregistrations+=ids.length;for(const id of ids)browserRows.delete(id);}
};
const managed=createUserscriptRegistry({storage,browserAPI:()=>browserAPI,granted:async()=>{grants++;return true;},
 liveControl:{async targetsForOrigins(){return new Map();},async syncRevision(){live++;},async syncSettings(){live++;}}});
// Real platform startup gate: retained legacy session must not reach its
// old GitHub alarm or silently publish a new Centeral seed on upgrade.
{
 let githubCalls=0,nativeCalls=0;
 const {createBridgePlatform}=Function('fetch',[
  source('shared/userscripts'),source('typescript-compile'),source('userscript-format'),source('managed-runtime'),
  source('platform-capabilities'),registry,source('script-sync'),source('centeral-script-sync'),source('platform-controls'),
  'return {createBridgePlatform}'
 ].join('\n'))(async()=>{githubCalls++;throw Error('Unexpected GitHub request');});
 const legacy=store(),central=store(),legacyRegistryStore=store(),scheduled=new Set(['control.git.flush']);
 const legacyManaged=createUserscriptRegistry({storage:legacyRegistryStore,browserAPI:()=>null,granted:async()=>false});
 await legacyManaged.save({package:{name:'Retained legacy source',namespace:'owned-fixture',origin:'https://example.org',runAt:'document_idle',allFrames:false,entry:'main.js',files:[{path:'main.js',source:'function load(){}\nfunction unload(){}'}]}});
 const oldRegistry=structuredClone(legacyRegistryStore.state);
 legacy.state['control.git']={repo:'fixture/legacy',token:'owned-test-token',share:false,identities:{}};
 const original=structuredClone(legacy.state['control.git']);
 const platform=createBridgePlatform({managed:legacyManaged,storage:store(),session:legacy,centralStorage:central,
  alarms:{async create(name){scheduled.add(name);},async clear(name){scheduled.delete(name);}},
  admit:async()=>{},centralNative:async()=>{nativeCalls++;throw Error('Unexpected native upload');}});
 await platform.migrationReady;
 const state=await platform.dispatch({op:'centeral.status'},{human:true});
 assert.equal(state.selected,true);assert.equal(state.enabled,false);assert.equal(state.migrationPending,true);
 assert.equal(legacy.state['control.git'].token,original.token);
 assert.equal(legacy.state['control.git'].repo,original.repo);
 assert.equal(legacy.state['control.git'].paused,true);
 assert.equal(scheduled.has('control.git.flush'),false);
 await platform.git.onAlarm({name:'control.git.flush'});
 assert.equal(githubCalls,0);assert.equal(nativeCalls,0);
 assert.equal((await legacyManaged.syncRecords())[0].size,1);
 assert.deepEqual(legacyRegistryStore.state,oldRegistry);
 console.log("CONTROL_PORTABLE_LEGACY_UPGRADE_PASS old_cache_unchanged=yes legacy_config_retained=yes github_calls=0 new_native_uploads=0");
}
{
 let calls=0;
 const unavailable=createCenteralScriptSync({managed,storage:store(),alarms:{async create(){},async clear(){}},serialize:fn=>fn(),
  admit:async()=>{},pauseLegacy:async()=>{},native:async req=>{calls++;assert.equal(req.op,'bind');throw Error('Centeral sync helper unavailable');}});
 const result=await unavailable.enable();
 assert.equal(result.error,'Install or update Centeral desktop.');assert.equal(calls,1);
}
const account='a'.repeat(64),desktop='b'.repeat(64),mobile='c'.repeat(64);
let active=[desktop,mobile];const blobReads=new Map();
const native=async request=>{
 switch(request.op){
  case 'plan':return plan(request.request);
  case 'bind':assert.ok(!request.expected_account||request.expected_account===account);return {kind:'bound',account,local_device:desktop,active_devices:active.slice()};
  case 'read':{if(!active.includes(request.key.split('/')[1]))throw Error('Revoked writer');
   if(request.key.includes('/blob/'))blobReads.set(request.key,(blobReads.get(request.key)||0)+1);
   return {kind:'value',found:remote.has(request.key),data:remote.get(request.key)??''};}
  case 'write':assert.ok(request.key.startsWith('writer/'+desktop+'/'));remote.set(request.key,request.data);return {kind:'written',status:'applied'};
  case 'close':return {kind:'closed'};
  default:throw Error('Unexpected native call');
 }
};
const pkg=(name,body,settings)=>({name,namespace:'owned-fixture',origin:'https://example.org',runAt:'document_idle',allFrames:false,
 entry:'index.js',files:[{path:'index.js',source:'function load() { '+body+' }\nfunction unload() {}\n'},
  {path:'ui/settings.json',source:JSON.stringify(settings??{})}]});
const saved=await managed.save({package:pkg('Desktop current','/*owned desktop current*/',{color:'blue',password:'local-only'})});
let [rows]=await managed.syncRecords();
const desktopId=saved.id;
await managed.enable(desktopId,rows.get(desktopId).payload.sha256,true);
assert.equal(registrations,1);
const sync=createCenteralScriptSync({managed,storage,alarms:{async create(){},async clear(){}},serialize:fn=>fn(),
 admit:async()=>{},native,pauseLegacy:async()=>{legacy++;}});
const seeded=await sync.enable();
assert.equal(seeded.error,'');
assert.equal(legacy,1);
const desktopIndex=storage.state[CENTERAL_SYNC_KEY].writers[desktop].index;
assert.ok(desktopIndex.records['script/'+desktopId+'/package']);
assert.ok(!JSON.stringify(desktopIndex).includes('local-only'));
const mobileStore=store(),mobileRegistry=createUserscriptRegistry({storage:mobileStore,browserAPI:()=>null,granted:async()=>false});
const androidPackage={...pkg('Android only','/*owned Android definition*/',{color:'green'}),world:'isolated'};
const unique=await mobileRegistry.save({package:androidPackage});
const mobileId=unique.id;
const mobileProjection=await createCentralProjection(mobileRegistry,plan);
// Match the Android-authored raw factory projection, which is not byte-equal
// to the desktop compiled factory. The portable source identity stays exact.
const androidBody=centralBytes(JSON.stringify({id:mobileId,package:{...androidPackage,files:androidPackage.files.map(f=>f.path==='ui/settings.json'?{...f,source:'{}'}:f)},assets:{'ui/settings.json':'{}'},factory:'(api, preflight) => {if(preflight)return; function load(){/*owned Android definition*/} function unload(){} return {load,unload};}'}));
const androidRef=await centralBlob(androidBody);
mobileProjection.records['script/'+mobileId+'/package']={kind:'package',value:androidRef};
mobileProjection.payloads.set(androidRef.sha256,androidBody);
const desktopEditRegistry=createUserscriptRegistry({storage:store(),browserAPI:()=>null,granted:async()=>false});
await desktopEditRegistry.save({package:pkg('Desktop current','/*owned mobile concurrent edit*/',{color:'blue'})});
const mobileEdit=await createCentralProjection(desktopEditRegistry,plan);
const packageKey='script/'+desktopId+'/package',uniqueKey='script/'+mobileId+'/package';
let mobileIndex=await plan({op:'empty',account,writer:mobile});
const edits={...mobileProjection.records,[packageKey]:mobileEdit.records[packageKey]};
edits['script/'+mobileId+'/enabled']={kind:'enabled',value:true};
mobileIndex=(await plan({op:'author_batch',index:mobileIndex,indexes:[desktopIndex],edits})).index;
for(const projection of [mobileProjection,mobileEdit])for(const [hash,bytes] of projection.payloads)
 remote.set('writer/'+mobile+'/blob/'+hash+'/0',Buffer.from(bytes).toString('base64'));
const head=await plan({op:'encode_index',index:mobileIndex});
assert.equal(head.blob,null);
remote.set('writer/'+mobile+'/index',Buffer.from(head.head).toString('base64'));
[rows]=await managed.syncRecords();
await managed.save({id:desktopId,sha256:rows.get(desktopId).payload.sha256,package:pkg('Desktop current','/*owned desktop concurrent edit*/',{color:'blue',password:'local-only'})});
const before={grants,registrations,updates,unregistrations,live};
const missingKey="writer/"+mobile+"/blob/"+mobileEdit.records[packageKey].value.sha256+"/0";
const delayed=remote.get(missingKey);assert.ok(delayed);remote.delete(missingKey);
await sync.flush();
const state=storage.state[CENTERAL_SYNC_KEY];
assert.equal(state.error,'');
assert.ok(state.conflicts>0);
[rows]=await managed.syncRecords();
assert.equal(rows.get(mobileId).enabled,false);
assert.ok(rows.get(mobileId).payload.package.files[0].source.includes('owned Android definition'));
assert.equal(rows.get(desktopId).enabled,true);
assert.ok(rows.get(desktopId).payload.package.files[0].source.includes('owned desktop concurrent edit'));
assert.ok(rows.get(desktopId).payload.package.files[1].source.includes('local-only'));
assert.equal(state.portablePreferences['script/'+mobileId+'/enabled'].value,true);
assert.deepEqual({grants,registrations,updates,unregistrations,live},before);
const merged=await plan({op:'merge',account,indexes:Object.values(state.writers).map(x=>x.index)});
assert.equal(merged[packageKey].value,null);
assert.equal(merged[packageKey].resolution.candidates.length,2);
assert.deepEqual(new Set(merged[packageKey].resolution.candidates.map(c=>c.entry.value.value.sha256)),
 new Set([mobileEdit.records[packageKey].value.sha256,(await createCentralProjection(managed,plan)).records[packageKey].value.sha256]));
assert.ok(merged[uniqueKey].value);
const initialConflict=(await sync.status()).conflictReviews.find(row=>row.key===packageKey);
assert.ok(initialConflict);
const partial=storage.state[CENTERAL_SYNC_KEY].conflictHistory[initialConflict.receipt];
assert.equal(partial.candidates.length,2);
assert.ok(partial.candidates.some(row=>row.chunks===null));
const unavailable=await sync.review(initialConflict.key,initialConflict.receipt);
assert.equal(unavailable.complete,false);
const unchangedKV=new Map(remote);
const denied=await sync.resolve({key:initialConflict.key,receipt:initialConflict.receipt,writer:desktop});
assert.ok(denied.error);
assert.deepEqual(remote,unchangedKV,'cannot settle conflict while an exact original body is unavailable');
remote.set(missingKey,delayed);
await sync.flush();
const archived=storage.state[CENTERAL_SYNC_KEY].conflictHistory[initialConflict.receipt];
assert.ok(archived.candidates.every(row=>Array.isArray(row.chunks)));
const archivedReads=new Map(blobReads);
const writes=new Map(remote);
await sync.flush();
assert.deepEqual(remote,writes,'unchanged import must not publish a disabled preference or rewrite payload');
assert.deepEqual(blobReads,archivedReads,'settled conflict archive is not re-downloaded');
active=[desktop]; // revoke only in this synthetic roster after exact local archive
assert.deepEqual({grants,registrations,updates,unregistrations,live},before);
const conflict=(await sync.status()).conflictReviews.find(row=>row.key===packageKey);
assert.ok(conflict);
const review=await sync.review(conflict.key,conflict.receipt);
assert.equal(review.candidates.length,2);
assert.equal(review.complete,true);
assert.ok(review.candidates.some(row=>row.detail.includes('owned desktop concurrent edit')));
assert.ok(review.candidates.some(row=>row.detail.includes('owned mobile concurrent edit')));
const choice=await sync.resolve({key:conflict.key,receipt:conflict.receipt,writer:mobile});
assert.equal(choice.error,'');
assert.ok(!choice.conflictReviews.some(row=>row.key===packageKey));
const retained=storage.state[CENTERAL_SYNC_KEY].conflictHistory[conflict.receipt];
assert.equal(retained.candidates.length,2);
for(const candidate of retained.candidates){
 const bytes=Buffer.concat(candidate.chunks.map(chunk=>Buffer.from(chunk,'base64')));
 assert.equal((await centralBlob(bytes)).sha256,candidate.entry.value.value.sha256);
}
const afterChoice=await plan({op:'merge',account,indexes:Object.values(storage.state[CENTERAL_SYNC_KEY].writers).map(x=>x.index)});
assert.equal(afterChoice[packageKey].value.value.sha256,mobileEdit.records[packageKey].value.sha256);
[rows]=await managed.syncRecords();
assert.equal(rows.get(desktopId).enabled,true);
assert.ok(rows.get(desktopId).payload.package.files[0].source.includes('owned desktop concurrent edit'));
const chosenKV=new Map(remote);
await sync.flush();
assert.deepEqual(remote,chosenKV,'explicit remote choice must not re-publish an unchanged still-active local definition');
assert.deepEqual({grants,registrations,updates,unregistrations,live},before);
console.log('CONTROL_PORTABLE_REGISTRY_PASS desktop_seed=yes android_only_saved_disabled=yes concurrent_package_conflicts=2 private_setting_local=yes remote_auto_run_not_applied=yes browser_side_effects=0 explicit_review=2 retained_exact=2 unavailable_guard=yes revoked_after_archive=yes');
