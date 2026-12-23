'use strict';

// Test sessions are browser-session state, not catalog entries. Chrome has no
// tab filter for registered user scripts. While a session needs an override,
// replace only the affected registrations with a trusted isolated startup
// gate. The gate never accepts source from a page. Other tabs receive the
// saved package; test tabs suppress it. Restore native registrations on exit.
const TEST_SESSIONS_KEY='control_tab_tests_v1';
const TEST_RECEIPTS_KEY='control_tab_test_receipts_v1';
const TEST_GATE_WORLD='control-test-startup';
const TEST_GATE_MESSAGE='control-test-startup-v1';
const TEST_LIMIT=8;

function createTabTests({browser,sessionStorage,registry,admit,allowed,credential=()=>false,now=Date.now}){
 let state=null,reading=null,canonical=null,catalogRead=null,tail=Promise.resolve(),receiptTail=Promise.resolve();
 const recent=new Map(),startupClaims=new Set(),gateCache=new WeakMap(),prepared=new Map(),inflight=new Set(),stores=new Map(),ports=new Map();
 const serial=fn=>{const p=tail.then(fn);tail=p.catch(()=>{});return p;};
 const receiptSerial=fn=>{const p=receiptTail.then(fn);receiptTail=p.catch(()=>{});return p;};
 const own=(o,k)=>Object.hasOwn(o,k);
 const exact=(value,keys)=>{
  if(!value||typeof value!=='object'||Array.isArray(value)||Object.keys(value).some(k=>!keys.includes(k)))throw Error('Unexpected test session arguments.');
 };
 const sessions=async()=>{
  if(state)return state;
  if(!reading)reading=sessionStorage.get(TEST_SESSIONS_KEY).then(v=>state=v[TEST_SESSIONS_KEY]??{}).finally(()=>reading=null);
  return reading;
 };
 async function save(next){await sessionStorage.set({[TEST_SESSIONS_KEY]:next});state=next;}
 const find=(all,id)=>{const s=own(all,id)?all[id]:null;if(!s)throw Error('Test session not found.');return s;};
 const expectRevision=(s,rev)=>{if(s.revision!==rev)throw Error('Test session changed; read its status before editing.');};
 const view=s=>({id:s.id,tabId:s.tabId,origin:s.origin,revision:s.revision,defaults:s.defaults,owned:s.owned,
  drafts:Object.values(s.drafts).map(d=>({id:d.id,name:d.package.name,baseSHA:d.baseSHA,sha256:d.sha256,active:d.active,runAt:d.package.runAt,allFrames:d.package.allFrames,world:d.package.world??'page',files:d.package.files.map(f=>f.path)})),
  suppressed:s.suppressed,saved:s.saved??[],automations:Object.values(s.automations).map(d=>({id:d.id,baseRevision:d.baseRevision,revision:d.revision,automation:d.automation,lastRun:d.lastRun??null}))});
 const overridden=(s,id)=>s.suppressed.includes(id)||s.drafts[id]?.active===true||s.defaults==='off'&&!(s.saved??[]).includes(id);
 const testForTab=async tabId=>Object.values(await sessions()).find(s=>s.tabId===tabId);
 const isOverridden=async(tabId,id)=>{const s=await testForTab(tabId);return !!s&&overridden(s,id);};
 const needsGate=(all,id)=>Object.values(all).some(s=>overridden(s,id));
 async function gate(script){
  let result=gateCache.get(script);
  if(!result){
   result=(async()=>{
    const fingerprint=await managedDigest(script);
    // This code runs only in a dedicated Chrome user-script world.
    const code='(()=>{const k=Symbol.for("control.test.startup");const seen=globalThis[k]??(globalThis[k]=new Set());const id='+JSON.stringify(script.id)+';if(seen.has(id))return;seen.add(id);try{void chrome.runtime.sendMessage('+JSON.stringify({type:TEST_GATE_MESSAGE,id:script.id,fingerprint})+').catch(()=>{});}catch{}})();';
    return {...script,world:'USER_SCRIPT',worldId:TEST_GATE_WORLD,js:[{code}]};
   })();
   gateCache.set(script,result);
  }
  return result;
 }
 const observe=map=>{canonical=map;for(const id of recent.keys())if(!map.has(id))recent.delete(id);};
 const invalidate=()=>{canonical=null;};
 async function catalog(){
  if(canonical)return canonical;
  if(!catalogRead)catalogRead=registry().testSnapshot().finally(()=>catalogRead=null);
  return catalogRead;
 }
 const raw=()=>browser.userScripts;
 async function choose(script){
  recent.set(script.id,[script,...(recent.get(script.id)??[])].slice(0,3));
  if(!needsGate(await sessions(),script.id))return script;
  const api=raw();
  if(typeof api?.execute!=='function'||typeof api.configureWorld!=='function')throw Error('Tab tests require live user scripts and messaging.');
  await api.configureWorld({worldId:TEST_GATE_WORLD,messaging:true});
  return gate(script);
 }
 // The saved registry keeps its canonical view. A gate is recognized only if
 // every field and its fingerprint match the exact saved registration.
 function api(native){
  if(!native)return native;
  return {
   getScripts:async filter=>{
    const rows=await native.getScripts(filter),map=canonical??new Map();
    return Promise.all(rows.map(async row=>{
     if(row.worldId!==TEST_GATE_WORLD)return row;
     for(const script of [map.get(row.id)?.payload.script,...(recent.get(row.id)??[])].filter(Boolean))
      if(matchesUserScript(row,await gate(script)))return script;
     return row;
    }));
   },
   register:async scripts=>native.register(await Promise.all(scripts.map(choose))),
   update:async scripts=>replaceRegistrations(native,await Promise.all(scripts.map(choose))),
   unregister:args=>native.unregister(args),
   configureWorld:args=>native.configureWorld(args),
  };
 }
 // Chromium merges omitted update fields. A routed USER_SCRIPT world cannot
 // be changed back to MAIN by update() because the old worldId survives.
 // Re-register only that exact owned entry, verifying and compensating on failure.
 async function replaceRegistrations(native,desired,check=async()=>{}){
  const existing=new Map((await native.getScripts({ids:desired.map(s=>s.id)})).map(s=>[s.id,s]));
  const update=[],replace=[];
  for(const script of desired){
   const before=existing.get(script.id);
   if(!before)throw Error('A registered test participant disappeared.');
   if(before.worldId&&!script.worldId)replace.push({before,script});else update.push(script);
  }
  if(update.length){await check();await native.update(update);}
  for(const {before,script} of replace){
   await check();
   try{await native.unregister({ids:[script.id]});await native.register([script]);}
   catch(error){
    const observed=(await native.getScripts({ids:[script.id]}))[0];
    if(matchesUserScript(observed,script))continue;
    if(!observed)await native.register([before]);
    else if(!matchesUserScript(observed,before))throw Error('Registration changed during restoration. Inspect before retrying.');
    throw error;
   }
  }
 }
 async function reconcile(map,check=async()=>{}){
  const native=raw(),all=await sessions();
  if(!native||typeof native.getScripts!=='function')throw Error('Allow User Scripts is required for tab tests.');
  const rows=await native.getScripts(),updates=[];
  for(const row of rows){
   const script=map.get(row.id)?.payload.script;
   if(!script)continue; // Foreign registrations are never altered.
   const routing=needsGate(all,row.id);if(!routing&&matchesUserScript(row,script))continue;
   const routed=await gate(script),wanted=routing?routed:script;
   if(!matchesUserScript(row,script)&&!matchesUserScript(row,routed)){
    if(needsGate(all,row.id))throw Error('A saved script has a conflicting browser registration: '+row.id);
    continue;
   }
   if(!matchesUserScript(row,wanted))updates.push(wanted);
  }
  if(updates.length){
   if(updates.some(s=>s.worldId===TEST_GATE_WORLD)){
    if(typeof native.execute!=='function')throw Error('Live user scripts are unavailable.');
    await native.configureWorld({worldId:TEST_GATE_WORLD,messaging:true});
   }
   await replaceRegistrations(native,updates,check);
   const after=await native.getScripts({ids:updates.map(s=>s.id)});
   if(updates.some(s=>!after.some(r=>matchesUserScript(r,s))))throw Error('Test startup routing was not confirmed. Inspect session status; do not replay.');
  }
  return {routed:rows.filter(r=>map.has(r.id)&&needsGate(all,r.id)).length,changed:updates.length};
 }
 async function setSession(next,check){
  // Serialize with catalog writes. Publish policy before installing gates;
  // only navigate a fresh test tab after the browser confirms routing.
  return registry().testExclusive(async map=>{
   const previous=await sessions();
   await check();await save(next);
   try{return await reconcile(map,check);}
   catch(error){
    try{await save(previous);await reconcile(map);}catch(rollback){throw Error('Test routing outcome unknown: '+String(error?.message||error)+'; restore: '+String(rollback?.message||rollback)+'. Inspect session and registrations before retrying.');}
    throw error;
   }
  });
 }
 async function validFrame(tabId,frameId,documentId,url){
  if(!Number.isSafeInteger(tabId)||!Number.isSafeInteger(frameId)||typeof documentId!=='string'||!await allowed(tabId))return null;
  const f=await browser.webNavigation.getFrame({tabId,frameId}).catch(()=>null);
  if(!f||f.documentId!==documentId||f.url!==url||f.documentLifecycle&&f.documentLifecycle!=='active'||credential(f.url))return null;
  let origin;try{origin=checkManagedOrigin(new URL(f.url).origin);}catch{return null;}
  const u=new URL(origin);
  if(!await browser.permissions.contains({origins:[u.protocol+'//'+u.hostname+'/*']}))return null;
  return {...f,tabId,frameId,documentId,origin};
 }
 async function senderFrame(sender){
  if(sender?.id!==browser.runtime.id||typeof sender.url!=='string')return null;
  const f=await validFrame(sender.tab?.id,sender.frameId,sender.documentId,sender.url);
  return f&&sender.origin===f.origin?f:null;
 }
 async function runFrame(f,script,code){
  if(!await validFrame(f.tabId,f.frameId,f.documentId,f.url))throw Error('Test frame changed before execution.');
  const result=await raw().execute({target:{tabId:f.tabId,documentIds:[f.documentId]},world:script.world,
   ...(script.worldId?{worldId:script.worldId}:{}),injectImmediately:true,js:[{code}]});
  if(!await validFrame(f.tabId,f.frameId,f.documentId,f.url))throw Error('Test frame changed during execution.');
  const row=result?.find(r=>r.frameId===f.frameId&&r.documentId===f.documentId);
  if(!row||row.error)throw Error('Browser did not verify script execution.');
  return row.result;
 }
 async function startupMessage(msg,sender){
  if(!exactManagedObject(msg,['type','id','fingerprint'])||!MANAGED_KEY.test(msg.id)||!MANAGED_HASH.test(msg.fingerprint))return;
  const f=await senderFrame(sender);if(!f)return;
  if(await isOverridden(f.tabId,msg.id))return {suppressed:true};
  let row=(await catalog()).get(msg.id);
  if(!row||await managedDigest(row.payload.script)!==msg.fingerprint){invalidate();row=(await catalog()).get(msg.id);}
  if(!row?.enabled||await managedDigest(row.payload.script)!==msg.fingerprint)return;
  const script=row.payload.script;
  if(!scriptMatchesOrigin(script,f.origin)||!script.allFrames&&f.frameId!==0)return;
  const expected=await gate(script),registered=(await raw().getScripts({ids:[script.id]}))[0];
  if(!matchesUserScript(registered,expected)||await isOverridden(f.tabId,msg.id))return;
  // The gate has no production capability. Execute the already registered
  // canonical code in its own original world, not in the gate's world.
  const claim=[f.tabId,f.documentId,script.id,msg.fingerprint].join(':');
  if(startupClaims.has(claim))return {duplicate:true};
  startupClaims.add(claim);if(startupClaims.size>4096)startupClaims.delete(startupClaims.values().next().value);
  await runFrame(f,script,script.js[0].code);
  return {dispatched:true};
 }
 const runtimeSHA=(s,d)=>managedDigest(['control-tab-test',s.id,d.id,d.sha256]);
 async function draftPayload(s,d){
  const key=s.id+':'+d.id+':'+d.sha256;
  let task=prepared.get(key);
  if(!task){
   task=(async()=>{
    const p=await prepareRegistryManagedPackage(d.package,d.sha256,undefined,{author:true});
    return {...p,lifecycle:{...p.lifecycle,sourceMapURL:undefined},sha256:await runtimeSHA(s,d)};
   })();
   prepared.set(key,task);
   task.catch(()=>{if(prepared.get(key)===task)prepared.delete(key);});
   if(prepared.size>32)prepared.delete(prepared.keys().next().value);
  }
  return task;
 }
 function testOpts(s,d,origin){return {origin,testCapability:d.capability};}
 async function receiptClaim(s,f,d){
  const key=[s.id,f.documentId,d.id,d.sha256].join(':');
  return receiptSerial(async()=>{
   const all=(await sessionStorage.get(TEST_RECEIPTS_KEY))[TEST_RECEIPTS_KEY]??{};
   if(own(all,key)||inflight.has(key))return null;
   const row={session:s.id,documentId:f.documentId,frameId:f.frameId,scriptId:d.id,sha256:d.sha256,state:'dispatched',at:now()};
   const next=Object.fromEntries([...Object.entries(all).slice(-511),[key,row]]);
   await sessionStorage.set({[TEST_RECEIPTS_KEY]:next});inflight.add(key);return key;
  });
 }
 async function receiptFinish(key,value){
  inflight.delete(key);
  await receiptSerial(async()=>{
   const all=(await sessionStorage.get(TEST_RECEIPTS_KEY))[TEST_RECEIPTS_KEY]??{};
   if(!all[key])return;
   await sessionStorage.set({[TEST_RECEIPTS_KEY]:{...all,[key]:{...all[key],...value,finishedAt:now()}}});
  });
 }
 function outcome(value){
  if(!value||typeof value.ok!=='boolean')return {ok:false,state:'unverified',requiresReload:true};
  const out={ok:value.ok,state:String(value.state).slice(0,64),sha256:value.sha256??null,canUnload:value.canUnload??null,requiresReload:!!value.requiresReload};
  if(value.sourceLocation&&typeof value.sourceLocation.path==='string'&&Number.isSafeInteger(value.sourceLocation.line))out.sourceLocation=value.sourceLocation;
  return out;
 }
 async function topMatches(s){
  const tab=await browser.tabs.get(s.tabId).catch(()=>null);
  if(!tab?.url||tab.incognito||credential(tab.url))return false;
  try{return new URL(tab.url).origin===s.origin;}catch{return false;}
 }
 async function injectOnNavigation(details,when){
  if(!Number.isSafeInteger(details.tabId)||details.tabId<0)return;
  const s=await testForTab(details.tabId);
  if(!s||!await topMatches(s))return;
  const f=await validFrame(details.tabId,details.frameId,details.documentId,details.url);if(!f)return;
  for(const d of Object.values(s.drafts)){
   if(!d.active||d.package.runAt!==when||!d.package.allFrames&&f.frameId!==0)continue;
   if(d.package.origin!==ALL_WEBSITES&&!(d.package.origins??[d.package.origin]).includes(f.origin))continue;
   try{
    await admit();if(!await registry().testGlobal())continue;const payload=await draftPayload(s,d);
    // Compile before claim; never resubmit a claimed document if the
    // response is lost or the worker is suspended.
    const fresh=await testForTab(f.tabId);
    if(fresh?.id!==s.id||fresh.drafts[d.id]?.sha256!==d.sha256||!fresh.drafts[d.id].active||!await topMatches(s))continue;
    const key=await receiptClaim(s,f,d);if(!key)continue;
    let result;
    try{
     await configureManagedWorld(raw(),payload.script);
     result=outcome(await runFrame(f,payload.script,managedLifecycleCode(payload,'load',testOpts(s,d,f.origin))));
    }catch{result={ok:false,state:'unverified',requiresReload:true};}
    await receiptFinish(key,result);
   }catch{/* No retry. The agent can explicitly inspect and apply a draft. */}
  }
 }
 async function exactTab(s,target,check){
  if(!target||target.tabId!==s.tabId||new URL(target.url).origin!==s.origin)throw Error('Use the current exact target token for this test tab and origin.');
  await check();if(!await topMatches(s)||!await validFrame(s.tabId,0,target.identity.documentId,target.url))throw Error('The test document changed.');
 }
 async function frameList(s,target,script,check){
  await exactTab(s,target,check);
  const frames=await browser.webNavigation.getAllFrames({tabId:s.tabId});
  if(frames.find(f=>f.frameId===0)?.documentId!==target.identity.documentId)throw Error('The test document changed.');
  const chosen=[];
  for(const f of frames){
   if(f.frameId!==0&&!script.allFrames)continue;
   let origin;try{origin=new URL(f.url).origin;}catch{continue;}
   if(!scriptMatchesOrigin(script,origin))continue;
   const valid=await validFrame(s.tabId,f.frameId,f.documentId,f.url);if(valid)chosen.push(valid);
  }
  if(chosen.length>32)throw Error('Too many matching test frames.');
  return chosen;
 }
 async function live(s,target,payload,d,verb,check,known=[]){
  const frames=await frameList(s,target,payload.script,check),results=[];
  await configureManagedWorld(raw(),payload.script);
  for(const f of frames){
   await exactTab(s,target,check);
   const invoke=async(op,opts={})=>outcome(await runFrame(f,payload.script,managedLifecycleCode(payload,op,{origin:f.origin,...(d?testOpts(s,d,f.origin):{}),...opts})));
   let result=await invoke('status');
   if(verb!=='status'){
    if(!result.ok||result.requiresReload||result.sha256&&(verb==='unload'||result.sha256!==payload.sha256)&&(!known.includes(result.sha256)||result.canUnload!==true))
     result={...result,ok:false,state:'reload_required',requiresReload:true};
    else if(verb==='unload'){
     if(result.sha256)result=await invoke('retire',{previousSHA:result.sha256});
    }else if(result.sha256!==payload.sha256){
     result=await invoke(result.sha256?'autoReplace':'load',result.sha256?{previousSHA:result.sha256}:{});
    }
   }
   results.push({frameId:f.frameId,documentId:f.documentId,...result});
  }
  return {frames:results,ok:results.length>0&&results.every(r=>r.ok&&!r.requiresReload),requiresReload:results.some(r=>!r.ok||r.requiresReload)};
 }
 async function makeDraft(s,input,base){
  const pkg=normalizeManagedPackage(input),payload=await prepareRegistryManagedPackage(pkg,undefined,undefined,{author:true});
  if(!scriptMatchesOrigin(payload.script,s.origin))throw Error('Draft is outside the test tab origin.');
  if(base&&(!base.payload.package||payload.script.id!==base.payload.script.id||
    !sameScope(payload.script,base.payload.script)||payload.script.world!==base.payload.script.world))throw Error('A draft must keep its base identity, website scope and execution world.');
  const id=payload.script.id,old=s.drafts[id];
  const d={id,baseSHA:base?.payload.sha256??old?.baseSHA??null,package:pkg,sha256:payload.sha256,active:old?.active??false,
   capability:old?.capability??(crypto.randomUUID().replaceAll('-','')+crypto.randomUUID().replaceAll('-','')),history:[...(old?.history??[])]};
  if(old&&old.sha256!==d.sha256)d.history=[...new Set([...d.history,await runtimeSHA(s,old)])].slice(-32);
  prepared.set(s.id+':'+id+':'+d.sha256,Promise.resolve({...payload,lifecycle:{...payload.lifecycle,sourceMapURL:undefined},sha256:await runtimeSHA(s,d)}));
  if(prepared.size>32)prepared.delete(prepared.keys().next().value);
  return d;
 }
 async function records(s){
  const rows=(await sessionStorage.get(TEST_RECEIPTS_KEY))[TEST_RECEIPTS_KEY]??{};
  return Object.values(rows).filter(r=>r.session===s.id).slice(-64);
 }
 async function status(s){const tab=await browser.tabs.get(s.tabId).catch(()=>null);return {...view(s),tabOpen:!!tab,activeTab:!!tab?.active,inScope:await topMatches(s),receipts:await records(s)};}
 function validatedURL(url,origin){
  const u=new URL(url);
  if(!globalWebOrigin(u.origin)||u.username||u.password||credential(u.href)||origin&&u.origin!==origin)throw Error('Choose an exact non-credential HTTP(S) page on the test origin.');
  return u;
 }
 const policy=value=>{if(!['inherit','off'].includes(value))throw Error('defaults must be inherit or off.');return value;};
 async function dispatch(op,args={},target,check=async()=>{}){
  const fields={
   list:[],open:['url','defaults','defer'],bind:['defaults'],status:['id'],
   navigate:['id','revision','url'],reload:['id','revision'],defaults:['id','revision','defaults'],fork:['id','revision','script_id','base_sha256'],
   stage:['id','revision','package','base_sha256'],read_file:['id','script_id','path'],
   write_file:['id','revision','script_id','sha256','path','text'],patch_file:['id','revision','script_id','sha256','path','before','after'],delete_file:['id','revision','script_id','sha256','path'],activate:['id','revision','script_id','mode'],
   apply:['id','revision','script_id'],inspect:['id','script_id'],promote:['id','revision','script_id','sha256'],
   discard:['id','revision','script_id'],end:['id','revision'],ui_read:['id','script_id','surface'],ui_message:['id','script_id','message','frameId'],
   stage_automation:['id','revision','automation','base_revision'],run_automation:['id','revision','automation_id'],
   promote_automation:['id','revision','automation_id'],discard_automation:['id','revision','automation_id'],
  };
  if(!own(fields,op))throw Error('Unknown test session operation.');
  exact(args,fields[op]);
  // User handlers can write test settings; do not hold the mutation lock
  // while awaiting their code.
  if(op==='ui_message'){
   await check();const s=find(await sessions(),args.id),d=s.drafts[args.script_id];
   if(!d?.active)throw Error('Activate the draft first.');
   await exactTab(s,target,check);
   if(JSON.stringify(args.message??null).length>16384)throw Error('Test message too large.');
   return managedLive.uiMessage(target,await draftPayload(s,d),{frameId:args.frameId??0,message:args.message},check,async()=>{
    const fresh=find(await sessions(),s.id);
    if(fresh.drafts[d.id]?.sha256!==d.sha256||!fresh.drafts[d.id].active)throw Error('Draft changed.');
   });
  }
  return serial(async()=>{
   await check();const all=await sessions();
   if(op==='list')return Promise.all(Object.values(all).map(status));
   if(op==='open'||op==='bind'){
    if(Object.keys(all).length>=TEST_LIMIT)throw Error('Too many test sessions. End an unused session first.');
    const u=op==='open'?validatedURL(args.url):validatedURL(target?.url);
    if(!await browser.permissions.contains({origins:[u.protocol+'//'+u.hostname+'/*']}))throw Error('Grant access to the test website first.');
    const defaults=policy(args.defaults??'inherit');
    if(!await registry().testGlobal())throw Error('Managed userscripts are globally paused.');
    let tab;
    if(op==='open'){
     if(args.defer!==undefined&&typeof args.defer!=='boolean')throw Error('defer must be boolean.');
     tab=await browser.tabs.create({url:'about:blank',active:false});
    }else{
     if(!target||!await validFrame(target.tabId,0,target.identity.documentId,target.url))throw Error('Use an exact open test document.');
     tab=await browser.tabs.get(target.tabId);
    }
    if(!Number.isSafeInteger(tab?.id)||tab.incognito||Object.values(all).some(s=>s.tabId===tab.id))throw Error('Tab is unavailable or already has a test session.');
    const s={id:crypto.randomUUID(),tabId:tab.id,origin:u.origin,revision:1,defaults,owned:op==='open',drafts:{},suppressed:[],saved:[],automations:{},createdAt:now()};
    try{await setSession({...all,[s.id]:s},check);}
    catch(error){if(s.owned&&!tab.active&&tab.url==='about:blank')await browser.tabs.remove(tab.id).catch(()=>{});throw error;}
    if(op==='open'&&!args.defer){await check();const fresh=await browser.tabs.get(tab.id);if(fresh.active||fresh.url!=='about:blank')throw Error('Test tab was taken over.');await browser.tabs.update(tab.id,{url:u.href});}
    return {...view(s),requiresReload:op==='bind',refreshInventoryRequired:true};
   }
   const s=find(all,args.id);
   if(op==='status')return status(s);
   if(op==='read_file'){
    const d=s.drafts[args.script_id],f=d?.package.files.find(f=>f.path===args.path);
    if(!f)throw Error('Draft file not found.');return {id:d.id,sha256:d.sha256,path:f.path,text:f.source};
   }
   const d=s.drafts[args.script_id];
   if(op==='inspect'||op==='ui_read'){
    if(!d)throw Error('Draft not found.');
    if(op==='ui_read'){
     const surface=args.surface??'popup';if(!['popup','page'].includes(surface))throw Error('Unknown UI surface.');
     return {sha256:d.sha256,files:d.package.files.filter(f=>f.path.startsWith('ui/'))};
    }
    return live(s,target,await draftPayload(s,d),d,'status',check);
   }
   expectRevision(s,args.revision);
   const next=structuredClone(s),commit=async()=>{next.revision++;await setSession({...all,[s.id]:next},check);return view(next);};
   if(op==='navigate'||op==='reload'){
    const u=validatedURL(op==='reload'?target?.url:args.url,s.origin),tab=await browser.tabs.get(s.tabId);
    if(tab.url==='about:blank'&&s.owned&&!tab.active){await check();await browser.tabs.update(s.tabId,{url:u.href});return {...view(s),refreshInventoryRequired:true};}
    await exactTab(s,target,check);
    const empty=await browser.scripting.executeScript({world:'ISOLATED',target:{tabId:tab.id,documentIds:[target.identity.documentId]},func:()=>[...document.querySelectorAll('[contenteditable=true],textarea,input:not([type=hidden]):not([type=checkbox]):not([type=radio])')].every(e=>!(e.value??e.innerText??'').trim())});
    if(empty.length!==1||empty[0].documentId!==target.identity.documentId||empty[0].result!==true)throw Error('Editable content exists; preserve it before test navigation or reload.');
    await exactTab(s,target,check);if(op==='reload')await browser.tabs.reload(tab.id);else await browser.tabs.update(tab.id,{url:u.href});return {...view(s),refreshInventoryRequired:true};
   }
   if(op==='defaults'){next.defaults=policy(args.defaults);return {...await commit(),requiresReload:true};}
   if(op==='fork'||op==='stage'){
    const map=await catalog();let base;
    if(op==='fork'){
     base=map.get(args.script_id);if(!base||base.payload.sha256!==args.base_sha256||!base.payload.package)throw Error('Saved base revision changed or is not a package.');
    }else{
     const pkg=normalizeManagedPackage(args.package),id='codex-'+(await managedDigest([pkg.origin,pkg.namespace,pkg.name])).slice(0,40);
     base=map.get(id);
     if(base?.payload.sha256!==args.base_sha256&&!(base===undefined&&args.base_sha256===undefined))throw Error('Saved base revision changed; supply its exact hash.');
    }
    const draft=await makeDraft(s,op==='fork'?base.payload.package:args.package,base);
    next.drafts[draft.id]=draft;return {...await commit(),draft:next.drafts[draft.id]&&{id:draft.id,sha256:draft.sha256}};
   }
   if(['write_file','patch_file','delete_file'].includes(op)){
    if(!d||d.sha256!==args.sha256||!isManagedFilePath(args.path))throw Error('Supply an exact draft file and current draft hash.');
    const files=d.package.files.slice(),i=files.findIndex(f=>f.path===args.path);
    if(op==='delete_file'){if(i<0)throw Error('Draft file not found.');files.splice(i,1);}
    else{
     let source=args.text;
     if(op==='patch_file'){
      if(i<0||typeof args.before!=='string'||!args.before||typeof args.after!=='string')throw Error('Supply one exact patch.');
      const old=files[i].source,at=old.indexOf(args.before);
      if(at<0||old.indexOf(args.before,at+1)>=0)throw Error('Patch must match exactly once.');
      source=old.slice(0,at)+args.after+old.slice(at+args.before.length);
     }
     if(typeof source!=='string')throw Error('Draft file text is required.');
     files[i<0?files.length:i]={path:args.path,source};
    }
    next.drafts[d.id]=await makeDraft(s,{...d.package,files},null);
    return {...await commit(),draft:{id:d.id,sha256:next.drafts[d.id].sha256}};
   }
   if(op==='activate'){
    if(!MANAGED_KEY.test(args.script_id)||!['draft','off','inherit','saved'].includes(args.mode)||args.mode==='draft'&&!d)throw Error('Choose a draft or saved script and activation mode.');
    const base=(await catalog()).get(args.script_id);
    if(!base&&!d)throw Error('Script not found.');
    if(base&&!scriptMatchesOrigin(base.payload.script,s.origin))throw Error('Script is outside the test origin.');
    if(d)next.drafts[d.id].active=args.mode==='draft';
    next.suppressed=next.suppressed.filter(id=>id!==args.script_id);
    next.saved=(next.saved??[]).filter(id=>id!==args.script_id);if(args.mode==='saved'){if(!base)throw Error('No saved script.');next.saved.push(args.script_id);}
    if(args.mode==='off')next.suppressed.push(args.script_id);
    return {...await commit(),requiresReload:true};
   }
   if(op==='apply'){
    await exactTab(s,target,check);
    const base=(await catalog()).get(args.script_id);
    if(!d&&!base)throw Error('Script not found.');
    if(!await registry().testGlobal())throw Error('Managed userscripts are globally paused.');
    const useDraft=d?.active===true,off=s.suppressed.includes(args.script_id)||!useDraft&&(overridden(s,args.script_id)||!base?.enabled);
    const p=useDraft||!base?await draftPayload(s,d):base.payload;
    if(d&&base&&d.package.allFrames!==base.payload.script.allFrames)return {...view(s),ok:false,requiresReload:true};
    if(!p.lifecycle)return {...view(s),ok:false,requiresReload:true};
    const known=[base?.payload.sha256,d?.baseSHA,...(d?.history??[]),d?await runtimeSHA(s,d):null].filter(Boolean);
    const result=await live(s,target,p,useDraft?d:null,off?'unload':'apply',check,known);
    return {...view(s),...result};
   }
   if(op==='promote'){
    if(!d||d.sha256!==args.sha256)throw Error('Draft revision changed.');
    const result=await registry().promoteTest(d.package,d.sha256,d.baseSHA,check);
    next.drafts[d.id].baseSHA=result.sha256;next.revision++;
    await save({...all,[s.id]:next});
    return {...result,revision:next.revision};
   }
   if(op==='discard'){
    if(!d)throw Error('Draft not found.');
    if(d.active)throw Error('Deactivate the draft and reload the test tab before discarding it.');
    delete next.drafts[d.id];next.suppressed=next.suppressed.filter(id=>id!==d.id);
    return {...await commit(),requiresReload:true};
   }
   if(op==='end'){
    const rest={...all};delete rest[s.id];
    await setSession(rest,check);
    await clearSession(s.id);
    return {id:s.id,tabId:s.tabId,ended:true,requiresReload:true,owned:s.owned};
   }
   if(op==='stage_automation'){
    const spec=await automationEngine.validateTest(args.automation);
    if(spec.origin!==s.origin)throw Error('Automation is outside the test origin.');
    const id=spec.id??'auto-'+crypto.randomUUID();
    const existing=s.automations[id];
    if(existing){
     if(args.base_revision!==existing.revision)throw Error('Test workflow revision changed.');
    }else if(spec.id){
     const prior=await automationEngine.rpc('get_automation',{id,revision:args.base_revision});
     if(prior.origin!==s.origin)throw Error('Automation origin changed.');
    }else if(args.base_revision!==undefined)throw Error('New automation has no base revision.');
    const a={id,baseRevision:existing?existing.baseRevision:args.base_revision??null,revision:crypto.randomUUID(),automation:{...spec,id}};
    next.automations[id]=a;return {...await commit(),automation:a};
   }
   const a=s.automations[args.automation_id];if(!a)throw Error('Test automation not found.');
   if(op==='discard_automation'){delete next.automations[a.id];return commit();}
   if(op==='run_automation'){
    await exactTab(s,target,check);
    const run=await automationEngine.runTest(a.automation,a.revision,target,check);
    next.automations[a.id].lastRun=run;
    await save({...all,[s.id]:next});
    return run;
   }
   if(op==='promote_automation'){
    const {id,...spec}=a.automation;
    const published=await automationEngine.rpc('save_automation',{automation:a.baseRevision?{...spec,id}:spec,...(a.baseRevision?{expectedRevision:a.baseRevision}:{})},{check});
    delete next.automations[a.id];next.automations[published.id]={...a,id:published.id,baseRevision:published.revision,automation:{...a.automation,id:published.id}};
    next.revision++;await save({...all,[s.id]:next});
    return {automation:published,revision:next.revision};
   }
  });
 }
 async function clearSession(id){
  for(const key of prepared.keys())if(key.startsWith(id+':'))prepared.delete(key);
  for(const port of ports.get(id)??[])try{port.disconnect();}catch{}
  ports.delete(id);
  const store=stores.get(id);stores.delete(id);
  await store?.close?.();
  if(globalThis.indexedDB)await new Promise(resolve=>{
   const request=indexedDB.deleteDatabase('control-test-storage-'+id);
   request.onsuccess=request.onerror=request.onblocked=()=>resolve();
  });
  await receiptSerial(async()=>{
   const all=(await sessionStorage.get(TEST_RECEIPTS_KEY))[TEST_RECEIPTS_KEY]??{};
   await sessionStorage.set({[TEST_RECEIPTS_KEY]:Object.fromEntries(Object.entries(all).filter(([,r])=>r.session!==id))});
  });
 }
 async function storageOwner(msg,sender){
  const f=await senderFrame(sender);if(!f)throw Error('Test storage document changed.');
  const s=await testForTab(f.tabId);
  if(!s||!await topMatches(s))throw Error('Test session is unavailable.');
  const d=Object.values(s.drafts).find(d=>d.active&&d.capability===msg.capability&&d.package.world==='isolated');
  if(!d||!d.package.allFrames&&f.frameId!==0||d.package.origin!==ALL_WEBSITES&&!(d.package.origins??[d.package.origin]).includes(f.origin))throw Error('Test storage capability is unavailable.');
  return {s,d,f};
 }
 function testStore(s){
  if(!stores.has(s.id))stores.set(s.id,createPlatformStorage({database:'control-test-storage-'+s.id,
   authorizeOwner:async(kind,id)=>kind==='userscript'&&!!(await sessions())[s.id]?.drafts[id]?.active}));
  return stores.get(s.id);
 }
 async function storageMessage(msg,sender){
  if(!exactManagedObject(msg,msg.type==='control-test-storage'?['type','capability','storage']:['type','capability','id','sha256','settings']))throw Error('Invalid test storage message.');
  const {s,d}=await storageOwner(msg,sender);
  if(msg.type==='control-test-storage')return testStore(s).scope('userscript',d.id).request(msg.storage);
  if(msg.type==='control-test-settings'){
   if(msg.id!==d.id||msg.sha256!==await runtimeSHA(s,d))throw Error('Test settings revision changed.');
   return serial(async()=>{
    const all=await sessions(),fresh=find(all,s.id),old=fresh.drafts[d.id];
    if(old?.sha256!==d.sha256||!old.active)throw Error('Test settings revision changed.');
    const value=JSON.stringify(msg.settings,null,2)+'\n';
    if(!msg.settings||typeof msg.settings!=='object'||Array.isArray(msg.settings)||value.length>131072)throw Error('Invalid test settings.');
    const pkg={...d.package,files:d.package.files.map(f=>f.path==='ui/settings.json'?{path:f.path,source:value}:f)};
    const next=structuredClone(fresh);
    next.drafts[d.id]=await makeDraft(fresh,pkg,null);next.revision++;
    await save({...all,[s.id]:next});
    return {sha256:await runtimeSHA(next,next.drafts[d.id]),changed:true};
   });
  }
  throw Error('Unknown test storage operation.');
 }
 function install(){
  browser.runtime.onUserScriptMessage?.addListener((msg,sender,reply)=>{
   if(msg?.type===TEST_GATE_MESSAGE){
    void startupMessage(msg,sender).then(value=>reply(value??{skipped:true}),()=>reply({skipped:true}));return true;
   }
   if(!['control-test-storage','control-test-settings'].includes(msg?.type))return;
   void storageMessage(msg,sender).then(value=>reply({value}),error=>reply({error:msg.type==='control-test-storage'?platformStorageResultError(error):String(error?.message||error).slice(0,180)}));return true;
  });
  browser.runtime.onUserScriptConnect?.addListener(port=>{
   if(port.name!=='control-test-storage-watch')return;
   let unsubscribe,started=false,closed=false,sessionId;
   port.onDisconnect.addListener(()=>{closed=true;unsubscribe?.();ports.get(sessionId)?.delete(port);});
   port.onMessage.addListener(msg=>{
    if(started||!exactManagedObject(msg,['capability'])){port.disconnect();return;}started=true;
    void storageOwner(msg,port.sender).then(({s,d})=>{
     if(closed)return;sessionId=s.id;
     const list=ports.get(s.id)??new Set();list.add(port);ports.set(s.id,list);
     unsubscribe=testStore(s).subscribe(change=>{if(change.id===d.id&&!closed)void storageOwner(msg,port.sender).then(owner=>{if(!closed&&owner.s.id===s.id&&owner.d.id===d.id)port.postMessage({type:'changed'});},()=>{try{port.disconnect();}catch{}});});
     port.postMessage({type:'changed'});
    }).catch(()=>{try{port.disconnect();}catch{}});
   });
  });
  for(const [event,when] of [['onCommitted','document_start'],['onDOMContentLoaded','document_end'],['onCompleted','document_idle']])
   browser.webNavigation[event]?.addListener(details=>{void injectOnNavigation(details,when).catch(()=>{});});
  browser.tabs.onRemoved?.addListener(tabId=>{void serial(async()=>{
   const all=await sessions(),s=Object.values(all).find(s=>s.tabId===tabId);if(!s)return;
   const rest={...all};delete rest[s.id];await setSession(rest,async()=>{});await clearSession(s.id);
  }).catch(()=>{});});
  browser.storage.onChanged?.addListener((changes,area)=>{if(area==='local'&&changes[SCRIPT_CATALOG_KEY])invalidate();});
 }
 async function startup(){
  return serial(async()=>{
   const all=await sessions(),tabs=new Set((await browser.tabs.query({})).map(t=>t.id));
   const remaining=Object.fromEntries(Object.entries(all).filter(([,s])=>tabs.has(s.tabId)));
   if(Object.keys(remaining).length!==Object.keys(all).length)await save(remaining);
   const native=raw();if(Object.keys(remaining).length||(await native?.getScripts?.()??[]).some(r=>r.worldId===TEST_GATE_WORLD))await registry().testExclusive(map=>reconcile(map));
   if(globalThis.indexedDB?.databases)for(const db of await indexedDB.databases()){
    if(db.name?.startsWith('control-test-storage-')&&!remaining[db.name.slice('control-test-storage-'.length)])
     await clearSession(db.name.slice('control-test-storage-'.length));
   }
  });
 }
 return {api,observe,invalidate,install,startup,dispatch,isOverridden,active:async()=>Object.keys(await sessions()).length>0,
  startupMessage,injectOnNavigation,gate,reconcile,testForTab};
}
