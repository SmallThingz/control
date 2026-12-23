'use strict';
const ACTION_DEADLINE_MS=14000,INACTIVE_OPEN_DEADLINE_MS=90000;
let actionSerial=0,blockedLegacyAction=null;
const executingActions=new Map();
// A pending close is tab-scoped: even a replacement document must not race removal.
const closeQuarantines=new Map(),closeRuns=new Map();
function assertCloseAvailable(tabId){if(closeQuarantines.has(tabId))throw Error('Close outcome unknown; target tab is still settling, do not replay');}
function actionLifecycleState(){return {deadline_ms:ACTION_DEADLINE_MS,active:[...executingActions.values()].map(run=>({request_id:run.requestId,action:run.name,started:run.started})),pending_closes:[...closeQuarantines.values()].map(run=>({request_id:run.requestId,tab_id:run.tabId,removal_dispatched:run.removalDispatched,outcome_unknown:true})),blocked:blockedLegacyAction?{request_id:blockedLegacyAction.requestId,action:blockedLegacyAction.name,started:blockedLegacyAction.started,outcome_unknown:true}:null};}
function blockedActionError(){const error=Error('Earlier action is still settling; this request was not dispatched. Reconcile the original request without replay.');error.bridgeBlocked={request_id:blockedLegacyAction.requestId,action:blockedLegacyAction.name};return error;}
function actionErrorValue(name,error){
 if(name==='open_tab'&&error.openObservation)return {message:'Opening background tab failed or timed out; reconcile the original request without replay.',outcome_unknown:true,...error.openObservation};
 if(name==='download_status')return error?.downloadSaveCode?downloadSaveError(error):downloadStatusError(error);
 if(name==='save_download')return downloadSaveError(error);
 if(name.startsWith('private_'))return 'Private field transfer failed; reconcile request status';
 if(error.bridgeBlocked)return {message:error.message,dispatched:false,blocked_by:error.bridgeBlocked};
 if(name==='click'||name==='fill'){
  if(error.frameActionUnknown)return {message:'Iframe action outcome unknown; reconcile without replay.',outcome_unknown:true};
  if(typeof FRAME_REFUSALS!=='undefined'&&typeof error.frameActionRefusal==='string'&&Object.hasOwn(FRAME_REFUSALS,error.frameActionRefusal))
   return {message:FRAME_REFUSALS[error.frameActionRefusal]+'; '+name+' not dispatched.',dispatched:false};
 }
 if((name==='userscript_catalog'||name==='manage_userscript')&&error?.diagnostics){
  const diagnostics=managedAuthorDiagnostics(error);
  if(diagnostics)return {message:'TypeScript checking failed. No new revision was saved.',diagnostics};
 }
 if(name==='fill')return 'Fill failed; refresh snapshot';
 return safeDiagnostic(error);
}
function newActionRun(name,requestId,deadlineMs=ACTION_DEADLINE_MS){return {id:'action-'+(++actionSerial),name,requestId,started:Date.now(),deadlineMs,expiresAt:performance.now()+deadlineMs,cancelled:false,tabId:null,attachPending:false,debuggerMayBeAttached:false,detachPromise:null};}
function runWithinDeadline(run,operation,onExpire){
 let timer,rejectDeadline;
 const deadline=new Promise((_,reject)=>{rejectDeadline=reject;});
 run.expire=()=>{if(run.cancelled)return;onExpire();rejectDeadline(Error(run.timeoutMessage||'Browser action timed out; outcome unknown. Reconcile the original request without replay.'));};
 timer=setTimeout(run.expire,run.deadlineMs??ACTION_DEADLINE_MS);
 const underlying=Promise.resolve().then(operation);
 return {underlying,result:Promise.race([underlying,deadline]).finally(()=>clearTimeout(timer))};
}
function checkActionRun(run){if(run.cancelled||performance.now()>=run.expiresAt){run.expire();throw Error(run.timeoutMessage||'Browser action timed out; outcome unknown. Reconcile without replay.');}}
async function boundedOpenTab(args,requestId,admissionEpoch,diagnostic=()=>{}){
 if(!args||typeof args!=='object'||Array.isArray(args)||Object.keys(args).some(k=>!['url','active'].includes(k))||(args.active!==undefined&&args.active!==false))throw Error('Fresh background open requires only URL and optional active:false');
 const url=webURL(args.url),run=newActionRun('open_tab',requestId,INACTIVE_OPEN_DEADLINE_MS);
 const openingGeneration=generation;
 run.timeoutMessage='Opening tab timed out; outcome unknown. A tab may appear later; reconcile inventory without replay.';
 let createDispatched=false,createAcknowledged=false,grantIssued=false;
 const check=()=>{checkActionRun(run);activity.assertEpoch(admissionEpoch);if(generation!==openingGeneration)throw Error('Generation changed during background open');};
 const step=async fn=>{check();const result=await fn();check();return result;};
 const {result}=runWithinDeadline(run,async()=>{
  diagnostic('open_selection_before');
  const before=activeSelection(await step(()=>chrome.tabs.query({active:true})));
  let tab,error;
  try{
   await step(()=>activity.ready);await step(()=>activity.begin('open_tab',null,run));
   check();createDispatched=true;diagnostic('open_create_dispatched');
   tab=await chrome.tabs.create({url,active:false});
   createAcknowledged=true;diagnostic('open_create_acknowledged');check();
  }catch(failure){error=failure;}
  if(!run.cancelled)await step(()=>activity.end(!!error,run));
  check();diagnostic('open_selection_after');
  const after=activeSelection(await step(()=>chrome.tabs.query({active:true})));
  if(error)throw error;
  const value={tab_id:tab.id,refreshInventoryRequired:true};
  check();recovery.grant(tab,run);grantIssued=recovery.state().restricted;diagnostic('open_granted');
  if(JSON.stringify(before)!==JSON.stringify(after))value.active_selection_changed={before,after,expected:false,cause:'not_attributed',focus_restored:false};
  return value;
 },()=>{run.cancelled=true;activity.cancelRun(run);});
 try{return await result;}catch(error){
  // Snapshot observations at failure; subsequent late acknowledgements cannot
  // change this receipt or grant a tab. Never include a Chrome error payload.
  error.openObservation={create_dispatched:createDispatched,create_acknowledged:createAcknowledged,grant_issued:grantIssued};throw error;
 }
}
async function boundedInventory(requestId,diagnostic=()=>{}){
 const run=newActionRun('list_tabs',requestId);run.kind='inventory';run.diagnostic=diagnostic;run.timeoutMessage='Tab inventory timed out; discard partial results and reconcile request status.';
 // No debugger attachment while another action may still be executing.
 run.metadataOnly=true;
 const {result}=runWithinDeadline(run,()=>list(run),()=>cancelScreenshot(run));
 return result;
}
async function cleanupClose(run){
 if(!run.chainSettled)return;
 const clear=()=>{if(closeQuarantines.get(run.tabId)===run)closeQuarantines.delete(run.tabId);if(closeRuns.get(run.tabId)===run)closeRuns.delete(run.tabId);};
 if(run.tabRemoved||!run.cancelled){clear();return;}
 if(run.cleaning)return;run.cleaning=true;
 try{
  if(run.ownsAttachment&&run.debuggerMayBeAttached){
   await chrome.debugger.detach({tabId:run.tabId});
   run.debuggerMayBeAttached=false;
   attached.delete(run.tabId);focusEmulated.delete(run.tabId);contexts.delete(run.tabId);pointerPositions.delete(run.tabId);activity.forget(run.tabId);
  }
  clear();
 }catch{/* Keep unknown cleanup isolated. An authoritative removal can settle it. */}
 finally{run.cleaning=false;}
}
async function boundedCloseTab(args,requestId,admissionEpoch){
 const run=newActionRun('close_tab',requestId);run.kind='close';
 run.tabId=targets.get(args.target_token)?.tabId??null;
 run.ownsAttachment=false;run.removalDispatched=false;run.admissionEpoch=admissionEpoch;run.tabRemoved=false;run.allowActive=args.allow_active===true;
 run.timeoutMessage='Closing tab timed out; outcome unknown. Reconcile without replay; the affected tab is quarantined until this close settles.';
 if(run.tabId!==null)assertCloseAvailable(run.tabId);
 if(closeQuarantines.size>=64)throw Error('Too many unresolved closes; reconcile existing requests');
 if(run.tabId!==null)closeRuns.set(run.tabId,run);
 const {underlying,result}=runWithinDeadline(run,async()=>{
  await activity.ready;checkActionRun(run);activity.assertEpoch(admissionEpoch);
  return execute('close_tab',args,false,run);
 },()=>{
  run.cancelled=true;activity.cancelRun(run);
  if(run.tabId!==null)closeQuarantines.set(run.tabId,run);
 });
 // Never cancel a Chrome operation already dispatched. Keep its target isolated
 // until the full continuation and our own attachment cleanup have settled.
 void underlying.finally(()=>{run.chainSettled=true;return cleanupClose(run);}).catch(()=>{});
 return result;
}
async function executeQueuedRequest(msg,privateExport,admissionEpoch,diagnostic=()=>{}){
 if(msg.name==='bridge_status'||msg.name==='control_help')return executeCommand(msg.name,msg.arguments||{},privateExport);
 if(msg.name==='control_js'){if(blockedLegacyAction)throw blockedActionError();return runControlJS(msg,admissionEpoch);}
  recovery.admit(msg.name,msg.arguments||{});
  assertCredentialAction(msg.name,msg.arguments||{});
 if(msg.name==='list_tabs')return boundedInventory(msg.request_id,diagnostic);
 if(msg.name==='download_status')return downloadSaveStatus(msg.arguments||{},msg.expected_generation);
 if(blockedLegacyAction)throw blockedActionError();
 const tracked={requestId:msg.request_id,name:msg.name,started:Date.now()};executingActions.set(msg.request_id,tracked);
 try{
  if(msg.name==='snapshot'||msg.name==='evaluate_script'){
   activity.assertEpoch(admissionEpoch);
   return await executeBoundedEvaluation(msg.arguments||{},msg.name==='snapshot',diagnostic);
  }
  if(msg.name==='close_tab')return await boundedCloseTab(msg.arguments||{},msg.request_id,admissionEpoch);
  if(msg.name==='open_tab')return await boundedOpenTab(msg.arguments||{},msg.request_id,admissionEpoch,diagnostic);
  if(msg.name==='screenshot'){
   const run={id:++screenshotSerial,name:'screenshot',requestId:msg.request_id,tabId:null,cancelled:false,attachPending:false,debuggerMayBeAttached:false,detachPromise:null,expiresAt:performance.now()+SCREENSHOT_DEADLINE_MS};
   return await screenshotWithinDeadline(run,async()=>{await activity.ready;checkScreenshot(run);activity.assertEpoch(admissionEpoch);return execute(msg.name,msg.arguments||{},privateExport,run);});
  }
  const run=newActionRun(msg.name,msg.request_id);run.kind='legacy';
  const {underlying,result}=runWithinDeadline(run,async()=>{await activity.ready;checkActionRun(run);if(msg.name!=='release_tab')activity.assertEpoch(admissionEpoch);return execute(msg.name,msg.arguments||{},privateExport,run);},()=>{
   // The legacy helper may still continue internally. Never admit another action
   // until that exact chain, including its cleanup, has settled.
   blockedLegacyAction=run;run.cancelled=true;activity.cancelRun(run);
  });
  void underlying.finally(()=>{if(blockedLegacyAction===run)blockedLegacyAction=null;}).catch(()=>{});
  return await result;
 }finally{executingActions.delete(msg.request_id);}
}
