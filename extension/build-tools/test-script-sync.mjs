import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {indexedDB,IDBKeyRange} from 'fake-indexeddb';

const source = name => readFileSync(new URL('../'+name+'.js',import.meta.url),'utf8');
const build = Function('fetch',[
 source('shared/userscripts'),source('typescript-compile'),source('userscript-format'),source('managed-runtime'),
 source('platform-storage'),source('script-sync'),source('centeral-script-sync'),source('platform-controls'),
 'return {createBridgePlatform,githubRepository,scriptSnapshot,createPlatformStorage,prepareManagedPackage}'
].join('\n'));

const id='codex-'+'b'.repeat(40),repo='alice/control-scripts',dataRepo='alice/control-data';
const origin='https://example.org';
const settings='{"name":"private setting"}',token='test-credential';
const records=new Map([[id,{enabled:true,payload:{
 package:{name:'Test',origin,files:[{path:'entry.ts',source:'function load(){}'},{path:'ui/settings.json',source:settings}]},
 lifecycle:{factory:'()=>({})',assets:{'ui/settings.json':settings,'style.css':'body {}'},
  reactiveSettings:true,storageCapability:'secret-capability'},
 history:'private revision'
}}]]);
const stored={version:1,entries:[{kind:'userscript',id,area:'kv',key:'key',value:'private value'}]};
const forbidden=/private setting|private value|secret-capability|private revision|test-credential/;

const repositoryId=name=>name===repo?1:2;
function fixture({isPrivate=()=>true,unchanged=false,identity=repositoryId,branch=()=>'stable/channel',fail=()=>false,
 scriptRecords=records,owners=[{id,origin,storageId:id}],db}={}){
 const calls=[],counts=new Map();
 let storageReads=0;
 const {createBridgePlatform,githubRepository,scriptSnapshot}=build(async(url,options)=>{
  const {pathname,origin}=new URL(url);
  assert.equal(origin,'https://api.github.com');
  assert.equal(options.redirect,'error');
  assert.equal(options.cache,'no-store');
  assert.equal(options.credentials,'omit');
  assert.equal(options.headers.Authorization,'Bearer '+token);
  const [,name,path]=pathname.match(/^\/repos\/(alice\/control-(?:scripts|data))(.*)$/);
  const body=options.body&&JSON.parse(options.body);
  calls.push({name,path,body});
  if(fail(name,path))return {ok:false,status:409};
  const respond=value=>({ok:true,json:async()=>value});
  if(!path){
   const n=(counts.get(name)??0)+1;
   counts.set(name,n);
   return respond({id:identity(name,n),private:isPrivate(name,n),default_branch:branch(name,n)});
  }
  if(path==='/git/ref/heads/stable/channel')return respond({object:{sha:'head'}});
  if(path==='/git/commits/head')return respond({tree:{sha:'existing'}});
  if(path==='/git/trees'){
   assert.equal(body.base_tree,'existing');
   return respond({sha:unchanged?'existing':'tree'});
  }
  if(path==='/git/commits'){
   assert.deepEqual(body.parents,['head']);
   return respond({sha:'commit'});
  }
  assert.equal(path,'/git/refs/heads/stable/channel');
  assert.equal(options.method,'PATCH');
  assert.deepEqual(body,{sha:'commit',force:false});
  return respond({});
 });
 const state={},scheduled=new Set();
 const session={
  async get(key){return {[key]:structuredClone(state[key])};},
  async set(row){Object.assign(state,structuredClone(row));},
  async remove(key){delete state[key];}
 };
 const alarms={async create(name){scheduled.add(name);},async clear(name){scheduled.delete(name);}};
 const manager=createBridgePlatform({
  session,alarms,
  admit:async()=>{},managed:{
   syncRecords:async()=>[scriptRecords,false],scopedOwners:async()=>owners
  },
  storage:db??{async exportBackup(owners){
   storageReads++;
   assert.deepEqual(owners,[{kind:'userscript',id}]);
   return stored;
  }}
 });
 const push=(args={},human=true)=>manager.dispatch({op:'git.enable',args:{repo,token,...args}},{human});
 const files=name=>Object.fromEntries(calls.filter(c=>c.name===name&&c.path==='/git/trees')
  .flatMap(c=>c.body.tree.map(row=>[row.path,JSON.parse(row.content)])));
 return {calls,push,files,githubRepository,scriptSnapshot,manager,scheduled,state,reads:()=>storageReads};
}

{
 const {githubRepository,scriptSnapshot}=fixture();
 for(const bad of [[repo],'alice/..','alice/.','https://evil.test/x','alice/x?token','alice/x/y','alice/x#fragment','alice/%2e'])
  assert.throws(()=>githubRepository(bad));
 await assert.rejects(scriptSnapshot(new Map([[id,{payload:{}}]]),false,null),/legacy/);
}
{
 const f=fixture();
 await assert.rejects(f.push({},false),/manager/);
 await assert.rejects(f.push({share:true,ack:'true'}),/Confirm/);
 for(const invalid of ['',42,'fixture\ncredential','a b'])await assert.rejects(f.push({token:invalid}),/token/);
 assert.equal(f.calls.length,0);
 assert.equal(f.reads(),0);
}
{
 const f=fixture({isPrivate:()=>false});
 assert.deepEqual(await f.push({dataRepo,share:'true',ack:true}),{count:1});
 assert.equal(f.reads(),0);
 assert.ok(f.calls.every(c=>c.name===repo));
 assert.doesNotMatch(JSON.stringify(f.calls),forbidden);
 const files=f.files(repo),catalog=files['userscripts.json'];
 assert.deepEqual(Object.keys(files),['userscripts.json']);
 assert.equal(catalog.autoRun,false);
 assert.equal(catalog.scripts[0].assets['ui/settings.json'],'{}');
 assert.equal(catalog.scripts[0].package.files[1].source,'{}');
 assert.equal(catalog.scripts[0].assets['style.css'],'body {}');
}
for(const separate of [false,true]){
 const f=fixture({isPrivate:()=>false});
 const destination=separate?dataRepo:repo;
 const args={share:true,ack:true,dataRepo:separate?dataRepo:''};
 const warning={name:destination,id:repositoryId(destination)};
 for(const stale of [null,'alice/stale',{...warning,id:999},{...warning,name:'alice/stale'}])
  assert.deepEqual(await f.push({...args,publicAck:stale}),{warning});
 assert.equal(f.reads(),0);
 assert.ok(f.calls.every(c=>!c.body));
 await f.push({...args,publicAck:warning});
 assert.equal(f.reads(),1);
 const data=f.files(destination)['data.json'];
 assert.deepEqual(data.storage,stored);
 assert.equal(data.settings[id],settings);
 assert.doesNotMatch(JSON.stringify(f.files(repo)['userscripts.json']),forbidden);
 assert.doesNotMatch(JSON.stringify(f.calls),/secret-capability|private revision|test-credential/);
 if(separate){
  assert.deepEqual(Object.keys(f.files(repo)),['userscripts.json']);
  assert.deepEqual(Object.keys(f.files(dataRepo)),['data.json']);
 }
}
{
 const f=fixture({unchanged:true});
 await f.push({share:true,ack:true,dataRepo});
 assert.equal(f.calls.filter(c=>c.path==='/git/trees').length,2);
 assert.ok(!f.calls.some(c=>c.path==='/git/commits'||c.path.startsWith('/git/refs/')));
}
{
 const f=fixture({isPrivate:(name,n)=>name!==dataRepo||n===1});
 await assert.rejects(f.push({share:true,ack:true,dataRepo}),/visibility/);
 assert.ok(!f.calls.some(c=>c.name===dataRepo&&c.body),'Private data was uploaded after the destination became public');
}


// Automatic sync keeps credentials in session storage and never exposes them
// through manager status. IndexedDB changes alone require data consent.
{
 const f=fixture(),{git}=f.manager;
 await assert.rejects(f.manager.dispatch({op:'git.status'}),/manager/);
 await assert.rejects(f.manager.dispatch({op:'git.disable'}),/manager/);
 await git.changed();
 assert.equal(f.scheduled.size,0);
 await f.push();
 const status=await f.manager.dispatch({op:'git.status'},{human:true});
 assert.equal(status.enabled,true);
 assert.equal(status.repo,repo);
 assert.doesNotMatch(JSON.stringify(status),forbidden);
 await assert.rejects(f.push({dataRepo}),/Disable/);
 await git.changed(true);
 assert.equal(f.scheduled.size,0);
 await git.changed();
 await git.changed();
 assert.equal(f.scheduled.size,1);
 const before=f.calls.length;
 await git.onAlarm({name:'unrelated'});
 assert.equal(f.calls.length,before);
 await git.onAlarm({name:'control.git.flush'});
 assert.equal(f.scheduled.size,0);
 assert.equal(f.calls.filter(c=>c.path==='/git/trees').length,2);
 assert.equal(f.reads(),0);
 await git.changed();
 await f.manager.dispatch({op:'git.disable'},{human:true});
 assert.equal(f.scheduled.size,0);
 assert.deepEqual(f.state,{});
 await git.onAlarm({name:'control.git.flush'});
 assert.deepEqual(await git.status(),{enabled:false});
}
for(const change of ['public','identity','retry']){
 let started=false;
 const f=fixture({
  identity:name=>started&&change==='identity'&&name===dataRepo?99:repositoryId(name),
  isPrivate:name=>!(started&&change==='public'&&name===dataRepo),
  fail:()=>started&&change==='retry'
 });
 await f.push({share:true,ack:true,dataRepo});
 started=true;
 await f.manager.git.changed(true);
 assert.equal(f.scheduled.size,1);
 await f.manager.git.onAlarm({name:'control.git.flush'});
 assert.equal(f.reads(),1,'changed destination must not read storage');
 assert.equal(f.calls.filter(c=>c.path==='/git/trees').length,2);
 const status=await f.manager.git.status();
 assert.match(status.error,/public|identity|409/);
 assert.doesNotMatch(JSON.stringify(status),forbidden);
 assert.equal(f.scheduled.size,change==='retry'?1:0);
 await f.manager.git.disable();
}
{
 const f=fixture({isPrivate:()=>false});
 const args={share:true,ack:true,dataRepo};
 const result=await f.push(args);
 assert.deepEqual(f.state,{});
 await f.push({...args,publicAck:result.warning});
 await f.manager.git.changed(true);
 await f.manager.git.onAlarm({name:'control.git.flush'});
 assert.equal(f.reads(),2);
 await f.manager.git.disable();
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

// A rename, transfer or visibility change between the initial check and
// the final update must not publish the new tree to the default branch.
for(const change of [
 {identity:(_,n)=>n<3?1:999},
 {isPrivate:(_,n)=>n<3},
 {branch:(_,n)=>n<3?'stable/channel':'new-branch'}
]){
 const f=fixture(change);
 await assert.rejects(f.push({share:true,ack:true}),/visibility/);
 assert.ok(f.calls.some(c=>c.path==='/git/commits'));
 assert.ok(!f.calls.some(c=>c.path.startsWith('/git/refs/')));
}
{
 const f=fixture({identity:()=>undefined});
 await assert.rejects(f.push({share:true,ack:true}),/metadata/);
 assert.equal(f.reads(),0);
}
{
 // Two spellings of one GitHub repo must update one ref, not compete for it.
 const f=fixture();
 await f.push({share:true,ack:true,dataRepo:repo.toUpperCase()});
 assert.deepEqual(Object.keys(f.files(repo)),['userscripts.json','data.json']);
 assert.equal(f.calls.filter(c=>c.path.startsWith('/git/refs/')).length,1);
}
{
 const f=fixture({owners:[{id,storageId:id,origin:'https://new.example.org'}]});
 await assert.rejects(f.push({share:true,ack:true}),/changed/);
 assert.equal(f.reads(),0);
 assert.ok(!f.calls.some(c=>c.body));
}
{
 let fail=true;
 const f=fixture({fail:(name,path)=>fail&&name===dataRepo&&path.startsWith('/git/refs/')});
 await assert.rejects(f.push({share:true,ack:true,dataRepo}),/Scripts pushed.*Data sync incomplete.*409/);
 assert.equal(f.manager.isBusy(),false);
 fail=false;
 await f.push({share:true,ack:true,dataRepo});
 assert.equal(f.manager.isBusy(),false);
}
{
 const f=fixture({fail:(name,path)=>name===repo&&path.startsWith('/git/refs/')});
 await assert.rejects(f.push({share:true,ack:true,dataRepo}),/409/);
 assert.ok(!f.calls.some(c=>c.name===dataRepo&&c.body));
}

// Exercise the real package builder, isolated storage and serialized platform
// dispatch. Only the network and Chrome's IndexedDB backend are substituted.
{
 const {createPlatformStorage,prepareManagedPackage}=build(()=>assert.fail('Unexpected network access'));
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
  const f=fixture({scriptRecords:new Map([[owner,{payload,enabled:true}]]),owners:[{id:owner,storageId:owner,origin}],db});
  await f.push({share:true,ack:true,dataRepo});
  const catalog=f.files(repo)['userscripts.json'],data=f.files(dataRepo)['data.json'];
  assert.equal(catalog.scripts[0].id,owner);
  assert.doesNotMatch(JSON.stringify(catalog),/private setting|note\.txt|file\.bin|number|flag/);
  assert.ok(!JSON.stringify(f.calls).includes(capability));
  assert.equal(data.settings[owner],settings);
  const entries=Object.fromEntries(data.storage.entries.map(row=>[row.key,row]));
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
console.log('Control script sync privacy and Git writes passed');
