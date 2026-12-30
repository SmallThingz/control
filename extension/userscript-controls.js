'use strict';

const managedOutcomeKey='managed_userscript_last_outcome';
let bridgeReloadPending=false,managedOutcomeTail=Promise.resolve();
function userscriptControlSender(sender){
 if(sender?.id!==chrome.runtime.id||typeof sender.url!=='string')return null;
 try{
  const actual=new URL(sender.url), local=new URL(chrome.runtime.getURL('manager.html'));
  if(actual.host!==local.host||actual.protocol!==local.protocol||actual.username||actual.password)return null;
  if(actual.pathname==='/popup.html'&&!actual.search&&!actual.hash)return 'popup';
  if(actual.pathname==='/userscript-ui.html'&&!actual.hash&&
    [...actual.searchParams.keys()].every(key=>['id','site'].includes(key)&&actual.searchParams.getAll(key).length===1)&&
    userScriptID.test(actual.searchParams.get('id')??''))return 'script-ui';
  if(actual.searchParams.has('site')&&(actual.searchParams.get('view')!=='storage'||
    !userScriptID.test(actual.searchParams.get('script_id'))||!checkManagedOrigin(actual.searchParams.get('site'))))return null;
  if(actual.pathname===local.pathname&&!actual.hash&&
    [...actual.searchParams.keys()].every(key=>['script_id','file','view','site'].includes(key)&&actual.searchParams.getAll(key).length===1)&&
    (!actual.searchParams.has('view')||['home','scripts','storage'].includes(actual.searchParams.get('view'))))return 'manager';
 }catch{}
 return null;
}
async function activeUserscriptSite(){
 const [tab]=await chrome.tabs.query({active:true,currentWindow:true});
 let origin;
 try{origin=checkManagedOrigin(new URL(tab?.url).origin);}catch{}
 return origin&&Number.isSafeInteger(tab.id)?{id:tab.id,origin}:null;
}
function popupScriptSummary({items,available,globalEnabled}){
 return {available,globalEnabled,items:items.map(({id,name,origin,origins,allWebsites,kind,enabled,sha256,registered,conflict,files,ui,icon})=>
  ({id,name,origin,...(origins?{origins}:{}),...(allWebsites?{allWebsites}:{}),kind,enabled,sha256,registered,conflict,files,ui,...(icon?{icon}:{})}))};
}
async function rememberManagedOutcome(value){
 if(!userScriptID.test(value?.id)||!Array.isArray(value.frames))return value;
 const row={id:value.id,sha256:value.sha256,ok:value.ok===true,requiresReload:value.requiresReload===true,frames:value.frames};
 managedOutcomeTail=managedOutcomeTail.then(async()=>{
  try{
   const data=(await chrome.storage.session.get(managedOutcomeKey))[managedOutcomeKey]||{};
   const pairs=Object.entries(data).filter(([id])=>userScriptID.test(id)&&id!==row.id).slice(-23);
   await chrome.storage.session.set({[managedOutcomeKey]:Object.fromEntries([...pairs,[row.id,row]])});
  }catch{}
 });
 await managedOutcomeTail;
 return value;
}
async function managerCatalog(){
 const value=await managedUserScripts.list();
 try{
  const rows=(await chrome.storage.session.get(managedOutcomeKey))[managedOutcomeKey];
  if(rows)for(const item of value.items)if(rows[item.id]?.sha256===item.sha256)item.outcome=rows[item.id];
 }catch{}
 return value;
}
async function rememberEnableOutcome(value){
 if(value.outcome)await rememberManagedOutcome(value.outcome);
 return value;
}
async function approvedUserscriptCatalog(args,check){
 const {op,script_id:id,expected_origin:origin,expected_origins:origins,source_sha256:sha,previous_sha256:previous,enabled,expected_enabled:expected,package:pkg,path,text}=args;
 const specs={list:[],get:['script_id','expected_origin','source_sha256'],set_enabled:['script_id','expected_origin','source_sha256','enabled'],
  set_global:['enabled','expected_enabled'],save:['expected_origin','source_sha256','previous_sha256','package'],
  remove:['script_id','expected_origin','source_sha256'],
  read_file:['script_id','expected_origin','expected_origins','source_sha256','path'],
  write_file:['script_id','expected_origin','expected_origins','source_sha256','path','text'],
  versions:['script_id','expected_origin','source_sha256'],
  retain_version:['script_id','expected_origin','source_sha256','label'],
  restore_version:['script_id','expected_origin','source_sha256','version_sha256'],
  delete_version:['script_id','expected_origin','source_sha256','version_sha256']};
 if(!Object.hasOwn(specs,op)||Object.keys(args).some(key=>key!=='op'&&!specs[op].includes(key)))throw Error('Unsupported userscript catalog arguments.');
 if(!['list','set_global'].includes(op)){
  if(origin!==ALL_WEBSITES)checkManagedSite(origin);
  else if(origins!==undefined)throw Error('Global scope cannot be combined with exact websites.');
  if(typeof sha!=='string'||!userScriptSHA.test(sha)||(op!=='save'&&(typeof id!=='string'||!userScriptID.test(id))))
   throw Error('Supply the exact script identity, origin and revision.');
 }
 if(previous!==undefined&&(typeof previous!=='string'||!userScriptSHA.test(previous)))throw Error('Invalid previous revision.');
 await check();
 switch(op){
  case 'versions':case 'retain_version':case 'restore_version':case 'delete_version':
   return managedUserScripts.versions(op,id,sha,origin,{label:args.label,version_sha256:args.version_sha256},check);
  case 'list':return managedUserScripts.summary();
  case 'get':return managedUserScripts.details(id,sha,origin);
  case 'read_file':return managedUserScripts.readFile(id,sha,origins===undefined?[origin]:checkManagedOrigins(origins,origin),path,check);
  case 'write_file':return managedUserScripts.writeFile(id,sha,origins===undefined?[origin]:checkManagedOrigins(origins,origin),path,text,check);
  case 'set_enabled':return managedUserScripts.toggle(id,sha,origin,enabled,check);
  case 'set_global':
   if(typeof expected!=='boolean')throw Error('Supply the expected global state from the catalog.');
   return managedUserScripts.global(enabled,expected,check);
  case 'save':return managedUserScripts.stage(pkg,sha,previous,check,origin);
  case 'remove':return managedUserScripts.remove(id,sha,origin,check);
 }
}
function managedAuthorDiagnostics(error){
 if(!Array.isArray(error?.diagnostics))return null;
 const number=(value,min,max)=>Number.isSafeInteger(value)&&value>=min&&value<=max?value:undefined;
 return error.diagnostics.slice(0,24).map(d=>({
  path:typeof d?.path==='string'&&/^[\w./-]{1,128}$/.test(d.path)?d.path:undefined,
  line:number(d?.line,1,500000),column:number(d?.column,1,500000),length:number(d?.length,0,262144),
  code:number(d?.code,1,100000),message:String(d?.message||'').replace(/[\u0000-\u001f\u007f]+/g,' ').slice(0,350),
 }));
}
function onManagerError(reply,error){
 const diagnostics=managedAuthorDiagnostics(error);
 reply({error:String(error?.message||error).slice(0,400),...(diagnostics?{diagnostics}:{})});
}
function validControlPairingPort(port){return Number.isInteger(port)&&port>=1&&port<=65535;}
function validControlPairingKey(key){return typeof key==='string'&&key.length>=32&&key.length<=256&&!/\s/.test(key);}
async function readControlPairingPresentation(){
 const {controlPairing:row}=await chrome.storage.local.get('controlPairing');
 const port=validControlPairingPort(row?.port)?row.port:null;
 return {port,paired:port!==null&&validControlPairingKey(row?.key)};
}
async function prepareControlReload(requestId){
 await recovery.ready;await activity.ready;
 const run=actionLifecycleState();
 if(bridgeReloadPending||recovery.state().restricted||run.active.some(action=>action.request_id!==requestId)||run.pending_closes.length||run.blocked||
    evaluationQuarantines.size||bridgePlatformBusy()||(activity.state().current&&requestId===undefined))
  throw Error('Bridge is busy or recovering. Wait for the active operation to settle before reloading.');
 if(await tabTests.active())throw Error("End test sessions before reloading Control.");
 bridgeReloadPending=true;
 try{await managedUserScripts.prepareExtensionReload();}
 catch(error){await cancelControlReload();throw error;}
}
async function cancelControlReload(){
 try{await managedUserScripts.resumeExtensionReload();}
 finally{bridgeReloadPending=false;}
}
chrome.runtime.onMessage.addListener((msg,sender,reply)=>{
 const surface=userscriptControlSender(sender);
 if(!surface)return;
 if(bridgeReloadPending&&['userscript-ui','userscript-manager','bridge-reload','bridge-pair','bridge-pairing-info'].includes(msg?.type)){
  reply({error:'Control is reloading. Reopen the settings view.'});return true;
 }
 if(msg?.type==='userscript-ui'){
  if(!['popup','script-ui'].includes(surface)||!userScriptID.test(msg.id??''))return;
  if(surface==='script-ui'&&new URL(sender.url).searchParams.get('id')!==msg.id)return;
  const op=async()=>{
   if(surface==='script-ui'){
    if(msg.op==='read')return managedUserScripts.uiRead(msg.id,'page',msg.site);
    if(msg.op==='save')return managedUserScripts.uiSave(msg.id,msg.sha256,msg.settings);
    throw Error('Live controls are available only in the current-site popup.');
   }
   const current=await activeUserscriptSite();
   if(!current||!globalWebOrigin(current.origin))throw Error('Choose a permitted website.');
   const target=await managedLive.targetForTab(current.id,current.origin);
   const binding={tabId:current.id,documentId:target.identity.documentId,origin:current.origin};
   if(await tabTests.isOverridden(current.id,msg.id))throw Error('This tab has a test override. Use the test session API to inspect and edit its draft.');
   if(msg.op==='read')return {...await managedUserScripts.uiRead(msg.id,'popup',current.origin),binding};
   const verify=async()=>{
    const active=await activeUserscriptSite();
    const frame=await chrome.webNavigation.getFrame({tabId:binding.tabId,frameId:0});
    if(active?.id!==binding.tabId||active.origin!==binding.origin||frame?.documentId!==binding.documentId)
     throw Error('The current tab or document changed. Reopen the popup.');
   };
   if(msg.binding?.tabId!==binding.tabId||msg.binding?.documentId!==binding.documentId||msg.binding?.origin!==binding.origin)
    throw Error('The current tab or document changed. Reopen the popup.');
   await verify();
   if(msg.op==='save')return managedUserScripts.uiSave(msg.id,msg.sha256,msg.settings,{target,check:verify});
   if(msg.op==='message')return managedUserScripts.uiMessage(msg.id,msg.sha256,target,{frameId:msg.frameId,documentId:msg.documentId,message:msg.message},verify);
   if(msg.op==='reload')return rememberManagedOutcome(await managedUserScripts.uiReload(msg.id,msg.sha256,target,verify));
   throw Error('Unknown custom UI operation.');
  };
  op().then(value=>reply({value}),error=>onManagerError(reply,error));return true;
 }
 if(surface==='script-ui')return;
 if(surface==='popup'&&msg?.type==='bridge-pairing-info'){
  if(Object.keys(msg).length!==1)return;
  readControlPairingPresentation().then(value=>reply({value}),error=>onManagerError(reply,error));return true;
 }
 if(surface==='popup'&&['bridge-reload','bridge-pair'].includes(msg?.type)){
  void (async()=>{
   const pairing=msg.type==='bridge-pair';
   let next;
   if(pairing){
    const port=msg.pairing?.port,key=msg.pairing?.key;
    if(!validControlPairingPort(port)||typeof key!=='string')
     throw Error('Enter a valid port and pairing key.');
    // Blank key explicitly retains the saved credential, never sends it to the popup.
    const saved=key?key:(await chrome.storage.local.get('controlPairing')).controlPairing?.key;
    if(!validControlPairingKey(saved))
     throw Error('Enter a valid pairing key.');
    next={port,key:saved};
   }
   await prepareControlReload();
   try{if(pairing)await chrome.storage.local.set({controlPairing:next});}
   catch{await cancelControlReload();throw Error('Could not save pairing settings. Previous connection is unchanged.');}
   reply({value:{ok:true}});
   setTimeout(()=>chrome.runtime.reload(),150);
  })().catch(error=>onManagerError(reply,error));
  return true;
 }
 if(msg?.type!=='userscript-manager')return;
 const {op,id,sha256,enabled,expected,source,package:pkg,tabId,moveSite}=msg;
 let operation;
 if(surface==='popup'){
  if(!['popup-list','enable','reload'].includes(op))return;
  operation=async()=>{
   const site=await activeUserscriptSite();
   if(!site){
    if(op!=='popup-list')throw Error('The active website changed.');
    const {available,globalEnabled}=await managedUserScripts.summary();
    return {items:[],available,globalEnabled};
   }
   if(op==='popup-list')return {...popupScriptSummary(await managedUserScripts.summary(site.origin)),site:site.origin};
   const verify=async()=>{
    const current=await activeUserscriptSite();
    if(current?.id!==site.id||current.origin!==site.origin)throw Error('The active website changed.');
   };
   if(op==='reload'){
    const result=await managedUserScripts.lifecycle({op:'reload',id,sha256,tabId:site.id,expectedOrigin:site.origin,check:verify});
    return rememberManagedOutcome(result);
   }
   const value=await rememberEnableOutcome(await managedUserScripts.toggle(id,sha256,site.origin,enabled,verify,site.id));
   const {outcome,liveError}=value;
   return {...popupScriptSummary(value),site:site.origin,outcome,liveError};
  };
 }else{
  const live=scriptOp=>managedUserScripts.lifecycle({op:scriptOp,id,sha256,tabId}).then(rememberManagedOutcome);
  const operations={
   list:managerCatalog,
   versions:()=>managedUserScripts.versions(op,id,sha256),
   retain_version:()=>managedUserScripts.versions(op,id,sha256,undefined,{label:msg.label}),
   restore_version:()=>managedUserScripts.versions(op,id,sha256,undefined,{version_sha256:msg.version_sha256}),
   delete_version:()=>managedUserScripts.versions(op,id,sha256,undefined,{version_sha256:msg.version_sha256}),
   save:async()=>{
    const value=await managedUserScripts.save({source,id,sha256,package:pkg,tabId,moveSite});
    if(value.outcome)await rememberManagedOutcome(value.outcome);
    return value;
   },
   status:()=>managedUserScripts.lifecycle({op:'status',id,sha256,tabId}),
   load:()=>live('load'),
   unload:()=>live('unload'),
   reload:()=>live('reload'),
   global:()=>managedUserScripts.global(enabled,expected),
   enable:()=>managedUserScripts.enable(id,sha256,enabled,tabId).then(rememberEnableOutcome),
   remove:()=>managedUserScripts.remove(id,sha256),
  };
  if(!Object.hasOwn(operations,op))return;
  operation=operations[op];
 }
 Promise.resolve().then(operation).then(value=>reply({value}),error=>onManagerError(reply,error));
 return true;
});
