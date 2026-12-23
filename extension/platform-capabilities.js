'use strict';

const MANAGED_SCOPE_SECRET='managed_userscript_scope_secret_v1';
const managedStorageMessageType='platform-userscript-storage';
const validManagedStorageToken=/^[A-Za-z0-9_-]{43}$/;
let managedScopeKeyPromise;

function managedScopeKey(){
 if(!managedScopeKeyPromise){
  managedScopeKeyPromise=(async()=>{
   const store=chrome.storage.local;
   let bytes=(await store.get(MANAGED_SCOPE_SECRET))[MANAGED_SCOPE_SECRET];
   if(bytes===undefined){
    bytes=Array.from(crypto.getRandomValues(new Uint8Array(32)));
    await store.set({[MANAGED_SCOPE_SECRET]:bytes});
   }
   if(!Array.isArray(bytes)||bytes.length!==32||bytes.some(b=>!Number.isInteger(b)||b<0||b>255))
    throw Error('Isolated userscript storage key is unavailable.');
   return crypto.subtle.importKey('raw',new Uint8Array(bytes),{name:'HMAC',hash:'SHA-256'},false,['sign']);
  })().catch(error=>{managedScopeKeyPromise=null;throw error;});
 }
 return managedScopeKeyPromise;
}
async function isolatedStorageToken(id,origin){
 const entry=new TextEncoder().encode(JSON.stringify(['codex-bridge-storage-v1',id,origin]));
 const hash=new Uint8Array(await crypto.subtle.sign('HMAC',await managedScopeKey(),entry));
 return btoa(String.fromCharCode(...hash)).replaceAll('+','-').replaceAll('/','_').replace(/=+$/,'');
}
function exactScopedToken(expected,presented){
 let difference=expected.length^presented.length;
 for(let i=0;i<expected.length;i++)difference|=expected.charCodeAt(i)^presented.charCodeAt(i);
 return difference===0;
}
async function prepareRegistryManagedPackage(pkg,hash,compiled,options){
 if(pkg?.world!=='isolated')return prepareManagedPackage(pkg,hash,compiled,options);
 const normalized=normalizeManagedPackage(pkg);
 const id='codex-'+(await managedDigest([normalized.origin,normalized.namespace,normalized.name])).slice(0,40);
 if(normalized.origins){
  const storageCapabilities=Object.fromEntries(await Promise.all(normalized.origins.map(async origin=>
   [origin,await isolatedStorageToken(id,origin)])));
  return prepareManagedPackage(normalized,hash,compiled,{...options,storageCapabilities});
 }
 const storageCapability=await isolatedStorageToken(id,normalized.origin);
 return prepareManagedPackage(normalized,hash,compiled,{...options,storageCapability});
}
async function configureManagedWorld(api,script){
 if(!script.worldId)return;
 if(script.world!=='USER_SCRIPT'||script.worldId!==script.id||typeof api?.configureWorld!=='function')
  throw Error('Isolated userscripts need separate user-script world support in Brave.');
 await api.configureWorld({worldId:script.worldId,messaging:true});
}
function installManagedStorageMessages(browser,storage,lookup){
 // Use the same authorization for reads, writes and subscriptions. A
 // notification grants no storage capability and carries no stored value.
 async function resolveOwner(capability,sender){
   const rejected=()=>{throw Error('Userscript storage scope is unavailable.');};
   const tabId=sender?.tab?.id,frameId=sender?.frameId;
   if(typeof capability!=='string'||!validManagedStorageToken.test(capability)||
      sender?.id!==browser.runtime.id||!Number.isSafeInteger(tabId)||
      !Number.isSafeInteger(frameId)||typeof sender?.documentId!=='string'||typeof sender.url!=='string'||
      (sender.documentLifecycle&&sender.documentLifecycle!=='active'))rejected();
   let origin;
   try{origin=checkManagedOrigin(new URL(sender.url).origin);}catch{rejected();}
   if(sender.origin!==origin)rejected();
   await recovery.ready;
   if(!recovery.inspectable(tabId)||closeQuarantines.has(tabId)||quarantinedTabs.has(tabId))rejected();
   const rows=await lookup(origin);
   let owner;
   for(const s of rows){
    if(s.origin!==origin||s.world!=='isolated'||!s.allFrames&&frameId!==0)continue;
    const token=await isolatedStorageToken(s.id,origin);
    if(exactScopedToken(token,capability)){owner=s.storageId;break;}
   }
   if(!owner)rejected();
   const frame=await browser.webNavigation.getFrame({tabId,frameId});
   if(!frame||frame.documentId!==sender.documentId||frame.url!==sender.url||
      (frame.documentLifecycle&&frame.documentLifecycle!=='active'))rejected();
   return owner;
 }
 browser.runtime.onUserScriptMessage?.addListener((msg,sender,reply)=>{
  if(msg?.type!==managedStorageMessageType)return;
  void (async()=>{
   if(!exactManagedObject(msg,['type','capability','storage']))throw Error('Invalid storage request.');
   return storage.scope('userscript',await resolveOwner(msg.capability,sender)).request(msg.storage);
  })().then(value=>reply({value}),error=>reply({error:platformStorageResultError(error)}));
  return true;
 });
 browser.runtime.onUserScriptConnect?.addListener(port=>{
  if(port.name!=='platform-userscript-storage-watch')return;
  let closed=false,started=false,unsubscribe;
  const close=()=>{closed=true;unsubscribe?.();};
  const reject=()=>{close();try{port.disconnect();}catch{}};
  port.onDisconnect.addListener(close);
  port.onMessage.addListener(msg=>{
   if(started||!exactManagedObject(msg,['capability'])){reject();return;}
   started=true;
   void (async()=>{
    const owner=await resolveOwner(msg.capability,port.sender);
    if(closed)return;
    let pending=false,again=false;
    const invalidate=async()=>{
     if(closed)return;
     if(pending){again=true;return;}
     pending=true;
     try{
      do{
       again=false;
       if(await resolveOwner(msg.capability,port.sender)!==owner)throw Error('Owner changed.');
       if(!closed)port.postMessage({type:'changed'});
      }while(again&&!closed);
     }catch{reject();}
     finally{pending=false;}
    };
    unsubscribe=storage.subscribe(change=>{if(change.kind==='userscript'&&change.id===owner)return invalidate();});
    // Re-read after first connection or service-worker restart.
    await invalidate();
   })().catch(reject);
  });
 });
}

function installManagedSettingsMessages(browser,registry){
 browser.runtime.onUserScriptMessage?.addListener((msg,sender,reply)=>{
  if(msg?.type!=='platform-userscript-settings')return;
  void (async()=>{
   if(!exactManagedObject(msg,['type','id','capability','sha256','settings'])||
      !userScriptID.test(msg.id)||!userScriptSHA.test(msg.sha256)||!validManagedStorageToken.test(msg.capability)||
      !msg.settings||typeof msg.settings!=='object'||Array.isArray(msg.settings)||
      new TextEncoder().encode(JSON.stringify(msg.settings)).length>131072)
    throw Error('Invalid userscript settings request.');
   const tabId=sender?.tab?.id,frameId=sender?.frameId;
   if(sender?.id!==browser.runtime.id||!Number.isSafeInteger(tabId)||!Number.isSafeInteger(frameId)||
      typeof sender.documentId!=='string'||typeof sender.url!=='string')
    throw Error('Userscript settings sender is unavailable.');
   const origin=checkManagedOrigin(new URL(sender.url).origin);
   if(sender.origin!==origin||!globalWebOrigin(origin))throw Error('Userscript settings origin is unavailable.');
   const authorize=async scope=>{
    await recovery.ready;
    if(bridgeReloadPending||!recovery.inspectable(tabId)||closeQuarantines.has(tabId)||quarantinedTabs.has(tabId))
     throw Error('Userscript settings document is unavailable.');
    const [frame,tab]=await Promise.all([browser.webNavigation.getFrame({tabId,frameId}),browser.tabs.get(tabId)]);
    if(!frame||frame.documentId!==sender.documentId||new URL(frame.url).origin!==origin||
       (frame.documentLifecycle&&frame.documentLifecycle!=='active')||!globalWebOrigin(new URL(tab.url).origin))
     throw Error('Userscript settings document changed.');
    const u=new URL(origin);
    if(!await browser.permissions.contains({origins:[u.protocol+'//'+u.hostname+'/*']})||
       !exactScopedToken(await isolatedStorageToken(msg.id,scope),msg.capability))
     throw Error('Userscript settings capability is unavailable.');
   };
   return registry.runtimeSettingsSave(msg.id,msg.sha256,msg.settings,origin,frameId,authorize);
  })().then(value=>reply({value}),error=>reply({error:String(error?.message||error).slice(0,180)}));
  return true;
 });
}


// The endpoint is intentionally fixed. Isolated scripts cannot use this
// capability as a general-purpose loopback proxy or select headers or URLs.
function installManagedLocalSpeechMessages(browser,registry,fetchSpeech=fetch){
 browser.runtime.onUserScriptMessage?.addListener((msg,sender,reply)=>{
  if(msg?.type!=='platform-userscript-local-speech')return;
  void (async()=>{
   if(!exactManagedObject(msg,['type','id','capability','sha256','input'])||
      !userScriptID.test(msg.id)||!userScriptSHA.test(msg.sha256)||!validManagedStorageToken.test(msg.capability))
    throw Error('Invalid local speech request.');
   const input=msg.input,models=exactManagedObject(input,['op'])&&input.op==='models';
   if(!models&&(!input||typeof input!=='object'||Array.isArray(input)||
      Object.keys(input).some(k=>!['model','input','response_format','voice'].includes(k))||
      typeof input.model!=='string'||!/^[a-zA-Z0-9_.-]{1,64}$/.test(input.model)||
      typeof input.input!=='string'||!input.input.trim()||input.input.length>1000||
      input.response_format!=='wav'||(input.voice!==undefined&&
      (typeof input.voice!=='string'||!/^[a-zA-Z0-9_.-]{1,64}$/.test(input.voice)))))
    throw Error('Invalid speech input.');
   const tabId=sender?.tab?.id,frameId=sender?.frameId;
   if(sender?.id!==browser.runtime.id||!Number.isSafeInteger(tabId)||!Number.isSafeInteger(frameId)||
      typeof sender.documentId!=='string'||typeof sender.url!=='string'||
      (sender.documentLifecycle&&sender.documentLifecycle!=='active'))
    throw Error('Local speech sender is unavailable.');
   const origin=checkManagedOrigin(new URL(sender.url).origin);
   if(sender.origin!==origin||!globalWebOrigin(origin))throw Error('Local speech origin is unavailable.');
   const authorize=async scope=>{
    await recovery.ready;
    if(bridgeReloadPending||!recovery.inspectable(tabId)||closeQuarantines.has(tabId)||quarantinedTabs.has(tabId))
     throw Error('Local speech document is unavailable.');
    const frame=await browser.webNavigation.getFrame({tabId,frameId});
    if(!frame||frame.documentId!==sender.documentId||frame.url!==sender.url||
       (frame.documentLifecycle&&frame.documentLifecycle!=='active'))throw Error('Local speech document changed.');
    const u=new URL(origin);
    if(!await browser.permissions.contains({origins:[u.protocol+'//'+u.hostname+'/*']})||
       !exactScopedToken(await isolatedStorageToken(msg.id,scope),msg.capability))
     throw Error('Local speech capability is unavailable.');
   };
   const token=await registry.runtimeLocalSpeech(msg.id,msg.sha256,origin,frameId,authorize);
   if(token==='browser-kokoro'){
    if(!(await fetch(browser.runtime.getURL('kokoro/engine.js')).catch(()=>null))?.ok)
     throw Error('Local Kokoro requires the speech build of Control.');
    if(models)return {data:[{id:'kokoro',name:'Kokoro 82M',voices:[],default:'af_heart'}]};
    if(input.model!=='kokoro')throw Error('Only Kokoro is supported.');
    const release=await acquireControlOffscreen();
    try{
     const value=await browser.runtime.sendMessage({type:'kokoro-offscreen-speech',input});
     await registry.runtimeLocalSpeech(msg.id,msg.sha256,origin,frameId,authorize);
     if(!value||value.error)throw Error(value?.error||'Kokoro worker unavailable.');
     return value;
    }finally{await release()}
   }
   if(models){
    const response=await fetchSpeech('http://127.0.0.1:8081/models',{method:'GET',headers:{'X-TTS-Token':token},
     credentials:'omit',redirect:'error',cache:'no-store',signal:AbortSignal.timeout(10000)});
    if(!response.ok)throw Error('Local model catalog unavailable.');
    const raw=await response.text();if(raw.length>262144)throw Error('Local model catalog too large.');
    const value=JSON.parse(raw);
    await registry.runtimeLocalSpeech(msg.id,msg.sha256,origin,frameId,authorize);
    if(!Array.isArray(value.data))throw Error('Invalid model catalog.');
    return {data:value.data.slice(0,256).map(m=>({id:String(m.id).slice(0,64),name:String(m.name).slice(0,160),family:String(m.family).slice(0,64),
     voices:Array.isArray(m.voices)?m.voices.slice(0,1024).map(v=>String(v).slice(0,64)):[],default:String(m.default||'').slice(0,64)}))};
   }
   const response=await fetchSpeech('http://127.0.0.1:8081/speech',{
    method:'POST',headers:{'Content-Type':'application/json','X-TTS-Token':token},
    credentials:'omit',redirect:'error',cache:'no-store',body:JSON.stringify(input),signal:AbortSignal.timeout(90000)
   });
   if(!response.ok||!response.headers.get('content-type')?.startsWith('audio/wav'))throw Error('Local speech engine returned HTTP '+response.status+'.');
   const max=16*1024*1024,declared=Number(response.headers.get('content-length'));
   if(declared>max)throw Error('Local speech response too large.');
   const stream=response.body?.getReader();if(!stream)throw Error('Local speech response missing.');
   let size=0;const chunks=[];
   try{
    for(;;){const {done,value}=await stream.read();if(done)break;
     size+=value.length;if(size>max)throw Error('Local speech response too large.');chunks.push(value);
    }
   }catch(e){await stream.cancel().catch(()=>{});throw e;}
   // Re-check the exact package/document after inference, before delivering data.
   await registry.runtimeLocalSpeech(msg.id,msg.sha256,origin,frameId,authorize);
   const bytes=new Uint8Array(size);let offset=0;for(const chunk of chunks){bytes.set(chunk,offset);offset+=chunk.length;}
   if(String.fromCharCode(...bytes.subarray(0,4))!=='RIFF')throw Error('Invalid local speech WAV.');
   let raw='';for(let i=0;i<bytes.length;i+=16384)raw+=String.fromCharCode(...bytes.subarray(i,i+16384));
   return {audio:btoa(raw)};
  })().then(value=>reply({value}),error=>reply({error:String(error?.message||error).slice(0,180)}));
  return true;
 });
}


// A user-initiated native selection menu. Route only to the named, enabled
// Local TTS package on the exact clicked frame and document, never page code.
function installLocalSpeechMenu(browser,registry,live,{admit,credential}){
 const id='control-local-tts-read',pageId='control-local-tts-page',scriptId='codex-cc519c6eee75f872000d86ca572c969fcd500559';
 if(!browser.contextMenus)return;
 async function register(){
  for(const [menuId,title,contexts] of [[pageId,'Read page aloud',['page']],[id,'Read selection aloud',['selection']]]){
   const properties={title,contexts,documentUrlPatterns:['http://*/*','https://*/*']};
   try{await browser.contextMenus.update(menuId,properties)}
   catch{await browser.contextMenus.create({id:menuId,...properties})}
  }
 }
 browser.runtime.onInstalled?.addListener(()=>void register().catch(()=>{}));
 void register().catch(()=>{});
 browser.contextMenus.onClicked.addListener((info,tab)=>{
  if(![id,pageId].includes(info.menuItemId)||!Number.isSafeInteger(tab?.id)||info.menuItemId===id&&!info.selectionText?.trim())return;
  void (async()=>{
   await admit();
   if(credential(tab.url)||credential(info.frameUrl||info.pageUrl||tab.url))throw Error('Protected page');
   const scope=new URL(tab.url).origin,target=await live.targetForTab(tab.id,scope);
   if(target.url!==tab.url||info.pageUrl&&info.pageUrl!==target.url)throw Error('Page changed');
   const frameId=Number.isSafeInteger(info.frameId)?info.frameId:0;
   const frame=await browser.webNavigation.getFrame({tabId:tab.id,frameId});
   if(!frame?.documentId||frame.url!==(info.frameUrl||info.pageUrl||tab.url))throw Error('Selection document changed');
   const check=async()=>{
    await admit();const current=await browser.webNavigation.getFrame({tabId:tab.id,frameId});
    if(current?.documentId!==frame.documentId||current.url!==frame.url)throw Error('Selection document changed');
   };
   const catalog=await registry.summary(scope);
   if(!catalog.globalEnabled)return;
   const row=catalog.items.find(x=>x.id===scriptId&&x.enabled&&x.registered&&x.world==='isolated');
   if(!row)return;
   const message={type:info.menuItemId===pageId?'read-page':'read-selection'};
   if(info.menuItemId===id&&JSON.stringify(info.selectionText).length<=15000)message.text=info.selectionText;
   // Load only when the exact saved revision is absent; never replace a stale
   // live revision or a test draft as an implicit side effect of the menu.
   const state=await registry.lifecycle({op:'status',id:scriptId,sha256:row.sha256,target,expectedOrigin:scope,check});
   const participant=state.frames.find(f=>f.frameId===frameId);
   if(!participant?.sha256&&frameId===0&&!state.requiresReload){
    const loaded=await registry.lifecycle({op:'load',id:scriptId,sha256:row.sha256,target,expectedOrigin:scope,check});
    if(!loaded.ok||loaded.requiresReload)return;
   }else if(participant?.sha256&&participant.sha256!==row.sha256)return;
   await registry.uiMessage(scriptId,row.sha256,target,{frameId,documentId:frame.documentId,message},check);
  })().catch(error=>console.warn('Local TTS menu:',String(error?.message||error).slice(0,160)));
 });
}
