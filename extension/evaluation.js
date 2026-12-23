'use strict';
// A transport deadline cannot undo JavaScript already accepted by the page.
const EVALUATION_DEADLINE_MS=14000;
const evaluationQuarantines=new Map();
let evaluationSerial=0;
function evaluationIdentityAvailable(tabId,identity){
 const pending=evaluationQuarantines.get(tabId);
 if(!pending)return true;
 if(pending.attachPending||!pending.cleanupComplete)return false;
 if(pending.dispatched&&!pending.readOnlySnapshot&&sameBridgeDocument(pending.target?.identity,identity))return false;
 evaluationQuarantines.delete(tabId);return true;
}
async function cleanupEvaluation(run){
 if(run.attachPending||run.cleaning||run.cleanupComplete||!run.target||evaluationQuarantines.get(run.target.tabId)!==run)return;
 run.cleaning=true;
 try{
  const releaseAttachment=!run.scriptOnly&&(!run.readOnlySnapshot||run.ownsAttachment);
  if(releaseAttachment&&(run.debuggerMayBeAttached||attached.has(run.target.tabId)))await chrome.debugger.detach({tabId:run.target.tabId});
  if(evaluationQuarantines.get(run.target.tabId)!==run)return;
  if(releaseAttachment){attached.delete(run.target.tabId);focusEmulated.delete(run.target.tabId);contexts.delete(run.target.tabId);pointerPositions.delete(run.target.tabId);activity.forget(run.target.tabId);}
  run.cleanupComplete=true;
  // Arbitrary page code remains uncertain after detach. Fixed snapshot code
  // only reads the document and maintains its own control-reference registry.
  if((!run.dispatched||run.readOnlySnapshot)&&evaluationQuarantines.get(run.target.tabId)===run)evaluationQuarantines.delete(run.target.tabId);
 }catch{}finally{run.cleaning=false;}
}
function claimEvaluationCleanup(run){
 if(!run.target||!run.resourcesUsed)return false;
 const owner=evaluationQuarantines.get(run.target.tabId);
 if(owner&&owner!==run)return false;
 if(typeof quarantinedTabs!=='undefined'&&quarantinedTabs.has(run.target.tabId))return false;
 evaluationQuarantines.set(run.target.tabId,run);return true;
}
function cancelEvaluation(run){
 if(run.cancelled)return;
 run.cancelled=true;activity.cancelRun(run);
 if(claimEvaluationCleanup(run))void cleanupEvaluation(run);
}
function evaluationTimeout(run){
 const pending=run.readOnlySnapshot&&['attach','runtime_enable','focus_emulation'].includes(run.pendingDebuggerOperation)?` Pending debugger operation: ${run.pendingDebuggerOperation}.`:'';
 return Error((run.readOnlySnapshot?'Snapshot timed out; discard late results; target debugger cleanup may be pending':'Page evaluation timed out; outcome unknown. Reconcile without replay; target document is quarantined.')+pending);
}
async function executeBoundedEvaluation(args,readOnlySnapshot=false,diagnostic=()=>{}){
 recovery.admit(readOnlySnapshot?'snapshot':'evaluate_script',args);
 assertCredentialAction(readOnlySnapshot?'snapshot':'evaluate_script',args);
 if(readOnlySnapshot&&args.frame_document_id!==undefined&&args.frame_id===undefined)
  throw Error('Specify frame_id with frame_document_id from the same snapshot');
 if(!readOnlySnapshot&&(typeof args.function!=='string'||args.function.length>500000))throw Error('Bounded function required');
 const known=targets.get(args.target_token);if(known)assertCloseAvailable(known.tabId);
 const run={id:'evaluation-'+(++evaluationSerial),readOnlySnapshot,resourcesUsed:false,ownsAttachment:false,target:targets.get(args.target_token)||null,cancelled:false,dispatched:false,attachPending:false,debuggerMayBeAttached:false,cleanupComplete:false,expiresAt:performance.now()+EVALUATION_DEADLINE_MS};
 if(run.target&&(evaluationQuarantines.has(run.target.tabId)||(typeof quarantinedTabs!=='undefined'&&quarantinedTabs.has(run.target.tabId))))throw Error('Target outcome unknown or debugger cleanup is pending; preserve the existing request');
 const epoch=activity.epoch;
 const check=()=>{if(run.cancelled||performance.now()>=run.expiresAt){cancelEvaluation(run);throw evaluationTimeout(run);}activity.assertEpoch(epoch);};
 const step=async operation=>{check();const result=await operation();check();return result;};
 const debuggerOperation=async(name,operation)=>{
  if(run.readOnlySnapshot)run.pendingDebuggerOperation=name;
  try{return await operation();}
  finally{if(run.readOnlySnapshot)run.pendingDebuggerOperation=null;}
 };
 const attachTarget=async target=>{
  check();run.resourcesUsed=true;diagnostic('attaching_debugger');
  try{
   if(!attached.has(target.tabId)){
    run.attachPending=true;run.debuggerMayBeAttached=true;run.ownsAttachment=true;
    try{check();await debuggerOperation('attach',()=>chrome.debugger.attach({tabId:target.tabId},'1.3'));}
    catch(failure){if(!run.cancelled){run.debuggerMayBeAttached=false;run.ownsAttachment=false;}throw failure;}
    finally{run.attachPending=false;if(run.cancelled)void cleanupEvaluation(run);}
    check();await step(()=>debuggerOperation('runtime_enable',()=>chrome.debugger.sendCommand({tabId:target.tabId},'Runtime.enable')));
   }
   run.debuggerMayBeAttached=true;
   if(!focusEmulated.has(target.tabId)){
    await step(()=>debuggerOperation('focus_emulation',()=>chrome.debugger.sendCommand({tabId:target.tabId},'Emulation.setFocusEmulationEnabled',{enabled:true})));
    focusEmulated.add(target.tabId);
   }
   attached.add(target.tabId);diagnostic('debugger_ready');
  }catch(error){
   if(run.debuggerMayBeAttached&&!attached.has(target.tabId)&&claimEvaluationCleanup(run))void cleanupEvaluation(run);
   throw error;
  }
 };
 const guardedTarget=async()=>{
  check();diagnostic('checking_target');const target=targets.get(args.target_token);
  if(!target||Date.now()-target.created>1800000)throw Error('Unknown/expired target token; refresh list_tabs');
  if(typeof quarantinedTabs!=='undefined'&&quarantinedTabs.has(target.tabId))throw Error('Target debugger cleanup is pending');
  const tab=await step(()=>chrome.tabs.get(target.tabId));
  if(tab.url!==target.url)throw Error('Target navigated; refresh list_tabs');
  if(target.kind==='local-file'&&!await step(()=>chrome.extension.isAllowedFileSchemeAccess()))throw Error('Allow access to file URLs in Brave extension details first');
  let identity;
  const navigation=await step(()=>frame(target.tabId));
  if(!navigation?.documentId)throw Error('No browser-authoritative main document ID');
  identity={kind:'webNavigation',documentId:navigation.documentId};
  if(!evaluationIdentityAvailable(target.tabId,identity))throw Error('Page evaluation outcome unknown; target document quarantined');
  if(!sameBridgeDocument(identity,target.identity))throw Error('Target document changed; refresh list_tabs');
  return target;
 };
 // Resolve capability before dispatch. A dispatched script never falls back to
 // CDP, even on permission changes, a rejected result, or an unknown outcome.
 const browserScript=async target=>{
  if(target.identity.kind!=='webNavigation'||!['web','local-file'].includes(target.kind))return null;
  const url=new URL(target.url),pattern=target.kind==='local-file'?'file:///*':url.protocol+'//'+url.hostname+'/*';
  const granted=await step(()=>chrome.permissions.contains({origins:[pattern]}));
  if(!granted)return null;
  // Snapshots use the same redaction on both execution paths.
  if(readOnlySnapshot)return 'snapshot';
  if(typeof chrome.userScripts?.execute!=='function')return null;
  let enabled=false;
  await step(async()=>{try{await chrome.userScripts.getScripts();enabled=true;}catch{}});
  return enabled?'function':null;
 };
 const readPage=async (target,script)=>{
   if(script){
    await step(()=>guardedTarget());
    const options={target:{tabId:target.tabId,documentIds:[target.identity.documentId]},world:'MAIN',injectImmediately:true};
    const results=await step(()=>{
     run.dispatched=true;diagnostic('page_dispatch');
     if(script==='snapshot')return chrome.scripting.executeScript({...options,func:pageSnapshot,args:[target.url]});
     const code=`(()=>{if(globalThis.top!==globalThis||location.href!==${JSON.stringify(target.url)})throw Error('Target URL changed');return (
${args.function}
)();})()`;
     return chrome.userScripts.execute({...options,js:[{code}]});
    });
    const entry=results?.[0];
    if(!Array.isArray(results)||results.length!==1||entry.frameId!==0||entry.documentId!==target.identity.documentId)
     throw Error('Main-document script identity changed');
    await step(()=>guardedTarget());
    if(entry.error!==undefined)throw Error(String(entry.error).slice(0,4000));
    if(script==='function')return entry.result;
    if(!entry.result||typeof entry.result!=='object'||Array.isArray(entry.result))throw Error('Invalid main-document snapshot');
    return {...entry.result,input_source:'main_frame_dom_exact_document'};
   }
   await attachTarget(target);
   await step(()=>activity.show(target,undefined,run));
   await step(()=>guardedTarget());
   const tree=await step(()=>chrome.debugger.sendCommand({tabId:target.tabId},'Page.getFrameTree'));
   const context=[...(contexts.get(target.tabId)?.values()||[])].find(value=>value.auxData?.isDefault&&value.auxData?.frameId===tree.frameTree.frame.id);
   if(!context?.uniqueId)throw Error('No current main-document execution context; refresh targets');
   await step(()=>guardedTarget());
   const response=await step(()=>{
    run.dispatched=true;diagnostic('page_dispatch');
    return chrome.debugger.sendCommand({tabId:target.tabId},'Runtime.evaluate',{uniqueContextId:context.uniqueId,expression:`(()=>{if(location.href!==${JSON.stringify(target.url)})throw Error('Target URL changed');return ${readOnlySnapshot?snapshotExpression(target.url):`(${args.function})()`};})()`,awaitPromise:true,returnByValue:true,timeout:12000});
   });
   if(response.exceptionDetails)throw Error(response.exceptionDetails.exception?.description||'Page evaluation failed');
   return response.result.value;
 };
 const action=async()=>{
  const before=activeSelection(await step(()=>chrome.tabs.query({active:true})));
  let result,error;
  try{
   await step(()=>activity.ready);
   const target=await step(()=>guardedTarget());run.target=target;
   if(readOnlySnapshot&&args.frame_id!==undefined){
    run.scriptOnly=true;run.resourcesUsed=true;
    diagnostic('activity_setup');
    await step(()=>activity.begin('snapshot',target,run));
    result=await frameSnapshot(target,args,run);
   }else{
   const script=await browserScript(target);
   if(target.kind==='local-file'&&!script)throw Error(readOnlySnapshot?'File URL access is unavailable':'Enable Allow User Scripts to evaluate a local file');
   run.scriptOnly=!!script;run.resourcesUsed=true;
   diagnostic('activity_setup');
   await step(()=>activity.begin(readOnlySnapshot?'snapshot':'evaluate_script',target,run));
   result=await readPage(target,script);
   if(readOnlySnapshot&&target.kind==='web'&&
      typeof chrome.webNavigation.getAllFrames==='function')
    result.frames=await listAccessibleFrames(target,run);
   }
  }catch(failure){error=failure;}
  // The same deadline also covers final overlay acknowledgement and selection read.
  if(!run.cancelled){diagnostic('activity_cleanup');await activity.end(!!error,run);}
  check();
  const after=activeSelection(await step(()=>chrome.tabs.query({active:true})));
  const changed=JSON.stringify(before)!==JSON.stringify(after);
  if(error){if(changed)error.message+=' Active tab selection changed during the request (site or user activity); no focus restoration attempted.';throw error;}
  if(changed){if(!result||typeof result!=='object'||Array.isArray(result))result={value:result};result.active_selection_changed={before,after,expected:false,cause:'not_attributed',focus_restored:false};}
  return result;
 };
 let timer;
 const deadline=new Promise((_,reject)=>{timer=setTimeout(()=>{cancelEvaluation(run);reject(evaluationTimeout(run));},EVALUATION_DEADLINE_MS);});
 return Promise.race([Promise.resolve().then(action),deadline]).finally(()=>clearTimeout(timer));
}
