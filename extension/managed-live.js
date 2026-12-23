'use strict';

// No tab activation, debugger attachment, eval fallback, or protected-document
// injection. Chrome documentIds are the authority for each live participant.
const knownManagedStates=new Set(['loaded','unchanged','replaced','replaced_with_warning','reload_required','reloaded','reloaded_with_warning','unloaded','blocked',
 'ui_revision_updated','settings_updated','stale_revision','revision_loaded','load_failed','unload_failed','pending_update','committed','rolled_back','rollback_failed',
 'origin_changed','invalid_operation','invalid_payload','wrong_origin','no_runtime','foreign_runtime','invalid_slot','invalid_entry','busy']);
function createManagedLive(browser,{isWeb,onTarget,allowed=async()=>true,isTestOverride=async()=>false}){
 const eligible=url=>{
  try{return isWeb(url)&&['http:','https:'].includes(new URL(url).protocol);}catch{return false;}
 };
 const originOf=url=>{
  try{return new URL(url).origin;}catch{return null;}
 };
 async function targetForTab(tabId,sites){
  if(!Number.isSafeInteger(tabId)||tabId<0)throw Error('Choose one open matching tab.');
  const tab=await browser.tabs.get(tabId);
  const origin=originOf(tab.url);
  if(!eligible(tab.url)||!(sites===ALL_WEBSITES?globalWebOrigin(origin):(Array.isArray(sites)?sites.some(site=>managedSiteMatches(site,origin)):managedSiteMatches(sites,origin)))||!await allowed(tabId))
   throw Error('The tab is unavailable or outside this userscript’s allowed websites.');
  const frame=await browser.webNavigation.getFrame({tabId,frameId:0});
  if(!frame?.documentId||frame.url!==tab.url||(frame.documentLifecycle&&frame.documentLifecycle!=='active'))
   throw Error('The tab changed before it could be approved.');
  const target={tabId,url:tab.url,identity:{kind:'webNavigation',documentId:frame.documentId},kind:'web'};
  await assertTarget(target);
  return target;
 }
 async function assertTarget(t){
  const [tab,doc]=await Promise.all([browser.tabs.get(t.tabId),browser.webNavigation.getFrame({tabId:t.tabId,frameId:0})]);
  if(tab.url!==t.url||!eligible(doc?.url)||doc.url!==t.url||doc?.documentId!==t.identity.documentId||
     (doc?.documentLifecycle&&doc.documentLifecycle!=='active')||!await allowed(t.tabId))
   throw Error('The approved tab or exact document changed.');
  await onTarget?.(t);
 }
 async function targetsForOrigins(origins){
  const byOrigin=new Map();
  if(!origins.size)return byOrigin;
  const tabs=await browser.tabs.query({});
  for(const tab of tabs){
   if(!Number.isSafeInteger(tab.id)||!eligible(tab.url))continue;
   const origin=originOf(tab.url);
   if(!origins.has(ALL_WEBSITES)&&![...origins].some(site=>managedSiteMatches(site,origin))||!await allowed(tab.id))continue;
   const found=byOrigin.get(origin)||[];
   // This label is only returned to the extension's own settings manager.
   // Never emit the URL itself or embedded URLs in a tab title.
   const title=String(tab.title||'').replace(/https?:\/\/[^\s]+/gi,'').replace(/[\x00-\x1f\x7f]/g,'').trim().slice(0,96);
   if(found.length<32)found.push({tabId:tab.id,title:title||origin.slice(8),active:!!tab.active});
   byOrigin.set(origin,found);
  }
  return byOrigin;
 }
 async function operation(target,origin,check){
  if(target?.identity?.kind!=='webNavigation'||!target.identity.documentId||
     !eligible(target.url)||originOf(target.url)!==origin)
   throw Error('Approve an exact open HTTP or HTTPS page on this userscript’s website.');
  const api=browser.userScripts;
  if(typeof api?.execute!=='function')throw Error('Live userscripts need Allow User Scripts and Chrome/Brave 135 or newer.');
  const checkTarget=async()=>{await check();await assertTarget(target);await check();};
  await checkTarget();
  if(!await browser.permissions.contains({origins:[origin+'/*']}))
   throw Error('Allow Browser Bridge on this website in Brave settings.');
  const frames=(await browser.webNavigation.getAllFrames({tabId:target.tabId})||[])
   .filter(f=>f?.documentId&&eligible(f.url)&&originOf(f.url)===origin&&(!f.documentLifecycle||f.documentLifecycle==='active'));
  const main=frames.find(f=>f.frameId===0);
  if(main?.documentId!==target.identity.documentId)throw Error('The approved page changed before frame enumeration.');
  if(frames.length>32)throw Error('Too many matching frames for a bounded live userscript operation.');
  if(new Set(frames.map(f=>f.documentId)).size!==frames.length)throw Error('Browser returned duplicate document identities.');
  await checkTarget();
  async function inject(code,selected,script){
   if(!selected.length)return [];
   await checkTarget();
   if(script.worldId){await configureManagedWorld(api,script);await checkTarget();}
   const rows=await api.execute({
    target:{tabId:target.tabId,documentIds:selected.map(f=>f.documentId)},world:script.world,
    ...(script.worldId?{worldId:script.worldId}:{}),injectImmediately:true,js:[{code}],
   });
   const byDocument=new Map();
   if(Array.isArray(rows))for(const item of rows){
    if(byDocument.has(item.documentId))throw Error('Browser returned an ambiguous live result.');
    byDocument.set(item.documentId,item);
   }
   const result=selected.map(f=>{
    const row=byDocument.get(f.documentId);
    if(!row||row.frameId!==f.frameId||row.error||!row.result||typeof row.result.ok!=='boolean'||typeof row.result.state!=='string')
     return {frameId:f.frameId,state:'unverified',ok:false};
    const value=row.result,state=knownManagedStates.has(value.state)?value.state:'unverified',out={frameId:f.frameId,state,ok:state!=='unverified'&&value.ok};
    if(value.sha256===null||MANAGED_HASH.test(value.sha256))out.sha256=value.sha256;
    if(value.canUnload===true||value.canUnload===false||value.canUnload===null)out.canUnload=value.canUnload;
    if(value.requiresReload===true)out.requiresReload=true;
    if(value.unloadState==='declined'||value.unloadState==='failed')out.unloadState=value.unloadState;
    if(out.unloadState==='declined')out.warning='Unload reported possible remaining side effects.';
    if(out.unloadState==='failed')out.warning='Unload threw an error; page effects may remain.';
    if(!out.warning&&out.requiresReload)out.warning='Reload is required to apply this revision.';
    const loc=value.sourceLocation;
    if(loc&&typeof loc.path==='string'&&/^[\w./-]{1,180}$/.test(loc.path)&&
       Number.isSafeInteger(loc.line)&&loc.line>0&&loc.line<=500000&&
       Number.isSafeInteger(loc.column)&&loc.column>0&&loc.column<=500000&&
       ['entry','load','unload','cleanup','canUnload'].includes(loc.phase))
     out.sourceLocation={path:loc.path,line:loc.line,column:loc.column,phase:loc.phase};
    // Return bounded statuses, never page-supplied arbitrary strings or values.
    if(value.rolledBack===true)out.rolledBack=true;
    return out;
   });
   await checkTarget();
   return result;
  }
  return {
   target,
   run:(payload,verb,{allFrames=payload.script.allFrames,onlyChildren=false,...opts}={})=>
    inject(managedLifecycleCode(payload,verb,{...opts,origin}),onlyChildren?frames.filter(f=>f.frameId!==0):allFrames?frames:[main],payload.script),
  };
 }
 const hostGrant=site=>{
  const u=new URL(site);
  return browser.permissions.contains({origins:[u.protocol+'//'+u.hostname+'/*']});
 };
 async function scopedFrames(target,script,request={frameId:null}){
  const frames=await browser.webNavigation.getAllFrames({tabId:target.tabId})||[];
  if(frames.find(f=>f.frameId===0)?.documentId!==target.identity.documentId)throw Error('The page changed.');
  const grants=new Map(),chosen=[];
  for(const f of frames){
   const site=originOf(f.url);
   if(!f.documentId||!eligible(f.url)||!globalWebOrigin(site)||!scriptMatchesOrigin(script,site)||
      (f.documentLifecycle&&f.documentLifecycle!=='active')||(f.frameId!==0&&!script.allFrames)||
      (request.frameId!==null&&f.frameId!==request.frameId)||
      (request.documentId!==undefined&&request.documentId!==f.documentId))continue;
   if(!grants.has(site))grants.set(site,await hostGrant(site));
   if(grants.get(site))chosen.push({...f,site});
  }
  if(chosen.length>32)throw Error('Too many matching frames for a bounded live UI operation.');
  if(new Set(chosen.map(f=>f.documentId)).size!==chosen.length)throw Error('Browser returned duplicate document identities.');
  return chosen;
 }
 async function frameCurrent(target,f){
  const now=await browser.webNavigation.getFrame({tabId:target.tabId,frameId:f.frameId});
  return now?.documentId===f.documentId&&originOf(now.url)===f.site&&
   (!now.documentLifecycle||now.documentLifecycle==='active')&&await hostGrant(f.site);
 }
 // Isolated worlds are destroyed/replaced by Chromium on extension reload.
 // Only transfer a cleanly retired, exact running revision. Page-world
 // instances need no handoff and are never touched by this path.
 function isolatedReloadWorld(payload){
  return payload.lifecycle&&payload.script.world==='USER_SCRIPT'&&payload.script.worldId===payload.script.id;
 }
 async function reloadParticipants(payload){
  if(!isolatedReloadWorld(payload))return [];
  const found=[],script=payload.script;
  for(const tab of await browser.tabs.query({})){
   if(!Number.isSafeInteger(tab.id)||!eligible(tab.url)||!globalWebOrigin(originOf(tab.url))||
      !script.allFrames&&!scriptMatchesOrigin(script,originOf(tab.url)))continue;
   if(await isTestOverride(tab.id,script.id))continue;
   try{
    const target=await targetForTab(tab.id,originOf(tab.url));
    for(const f of await scopedFrames(target,script)){
     const participant={id:script.id,sha256:payload.sha256,tabId:tab.id,mainDocumentId:target.identity.documentId,
      topOrigin:originOf(target.url),frameId:f.frameId,documentId:f.documentId,origin:f.site};
     try{
      const status=await reloadParticipant(payload,participant,'status');
      if(status.ok&&status.sha256===payload.sha256&&status.canUnload===true&&
         !status.requiresReload&&!status.warning&&!status.unloadState)found.push(participant);
     }catch{/* Unverified frames are not candidates. */}
    }
   }catch{/* Never transfer protected or changing documents. */}
  }
  return found;
 }
 async function reloadParticipant(payload,participant,op){
  if(!isolatedReloadWorld(payload)||participant.id!==payload.script.id||participant.sha256!==payload.sha256||
     !['status','retire','load'].includes(op))throw Error('Invalid isolated reload participant.');
  const script=payload.script;
  const target=await targetForTab(participant.tabId,participant.topOrigin);
  if(target.identity.documentId!==participant.mainDocumentId)throw Error('The document changed during reload.');
  const [f]=await scopedFrames(target,script,{frameId:participant.frameId,documentId:participant.documentId});
  if(!f||f.site!==participant.origin)throw Error('The reload frame changed.');
  await assertTarget(target);
  await configureManagedWorld(browser.userScripts,script);
  await assertTarget(target);
  if(!await frameCurrent(target,f))throw Error('The reload frame is no longer permitted.');
  const rows=await browser.userScripts.execute({
   target:{tabId:target.tabId,documentIds:[f.documentId]},world:script.world,worldId:script.worldId,
   injectImmediately:true,js:[{code:managedLifecycleCode(payload,op,{origin:f.site,
    ...(op==='retire'?{previousSHA:participant.sha256}:{})})}],
  });
  await assertTarget(target);
  if(!await frameCurrent(target,f))throw Error('The reload frame changed after execution.');
  const value=rows?.find(row=>row.documentId===f.documentId&&row.frameId===f.frameId)?.result;
  if(!value||typeof value.ok!=='boolean'||!knownManagedStates.has(value.state))throw Error('Unverified reload participant.');
  return value;
 }
 // Apply a saved revision to existing running instances. A saved
 // registration covers future documents. Never start scripts in absent frames.
 async function syncRunning(previous,next,check=async()=>{},settingsOnly=false,knownPrevious=[previous.sha256],uiCompatible=[]){
  const result={applied:0,failed:0,deferred:0,skipped:0};
  const script=next.script;
  if(script.world!=='MAIN'&&(script.world!=='USER_SCRIPT'||script.worldId!==script.id))throw Error('Invalid settings world.');
  for(const tab of await browser.tabs.query({})){
   if(!Number.isSafeInteger(tab.id)||!eligible(tab.url)||!globalWebOrigin(originOf(tab.url))||
      !script.allFrames&&!scriptMatchesOrigin(script,originOf(tab.url)))continue;
   if(await isTestOverride(tab.id,script.id)){result.skipped++;continue;}
   try{
    const target=await targetForTab(tab.id,originOf(tab.url));
    for(const f of await scopedFrames(target,script)){
     try{
      const run=async(payload,verb,opts={})=>{
       await check();await assertTarget(target);
       if(!await frameCurrent(target,f))throw Error('Frame changed.');
       await check();
       const world=payload.script;
       const rows=await browser.userScripts.execute({target:{tabId:tab.id,documentIds:[f.documentId]},world:world.world,...(world.worldId?{worldId:world.worldId}:{}),injectImmediately:true,
        js:[{code:managedLifecycleCode(payload,verb,{...opts,origin:f.site})}]});
       await assertTarget(target);
       const row=rows?.find(r=>r.frameId===f.frameId&&r.documentId===f.documentId);
       if(!row?.result?.ok)throw Error('Frame update not confirmed.');
       return row.result;
      };
      const status=await run(previous,'status');
      if(status.state==='blocked'||status.requiresReload){result.deferred++;continue;}
      if(!status.sha256||status.sha256===next.sha256){result.skipped++;continue;}
      const uiOnly=!settingsOnly&&uiCompatible.includes(status.sha256)&&previous.script.world===next.script.world;
      if(!knownPrevious.includes(status.sha256)||
         !settingsOnly&&!uiOnly&&(status.canUnload!==true||status.unloadState==='failed'||status.unloadState==='declined')){
       result.deferred++;continue;
      }
      let updated;
      if(previous.script.world!==next.script.world){
       const destination=await run(next,'status');
       if(destination.sha256||destination.requiresReload){result.deferred++;continue;}
       const retired=await run(previous,'retire',{previousSHA:status.sha256});
       if(retired.state!=='unloaded'||retired.sha256!==null||retired.requiresReload){result.failed++;continue;}
       updated=await run(next,'load');
      }else updated=await run(next,settingsOnly?'settings':uiOnly?'uiRevision':'autoReplace',{previousSHA:status.sha256});
      if(updated.state==='unchanged'&&updated.sha256===null){result.skipped++;continue;}
      if(updated.state==='reload_required'){result.deferred++;continue;}
      if(updated.sha256!==next.sha256||updated.requiresReload||updated.unloadState==='failed'||updated.unloadState==='declined')result.failed++;
      else result.applied++;
     }catch{result.failed++;}
    }
   }catch{result.failed++;}
  }
  return result;
 }
 async function reloadUI(target,payload,check){
  const verify=async()=>{await check();await assertTarget(target);await check();};
  await verify();
  const script=payload.script;
  if(script.world!=='MAIN'&&!(script.world==='USER_SCRIPT'&&script.worldId===script.id))throw Error('Invalid live UI world.');
  const frames=await scopedFrames(target,script),states=[];
  if(!frames.length)throw Error('No permitted documents to reload.');
  const run=async(f,op)=>{
   await verify();
   if(!await frameCurrent(target,f))throw Error('The frame changed.');
   await verify();
   const rows=await browser.userScripts.execute({target:{tabId:target.tabId,documentIds:[f.documentId]},world:script.world,...(script.worldId?{worldId:script.worldId}:{}),injectImmediately:true,
    js:[{code:managedLifecycleCode(payload,op,{origin:f.site})}]});
   await verify();
   const v=rows?.find(r=>r.frameId===f.frameId&&r.documentId===f.documentId)?.result;
   if(!v||!knownManagedStates.has(v.state))return {frameId:f.frameId,ok:false,state:'unverified'};
   return {frameId:f.frameId,ok:v.ok===true,state:v.state,sha256:v.sha256,canUnload:v.canUnload,requiresReload:!!v.requiresReload};
  };
  for(const f of frames)states.push(await run(f,'status'));
  if(states.some(v=>!v.ok||v.state==='blocked'||v.requiresReload||v.sha256&&v.canUnload!==true))
   throw Error('A running instance cannot unload cleanly. Refresh the website manually.');
  const results=[];
  for(const f of frames)results.push(await run(f,'reload'));
  return {id:script.id,sha256:payload.sha256,frames:results,ok:results.every(v=>v.ok),requiresReload:results.some(v=>!v.ok||v.requiresReload)};
 }
 async function uiMessage(target,payload,request,check,validate=async()=>{}){
  const origin=originOf(target.url),script=payload.script;
  if((script.world!=='MAIN'&&!(script.world==='USER_SCRIPT'&&script.worldId===script.id))||!globalWebOrigin(origin))throw Error('Live custom UI requires a permitted script world.');
  const verify=async()=>{await check();await assertTarget(target);await check();};
  await verify();
  if(!await hostGrant(origin))throw Error('Website access is unavailable.');
  const chosen=await scopedFrames(target,script,request);
  if(request.frameId!==null&&!chosen.length)throw Error('The matching frame changed or is not permitted.');
  // Only an explicitly registered handler on this exact script revision.
  // The UI cannot submit code or select arbitrary tabs/documents.
  const invoke=async (id,sha,site,message)=>{
   if(location.origin!==site)return {ok:false,error:'Origin changed'};
   const slot=globalThis[Symbol.for('codex.bridge.package-lifecycle.1')]?.get(id);
   if(!slot?.active||slot.active.definition.sha256!==sha||slot.active.context.signal.aborted)
    return {ok:false,error:'Refresh the page to load this script revision'};
   const handler=globalThis[Symbol.for('control.userscript.ui.'+id)];
   if(typeof handler!=='function')return {ok:false,error:'No live UI handler'};
   try{
    const result=await handler(message);
    const text=JSON.stringify(result??null);
    if(text.length>16384)throw Error('Response too large');
    return {ok:true,value:JSON.parse(text)};
   }catch{return {ok:false,error:'Userscript rejected the message'};}
  };
  const results=[];
  for(const f of chosen){
   await verify();
   if(!await frameCurrent(target,f))continue;
   await validate();
   const code='('+invoke.toString()+')('+[script.id,payload.sha256,f.site,request.message].map(x=>JSON.stringify(x)).join(',')+')';
   let result;
   try{
    const rows=await browser.userScripts.execute({target:{tabId:target.tabId,documentIds:[f.documentId]},world:script.world,...(script.worldId?{worldId:script.worldId}:{}),injectImmediately:true,js:[{code}]});
    const row=rows?.find(r=>r.documentId===f.documentId&&r.frameId===f.frameId);
    result=row?.result;
   }catch{}
   await verify();
   if(!await frameCurrent(target,f))result=null;
   if(result?.ok===true&&JSON.stringify(result.value??null).length<=16384)results.push({frameId:f.frameId,documentId:f.documentId,ok:true,value:result.value??null});
   else results.push({frameId:f.frameId,documentId:f.documentId,ok:false,error:'Live handler unavailable; refresh the page if needed.'});
  }
  return results;

 }
 return {targetForTab,targetsForOrigins,operation,uiMessage,reloadParticipants,reloadParticipant,syncSettings:(previous,next,check)=>syncRunning(previous,next,check,true),syncRevision:(previous,next,check,known,uiCompatible)=>syncRunning(previous,next,check,false,known,uiCompatible),reloadUI};
}
