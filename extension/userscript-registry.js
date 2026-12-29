'use strict';

// Catalog is the saved desired state. The browser's userScripts registry is
// the only playback entrypoint. Manager writes and native requests share a queue.
const SCRIPT_CATALOG_KEY='managed_userscripts_v1';
const SCRIPT_GLOBAL_KEY='managed_userscripts_auto_run_v1';
const SCRIPT_BACKUP_FORMAT='codex-bridge-userscripts';
const userScriptID=/^codex-[a-f0-9]{40}$/;
const userScriptSHA=/^[a-f0-9]{64}$/;
const noopScriptCheck=async()=>{};
const scriptIsGlobal=script=>!script.includeGlobs?.length&&script.matches.length===ALL_WEB_MATCHES.length&&ALL_WEB_MATCHES.every(match=>script.matches.includes(match));
const scriptOrigins=script=>managedScriptScopes.get(script)??(scriptIsGlobal(script)?[ALL_WEBSITES]:script.includeGlobs?.length?[]:script.matches.map(match=>match.includes('://*.')?match.slice(0,-2):new URL(match).origin));
const scriptMatchesOrigin=(script,origin)=>scriptIsGlobal(script)?globalWebOrigin(origin):scriptOrigins(script).some(site=>managedSiteMatches(site,origin));
const scriptScopeApproved=(script,origin)=>scriptOrigins(script).includes(origin);
const sameScope=(a,b)=>JSON.stringify(scriptOrigins(a))===JSON.stringify(scriptOrigins(b));
const userscriptSiteID=async (origin,namespace,name)=>'codex-'+(await managedDigest([origin,namespace,name])).slice(0,40);

// Chrome storage can reorder dictionary keys at any depth. Array positions
// and every value still have to match before reconciling an uncertain write.
function sameScriptCatalog(a,b){
 if(a===b)return true;
 if(!a||!b||typeof a!=='object'||typeof b!=='object')return false;
 const array=Array.isArray(a);
 if(array!==Array.isArray(b)||(array&&a.length!==b.length))return false;
 const keys=Object.keys(a);
 return keys.length===Object.keys(b).length&&keys.every(key=>Object.hasOwn(b,key)&&sameScriptCatalog(a[key],b[key]));
}
// UI presentation files are served by the extension sandbox, never injected
// into the target page. Layout, settings, executable files and other assets
// are deliberately part of the running identity.
function sameManagedRuntime(a,b){
 const runtime=pkg=>({...pkg,files:pkg.files.filter(f=>!MANAGED_UI_ASSETS.has(f.path)||f.path==='ui/layout.json')});
 const artifact=compiled=>compiled&&{version:compiled.version,compiler:compiled.compiler,files:compiled.files};
 return !!a?.package&&!!b?.package&&sameScriptCatalog(runtime(a.package),runtime(b.package))&&
  sameScriptCatalog(artifact(a.compiled),artifact(b.compiled));
}


function matchesUserScript(saved,script){
 return saved?.id===script.id&&(saved.allFrames??false)===script.allFrames&&saved.runAt===script.runAt&&saved.world===script.world&&
    saved.matches?.length===script.matches.length&&script.matches.every(match=>saved.matches.includes(match))&&
    saved.js?.length===1&&saved.js[0].code===script.js[0].code&&
    (saved.excludeMatches?.length??0)===(script.excludeMatches?.length??0)&&(script.excludeMatches??[]).every(match=>saved.excludeMatches?.includes(match))&&
    !saved.excludeGlobs?.length&&(saved.includeGlobs?.length??0)===(script.includeGlobs?.length??0)&&(script.includeGlobs??[]).every(glob=>saved.includeGlobs?.includes(glob))&&
    (saved.worldId??null)===(script.worldId??null);
}

function createUserscriptRegistry({storage,browserAPI,granted,liveControl=null,testRouter=null}) {
 const nativeAPI=browserAPI;
 if(testRouter)browserAPI=()=>testRouter.api(nativeAPI());
 let tail=Promise.resolve();
 const serialize=fn=>{const run=tail.then(fn);tail=run.catch(()=>{});return run;};
 const wrap=(payload,enabled)=>({payload,enabled});
 const shape=({payload,enabled},includeArtifact=false)=>payload.package
  ? {package:payload.package,sha256:payload.sha256,enabled,...(includeArtifact&&payload.compiled?{compiled:payload.compiled}:{})}
  : {source:payload.script.js[0].code,sha256:payload.sha256,enabled};
 const serializeCatalog=(map,includeArtifact=false)=>Array.from(map.values(),record=>shape(record,includeArtifact));
 // Explicit immutable checkpoints. No automatic eviction or deletion.
 const versionKey=id=>'managed_userscript_versions_'+id;
 async function retained(id){
  const key=versionKey(id),rows=(await storage.get(key))[key]??[];
  if(!Array.isArray(rows))throw Error('Invalid retained versions.');
  return rows;
 }
 const versionSummary=rows=>rows.map(({sha256,label,createdAt})=>({sha256,label,createdAt}));
 async function retain(id,row,label){
  if(!row.payload.package)throw Error('Retained versions require a managed package.');
  const rows=await retained(id);
  if(rows.some(v=>v.sha256===row.payload.sha256))return rows;
  if(typeof label!=='string'||label.length>120)throw Error('Invalid version label.');
  if(rows.length>=64)throw Error('64 retained versions reached. Remove a checkpoint first.');
  const next=[{...shape(row,true),label:label.trim(),createdAt:new Date().toISOString()},...rows];
  await storage.set({[versionKey(id)]:next});
  if(!sameScriptCatalog(await retained(id),next))throw Error('Could not verify retained version.');
  return next;
 }
 const hasOwn=(value,names)=>value&&typeof value==='object'&&!Array.isArray(value)&&
   Object.keys(value).length===names.length&&names.every(name=>Object.hasOwn(value,name));
 function validateScriptList(scripts) {
  if(!Array.isArray(scripts))throw Error('The userscript catalog must be an array.');
 }
 function assertSeparateSiteOwners(map){
  const claimed=new Map();
  for(const {payload} of map.values()){
   const key=JSON.stringify([payload.namespace,payload.name]),sites=claimed.get(key)??new Set();
   for(const origin of scriptOrigins(payload.script)){
    if([...sites].some(site=>managedSitesOverlap(site,origin)))throw Error('A userscript with this name and namespace already runs on one of these websites.');
    sites.add(origin);
   }
   claimed.set(key,sites);
  }
 }
 async function parseList(scripts,author=false){
  validateScriptList(scripts);
  const map=new Map();
  for(const row of scripts){
   const legacy=hasOwn(row,['source','sha256','enabled']), modern=hasOwn(row,['package','sha256','enabled'])||(!author&&hasOwn(row,['package','sha256','enabled','compiled']));
   if((!legacy&&!modern)||(legacy&&typeof row.source!=='string')||
      typeof row.sha256!=='string'||!userScriptSHA.test(row.sha256)||typeof row.enabled!=='boolean')
    throw Error('Invalid catalog entry or SHA-256');
   const payload=modern?await prepareRegistryManagedPackage(row.package,row.sha256,row.compiled,{author}):await prepareManagedSource(row.source,row.sha256);
   if(map.has(payload.script.id))throw Error('Duplicate userscript identity');
   map.set(payload.script.id,wrap(payload,row.enabled));
  }
  assertSeparateSiteOwners(map);
  return map;
 }
 async function load(){
  const result=(await storage.get(SCRIPT_CATALOG_KEY))[SCRIPT_CATALOG_KEY];
  if(result===undefined){const map=new Map();testRouter?.observe(map);return map;}
  if(!hasOwn(result,['version','scripts'])||![1,2].includes(result.version))throw Error('Unsupported userscript catalog format');
  const map=await parseList(result.scripts);testRouter?.observe(map);return map;
 }
 async function globalEnabled(){return (await storage.get(SCRIPT_GLOBAL_KEY))[SCRIPT_GLOBAL_KEY]!==false;}
 async function liveStatus(api){
  if(!api)return {available:false,rows:new Map()};
  try{
   const rows=await api.getScripts();
   if(!Array.isArray(rows))throw Error('Invalid browser registry');
   return {available:true,rows:new Map(rows.map(row=>[row.id,row]))};
  }catch{return {available:false,rows:new Map()};}
 }
 function assertCurrent(record,sha){
  if(!record||typeof sha!=='string'||record.payload.sha256!==sha)throw Error('Userscript changed. Reload the manager before editing this copy.');
 }
 function packageAtPath(record,sha,origins,path){
  if(!isManagedFilePath(path))throw Error('Supply an exact relative file path in the userscript package.');
  assertCurrent(record,sha);
  const actual=scriptOrigins(record.payload.script);
  if(actual.length!==origins.length||actual.some((origin,index)=>origin!==origins[index]))
   throw Error('Userscript allowed websites changed. Supply the full exact website list.');
  if(!record.payload.package)throw Error('File operations require a managed userscript package.');
  return record.payload.package;
 }
 function view(map,live,targets,global){
  return [...map.values()].map(({payload,enabled})=>{
   const {id,allFrames,runAt,js}=payload.script,browser=live.rows.get(id);
   const origins=scriptOrigins(payload.script),origin=origins[0];
   const fields=payload.package?{kind:'package',...payload.package}:{kind:'legacy',source:js[0].code};
   return {...fields,ui:managedUIInfo(payload.package),icon:managedUIIcon(payload.package),id,name:payload.name,namespace:payload.namespace,scope:origin,origin,origins,world:payload.package?.world??'page',
    targets:[...targets].filter(([site])=>origins.includes(ALL_WEBSITES)?globalWebOrigin(site):origins.some(scope=>managedSiteMatches(scope,site))).flatMap(([site,tabs])=>tabs.map(tab=>({...tab,origin:site}))),bytes:payload.bytes,sha256:payload.sha256,
    enabled,allFrames,runAt,registered:live.available&&matchesUserScript(browser,payload.script),conflict:live.available&&!!browser&&(!enabled||!global||!matchesUserScript(browser,payload.script))};
  });
 }
 // Do not remove foreign IDs or reconcile an externally changed script silently.
 async function writeSingle(api,before,after,id,expectedRow,check,global,onDispatch){
  const script=global&&after?.enabled?after.payload.script:null;
  const previous=before?.payload.script;
  if(expectedRow&&!matchesUserScript(expectedRow,previous||script))
   throw Error('Browser registry conflicts with this saved script. No change was made.');
  if(!expectedRow&&!script)return false;
  if(script&&matchesUserScript(expectedRow,script))return false;
  if(!api)throw Error('Turn on Allow User Scripts in Brave extension settings.');
  if(script&&!await granted(script.matches))throw Error('Allow Browser Bridge on the selected website in Brave settings.');
  await check();
  if(script)await configureManagedWorld(api,script);
  await check();
  onDispatch();
  if(expectedRow&&script)await api.update([script]);
  else if(script)await api.register([script]);
  else await api.unregister({ids:[id]});
  return true;
 }
 async function verify(api,id,expected){
  const rows=await api.getScripts({ids:[id]});
  if(!Array.isArray(rows)||(expected?(rows.length!==1||!matchesUserScript(rows[0],expected)):rows.length!==0))
   throw Error('Browser registry change could not be verified. Reopen the manager before retrying.');
 }
 async function saveCatalog(map){
  const scripts=serializeCatalog(map,true);validateScriptList(scripts);
  await storage.set({[SCRIPT_CATALOG_KEY]:{version:2,scripts}});
 }
 async function restoreSingle(api,id,previous,attempted){
  const live=await liveStatus(api),observed=live.rows.get(id);
  if(!live.available)throw Error('Browser registry unavailable.');
  const same=(a,b)=>b?matchesUserScript(a,b):!a;
  if(same(observed,previous))return;
  if(!same(observed,attempted))throw Error('Unexpected browser registration.');
  if(previous){if(observed)await api.update([previous]);else await api.register([previous]);}
  else await api.unregister({ids:[id]});
  await verify(api,id,previous);
 }
 async function mutateOne(map,id,next,{check=noopScriptCheck,requireBrowser=false,finalCheck=true,onRevisionApplied,deferLive=false}={}){
  const previous=map.get(id),copy=new Map(map);
  if(previous&&next&&previous.payload.package?.world!==next.payload.package?.world&&
     !previous.payload.lifecycle?.writableSettings&&!next.payload.lifecycle?.writableSettings)
   throw Error('Create a separate userscript to change its execution world.');
  if(next) copy.set(id,next);else copy.delete(id);
  assertSeparateSiteOwners(copy);
  // Validate the candidate before changing Chrome.
  const desired={version:2,scripts:serializeCatalog(copy,true)};
  validateScriptList(desired.scripts);
  const api=browserAPI(),status=await liveStatus(api),oldRow=status.rows.get(id);
  const global=await globalEnabled();
  const expectedAfter=global&&next?.enabled?next.payload.script:null;
  const mustAccess=!!(requireBrowser||(global&&(previous?.enabled||next?.enabled)));
  // When Brave has explicitly made user scripts unavailable, a previously
  // enabled record might resume once the switch returns. Never lose its source
  // or desired state through an unverified disable/delete.
  if(mustAccess&&!status.available)throw Error('Turn on Allow User Scripts in Brave extension settings to apply this change.');
  const prior=(await storage.get(SCRIPT_CATALOG_KEY))[SCRIPT_CATALOG_KEY];
  let dispatched=false,saving=false;
  try{
   const changed=await writeSingle(status.available?api:null,previous,next,id,oldRow,check,global,()=>{dispatched=true;});
   if(changed)await verify(api,id,expectedAfter);
   // Reconcile a dispatched change even if its originating request was cancelled.
   else await check();
   saving=true;
   await storage.set({[SCRIPT_CATALOG_KEY]:desired});
  }catch(error){
   if(!dispatched&&!saving)throw error;
   let committed=false;
   try{
    if(saving){
     const stored=(await storage.get(SCRIPT_CATALOG_KEY))[SCRIPT_CATALOG_KEY];
     committed=sameScriptCatalog(stored,desired);
     if(!committed&&!sameScriptCatalog(stored,prior))throw Error('Unexpected userscript catalog.');
    }
    if(!committed&&dispatched)await restoreSingle(api,id,oldRow,expectedAfter);
   }catch{throw Error('Userscript update could not be reconciled. Reopen the manager and inspect registrations before retrying.');}
   if(!committed)throw Error(saving?'Could not save userscripts locally. The prior settings were kept.':
    'Could not verify the browser registry change. The prior settings were kept.');
  }
  if(finalCheck)await check();
  testRouter?.observe(copy);
  const before=previous?.payload.package,after=next?.payload.package;
  // A code save is authoritative only after registration and catalog commit.
  // Automatic activation is best effort, never a reason to undo saved source.
  // Scope/world/frame/timing edits are deliberately not live replacements.
  if(!deferLive&&global&&previous?.enabled&&next?.enabled&&before&&after&&
     previous.payload.lifecycle&&next.payload.lifecycle&&previous.payload.sha256!==next.payload.sha256&&
     sameScope(previous.payload.script,next.payload.script)&&
     previous.payload.script.allFrames===next.payload.script.allFrames&&previous.payload.script.runAt===next.payload.script.runAt){
   const settingsOnly=next.payload.lifecycle.reactiveSettings&&
    before.files.find(f=>f.path===MANAGED_UI_SETTINGS)?.source!==after.files.find(f=>f.path===MANAGED_UI_SETTINGS)?.source&&
    sameScriptCatalog({...before,files:before.files.filter(f=>f.path!==MANAGED_UI_SETTINGS)},
                      {...after,files:after.files.filter(f=>f.path!==MANAGED_UI_SETTINGS)});
   const sync=settingsOnly?liveControl?.syncSettings:liveControl?.syncRevision;
   if(sync){
    let result;
    try{
     // A still-running checkpoint may predate the immediately preceding save.
     // Only accept an exact retained source hash with the same execution scope.
     const known=[previous.payload.sha256],uiCompatible=[];
     if(!settingsOnly&&sameManagedRuntime(previous.payload,next.payload))uiCompatible.push(previous.payload.sha256);
     if(!settingsOnly)for(const version of await retained(id)){
      const pkg=version.package;
      if(!pkg||!userScriptSHA.test(version.sha256)||
         !['name','namespace','origin','origins','world','allFrames','runAt'].every(key=>sameScriptCatalog(pkg[key],before[key])))continue;
      if(await managedDigest(pkg)===version.sha256){
       known.push(version.sha256);
       if(sameManagedRuntime(version,next.payload))uiCompatible.push(version.sha256);
      }
     }
     result=await sync(previous.payload,next.payload,check,known,uiCompatible);
    }catch{result={applied:0,failed:1,deferred:0,skipped:0};}
    onRevisionApplied?.(result);
   }
  }
  return copy;
 }
 async function changeWebsites(map,previous,payload) {
  const old=previous.payload,from=old.script.id,to=payload.script.id,sameID=from===to;
  if(old.name!==payload.name||old.namespace!==payload.namespace||
     !!old.package!==!!payload.package||old.package?.world!==payload.package?.world||
     sameScope(old.script,payload.script))
   throw Error('Only the allowed websites can change a userscript identity in this edit.');
  if(!sameID&&map.has(to))throw Error('This userscript already exists on the selected website.');
  // Keep catalog order and enabled state. Private storage stays with its original origin.
  const copy=new Map([...map].map(([id,row])=>id===from?[to,wrap(payload,previous.enabled)]:[id,row]));
  assertSeparateSiteOwners(copy);
  const catalog={version:2,scripts:serializeCatalog(copy,true)};
  validateScriptList(catalog.scripts);
  const api=browserAPI(),live=await liveStatus(api),oldRow=live.rows.get(from);
  const desired=previous.enabled&&await globalEnabled()?payload.script:null;
  if(desired&&!live.available)
   throw Error('Turn on Allow User Scripts in Brave extension settings to apply this change.');
  if((oldRow&&!matchesUserScript(oldRow,old.script))||!sameID&&live.rows.has(to))
   throw Error('Browser registry conflicts with this website list change. No change was made.');
  if(desired&&!await granted(desired.matches))
   throw Error('Allow Control on the selected websites in Brave settings. The previous website list was not changed.');
  const before=(await storage.get(SCRIPT_CATALOG_KEY))[SCRIPT_CATALOG_KEY];
  if(desired)await configureManagedWorld(api,desired);
  let saving=false;
  try{
   if(sameID&&oldRow&&desired)await api.update([desired]);
   else{
    if(oldRow)await api.unregister({ids:[from]});
    if(desired)await api.register([desired]);
   }
   if(oldRow||desired){
    if(!sameID)await verify(api,from,null);
    await verify(api,to,desired);
   }
   saving=true;await storage.set({[SCRIPT_CATALOG_KEY]:catalog});
  }catch{
   try{
    if(saving){
     const saved=(await storage.get(SCRIPT_CATALOG_KEY))[SCRIPT_CATALOG_KEY];
     if(sameScriptCatalog(saved,catalog))return copy;
     if(!sameScriptCatalog(saved,before))throw Error('Unexpected catalog after storage write.');
    }
    if(oldRow||desired){
     // Reconcile actual rows even if an API rejected after applying its write.
     const current=await liveStatus(api);
     if(!current.available)throw Error('Browser registry unavailable.');
     const newRow=current.rows.get(to),currentOld=current.rows.get(from);
     if(sameID){
      if(newRow&&(!oldRow||!matchesUserScript(newRow,oldRow))){
       if(!desired||!matchesUserScript(newRow,desired))throw Error('Unexpected registration.');
       if(oldRow)await api.update([oldRow]);else await api.unregister({ids:[to]});
      }else if(oldRow&&!newRow)await api.register([oldRow]);
     }else{
      if(newRow){
       if(!desired||!matchesUserScript(newRow,desired))throw Error('Unexpected new registration.');
       await api.unregister({ids:[to]});
      }
      if(oldRow&&!currentOld)await api.register([oldRow]);
      await verify(api,to,null);
     }
     await verify(api,from,oldRow);
    }
   }catch{throw Error('Website list change could not be reconciled. Reopen the manager and inspect registrations before retrying.');}
   throw Error('Could not change the userscript website list. The previous settings were kept.');
  }
  return copy;
 }
 async function resumeEnabled(map,api,live) {
  if(!live.available||!await globalEnabled())return [];
  const absent=[];
  for(const [id,{enabled,payload}] of map){
   if(!enabled||live.rows.has(id)||!await granted(payload.script.matches))continue;
   absent.push(payload.script);
  }
  if(!absent.length)return [];
  for(const script of absent)await configureManagedWorld(api,script);
  await api.register(absent);
  const after=await api.getScripts({ids:absent.map(s=>s.id)});
  if(!absent.every(script=>after.some(row=>matchesUserScript(row,script))))throw Error('Browser did not confirm restoration of enabled scripts.');
  for(const row of after)live.rows.set(row.id,row);
  return absent.map(script=>script.id);
 }
 async function describe(map){
  const api=browserAPI(),live=await liveStatus(api);
  let warning='';
  try{await resumeEnabled(map,api,live);}catch{warning='Some enabled scripts could not be registered. Review Brave website and User Scripts access.';}
  let targets=new Map();
  if(liveControl)try{
   const origins=new Set([...map.values()].filter(row=>row.payload.package).flatMap(row=>scriptOrigins(row.payload.script)));
   targets=await liveControl.targetsForOrigins(origins);
  }catch{warning||='Matching tabs could not be checked.';}
  const global=await globalEnabled();
  const items=await Promise.all(view(map,live,targets,global).map(async row=>row.world==='isolated'&&row.origin!==ALL_WEBSITES?
   {...row,storageSites:await Promise.all(row.origins.map(async origin=>({origin,id:await userscriptSiteID(origin,row.namespace,row.name)})))}:row));
  return {available:live.available,globalEnabled:global,warning,items};
 }
 async function catalog(map,origin=null) {
  const api=browserAPI(),live=await liveStatus(api),global=await globalEnabled();
  const items=view(map,live,new Map(),global).filter(row=>!origin||row.origins.some(site=>site===ALL_WEBSITES?globalWebOrigin(origin):managedSiteMatches(site,origin)))
   .map(({id,name,namespace,origin:primary,origins,kind,enabled,registered,conflict,sha256,runAt,allFrames,bytes,files,world,ui,icon})=>
    ({id,name,namespace,origin:origin??primary,...(origins.includes(ALL_WEBSITES)?{allWebsites:true}:{}),...(origins.length>1?{origins}:{}),kind,enabled,registered,conflict,sha256,runAt,allFrames,bytes,world,ui,...(icon?{icon}:{}),
     files:kind==='package'?files.map(({path})=>({path,kind:path.endsWith('.d.ts')?'types':path.endsWith('.ts')?'typescript':path.endsWith('.js')?'script':'asset'})):[{path:'script.user.js',kind:'script'}]}));
  return {available:live.available,globalEnabled:global,items};
 }
 async function toggleGlobal(next,expected,check) {
  if(typeof next!=='boolean'||(expected!==undefined&&typeof expected!=='boolean'))throw Error('Expected a boolean auto-run state');
  const map=await load(),previous=await globalEnabled();
  if(expected!==undefined&&previous!==expected)throw Error('Global state changed; refresh the catalog.');
  if(previous===next)return catalog(map);
  const api=browserAPI(),live=await liveStatus(api),touched=[];
  if(!live.available&&map.size)throw Error('Turn on Allow User Scripts before changing managed auto-run.');
  for(const [id,{payload,enabled}] of map){
   const row=live.rows.get(id);
   if(row&&!matchesUserScript(row,payload.script))throw Error('A registered script conflicts with the saved catalog.');
   if(!next&&row)touched.push(row);
   if(next&&enabled&&!row&&await granted(payload.script.matches))touched.push(payload.script);
  }
  const ids=touched.map(row=>row.id);
  await check();
  if(ids.length){
   if(next){for(const script of touched)await configureManagedWorld(api,script);await check();await api.register(touched);}
   else await api.unregister({ids});
  }
  try {
   for(const item of touched)await verify(api,item.id,next?item:null);
   await storage.set({[SCRIPT_GLOBAL_KEY]:next});
  }catch{
   try{
    if(ids.length){
     const rows=(await liveStatus(api)).rows;
     if(next){
      const owned=touched.filter(item=>matchesUserScript(rows.get(item.id),item));
      if(owned.length)await api.unregister({ids:owned.map(item=>item.id)});
     }else{
      const absent=touched.filter(item=>!rows.has(item.id));
      if(absent.length)await api.register(absent);
     }
     for(const item of touched)await verify(api,item.id,next?null:item);
    }
   }catch{throw Error('Global auto-run change was not reconciled; inspect the catalog before retrying.');}
   throw Error('Could not save global auto-run; previous registrations were restored.');
  }
  return catalog(map);
 }
 async function lifecycle(input){
  if(!liveControl)throw Error('Live userscripts are unavailable.');
  const {op,check=noopScriptCheck}=input;
  if(!['load','unload','status','replace','reload'].includes(op))throw Error('Choose a userscript lifecycle operation.');
  const map=input.map??await load();
  if(['load','replace','reload'].includes(op)&&!await globalEnabled())throw Error('Managed userscripts are paused.');
  let payload,id,previous;
  if(op==='replace'){
   payload=input.prepared??await prepareRegistryManagedPackage(input.package,input.sourceSHA,undefined,{author:true});
   id=payload.script.id;previous=map.get(id);
   if(input.id!=null&&input.id!==id)throw Error('Package identity cannot be changed in a live replacement.');
   if(input.native&&(scriptOrigins(payload.script).length!==1||previous&&scriptOrigins(previous.payload.script).length>1))
    throw Error('Use the Manager to update a userscript with multiple allowed websites.');
   if(!previous){
    // The previous Bridge version registered directly in Chrome. Adopt only
    // the exact explicit legacy revision, and keep the same logical ID.
    const live=await liveStatus(browserAPI()),row=live.rows.get(id),source=row?.js?.[0]?.code;
    if(row){
     if(typeof source!=='string'||!input.previousSHA)throw Error('An unmanaged registration already uses this identity.');
     const legacy=await prepareManagedSource(source,input.previousSHA);
     if(!matchesUserScript(row,legacy.script)||legacy.script.id!==id)
      throw Error('The unmanaged registration does not match the approved legacy revision.');
     previous=wrap(legacy,true);
     map.set(id,previous);
    }
   }
   if(previous?.payload.sha256!==payload.sha256){
    if(previous)assertCurrent(previous,input.previousSHA);
    else if(input.previousSHA)throw Error('Expected userscript revision is not installed.');
   }
   if(previous&&!sameScope(previous.payload.script,payload.script))throw Error('Change the allowed websites in Userscript Settings.');
   const proposed=new Map(map);
   proposed.set(id,wrap(payload,previous?.enabled??true));
   assertSeparateSiteOwners(proposed);
  }else{
   id=input.id;previous=map.get(id);
   if(typeof id!=='string'||!userScriptID.test(id))throw Error('Invalid userscript identity.');
   assertCurrent(previous,input.sha256);
   payload=previous.payload;
   if(!payload.lifecycle)throw Error('This legacy script has no load/unload lifecycle. Convert it to a package first.');
  }
  if(op==='replace'&&(previous?previous.payload.package?.world!==payload.package?.world:payload.package?.world==='isolated'))
   throw Error('Save a new isolated userscript before live load. An installed script cannot change worlds.');
  const origins=scriptOrigins(payload.script);
  if(input.expectedOrigin!==undefined&&!scriptMatchesOrigin(payload.script,input.expectedOrigin))
   throw Error('Userscript origin does not match the approved target.');
  await check();
  const target=input.target??await liveControl.targetForTab(input.tabId,input.expectedOrigin??(origins.length===1?origins[0]:origins));
  if(op!=='status'&&await testRouter?.isOverridden(target.tabId,id))throw Error('This tab has a test override. Use test_session to change its running revision.');
  const origin=target?.url?new URL(target.url).origin:input.expectedOrigin??(origins.length===1?origins[0]:null);
  if(!scriptMatchesOrigin(payload.script,origin)||input.expectedOrigin!==undefined&&input.expectedOrigin!==origin)
   throw Error('Userscript origin does not match the approved target.');
  const live=await liveControl.operation(target,origin,check);
  if(op!=='replace'){
   const frames=await live.run(payload,op,{allFrames:op==='unload'||op==='status'||payload.script.allFrames});
   if(op==='reload'&&!payload.script.allFrames&&frames.every(frame=>frame.ok))
    frames.push(...await live.run(payload,'retire',{onlyChildren:true,force:true}));
   return {id,sha256:payload.sha256,frames,ok:frames.every(frame=>frame.ok),requiresReload:frames.some(frame=>frame.requiresReload)};
  }

  const transaction=crypto.randomUUID(),oldSHA=previous?.payload.sha256;
  const subframes=!!previous?.payload.script.allFrames&&!payload.script.allFrames;
  const touchesFrames=payload.script.allFrames||subframes;
  if(previous?.payload.lifecycle){
   const states=await live.run(previous.payload,'status',{allFrames:touchesFrames});
   if(!states.every(frame=>frame.ok))throw Error('Could not verify the previous revision in each affected frame.');
   const running=states.some(frame=>frame.sha256);
   const deferred=states.some(frame=>frame.state==='blocked'||(frame.sha256&&
     ((subframes&&frame.frameId!==0)||frame.sha256!==payload.sha256)&&
     (frame.sha256!==oldSHA||frame.canUnload!==true)));
   if(deferred||input.onlyIfRunning&&!running){
    await mutateOne(map,id,wrap(payload,previous.enabled),{check});
    return {id,sha256:payload.sha256,previous_sha256:oldSHA,frames:states,ok:true,saved:true,requiresReload:deferred};
   }
  }
  const partial=async()=>{
   try{
    const undone=await live.run(payload,'rollback',{transaction,allFrames:touchesFrames});
    return undone.every(frame=>frame.ok);
   }catch{return false;}
  };
  let frames;
  try{
   frames=await live.run(payload,'replace',{transaction,previousSHA:oldSHA});
   if(subframes&&!frames.some(frame=>frame.requiresReload)){
    frames.push(...await live.run(payload,'retire',{transaction,previousSHA:oldSHA,onlyChildren:true}));
   }
   if(!frames.every(frame=>frame.ok||(subframes&&frame.frameId!==0&&frame.state==='unload_failed'))){
    const restored=await partial();
    return {id,sha256:oldSHA??null,frames,ok:false,saved:false,rolledBack:restored};
   }
  }catch(error){
   // Roll back only this exact transaction in the inventoried documents,
   // not a newly navigated page or an independently installed revision.
   const restored=await partial();
   if(!restored)throw Error('Live update was not verified. Inspect the approved document before retrying.');
   throw error;
  }
  try{
   await mutateOne(map,id,wrap(payload,previous?.enabled??true),{check,requireBrowser:true,finalCheck:false});
  }catch(error){
   const restored=await partial();
   if(!restored)throw Error('The live revision could not be rolled back after saving failed. Inspect the approved document.');
   throw error;
  }
  // A lost cleanup acknowledgement does not undo an already saved/active
  // revision. The next document will still run exactly one registration.
  let committed=false;
  try{committed=(await live.run(payload,'commit',{transaction,allFrames:touchesFrames})).every(row=>row.ok);}catch{}
  return {id,sha256:payload.sha256,previous_sha256:oldSHA??null,frames,ok:true,saved:true,committed,requiresReload:frames.some(frame=>frame.requiresReload)};
 }
 async function exportBackup(map,allowVersion=()=>true){
   const backup={format:SCRIPT_BACKUP_FORMAT,version:2,scripts:serializeCatalog(map)};
   const versions=[];
   for(const [id,row] of map){
    const checkpoints=await retained(id);
    if(!checkpoints.length)continue;
    const entries=[];
    for(const version of checkpoints){
     const payload=await prepareRegistryManagedPackage(version.package,version.sha256,version.compiled);
     if(payload.script.id!==id||!allowVersion(payload))throw Error('A retained revision is outside the requested backup scope.');
     // Compiled artifacts are regenerated from the original source at import.
     entries.push({...shape(wrap(payload,version.enabled)),label:version.label,createdAt:version.createdAt});
    }
    versions.push({id,entries});
   }
   if(versions.length)backup.versions=versions;
   return backup;
 }
 async function parseBackup(backup,allowVersion=()=>true){
   const basic=hasOwn(backup,['format','version','scripts']);
   const history=hasOwn(backup,['format','version','scripts','versions'])&&backup.version===2;
   if((!basic&&!history)||backup.format!==SCRIPT_BACKUP_FORMAT||backup.version!==2)
    throw Error('Choose a Browser Bridge userscripts backup.');
   const rows=await parseList(backup.scripts,true),versions=new Map();
   if(history){
    if(!Array.isArray(backup.versions)||backup.versions.length>rows.size)throw Error('Invalid backup version history.');
    for(const group of backup.versions){
     if(!hasOwn(group,['id','entries'])||!rows.get(group.id)?.payload.package||versions.has(group.id)||
        !Array.isArray(group.entries)||group.entries.length>64)throw Error('Invalid retained version owner or count.');
     const entries=[],hashes=new Set();
     for(const version of group.entries){
      if(!hasOwn(version,['package','sha256','enabled','label','createdAt'])||
         typeof version.label!=='string'||version.label.length>120||
         typeof version.createdAt!=='string'||!Number.isFinite(Date.parse(version.createdAt))||
         hashes.has(version.sha256))throw Error('Invalid retained version metadata.');
      const {label,createdAt,...source}=version;
      const parsed=await parseList([source],true),record=parsed.get(group.id);
      if(!record?.payload.package||!allowVersion(record.payload))throw Error('Retained revision is outside the requested backup scope.');
      hashes.add(version.sha256);
      entries.push({...shape(record,true),label,createdAt});
     }
     versions.set(group.id,entries);
    }
   }
   return {rows,versions};
 }
 async function planRestore(imported,versions=new Map()){
   const map=await load(),copy=new Map(map),add=[],history={};
   for(const [id,row] of imported){
    const current=map.get(id);
    if(current){
     if(current.payload.sha256!==row.payload.sha256||current.enabled!==row.enabled)
      throw Error('Backup conflicts with an existing userscript. Existing scripts were not changed.');
    }else{copy.set(id,row);add.push(row);}
   }
   assertSeparateSiteOwners(copy);
   validateScriptList(serializeCatalog(copy,true));
   for(const [id,entries] of versions){
    const existing=await retained(id),hashes=new Set(existing.map(v=>v.sha256));
    const merged=[...existing,...entries.filter(v=>!hashes.has(v.sha256))];
    if(merged.length>64)throw Error('Restore would exceed 64 retained versions for a script. No changes made.');
    if(merged.length!==existing.length)history[versionKey(id)]=merged;
   }
   return {map,copy,add,history};
 }
 async function restoreParsed(imported,versions=new Map()){
   const {map,copy,add,history}=await planRestore(imported,versions);
   if(!add.length&&!Object.keys(history).length)return {added:0,versionHistories:0,...await describe(map)};
   const api=browserAPI(),live=await liveStatus(api),global=await globalEnabled(),enabled=global?add.filter(row=>row.enabled).map(row=>row.payload.script):[];
   if(enabled.length&&!live.available)throw Error('Turn on Allow User Scripts in Brave before restoring enabled scripts.');
   if(add.some(row=>live.rows.has(row.payload.script.id)))throw Error('Backup conflicts with an unmanaged browser registration.');
   for(const script of enabled)if(!await granted(script.matches))throw Error('A backup site is not granted in Brave site access.');
   const desired={[SCRIPT_CATALOG_KEY]:{version:2,scripts:serializeCatalog(copy,true)},...history};
   const keys=Object.keys(desired),prior=await storage.get(keys);
   if(enabled.length){for(const script of enabled)await configureManagedWorld(api,script);await api.register(enabled);}
   try{
    for(const script of enabled)await verify(api,script.id,script);
    await storage.set(desired);
    const stored=await storage.get(keys);
    if(!sameScriptCatalog(stored,desired))throw Error('Backup storage readback mismatch.');
   }catch(error){
    // Check for a committed write before undoing any registrations. Never
    // destroy a valid imported history on an ambiguous storage receipt.
    const stored=await storage.get(keys);
    if(!sameScriptCatalog(stored,desired)){
     if(!sameScriptCatalog(stored,prior))throw Error('Backup storage outcome uncertain. Reopen the manager and inspect the catalog before retrying.');
     if(enabled.length){try{await api.unregister({ids:enabled.map(script=>script.id)});for(const script of enabled)await verify(api,script.id,null);}
      catch{throw Error('Storage failed and restored registrations could not be rolled back.');}}
     throw Error('Could not save the backup. Existing scripts were not changed.');
    }
   }
   return {added:add.length,versionHistories:Object.keys(history).length,...await describe(copy)};
 }
 // Browser UI switches can also apply the saved setting to one open document.
 async function changeEnabled(map,id,row,enabled,{tabId,origin,check=noopScriptCheck}={}){
  const interactive=Number.isSafeInteger(tabId);
  const shouldApply=interactive&&row.payload.lifecycle&&liveControl&&(!enabled||await globalEnabled());
  let target,liveError;
  if(shouldApply){
   await check();
   const sites=scriptOrigins(row.payload.script);
   try{target=await liveControl.targetForTab(tabId,origin??(sites.length===1?sites[0]:sites));}
   catch{liveError='Auto-run saved. The selected page is unavailable or has changed.';}
  }
  // A tab switch after the write should report the saved state and skip live execution.
  const next=await mutateOne(map,id,wrap(row.payload,enabled),{check,finalCheck:!interactive});
  let outcome;
  if(target){
   try{
    outcome=await lifecycle({op:enabled?'load':'unload',id,sha256:row.payload.sha256,
     expectedOrigin:origin,target,check,map:next});
   }catch{liveError='Auto-run saved. The current page could not be updated.';}
  }
  return {next,...(outcome?{outcome}:{}),...(liveError?{liveError}:{})};
 }
 // Storage hooks can run while the mutation queue awaits a page script.
 // Read committed ownership without taking its lock.
 async function saveSettings(id,sha,settings,check,deferLive=false){
   const map=await load(),row=map.get(id);assertCurrent(row,sha);
   const pkg=row.payload.package,info=managedUIInfo(pkg);
   if(!pkg||!info.settings||!(info.page||info.popup))throw Error('This script has no writable settings asset.');
   const source=JSON.stringify(settings,null,2)+'\n';
   const files=pkg.files.map(f=>f.path===MANAGED_UI_SETTINGS?{path:f.path,source}:f);
   const next={...pkg,files};managedUISettings(next);
   if(pkg.files.find(f=>f.path===MANAGED_UI_SETTINGS).source===source)return {sha256:sha,changed:false};
   const payload=await prepareRegistryManagedPackage(next,undefined,undefined,{author:true});
   let sync;
   await mutateOne(map,id,wrap(payload,row.enabled),{check,deferLive,onRevisionApplied:value=>{sync=value;}});
   return {sha256:payload.sha256,changed:true,applied:!!sync&&sync.failed===0&&!sync.deferred,reloadRequired:!sync||sync.failed>0||!!sync.deferred,...(sync?{sync}:{})};
 }
 async function scopedOwners(origin){
  const stored=(await storage.get(SCRIPT_CATALOG_KEY))[SCRIPT_CATALOG_KEY];
  const out=[];
  for(const row of (Array.isArray(stored?.scripts)?stored.scripts:[])){
   const pkg=row?.package;
   if(pkg){
    if(typeof pkg.origin!=='string'||typeof pkg.namespace!=='string'||typeof pkg.name!=='string')continue;
    const sites=pkg.origins??[pkg.origin];
    if(!Array.isArray(sites)||sites[0]!==pkg.origin||new Set(sites).size!==sites.length||origin&&!sites.includes(origin))continue;
    try{sites.forEach(checkManagedOrigin);}catch{continue;}
    const id=await userscriptSiteID(pkg.origin,pkg.namespace,pkg.name);
    for(const site of (origin?[origin]:sites))
     out.push({id,origin:site,storageId:site===pkg.origin?id:await userscriptSiteID(site,pkg.namespace,pkg.name),
      world:pkg.world??'page',allFrames:pkg.allFrames===true});
   }else if(!origin&&typeof row?.source==='string'){
    try{
     const payload=await prepareManagedSource(row.source,row.sha256),id=payload.script.id;
     for(const site of scriptOrigins(payload.script))
      out.push({id,origin:site,storageId:await userscriptSiteID(site,payload.namespace,payload.name),world:'page'});
    }catch{}
   }
  }
  return out;
 }
 return {
  testSnapshot:()=>serialize(load),
  testExclusive:fn=>serialize(async()=>fn(await load())),
  testGlobal:globalEnabled,
  promoteTest:(pkg,sha,baseSHA,check=noopScriptCheck)=>serialize(async()=>{
   const payload=await prepareRegistryManagedPackage(pkg,sha,undefined,{author:true}),id=payload.script.id;
   const map=await load(),old=map.get(id);
   if(old){
    assertCurrent(old,baseSHA);
    if(!old.payload.package||!sameScope(old.payload.script,payload.script)||old.payload.script.world!==payload.script.world)
     throw Error('Test publication cannot change the saved identity, scope or execution world.');
    await check();await retain(id,old,'Before test publication');
   }else if(baseSHA!==null)throw Error('The saved base revision no longer exists.');
   let autoUpdate;
   await mutateOne(map,id,wrap(payload,old?.enabled??false),{check,onRevisionApplied:r=>{autoUpdate=r;}});
   return {id,sha256:payload.sha256,previous_sha256:baseSHA,enabled:old?.enabled??false,checkpoint:!!old,...(autoUpdate?{autoUpdate}:{})};
  }),
  scopedOwners,
  versions:(op,id,sha,origin,options={},check=noopScriptCheck)=>serialize(async()=>{
   const map=await load(),row=map.get(id);assertCurrent(row,sha);
   if(origin!==undefined&&(!scriptScopeApproved(row.payload.script,origin)||!scriptIsGlobal(row.payload.script)&&scriptOrigins(row.payload.script).length!==1))throw Error('Use Manager for multi-site checkpoints; version scope must match.');
   await check();
   if(op==='versions')return versionSummary(await retained(id));
   if(op==='retain_version')return versionSummary(await retain(id,row,options.label??''));
   const rows=await retained(id),version=rows.find(v=>v.sha256===options.version_sha256);
   if(!version)throw Error('Retained version not found.');
   if(op==='delete_version'){
    if(version.sha256===sha)throw Error('Retain a different current revision before deleting this checkpoint.');
    await check();await storage.set({[versionKey(id)]:rows.filter(v=>v!==version)});
    return versionSummary(await retained(id));
   }
   if(op!=='restore_version')throw Error('Unknown version operation.');
   const payload=await prepareRegistryManagedPackage(version.package,version.sha256,version.compiled,{author:true});
   if(payload.script.id!==id||!sameScope(payload.script,row.payload.script)||(payload.script.world!==row.payload.script.world&&!payload.lifecycle?.writableSettings&&!row.payload.lifecycle?.writableSettings))
    throw Error('Version identity, website scope or world differs.');
   // Save the current revision before switching; restore is reversible.
   await retain(id,row,'Before restore');
   let autoUpdate;
   if(sha!==payload.sha256)await mutateOne(map,id,wrap(payload,row.enabled),{check,onRevisionApplied:r=>{autoUpdate=r;}});
   return {sha256:payload.sha256,versions:versionSummary(await retained(id)),reloadRequired:sha!==payload.sha256&&(!autoUpdate||!!(autoUpdate.failed||autoUpdate.deferred)),...(autoUpdate?{autoUpdate}:{})};
  }),
  uiMessage:async(id,sha,target,request,check)=>{
   const validate=()=>serialize(async()=>{
    const row=(await load()).get(id);assertCurrent(row,sha);
    const pkg=row.payload.package,site=new URL(target.url).origin;
    if(await testRouter?.isOverridden(target.tabId,id))throw Error('Use the test session UI to inspect this draft.');
    if(!pkg||!managedUIInfo(pkg).popup||!row.enabled||!await globalEnabled()||!scriptMatchesOrigin(row.payload.script,site))
     throw Error('Live settings are not available for this script on this page.');
    if(!liveControl)throw Error('Live userscripts are unavailable.');
    if(request.frameId!==null&&(!Number.isSafeInteger(request.frameId)||request.frameId<0))throw Error('Invalid frame.');
    if(request.documentId!==undefined&&(typeof request.documentId!=='string'||request.documentId.length>128||request.frameId===null))throw Error('Invalid document identity.');
    if(JSON.stringify(request.message??null).length>16384)throw Error('Message too large.');
    return row.payload;
   });
   const payload=await validate();
   return liveControl.uiMessage(target,payload,request,check,validate);
  },
  uiReload:(id,sha,target,check)=>serialize(async()=>{
   const map=await load(),row=map.get(id);assertCurrent(row,sha);
   const pkg=row.payload.package,origin=new URL(target.url).origin;
   if(await testRouter?.isOverridden(target.tabId,id))throw Error('Use test_session apply to reload the draft.');
   if(!pkg||!managedUIInfo(pkg).popup||!managedUILayout(pkg).popup.allowReload||
      !row.enabled||!await globalEnabled()||!scriptMatchesOrigin(row.payload.script,origin))
    throw Error('Script reload is unavailable on this page.');
   if(liveControl?.reloadUI)return liveControl.reloadUI(target,row.payload,check);
   const input={id,sha256:sha,target,expectedOrigin:origin,check,map};
   const status=await lifecycle({...input,op:'status'});
   if(!status.ok||status.frames.some(f=>f.state==='blocked'||f.requiresReload||f.sha256&&f.canUnload!==true))
    throw Error('The running script cannot unload cleanly. Refresh the website manually.');
   return lifecycle({...input,op:'reload'});
  }),
  uiRead:(id,surface,site)=>serialize(async()=>{
   const row=(await load()).get(id),pkg=row?.payload.package;
   if(!pkg||!['popup','page'].includes(surface))throw Error('No custom settings UI.');
   const info=managedUIInfo(pkg),view=info[surface]?surface:info.page?'page':info.popup?'popup':null;
   if(!view)throw Error('This script has no custom settings UI.');
   if(site&&!scriptMatchesOrigin(row.payload.script,site))throw Error('Site is outside the script scope.');
   const asset=path=>pkg.files.find(f=>f.path===path)?.source??'';
   return {id,name:pkg.name,sha256:row.payload.sha256,ui:info,layout:managedUILayout(pkg)[surface],site:site??null,
    html:asset('ui/'+view+'.html'),css:asset('ui/style.css')+'\n'+asset('ui/'+view+'.css'),
    js:asset('ui/settings.mjs')+'\n'+asset('ui/'+view+'.mjs'),settings:managedUISettings(pkg)};
  }),
  uiSave:(id,sha,settings,{check=noopScriptCheck}={})=>serialize(()=>saveSettings(id,sha,settings,check)),
  // Receiving portable settings updates saved source/registration only.
  // Never run the live settings callback or replace a running document.
  portableSaveSettings:(id,sha,settings)=>serialize(()=>saveSettings(id,sha,settings,noopScriptCheck,true)),
  runtimeLocalSpeech:(id,sha,origin,frameId,authorize)=>serialize(async()=>{
   const row=(await load()).get(id);assertCurrent(row,sha);
   const pkg=row.payload.package,script=row.payload.script;
   if(!row.enabled||!await globalEnabled()||script.world!=='USER_SCRIPT'||
      row.payload.lifecycle?.assets['local-speech.json']!=='true'||
      !scriptMatchesOrigin(script,origin)||(!script.allFrames&&frameId!==0))
    throw Error('Local speech scope is unavailable.');
   await authorize(pkg.origin===ALL_WEBSITES?ALL_WEBSITES:origin);
   const live=await liveStatus(browserAPI());
   if(!matchesUserScript(live.rows.get(id),script))throw Error('Userscript registration changed.');
   if(row.payload.lifecycle?.assets['browser-kokoro.json']==='true')return 'browser-kokoro';
   const token=pkg.files.find(f=>f.path==='token.txt')?.source.trim();
   if(!/^[a-f0-9]{64}$/.test(token||''))throw Error('Local speech token is unavailable.');
   return token;
  }),
  runtimeSettingsSave:(id,sha,settings,origin,frameId,authorize)=>serialize(async()=>{
   const row=(await load()).get(id);assertCurrent(row,sha);
   const pkg=row.payload.package,script=row.payload.script;
   if(!row.enabled||!await globalEnabled()||!row.payload.lifecycle?.writableSettings||
      script.world!=='USER_SCRIPT'||!scriptMatchesOrigin(script,origin)||(!script.allFrames&&frameId!==0))
    throw Error('Userscript settings scope is unavailable.');
   const capabilityOrigin=pkg.origin===ALL_WEBSITES?ALL_WEBSITES:origin;
   const check=()=>authorize(capabilityOrigin);
   await check();
   const live=await liveStatus(browserAPI());
   if(!matchesUserScript(live.rows.get(id),script))throw Error('Userscript registration changed.');
   return saveSettings(id,sha,settings,check);
  }),
  scopedBackup:(op,origin,backup,check=noopScriptCheck)=>serialize(async()=>{
   if(origin!==ALL_WEBSITES&&!globalWebOrigin(origin))throw Error('Choose an explicit approved backup scope.');
   const allowed=payload=>scriptOrigins(payload.script).length===1&&scriptScopeApproved(payload.script,origin);
   if(op==='export'){
    await check();
    return exportBackup(new Map([...await load()].filter(([,row])=>allowed(row.payload))),allowed);
   }
   if(op!=='import')throw Error('Unknown backup operation.');
   const {rows:imported,versions}=await parseBackup(backup,allowed);
   if([...imported.values()].some(row=>!row.payload.package||!allowed(row.payload)))
    throw Error('Backup contains a legacy script or a script outside the explicitly approved scope.');
   // Import scripts as disabled drafts; activation is a separate explicit call.
   const current=await load();
   const safe=new Map([...imported].map(([id,row])=>[id,current.get(id)?.payload.sha256===row.payload.sha256?current.get(id):wrap(row.payload,false)]));
   await check();
   return restoreParsed(safe,versions);
  }),
  lifecycle:input=>serialize(()=>lifecycle(input)),
  summary:(origin=null)=>serialize(async()=>catalog(await load(),origin)),
  global:(enabled,expected,check=noopScriptCheck)=>serialize(()=>toggleGlobal(enabled,expected,check)),
  details:(id,sha,origin)=>serialize(async()=>{
   const record=(await load()).get(id);assertCurrent(record,sha);
   if(!scriptScopeApproved(record.payload.script,origin))throw Error('Userscript scope changed. Supply the exact scope from the catalog.');
   return {id,origin,...shape(record)};
  }),
  readFile:(id,sha,origins,path,check=noopScriptCheck)=>serialize(async()=>{
   const pkg=packageAtPath((await load()).get(id),sha,origins,path);
   await check();
   const file=pkg.files.find(file=>file.path===path);
   if(!file)throw Error('The userscript file was not found.');
   return {id,origin:pkg.origin,sha256:sha,path,text:file.source};
  }),
  writeFile:(id,sha,origins,path,text,check=noopScriptCheck)=>serialize(async()=>{
   if(typeof text!=='string')throw Error('Supply the complete new file text as a string.');
   const map=await load(),row=map.get(id),pkg=packageAtPath(row,sha,origins,path),origin=pkg.origin;
   await check();
   const at=pkg.files.findIndex(file=>file.path===path);
   if(at!==-1&&pkg.files[at].source===text)return {id,origin,sha256:sha,path,enabled:row.enabled,changed:false};
   const files=pkg.files.slice();
   files[at===-1?files.length:at]={path,source:text};
   const payload=await prepareRegistryManagedPackage({...pkg,files},undefined,undefined,{author:true});
   let autoUpdate;
   await mutateOne(map,id,wrap(payload,row.enabled),{check,onRevisionApplied:r=>{autoUpdate=r;}});
   return {id,origin,sha256:payload.sha256,path,enabled:row.enabled,changed:true,...(autoUpdate?{autoUpdate}:{})};
  }),
  toggle:(id,sha,origin,enabled,check=noopScriptCheck,tabId)=>serialize(async()=>{
   const map=await load(),row=map.get(id);assertCurrent(row,sha);
   if(typeof enabled!=='boolean'||!(Number.isSafeInteger(tabId)?scriptMatchesOrigin(row.payload.script,origin):scriptScopeApproved(row.payload.script,origin)))throw Error('Userscript origin or state mismatch.');
   if(!Number.isSafeInteger(tabId)&&!scriptIsGlobal(row.payload.script)&&scriptOrigins(row.payload.script).length!==1)
    throw Error('Use the Manager to change auto-run for multiple allowed websites.');
   const {next,...result}=await changeEnabled(map,id,row,enabled,{tabId,origin,check});
   return {...await catalog(next,origin),...result};
  }),
  stage:(pkg,sourceSHA,expectedPrevious,check=noopScriptCheck,origin)=>serialize(async()=>{
   if(!pkg||pkg.origin!==origin||Object.hasOwn(pkg,'origins'))throw Error('Userscript origin does not match the single approved site.');
   const payload=await prepareRegistryManagedPackage(pkg,sourceSHA,undefined,{author:true}),id=payload.script.id,map=await load(),old=map.get(id);
   if(old)assertCurrent(old,expectedPrevious);
   else if(expectedPrevious)throw Error('Expected userscript revision is not installed.');
   if(old&&!scriptIsGlobal(old.payload.script)&&scriptOrigins(old.payload.script).length>1)throw Error('Use the Manager to update a userscript with multiple allowed websites.');
   let autoUpdate;
   await mutateOne(map,id,wrap(payload,old?.enabled??false),{check,onRevisionApplied:r=>{autoUpdate=r;}});
   return {id,sha256:payload.sha256,enabled:old?.enabled??false,...(autoUpdate?{autoUpdate}:{})};
  }),
  policySources:()=>serialize(async()=>{
   if(!await globalEnabled())return [];
   const map=await load(),live=await liveStatus(browserAPI());
   return [...map.values()].filter(({enabled,payload})=>enabled&&payload.package&&
    matchesUserScript(live.rows.get(payload.script.id),payload.script)).map(row=>row.payload.package);
  }),
  list:()=>serialize(async()=>describe(await load())),
  prepareExtensionReload:()=>serialize(async()=>{
   const key='managed_userscript_reload_handoff_v1';
   const existing=(await storage.get(key))[key];
   if(existing?.participants?.length)throw Error('A previous reload handoff is awaiting reconciliation.');
   if(!liveControl?.reloadParticipants||!await globalEnabled())return {retired:0};
   const map=await load(),live=await liveStatus(browserAPI()),candidates=[];
   for(const [id,row] of map){
    if(!row.enabled||row.payload.script.world!=='USER_SCRIPT'||!row.payload.lifecycle||
       !matchesUserScript(live.rows.get(id),row.payload.script))continue;
    candidates.push(...await liveControl.reloadParticipants(row.payload));
   }
   if(!candidates.length)return {retired:0};
   // Persist only confirmed retirements. Uncertain operations are never
   // replayed; the normal browser reload remains the safe fallback.
   const handoff={createdAt:Date.now(),participants:[]};
   const result={retired:0,deferred:0};
   for(const participant of candidates){
    const row=map.get(participant.id);
    if(!row||row.payload.sha256!==participant.sha256)continue;
    try{
     const status=await liveControl.reloadParticipant(row.payload,participant,'status');
     if(!status.ok||status.sha256!==participant.sha256||status.canUnload!==true||
        status.warning||status.unloadState||status.requiresReload){result.deferred++;continue;}
     const retired=await liveControl.reloadParticipant(row.payload,participant,'retire');
     if(!retired.ok||retired.state!=='unloaded'||retired.sha256!==null||retired.requiresReload){result.deferred++;continue;}
    }catch{result.deferred++;continue;}
    handoff.participants.push(participant);
    try{await storage.set({[key]:handoff});}
    catch(error){
     // A failure before the extension reload must not leave a known clean
     // instance stopped unnecessarily. The exact-document load is idempotent.
     try{await liveControl.reloadParticipant(row.payload,participant,'load');}catch{}
     throw error;
    }
    result.retired++;
   }
   return result;
  }),
  resumeExtensionReload:()=>serialize(async()=>{
   const key='managed_userscript_reload_handoff_v1';
   const handoff=(await storage.get(key))[key];
   if(!handoff)return {resumed:0,skipped:0};
   // Consume the journal before dispatching any load. A lost reply must
   // never cause a second execution of a userscript's raw statements.
   await storage.set({[key]:null});
   const result={resumed:0,skipped:0};
   if(!Array.isArray(handoff.participants)||!Number.isFinite(handoff.createdAt)||
      Date.now()-handoff.createdAt>300000||handoff.createdAt>Date.now()||
      !liveControl?.reloadParticipant||!await globalEnabled())return result;
   const map=await load(),live=await liveStatus(browserAPI());
   for(const participant of handoff.participants){
    const row=map.get(participant?.id);
    if(!row?.enabled||row.payload.sha256!==participant.sha256||
       row.payload.script.world!=='USER_SCRIPT'||!matchesUserScript(live.rows.get(participant.id),row.payload.script)){
     result.skipped++;continue;
    }
    try{
     const status=await liveControl.reloadParticipant(row.payload,participant,'status');
     if(!status.ok||status.warning||status.unloadState||status.requiresReload){result.skipped++;continue;}
     if(status.sha256===participant.sha256){result.resumed++;continue;}
     if(status.sha256!==null){result.skipped++;continue;}
     const loaded=await liveControl.reloadParticipant(row.payload,participant,'load');
     if(loaded.ok&&loaded.sha256===participant.sha256&&!loaded.requiresReload)result.resumed++;
     else result.skipped++;
    }catch{result.skipped++;}
   }
   return result;
  }),
  restoreEnabled:()=>serialize(async()=>{const map=await load(),api=browserAPI();return resumeEnabled(map,api,await liveStatus(api));}),
  // Private account sync only: never resume unrelated registrations through
  // describe(), or enable/replace a currently approved executable definition.
  portableSaveDefinition:(id,sha,pkg)=>serialize(async()=>{
   const map=await load(),previous=map.get(id);
   if(previous){assertCurrent(previous,sha);if(previous.enabled)throw Error('Review the active local script first.');}
   else if(sha!=null)throw Error('Portable local revision changed.');
   const payload=await prepareRegistryManagedPackage(pkg,undefined,undefined,{author:true});
   if(payload.script.id!==id||previous&&!sameScope(previous.payload.script,payload.script))
    throw Error('Portable script identity changed.');
   await mutateOne(map,id,wrap(payload,false),{deferLive:true});
   return {id,sha256:payload.sha256,enabled:false};
  }),
  save:(input)=>serialize(async()=>{
   const map=await load(),payload=input.package!==undefined
      ? await prepareRegistryManagedPackage(input.package,undefined,undefined,{author:true}) : await prepareManagedSource(input.source);
   const id=payload.script.id;
   if(input.id==null){
    if(map.has(id))throw Error('This userscript already exists. Open its existing entry to edit it.');
   }else{
    const previous=map.get(input.id);
    assertCurrent(previous,input.sha256);
    if(id!==input.id||!sameScope(previous.payload.script,payload.script)){
     if(input.moveSite!==true)throw Error('Change the website from the Userscript Settings tab.');
     const copy=await changeWebsites(map,previous,payload);
     const result=await describe(copy);
     const note='The previous copy may still be running in open pages until those pages reload.'+
      (previous.payload.package?.world==='isolated'?' Private storage stays with the previous website.':'');
     return {id,previousId:input.id,scopeChanged:true,...result,warning:[note,result.warning].filter(Boolean).join(' ')};
    }
   }
   const old=map.get(id);
   let autoUpdate;
   const copy=await mutateOne(map,id,wrap(payload,old?.enabled??false),{onRevisionApplied:r=>{autoUpdate=r;}});
   return {id,...await describe(copy),...(autoUpdate?{autoUpdate}:{})};
  }),
  enable:(id,sha,value,tabId)=>serialize(async()=>{
   const map=await load(),previous=map.get(id);
   if(!userScriptID.test(id)||typeof value!=='boolean')throw Error('Invalid enable change');
   assertCurrent(previous,sha);
   const {next,...result}=await changeEnabled(map,id,previous,value,{tabId});
   return {...await describe(next),...result};
  }),
  remove:(id,sha,origin,check=noopScriptCheck)=>serialize(async()=>{
   const map=await load(),row=map.get(id);assertCurrent(row,sha);
   if(origin!==undefined&&(!scriptScopeApproved(row.payload.script,origin)||!scriptIsGlobal(row.payload.script)&&scriptOrigins(row.payload.script).length!==1))
    throw Error('The removal approval does not cover this userscript’s allowed websites.');
   const next=await mutateOne(map,id,null,{check});
   return origin===undefined?describe(next):catalog(next,origin);
  }),
  export:()=>serialize(async()=>exportBackup(await load())),
  syncRecords:()=>serialize(async()=>[await load(),await globalEnabled()]),
  exportWorkspace:()=>serialize(async()=>({userscripts:await exportBackup(await load()),autoRun:await globalEnabled()})),
  prepareRestore:backup=>serialize(async()=>{
   const {rows,versions}=await parseBackup(backup);await planRestore(rows,versions);
   const scoped=await Promise.all([...rows.values()].flatMap(({payload})=>
    scriptOrigins(payload.script).filter(origin=>origin!==ALL_WEBSITES).map(origin=>userscriptSiteID(origin,payload.namespace,payload.name))));
   return {ids:[...rows.keys()],storageIds:scoped,apply:()=>serialize(()=>restoreParsed(rows,versions))};
  }),
  restore:backup=>serialize(async()=>{const {rows,versions}=await parseBackup(backup);return restoreParsed(rows,versions);}),
  install:(payload,expectedPrevious,check)=>serialize(async()=>{
   const map=await load(),id=payload.script.id,previous=map.get(id);
   if(scriptOrigins(payload.script).length!==1||previous&&scriptOrigins(previous.payload.script).length>1)
    throw Error('Use the Manager to edit a userscript with multiple allowed websites.');
   const row=(await liveStatus(browserAPI())).rows.get(id);
   const oldSHA=previous?.payload.sha256??(typeof row?.js?.[0]?.code==='string'?await scriptSHA(new TextEncoder().encode(row.js[0].code)):null);
   const same=oldSHA===payload.sha256;
   if(!same&&oldSHA&&expectedPrevious!==oldSHA)throw Error('Existing script must match its explicit previous SHA-256 before update.');
   if(!oldSHA&&expectedPrevious)throw Error('Expected userscript revision is not installed.');
   if(row&&!previous&&!same)throw Error('Legacy browser registration must be migrated before updating its source.');
   await mutateOne(map,id,wrap(payload,true),{check,requireBrowser:true});
   return {status:same?'unchanged':oldSHA?'updated':'registered',script_id:id,sha256:payload.sha256,
    previous_sha256:oldSHA,bytes:payload.bytes,origin:scriptOrigins(payload.script)[0]};
  }),
 };
}

const managedLive=createManagedLive(chrome,{
 isWeb:isManagedWebsite,
 isTestOverride:(tabId,id)=>tabTests.isOverridden(tabId,id),
 allowed:async tabId=>{
  await recovery.ready;
  return recovery.inspectable(tabId)&&!closeQuarantines.has(tabId)&&!quarantinedTabs.has(tabId);
 },
 onTarget:target=>{
  if(!evaluationIdentityAvailable(target.tabId,target.identity))throw Error('A page evaluation is awaiting reconciliation.');
 },
});
const tabTests=createTabTests({
 browser:chrome,sessionStorage:chrome.storage.session,registry:()=>managedUserScripts,
 admit:async()=>{await recovery.ready;await activity.ready;if(bridgeReloadPending||recovery.state().restricted)throw Error('Test execution is unavailable during recovery or reload.');activity.check();},
 allowed:async tabId=>{await recovery.ready;return recovery.inspectable(tabId)&&!closeQuarantines.has(tabId)&&!quarantinedTabs.has(tabId);},
 credential:url=>credentialRoute(url),
});
const managedUserScripts=createUserscriptRegistry({
 storage:chrome.storage.local,
 browserAPI:()=>chrome.userScripts,
 granted:origins=>chrome.permissions.contains({origins}),liveControl:managedLive,testRouter:tabTests,
});
tabTests.install();

async function installApprovedUserScript(args,target,run){
 const {script_source,source_sha256,expected_origin,previous_sha256}=args;
 if(Object.keys(args).some(k=>!['script_source','source_sha256','expected_origin','previous_sha256','target_token'].includes(k))||
    (previous_sha256!==undefined&&(typeof previous_sha256!=='string'||!userScriptSHA.test(previous_sha256))))throw Error('Unsupported userscript installation arguments');
 if(!isManagedWebsite(target.url)||target.identity.kind!=='webNavigation'||new URL(target.url).origin!==expected_origin)
  throw Error('An exact existing page on the approved HTTP or HTTPS origin is required');
 const check=async()=>{
  checkScreenshot(run);activity.check();
  if(await guard(args.target_token,run)!==target)throw Error('Userscript approval target changed');
  checkScreenshot(run);activity.check();
 };
 const payload=await prepareUserScript(script_source,expected_origin,source_sha256);
 return managedUserScripts.install(payload,previous_sha256,check);
}

async function manageApprovedUserscript(args,target,run){
 const {op,script_id:id,expected_origin:expectedOrigin}=args;
 if(!['load','unload','status','replace','reload'].includes(op)||typeof expectedOrigin!=='string')
  throw Error('Choose a lifecycle operation and exact approved origin.');
 const allowed=op==='replace'
  ? ['op','target_token','expected_origin','script_id','source_sha256','previous_sha256','package']
  : ['op','target_token','expected_origin','script_id','source_sha256'];
 if(Object.keys(args).some(key=>!allowed.includes(key))||
    typeof args.source_sha256!=='string'||!MANAGED_HASH.test(args.source_sha256)||
    (args.previous_sha256!==undefined&&(typeof args.previous_sha256!=='string'||!MANAGED_HASH.test(args.previous_sha256)))||
    (id!==undefined&&(typeof id!=='string'||!MANAGED_KEY.test(id))))
  throw Error('Invalid userscript identity, scope or revision hash.');
 if(!isManagedWebsite(target.url)||target.identity.kind!=='webNavigation'||new URL(target.url).origin!==expectedOrigin)
  throw Error('An exact existing page on the approved HTTP or HTTPS origin is required.');
 const check=async()=>{
  checkScreenshot(run);activity.check();
  if(await guard(args.target_token,run)!==target)throw Error('Userscript approval target changed.');
  checkScreenshot(run);activity.check();
 };
 return managedUserScripts.lifecycle({op,id,expectedOrigin,sha256:args.source_sha256,sourceSHA:args.source_sha256,native:true,
  previousSHA:args.previous_sha256,package:args.package,target,check}).then(op==='status'?value=>value:rememberManagedOutcome);
}

chrome.runtime.onInstalled.addListener(details=>{
 if(details.reason!=='update')return;
 void (async()=>{
  await managedUserScripts.restoreEnabled();
 })().catch(error=>console.warn('Browser Bridge userscript migration:',String(error?.message||error).slice(0,240)));
});
