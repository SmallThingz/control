import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

const source = name => readFileSync(new URL('../'+name+'.js',import.meta.url),'utf8');
const build = Function('fetch',[
 source('managed-runtime'),source('script-sync'),source('platform-controls'),
 'return {createBridgePlatform,githubRepository,scriptSnapshot}'
].join('\n'));

const id='codex-'+'b'.repeat(40),repo='alice/control-scripts',dataRepo='alice/control-data';
const settings='{"name":"private setting"}',token='test-credential';
const records=new Map([[id,{enabled:true,payload:{
 package:{name:'Test',files:[{path:'entry.ts',source:'function load(){}'},{path:'ui/settings.json',source:settings}]},
 lifecycle:{factory:'()=>({})',assets:{'ui/settings.json':settings,'style.css':'body {}'},
  reactiveSettings:true,storageCapability:'secret-capability'},
 history:'private revision'
}}]]);
const stored={version:1,entries:[{kind:'userscript',id,area:'kv',key:'key',value:'private value'}]};
const forbidden=/private setting|private value|secret-capability|private revision|test-credential/;

function fixture({isPrivate=()=>true,unchanged=false}={}){
 const calls=[],counts=new Map();
 let storageReads=0;
 const {createBridgePlatform,githubRepository,scriptSnapshot}=build(async(url,options)=>{
  const {pathname,origin}=new URL(url);
  assert.equal(origin,'https://api.github.com');
  assert.equal(options.redirect,'error');
  assert.equal(options.credentials,'omit');
  assert.equal(options.headers.Authorization,'Bearer '+token);
  const [,name,path]=pathname.match(/^\/repos\/(alice\/control-(?:scripts|data))(.*)$/);
  const body=options.body&&JSON.parse(options.body);
  calls.push({name,path,body});
  const respond=value=>({ok:true,json:async()=>value});
  if(!path){
   const n=(counts.get(name)??0)+1;
   counts.set(name,n);
   return respond({id:name,private:isPrivate(name,n),default_branch:'stable/channel'});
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
 const manager=createBridgePlatform({
  admit:async()=>{},managed:{
   syncRecords:async()=>[records,false],summary:async()=>({items:[]}),scopedOwners:async()=>[{storageId:id}]
  },
  storage:{async exportBackup(owners){
   storageReads++;
   assert.deepEqual(owners,[{kind:'userscript',id}]);
   return stored;
  }}
 });
 const push=(args={},human=true)=>manager.dispatch({op:'git.push',args:{repo,token,...args}},{human});
 const files=name=>Object.fromEntries(calls.filter(c=>c.name===name&&c.path==='/git/trees')
  .flatMap(c=>c.body.tree.map(row=>[row.path,JSON.parse(row.content)])));
 return {calls,push,files,githubRepository,scriptSnapshot,reads:()=>storageReads};
}

{
 const {githubRepository,scriptSnapshot}=fixture();
 for(const bad of ['alice/..','alice/.','https://evil.test/x','alice/x?token','alice/x/y','alice/x#fragment','alice/%2e'])
  assert.throws(()=>githubRepository(bad));
 await assert.rejects(scriptSnapshot(new Map([[id,{payload:{}}]]),false,null),/legacy/);
}
{
 const f=fixture();
 await assert.rejects(f.push({},false),/manager/);
 await assert.rejects(f.push({share:true,ack:'true'}),/Confirm/);
 await assert.rejects(f.push({token:''}),/token/);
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
 assert.deepEqual(await f.push({...args,publicAck:'alice/stale'}),{warning:destination});
 assert.equal(f.reads(),0);
 assert.ok(f.calls.every(c=>!c.body));
 await f.push({...args,publicAck:destination});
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
console.log('Control script sync privacy and Git writes passed');

// The execution host owns platform identity, including inside isolated adapters.
{
 const origin='https://example.org';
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
