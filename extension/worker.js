/* Pinned MUI public glyph definitions: commit403986ae957cea6959358fb8dbefc2178b62f2d5
MIT License

Copyright (c) 2014 Call-Em-All

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
*/
'use strict';
importScripts('connection.js');
importScripts('offscreen-lifetime.js','backup-zip.js','browser-policy.js','typescript-compile.js','shared/userscripts.js','managed-runtime.js','platform-capabilities.js','userscript-format.js','managed-live.js','tab-tests.js','userscript-registry.js','userscript-controls.js','recovery-bootstrap.js','recovery.js','activity.js','evaluation.js','lifetime.js','downloads.js','download-save.js','controls.js','frame-actions.js','extension-admin.js','control-js.js','vendor/bezier-easing/bezier-easing.min.js');
const BUILD='browser-extension-'+chrome.runtime.getManifest().version;
const POINTER_EASING=BezierEasing(.42,0,.58,1);
const POINTER_MOTION_STEPS=12;
let port, profileId, connecting=false, generation=crypto.randomUUID();
const recovery=createRecoveryGate();
let actionQueue=Promise.resolve();
const targets=new Map(), attached=new Set(), focusEmulated=new Set(), contexts=new Map();
const quarantinedTabs=new Map();
const SCREENSHOT_DEADLINE_MS=14000;
let screenshotSerial=0;
const pointerPositions=new Map();
const activity=createBridgeActivity({owner:generation,isAttached:id=>attached.has(id),connect:()=>connect()});
function scope(url){
 try{const u=new URL(url);if(u.username||u.password)return null;if(u.protocol==='file:'&&!u.host)return 'local-file';return ['http:','https:'].includes(u.protocol)?'web':null;}catch{return null;}
}
function webURL(url){const u=new URL(url);if(!['http:','https:'].includes(u.protocol)||u.username||u.password)throw Error('An HTTP(S) URL without embedded credentials is required');return u.href;}
function safeDiagnostic(error){return String(error?.message||error).replace(/(?:https?|chrome-extension):\/\/[^\s\"']+/g,'[URL omitted]').replace(/[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}/gi,'[identity omitted]').slice(0,200);}
function summary(url){try{const u=new URL(url);return {origin:u.origin==='null'?u.protocol+'//'+u.host:u.origin,path:u.pathname};}catch{return {};}}
async function frame(tabId){return chrome.webNavigation.getFrame({tabId,frameId:0});}
async function mainIdentity(tabId,kind,run){
 const navigation=await frame(tabId);checkScreenshot(run);
 if(!navigation?.documentId)throw Error('No browser-authoritative main document ID');
 return {kind:'webNavigation',documentId:navigation.documentId};
}
async function list(run){
  await recovery.ready;recovery.assertReady();checkScreenshot(run);
  const now=Date.now();for(const [key,value] of targets)if(now-value.created>1800000)targets.delete(key);const out=[],unavailable=[];
  run?.diagnostic?.('inventory_query');
  const inventoryTabs=await chrome.tabs.query({});checkScreenshot(run);
  for(const t of inventoryTabs){
    checkScreenshot(run);
    if(!recovery.inspectable(t.id)){unavailable.push({tab_id:t.id,reason:'recovery_existing_tab'});continue;}
    const kind=scope(t.url);if(!kind){unavailable.push({tab_id:t.id,...summary(t.url||t.pendingUrl),reason:t.status==='loading'&&scope(t.pendingUrl)?'loading':'browser_protected_page'});continue;}
    if(kind==='local-file'&&!await chrome.extension.isAllowedFileSchemeAccess()){checkScreenshot(run);unavailable.push({tab_id:t.id,kind,reason:'file_access_not_granted'});continue;}
    if(closeQuarantines.has(t.id)){unavailable.push({tab_id:t.id,kind,...summary(t.url),reason:'close_outcome_unknown'});continue;}
    if(quarantinedTabs.has(t.id)){unavailable.push({tab_id:t.id,kind,...summary(t.url),reason:'debugger_cleanup_pending'});continue;}
    try{
      run?.diagnostic?.('inventory_identity');
      const identity=await mainIdentity(t.id,kind,run);checkScreenshot(run);
      if(!evaluationIdentityAvailable(t.id,identity)){unavailable.push({tab_id:t.id,kind,...summary(t.url),reason:'evaluation_outcome_unknown'});continue;}
      // Recheck URL after asynchronous identity acquisition before publishing.
      const fresh=await chrome.tabs.get(t.id);checkScreenshot(run);
      if(fresh.url!==t.url)throw Error('Target navigated during inventory');
      const token=crypto.randomUUID();targets.set(token,{tabId:t.id,url:t.url,identity,kind,created:Date.now()});while(targets.size>4096)targets.delete(targets.keys().next().value);
      const test=await tabTests.testForTab(t.id);
      out.push({...(test?{test_session_id:test.id}:{}),tab_id:t.id,target_token:token,document_id:identity.documentId||null,identity_kind:identity.kind,kind,...summary(t.url),title:credentialRoute(t.url)?'Credential page':t.title,window_id:t.windowId,active:t.active});
    }catch(error){checkScreenshot(run);unavailable.push({tab_id:t.id,kind,...summary(t.url),reason:error.bridgeReason||'target_identity_unavailable',detail:safeDiagnostic(error)});}
    if(run){run.tabId=null;run.inventoryOwned=false;}
  }
  checkScreenshot(run);return {build:BUILD,generation,tabs:out,unavailable};
}
async function guard(token,run){
  const t=targets.get(token);if(!t||Date.now()-t.created>1800000)throw Error('Unknown/expired target token; refresh list_tabs');
  recovery.assertTarget(t.tabId);assertCloseAvailable(t.tabId);
  const tab=await chrome.tabs.get(t.tabId);
  checkScreenshot(run);
  if(run?.kind==='close'&&tab.active&&!run.allowActive)throw Error('Closing the active tab changes selection; explicit allow_active is required');
  if(tab.url!==t.url)throw Error('Target navigated; refresh list_tabs');
  const identity=await mainIdentity(t.tabId,t.kind,run);
  checkScreenshot(run);
  if(!evaluationIdentityAvailable(t.tabId,identity))throw Error('Page evaluation outcome unknown; target document quarantined, do not replay');
  if(identity.kind!==t.identity.kind||identity.documentId!==t.identity.documentId||identity.frameId!==t.identity.frameId||identity.loaderId!==t.identity.loaderId)throw Error('Target document changed; refresh list_tabs');
  return t;
}
function checkScreenshot(run){if(run?.expiresAt!==undefined&&performance.now()>=run.expiresAt)run.expire?.();if(run?.cancelled)throw Error(run.timeoutMessage||(run.kind==='legacy'?'Browser action timed out; outcome unknown, reconcile without replay':'Screenshot timed out; target debugger is being released'));if(run?.kind==='close')activity.assertEpoch(run.admissionEpoch);}
async function detachScreenshot(run){
  if(run.kind==='inventory'&&!run.inventoryOwned)return true;
  if(run.attachPending||run.detachPromise||run.tabId===null)return run.detachPromise;
  run.detachPromise=(async()=>{
    if(attached.has(run.tabId)||run.debuggerMayBeAttached){
      try{await chrome.debugger.detach({tabId:run.tabId});}
      catch{return false;}
    }
    attached.delete(run.tabId);focusEmulated.delete(run.tabId);contexts.delete(run.tabId);pointerPositions.delete(run.tabId);
    activity.forget(run.tabId);
    if(quarantinedTabs.get(run.tabId)===run)quarantinedTabs.delete(run.tabId);
    return true;
  })();
  return run.detachPromise;
}
function cancelScreenshot(run){
  if(run.cancelled)return;
  if(run.name==='screenshot'){
    const now=performance.now(),elapsed=since=>Math.max(0,Math.round(now-since));
    const timing=`elapsed_ms=${elapsed(run.expiresAt-SCREENSHOT_DEADLINE_MS)} stage_ms=${elapsed(run.stageStartedAt??(run.expiresAt-SCREENSHOT_DEADLINE_MS))}`;
    const capture=run.captureStartedAt===undefined?'capture_not_dispatched':`pre_capture_ms=${Math.max(0,Math.round(run.captureStartedAt-(run.expiresAt-SCREENSHOT_DEADLINE_MS)))} capture_wait_ms=${Math.max(0,Math.round((run.captureSettledAt??now)-run.captureStartedAt))}`;
    run.timeoutMessage=`Screenshot timed out during ${run.stage||'activity readiness'}; ${timing} ${capture}; debugger cleanup may be pending`;
  }
  run.cancelled=true;activity.cancelRun(run);
  if(run.kind==='inventory'&&!run.inventoryOwned)return;
  if(run.tabId!==null){quarantinedTabs.set(run.tabId,run);if(!run.attachPending)void detachScreenshot(run);}
}
function screenshotWithinDeadline(run,action){
  run.timeoutMessage='Screenshot timed out during activity readiness; target debugger cleanup may be pending';
  return runWithinDeadline(run,action,()=>cancelScreenshot(run)).result;
}
function screenshotStage(run,stage){if(run?.name==='screenshot'){run.stage=stage;run.stageStartedAt=performance.now();run.timeoutMessage=`Screenshot timed out during ${stage}; target debugger cleanup may be pending`;}}
// A screenshot must hide the bridge's own DOM overlay. Activity painting can
// fail on pages with restricted debugger worlds even when normal isolated
// scripting still works, so acknowledge hiding through a second channel.
function setScreenshotOverlayVisibility(expectedUrl,hidden){
 if(globalThis.top!==globalThis||location.href!==expectedUrl)return false;
 const nodes=[...document.querySelectorAll('[data-codex-bridge-ui]')];
 for(const node of nodes){
  if(hidden)node.style.setProperty('visibility','hidden','important');
  else node.style.removeProperty('visibility');
 }
 return !hidden||nodes.every(node=>getComputedStyle(node).visibility==='hidden');
}
async function screenshotOverlayFallback(t,hidden,run){
 const results=await chrome.scripting.executeScript({
  target:{tabId:t.tabId,documentIds:[t.identity.documentId]},
  world:'ISOLATED',
  func:setScreenshotOverlayVisibility,
  args:[t.url,hidden]
 });
 checkScreenshot(run);
 return results?.length===1&&results[0].frameId===0&&
  results[0].documentId===t.identity.documentId&&results[0].result===true;
}
async function attach(t,run){
  checkScreenshot(run);
  if(run){run.attachPending=true;run.debuggerMayBeAttached=attached.has(t.tabId);if(run.kind==='inventory')run.inventoryOwned=!attached.has(t.tabId);}
  try{
    if(attached.has(t.tabId)){
      if(!focusEmulated.has(t.tabId)){
        screenshotStage(run,'focus emulation');
        await chrome.debugger.sendCommand({tabId:t.tabId},'Emulation.setFocusEmulationEnabled',{enabled:true});
        checkScreenshot(run);focusEmulated.add(t.tabId);
      }
      checkScreenshot(run);return;
    }
    if(run){run.debuggerMayBeAttached=true;if(run.kind==='close')run.ownsAttachment=true;}
    screenshotStage(run,'debugger attachment');
    try{await chrome.debugger.attach({tabId:t.tabId},'1.3');}
    catch(error){if(run)run.debuggerMayBeAttached=false;throw error;}
    try{
      checkScreenshot(run);
      screenshotStage(run,'runtime initialization');
      await chrome.debugger.sendCommand({tabId:t.tabId},'Runtime.enable');checkScreenshot(run);
      // Keep the target page active for input/compositor work without changing
      // the browser's selected tab or focusing its window. Detach clears this.
      screenshotStage(run,'focus emulation');
      await chrome.debugger.sendCommand({tabId:t.tabId},'Emulation.setFocusEmulationEnabled',{enabled:true});checkScreenshot(run);
      focusEmulated.add(t.tabId);attached.add(t.tabId);
    }
    catch(error){
      if(!run?.cancelled){try{await chrome.debugger.detach({tabId:t.tabId});if(run?.kind==='close')run.debuggerMayBeAttached=false;}catch{}focusEmulated.delete(t.tabId);contexts.delete(t.tabId);}
      throw error;
    }
  }finally{
    if(run){run.attachPending=false;if(run.cancelled&&run.kind!=='close')void detachScreenshot(run);}
  }
}
async function evaluate(t,expression,run){
 const check=()=>{checkScreenshot(run);activity.check();};
 const step=async operation=>{check();const value=await operation();check();return value;};
 await step(()=>attach(t,run));await step(()=>activity.show(t,undefined,run));
 await step(()=>guard([...targets].find(([,x])=>x===t)?.[0],run));
 const tree=await step(()=>chrome.debugger.sendCommand({tabId:t.tabId},'Page.getFrameTree'));
 const context=[...(contexts.get(t.tabId)?.values()||[])].find(c=>c.auxData?.isDefault&&c.auxData?.frameId===tree.frameTree.frame.id);
 if(!context?.uniqueId)throw Error('No current main-document execution context; refresh targets');
 const r=await step(()=>chrome.debugger.sendCommand({tabId:t.tabId},'Runtime.evaluate',{uniqueContextId:context.uniqueId,expression:`(()=>{if(location.href!==${JSON.stringify(t.url)})throw Error('Target URL changed');return (${expression});})()`,awaitPromise:true,returnByValue:true,timeout:12000}));
 if(r.exceptionDetails)throw Error(r.exceptionDetails.exception?.description||'Page evaluation failed');return r.result.value;
}

function credentialRoute(url){
 try{return /(?:^|\/)(?:api[-_]?keys?|credentials?|secrets?|tokens?)(?:\/|$)/i.test(new URL(url).pathname);}catch{return false;}
}
function assertCredentialAction(name,args){
 const target=targets.get(args?.target_token);
 if(target&&credentialRoute(target.url)&&!['snapshot','navigate','release_tab','close_tab','private_export'].includes(name))
  throw Error('Credential page is restricted to navigation and a redacted snapshot.');
}
function pageSnapshot(expectedUrl,allowFrame=false){
  if(expectedUrl!==undefined&&((!allowFrame&&globalThis.top!==globalThis)||location.href!==expectedUrl))throw Error('Target document changed');
 if(/(?:^|\/)(?:api[-_]?keys?|credentials?|secrets?|tokens?)(?:\/|$)/i.test(location.pathname))
  return {title:'Credential page',text:'',controls:[],iframes:[],editable_trimmed_lengths:[],structural_only:true};
 const visible=e=>!e.closest('[data-codex-bridge-ui]')&&!!e.getClientRects().length&&!e.closest('[hidden],[inert]')&&getComputedStyle(e).visibility!=='hidden';
 // Walk lazily: a 400-control snapshot must not allocate arrays for the whole DOM.
 function* elements(root){
  const walkers=[document.createTreeWalker(root,NodeFilter.SHOW_ELEMENT)];
  while(walkers.length){const e=walkers[walkers.length-1].nextNode();if(!e){walkers.pop();continue;}yield e;if(e.shadowRoot)walkers.push(document.createTreeWalker(e.shadowRoot,NodeFilter.SHOW_ELEMENT));}
 }
 const controls=[];let controlsTruncated=false,visitedElements=0;
 for(const e of elements(document)){
  if(++visitedElements>100000){controlsTruncated=true;break;}
  if(e.matches('button,a,[role=button],[role=link],[role=checkbox],[role=tab],input,select,textarea,[contenteditable=true]')&&(visible(e)||e.matches('input[type=file]'))){if(controls.length===400){controlsTruncated=true;break;}controls.push(e);}
 }
 const key=Symbol.for('browser-mcp.controls');let registry=globalThis[key];
 if(!(registry instanceof Map)||!registry.codexWeakRefs){
  const previous=registry;
  registry=new class extends Map {
   constructor(){super();this.codexWeakRefs=true;}
   set(ref,element){return super.set(ref,new WeakRef(element));}
   get(ref){return super.get(ref)?.deref();}
  }();
  if(previous instanceof Map)for(const [ref,element] of previous){if(element?.isConnected)registry.set(ref,element);}
  globalThis[key]=registry;
 }
 let metadataBudget=20000;
 // Bounded DOM evidence, not a computed accessible-name implementation.
 const providerValues=new Set(['google','microsoft','github','apple','facebook','amazon','linkedin','twitter','x','okta','auth0','cognito']);
 const providerAttrs=['data-provider','data-provider-id','data-idp','data-social-provider'];
 let evidenceVisits=0;
 const evidenceText=value=>{
  if(typeof value!=='string')return '';
  const text=value.slice(0,512).replace(/[\u0000-\u001f\u007f-\u009f]/g,' ').trim().slice(0,180);
  if(!text||text.length>metadataBudget)return '';
  metadataBudget-=text.length;return text;
 };
 const evidenceVisible=n=>{
  const box=n.tagName?.toLowerCase()==='title'&&n.parentElement?.tagName.toLowerCase()==='svg'?n.parentElement:n;
  return visible(box)&&!n.isContentEditable&&!n.closest('script,style,noscript,template,input,textarea,[contenteditable]');
 };
 const boundedText=root=>{
  if(!evidenceVisible(root))return '';
  const walker=document.createTreeWalker(root,NodeFilter.SHOW_TEXT);let n,out='',count=0;
  while(count++<32&&evidenceVisits<4096&&(n=walker.nextNode())){
   evidenceVisits++;if(n.parentElement&&evidenceVisible(n.parentElement))out+=' '+String(n.nodeValue||'').slice(0,180);
   if(out.length>=180)break;
  }
  return evidenceText(out);
 };
 const domEvidence=e=>{
  if(!e.matches('button,a,[role=button],[role=link]')||metadataBudget<=0||evidenceVisits>=4096)return undefined;
  const evidence={};
  const rawIds=e.getAttribute('aria-labelledby')||'';
  const ids=rawIds.length<=2048?rawIds.trim().split(/\s+/).filter(Boolean).slice(0,8):[];
  const labelledby=[];const seen=new Set();
  const idRoot=e.getRootNode?.()||document;
  for(const id of ids){if(id.length>256||seen.has(id))continue;seen.add(id);const node=idRoot.getElementById?.(id);if(node){const text=boundedText(node);if(text)labelledby.push(text);}}
  if(labelledby.length)evidence.aria_labelledby_text=labelledby;
  const provider={};for(const attr of providerAttrs){const value=e.getAttribute(attr);if(providerValues.has(value)&&value.length<=metadataBudget){provider[attr]=value;metadataBudget-=value.length;}}
  if(Object.keys(provider).length)evidence.provider_attributes=provider;
  const images=[],titles=[];const walker=document.createTreeWalker(e,NodeFilter.SHOW_ELEMENT);let child,count=0;
  while(count++<64&&evidenceVisits<4096&&metadataBudget>0&&(child=walker.nextNode())){
   evidenceVisits++;if(!evidenceVisible(child))continue;
   if(child.tagName==='IMG'&&images.length<8){
    const item={},alt=evidenceText(child.getAttribute('alt'));if(alt)item.alt=alt;
    const raw=child.getAttribute('src');
    if(typeof raw==='string'&&raw.length<=4096)try{
     const u=new URL(raw,document.baseURI||location.href);
     if(['https:','http:'].includes(u.protocol)&&!u.username&&!u.password&&u.host.length<=255&&u.pathname.length<=1024&&u.host.length+u.pathname.length<=metadataBudget){item.src={host:u.host,path:u.pathname};metadataBudget-=u.host.length+u.pathname.length;}
    }catch{}
    if(Object.keys(item).length)images.push(item);
   }
   if(child.tagName.toLowerCase()==='title'&&child.parentElement?.tagName.toLowerCase()==='svg'&&titles.length<8){const text=boundedText(child);if(text)titles.push(text);}
  }
  if(images.length)evidence.images=images;if(titles.length)evidence.svg_titles=titles;
  return Object.keys(evidence).length?evidence:undefined;
 };
 const metadata=e=>{
  const extra={};
  const evidence=domEvidence(e);if(evidence)extra.dom_metadata=evidence;
  if(e.matches('input[type=file]'))Object.assign(extra,{upload:true,multiple:!!e.multiple,accept:e.accept||'',directory:!!e.webkitdirectory,visible:visible(e),selected_count:e.files?.length||0});
  if(e.matches('a[href]'))try{const u=new URL(e.getAttribute('href'),location.href);if(['http:','https:'].includes(u.protocol)&&!u.username&&!u.password&&u.href.length<=4096&&u.href.length<=metadataBudget){extra.href=u.href;metadataBudget-=u.href.length;}}catch{}
  if(e.tagName==='SELECT'){
   extra.options=[];
   for(let index=0;index<Math.min(e.options.length,100);index++){const option=e.options[index];
    const label=String(option.label||option.textContent||'').slice(0,180),value=String(option.value);
    if(value.length>10000||label.length+value.length>metadataBudget)break;
    metadataBudget-=label.length+value.length;extra.options.push({label,value,disabled:!!(option.disabled||option.parentElement?.disabled)});
   }
   extra.options_truncated=extra.options.length<e.options.length;
  }
  return extra;
 };
 const snapshot=crypto.randomUUID();const items=controls.map((e,i)=>{const ref=snapshot+':e'+i;registry.set(ref,e);return {ref,tag:e.tagName,role:e.getAttribute('role'),type:e.getAttribute('type'),disabled:!!e.disabled,sensitive:e.matches('input[type=password],input[autocomplete=one-time-code]'),label:(e.getAttribute('aria-label')||e.labels?.[0]?.innerText||e.getAttribute('placeholder')||(e.matches('input,textarea,[contenteditable=true]')?'':e.innerText)||e.getAttribute('title')||'').trim().slice(0,180),...metadata(e)};});
 while(registry.size>4000)registry.delete(registry.keys().next().value);
 const walker=document.createTreeWalker(document.body||document.documentElement,NodeFilter.SHOW_TEXT);const text=[];let n,size=0;
 while(size<20000&&(n=walker.nextNode())){const e=n.parentElement;if(!e||e.closest('script,style,noscript,textarea,[contenteditable=true]')||!visible(e))continue;const t=n.textContent.slice(0,20000-size).trim();if(t){text.push(t);size+=t.length;}}
 // Report only the main document's exposed active element, never an inferred
 // descendant inside a shadow root or iframe. Refs belong to this snapshot.
 const active=document.activeElement,activeIndex=controls.indexOf(active);
 const focusTags=new Set(['HTML','BODY','BUTTON','A','INPUT','SELECT','TEXTAREA','DIV','SPAN','IFRAME','SUMMARY']);
 const focusRoles=new Set(['button','link','checkbox','radio','tab','textbox','combobox','listbox','option','menu','menuitem','switch','slider','spinbutton','tree','treeitem','grid','gridcell','dialog']);
 const activeRole=active?.getAttribute('role'),activeTag=active?.tagName,documentHasFocus=document.hasFocus();
 if(typeof documentHasFocus!=='boolean')throw Error('Document focus metadata unavailable');
 const focus={scope:allowFrame?'frame_active_element':'main_document_active_element',document_has_focus:documentHasFocus,ref:activeIndex<0?null:items[activeIndex].ref,tag:active?(focusTags.has(activeTag)?activeTag:'OTHER'):null,role:focusRoles.has(activeRole)?activeRole:null};
 globalThis[Symbol.for('browser-mcp.latest-normal-snapshot')]=snapshot;
 return {title:document.title,snapshot_id:snapshot,text:text.join(' ').slice(0,20000),controls:items,controls_truncated:controlsTruncated,visited_elements:visitedElements,focus,iframes:[...document.querySelectorAll('iframe')].filter(visible).map(e=>({title:e.title,...(()=>{try{return {origin:new URL(e.src,location.href).origin};}catch{return {};}})()})),editable_trimmed_lengths:controls.filter(e=>e.matches('textarea,[contenteditable=true]')).map(e=>(e.value??e.innerText??'').trim().length)};
}
function snapshotExpression(expectedUrl){return `(${pageSnapshot.toString()})(${JSON.stringify(expectedUrl)})`;}
async function openScriptManager() {
  const manager=chrome.runtime.getURL('manager.html?view=scripts');
  const existing=(await chrome.tabs.query({})).find(t=>t.url===manager||t.pendingUrl===manager);
  activity.check();const tab=existing||await chrome.tabs.create({url:manager,active:false});
  return {opened:true,reused:!!existing,tab_id:tab.id,refreshInventoryRequired:true};
}

function controlExpression(ref,body){
 if(typeof ref!=='string'||!ref.match(/^[a-f0-9-]+:e\d+$/))throw Error('Use an exact ref from snapshot');
 return `(()=>{const e=globalThis[Symbol.for('browser-mcp.controls')]?.get(${JSON.stringify(ref)});if(!e||!e.isConnected||!e.getClientRects().length||e.disabled)throw Error('Stale/disabled control; snapshot again');${body}})()`;
}
async function focusTab(t){activity.check();const tab=await chrome.tabs.update(t.tabId,{active:true});activity.check();await chrome.windows.update(tab.windowId,{focused:true});return {focused:true};}
function rememberPointer(t,point){
 pointerPositions.set(t.tabId,{identity:t.identity,point:{x:point.x,y:point.y}});
 while(pointerPositions.size>4096)pointerPositions.delete(pointerPositions.keys().next().value);
}
function pointerPosition(t){const saved=pointerPositions.get(t.tabId);return sameBridgeDocument(saved?.identity,t.identity)?saved.point:null;}
function pointerTimeout(p,attempt){
 attempt.cancelled=true;
 const now=performance.now(),elapsed=start=>Math.max(0,Math.round(now-start));
 const movement=attempt.movement?` at movement ${attempt.movement.index}/${attempt.movement.total}; motion elapsed ${elapsed(attempt.movement.startedAt)} ms, pending ${attempt.dispatched?'acknowledgement':'preparation'} ${elapsed(attempt.dispatchedAt??attempt.startedAt)} ms`:'';
 return Error(`Pointer ${p.type} ${attempt.dispatched?'acknowledgement':'preparation'} timed out${movement}; reconcile before retrying`);
}
async function mouse(t,p,attempt){
 checkScreenshot(attempt?.run);
 if(p.type!=='mouseReleased')activity.check();await activity.show(t,p,attempt?.run);
 // A timed-out overlay must never resume input after the caller has cleaned up.
 if(attempt&&(attempt.cancelled||performance.now()>=attempt.expiresAt))throw pointerTimeout(p,attempt);
 checkScreenshot(attempt?.run);
 if(p.type!=='mouseReleased')activity.check();
 if(attempt){attempt.dispatched=true;attempt.dispatchedAt=performance.now();}
 await chrome.debugger.sendCommand({tabId:t.tabId},'Input.dispatchMouseEvent',p);
 if(attempt&&(attempt.cancelled||performance.now()>=attempt.expiresAt))throw pointerTimeout(p,attempt);
 checkScreenshot(attempt?.run);
 if(!attempt?.cancelled&&Number.isFinite(p.x)&&Number.isFinite(p.y))rememberPointer(t,p);
}
function motionPath(from,to,steps=POINTER_MOTION_STEPS,random=Math.random,bounds=null){
 const dx=to.x-from.x,dy=to.y-from.y,distance=Math.hypot(dx,dy),bend=(random()*2-1)*Math.min(6,distance*.025),duration=120+random()*120;
 // A verified viewport permits curves for horizontal/vertical moves too.
 const bounded=(value,a,b,size)=>Math.max(size?0:Math.min(a,b),Math.min(size?Math.max(0,size-.01):Math.max(a,b),value));
 return Array.from({length:steps},(_,i)=>{
  const progress=(i+1)/steps,eased=POINTER_EASING(progress),offset=Math.sin(Math.PI*progress)*bend;
  return {x:i===steps-1?to.x:bounded(from.x+dx*eased-(distance?dy/distance:0)*offset,from.x,to.x,bounds?.width),y:i===steps-1?to.y:bounded(from.y+dy*eased+(distance?dx/distance:0)*offset,from.y,to.y,bounds?.height),wait:duration/steps*(.85+random()*.3)};
 });
}
async function motionWait(ms){await new Promise(resolve=>setTimeout(resolve,ms));}
async function* pacedMotion(from,to,bounds){
 let due=performance.now();
 for(const point of motionPath(from,to,POINTER_MOTION_STEPS,Math.random,bounds)){
  // Browser acknowledgements consume the frame budget; do not add that time
  // again as a fixed delay on every frame when the shared browser is busy.
  due+=point.wait;activity.check();const remaining=due-performance.now();
  if(remaining>0)await motionWait(remaining);
  activity.check();yield point;
 }
}
async function movePointer(t,to,deadline,run,acknowledgementCap=2000,direct=false){
 const startedAt=performance.now(),from=direct?to:pointerPosition(t)||to;
 const bounds=await evaluate(t,'({width:innerWidth,height:innerHeight})',run);
 if(!(bounds.width>0&&bounds.height>0)||to.x<0||to.y<0||to.x>=bounds.width||to.y>=bounds.height)throw Error('Coordinates outside viewport before pointer motion');
 if(from.x===to.x&&from.y===to.y){
  await guard([...targets].find(([,x])=>x===t)?.[0],run);
  await dragMouse(t,{type:'mouseMoved',...to,buttons:0},deadline,run,acknowledgementCap,{index:1,total:1,startedAt});return;
 }
 let movementIndex=0;
 for await(const point of pacedMotion(from,to,bounds)){
  await guard([...targets].find(([,x])=>x===t)?.[0],run);
  await dragMouse(t,{type:'mouseMoved',x:point.x,y:point.y,buttons:0},deadline,run,acknowledgementCap,{index:++movementIndex,total:POINTER_MOTION_STEPS,startedAt});
 }
}
async function clickPoint(t,point,revalidate,run){
 const deadline=Math.min(performance.now()+12000,run?.expiresAt??Infinity);let pressed=false;
 // A click needs one acknowledged placement, not an artificial twelve-event path.
 await movePoint(t,point,revalidate,run,deadline,true);
 checkScreenshot(run);
 try{pressed=true;await dragMouse(t,{type:'mousePressed',...point,button:'left',clickCount:1},deadline,run);}
 finally{if(pressed)await dragMouse(t,{type:'mouseReleased',...point,button:'left',buttons:0,clickCount:1},performance.now()+2000);}
 return {dispatched:true};
}
async function movePoint(t,point,revalidate,run,deadline=Math.min(performance.now()+12000,run?.expiresAt??Infinity),direct=false){
 // Ordinary unpressed motion uses the remaining gesture budget. A short drag
 // acknowledgement cap must not abort a click before that budget is spent.
 checkScreenshot(run);
 await movePointer(t,point,deadline,run,Infinity,direct);
 checkScreenshot(run);
 await guard([...targets].find(([,x])=>x===t)?.[0],run);
 if(revalidate)await revalidate();
 checkScreenshot(run);
 return {moved:true,dispatched:true};
}
async function dragMouse(t,p,deadline,run,acknowledgementCap=2000,movement){
 let timer;
 const now=performance.now(),remaining=deadline-now;
 if(remaining<=0)throw Error('Pointer input deadline expired; reconcile before retrying');
 const wait=Math.min(acknowledgementCap,remaining),attempt={cancelled:false,dispatched:false,startedAt:now,expiresAt:Math.min(deadline,now+wait),run,movement};
 try{
  await Promise.race([
   mouse(t,p,attempt),
   new Promise((_,reject)=>{timer=setTimeout(()=>reject(pointerTimeout(p,attempt)),wait);})
  ]);
 }finally{clearTimeout(timer);}
}
async function clickRef(t,ref,moveOnly=false,run){
 const point=await evaluate(t,controlExpression(ref,`e.scrollIntoView({block:'center',inline:'center'});const r=e.getBoundingClientRect(),x=r.x+r.width/2,y=r.y+r.height/2;const hit=e.getRootNode().elementFromPoint(x,y);if(hit!==e&&!e.contains(hit))throw Error('Control is obscured');return {x,y};`));
 await guard([...targets].find(([,x])=>x===t)?.[0],run);
 return (moveOnly?movePoint:clickPoint)(t,point,()=>evaluate(t,controlExpression(ref,`const r=e.getBoundingClientRect(),x=r.x+r.width/2,y=r.y+r.height/2;if(x!==${JSON.stringify(point.x)}||y!==${JSON.stringify(point.y)})throw Error('Control moved during pointer motion; snapshot again');if(x<0||y<0||x>=innerWidth||y>=innerHeight)throw Error('Control outside viewport');const hit=e.getRootNode().elementFromPoint(x,y);if(hit!==e&&!e.contains(hit))throw Error('Control is obscured');return true;`)),run);
}
// Fixed main-document operation: no caller expression or selector is accepted.
function refKeyControl(ref,key,expectedUrl,nonce,focus){
 const fail=message=>{throw Error(message);};
 if(globalThis.top!==globalThis||location.href!==expectedUrl)fail('Target main document changed');
 const match=typeof ref==='string'&&ref.match(/^([a-f0-9-]+):e\d+$/);
 if(!match||globalThis[Symbol.for('browser-mcp.latest-normal-snapshot')]!==match[1])fail('Use an exact ref from the latest normal snapshot');
 const registry=globalThis[Symbol.for('browser-mcp.controls')],e=registry?.get(ref);
 const ticketKey=Symbol.for('browser-mcp.ref-key-focus');
 const check=()=>{
  if(location.href!==expectedUrl||globalThis[Symbol.for('browser-mcp.latest-normal-snapshot')]!==match[1]||registry!==globalThis[Symbol.for('browser-mcp.controls')]||registry.get(ref)!==e)fail('Snapshot or document changed during focus');
  if(!e?.isConnected||e.ownerDocument!==document||e.getRootNode()!==document||e.namespaceURI!=='http://www.w3.org/1999/xhtml'||!['BUTTON','A'].includes(e.tagName))fail('Ref key requires a native main-document button or link');
  if(!['Enter','Space'].includes(key)||(e.tagName==='A'&&key!=='Enter'))fail('Unsupported key for ref control');
  if(e.disabled||e.matches(':disabled')||e.getAttribute('aria-disabled')==='true'||!e.getClientRects().length)fail('Control is unavailable');
  let depth=0;
  for(let n=e;n;n=n.parentElement){const s=getComputedStyle(n);if(++depth>64||n.hidden||n.inert||n.getAttribute('aria-hidden')==='true'||n.hasAttribute('data-codex-bridge-ui')||s.display==='none'||s.visibility==='hidden'||s.visibility==='collapse'||Number(s.opacity)===0)fail('Control is unavailable');}
  if(e.tagName==='A'){
   let u;try{u=new URL(e.getAttribute('href'),location.href);}catch{fail('Link requires a permitted HTTP(S) href');}
   if(!e.hasAttribute('href')||!['http:','https:'].includes(u.protocol)||u.username||u.password||u.href.length>4096)fail('Link requires a permitted HTTP(S) href');
  }
  const r=e.getBoundingClientRect(),x=r.x+r.width/2,y=r.y+r.height/2;
  if(!Number.isFinite(x)||!Number.isFinite(y)||r.width<=0||r.height<=0||x<0||y<0||x>=innerWidth||y>=innerHeight)fail('Control is outside viewport');
  const hit=document.elementFromPoint(x,y);if(hit!==e&&!e.contains(hit))fail('Control is obscured');
 };
 check();
 if(focus){globalThis[ticketKey]={nonce,ref,element:e};e.focus({preventScroll:true});check();}
 const ticket=globalThis[ticketKey];
 if(ticket?.nonce!==nonce||ticket.ref!==ref||ticket.element!==e||document.activeElement!==e)fail('Exact ref control is not focused');
 return {focused_ref:ref,tag:e.tagName,scope:'main_document_active_element'};
}
async function refKeyAck(t,params,wait,pending){
 if(!(wait>0))throw Error('Ref key deadline expired; reconcile before retrying');
 let timer;
 const expiresAt=performance.now()+wait;let acknowledgement;
 try{acknowledgement=Promise.resolve(chrome.debugger.sendCommand({tabId:t.tabId},'Input.dispatchKeyEvent',params));}catch(error){acknowledgement=Promise.reject(error);}
 pending.push(acknowledgement);
 try{const value=await Promise.race([
  acknowledgement,
  new Promise((_,reject)=>{timer=setTimeout(()=>reject(Error(`Key ${params.type} acknowledgement timed out; reconcile before retrying`)),wait);})
 ]);if(performance.now()>=expiresAt)throw Error(`Key ${params.type} acknowledgement timed out; reconcile before retrying`);return value;}finally{clearTimeout(timer);}
}
async function releaseRefKeyAttachment(t,binding){
 if(binding.releasePromise)return binding.releasePromise;
 if(!binding.owned)return;
 binding.releasePromise=(async()=>{
 try{await chrome.debugger.detach({tabId:t.tabId});}
 catch(error){quarantinedTabs.set(t.tabId,binding);throw Error('Ref key debugger cleanup unknown; reconcile before retrying');}
 binding.owned=false;attached.delete(t.tabId);focusEmulated.delete(t.tabId);contexts.delete(t.tabId);pointerPositions.delete(t.tabId);activity.forget(t.tabId);
 if(quarantinedTabs.get(t.tabId)===binding)quarantinedTabs.delete(t.tabId);
 })();return binding.releasePromise;
}
async function attachRefKey(t,binding,check){
 check();
 if(attached.has(t.tabId)){
  if(!focusEmulated.has(t.tabId)){await chrome.debugger.sendCommand({tabId:t.tabId},'Emulation.setFocusEmulationEnabled',{enabled:true});check();focusEmulated.add(t.tabId);}
  check();return;
 }
 await chrome.debugger.attach({tabId:t.tabId},'1.3');binding.owned=true;
 try{
  check();await chrome.debugger.sendCommand({tabId:t.tabId},'Runtime.enable');check();
  await chrome.debugger.sendCommand({tabId:t.tabId},'Emulation.setFocusEmulationEnabled',{enabled:true});check();
  attached.add(t.tabId);focusEmulated.add(t.tabId);
 }catch(error){await releaseRefKeyAttachment(t,binding);throw error;}
}
async function pressRefKey(t,args,run){
 const binding={owned:false};
 try{return await performRefKey(t,args,run,binding);}
 finally{if(run?.cancelled)await releaseRefKeyAttachment(t,binding);}
}
async function performRefKey(t,args,run,binding){
 if(typeof args.ref!=='string'||!/^([a-f0-9-]+):e\d+$/.test(args.ref)||!['Enter','Space'].includes(args.key))throw Error('Ref mode requires an exact snapshot ref and Enter or Space without modifiers');
 const epoch=activity.epoch,nonce=crypto.randomUUID();
 const check=()=>{checkScreenshot(run);activity.assertEpoch(epoch);activity.check();};
 const step=async fn=>{check();const value=await fn();check();return value;};
 const before=activeSelection(await step(()=>chrome.tabs.query({active:true})));
 await step(()=>attachRefKey(t,binding,check));await step(()=>activity.show(t,undefined,run));
 const tree=await step(()=>chrome.debugger.sendCommand({tabId:t.tabId},'Page.getFrameTree'));
 const context=[...(contexts.get(t.tabId)?.values()||[])].find(c=>c.auxData?.isDefault&&c.auxData?.frameId===tree.frameTree.frame.id);
 if(!context?.uniqueId)throw Error('No current main-document execution context; refresh targets');
 const uniqueContextId=context.uniqueId;
 const checkContext=()=>{if(![...(contexts.get(t.tabId)?.values()||[])].some(c=>c.uniqueId===uniqueContextId&&c.auxData?.isDefault&&c.auxData?.frameId===tree.frameTree.frame.id))throw Error('Ref key execution context changed');};
 const fixed=async focus=>{
  await step(()=>guard(args.target_token,run));checkContext();
  const expression=`(${refKeyControl.toString()})(${JSON.stringify(args.ref)},${JSON.stringify(args.key)},${JSON.stringify(t.url)},${JSON.stringify(nonce)},${focus})`;
  const result=await step(()=>chrome.debugger.sendCommand({tabId:t.tabId},'Runtime.evaluate',{uniqueContextId,expression,awaitPromise:false,returnByValue:true,timeout:12000}));
  await step(()=>guard(args.target_token,run));checkContext();
  if(result.exceptionDetails)throw Error(result.exceptionDetails.exception?.description||'Ref focus verification failed');
  return result.result.value;
 };
 await fixed(true);
 const focused=await fixed(false);
 await step(()=>guard(args.target_token,run));checkContext();
 const after=activeSelection(await step(()=>chrome.tabs.query({active:true})));
 if(JSON.stringify(before)!==JSON.stringify(after))throw Error('Selected tab changed before ref key dispatch');
 await step(()=>guard(args.target_token,run));checkContext();
 if(focused?.focused_ref!==args.ref||!['BUTTON','A'].includes(focused.tag)||focused.scope!=='main_document_active_element')throw Error('Exact ref focus verification failed');
 check();
 const params={key:args.key==='Space'?' ':args.key,windowsVirtualKeyCode:args.key==='Space'?32:13,modifiers:0};
 const remaining=Math.min(12000,(run?.expiresAt??(performance.now()+12000))-performance.now());
 if(!(remaining>0))throw Error('Ref key deadline expired before dispatch');
 let failure;const pending=[];
 try{
  // Mark dispatch before invoking CDP. Even rejection or a late acknowledgement
  // needs one bounded release; the timeout must never resend keyDown.
  await refKeyAck(t,{type:'keyDown',...params,text:args.key==='Space'?' ':'\r'},remaining,pending);
  check();
 }catch(error){failure=error;}
 finally{
  try{await refKeyAck(t,{type:'keyUp',...params},2000,pending);}
  catch{failure=Error((failure?failure.message+'; ':'')+'Key release acknowledgement unknown; reconcile before retrying');}
 }
 // Keep unacknowledged delivery in the existing legacy underlying chain. Its
 // outer deadline blocks later actions until every dispatched event settles.
 await Promise.allSettled(pending);
 if(failure)throw failure;
 check();return {dispatched:true,focused_ref:args.ref,focus_scope:'main_document_active_element'};
}

async function pressKey(t,key){
 activity.check();
 if(typeof key!=='string')throw Error('key required');let name=key,modifiers=0;
 while(name.length>1&&name.includes('+')){
  const at=name.indexOf('+'),part=name.slice(0,at),bit={Alt:1,Control:2,Ctrl:2,Meta:4,Shift:8}[part];
  if(typeof bit!=='number')throw Error('Unsupported modifier');modifiers|=bit;name=name.slice(at+1);
 }
 const codes={Enter:13,Tab:9,Escape:27,Backspace:8,Delete:46,ArrowLeft:37,ArrowUp:38,ArrowRight:39,ArrowDown:40,Home:36,End:35,PageUp:33,PageDown:34,Space:32};
 const printable=/^[^\p{C}\p{Zl}\p{Zp}]$/u.test(name);
 let code=Object.hasOwn(codes,name)?codes[name]:0;
 if(printable){
  // Windows virtual keys identify keyboard keys, not Unicode code points.
  // In particular, '.' is VK_OEM_PERIOD (190), never VK_DELETE (46).
  const plain="`1234567890-=[]\\;',./",shifted='~!@#$%^&*()_+{}|:"<>?';
  const shiftedAt=shifted.indexOf(name),base=shiftedAt<0?name:plain[shiftedAt];
  const punctuation={' ':32,';':186,'=':187,',':188,'-':189,'.':190,'/':191,'`':192,'[':219,'\\':220,']':221,"'":222};
  code=/^[a-z0-9]$/i.test(base)?base.toUpperCase().charCodeAt(0):(punctuation[base]||0);
  if(shiftedAt>=0||(/^[A-Z]$/.test(name)&&!(modifiers&7)))modifiers|=8;
  if(modifiers&8){const at=plain.indexOf(name);if(at>=0)name=shifted[at];else if(/^[a-z]$/.test(name))name=name.toUpperCase();}
 }else if(!code)throw Error('Unsupported key');
 const params={key:name==='Space'?' ':name,windowsVirtualKeyCode:code,modifiers};
 await chrome.debugger.sendCommand({tabId:t.tabId},'Input.dispatchKeyEvent',{type:'keyDown',...params,...(!(modifiers&7)&&(printable||name==='Space'||name==='Enter')?{text:name==='Enter'?'\r':name==='Space'?' ':name}:{})});
 await chrome.debugger.sendCommand({tabId:t.tabId},'Input.dispatchKeyEvent',{type:'keyUp',...params});return {dispatched:true};
}
async function uploadFiles(t,args){
 const files=args.native_files;
 if(!Array.isArray(files)||files.length<1||files.length>16||files.some(p=>typeof p!=='string'||!p.startsWith('/')))throw Error('Use the updated native upload_files action with local paths');
 if(typeof args.ref!=='string'||!args.ref.match(/^[a-f0-9-]+:e\d+$/))throw Error('Use a file-input ref from snapshot, including hidden inputs');
 await attach(t);await activity.show(t);await guard(args.target_token);
 const tree=await chrome.debugger.sendCommand({tabId:t.tabId},'Page.getFrameTree');
 const context=[...(contexts.get(t.tabId)?.values()||[])].find(c=>c.auxData?.isDefault&&c.auxData?.frameId===tree.frameTree.frame.id);
 if(!context?.uniqueId)throw Error('Refresh the target and snapshot');
 const expression=`(()=>{if(location.href!==${JSON.stringify(t.url)})throw Error('Navigation');const e=globalThis[Symbol.for('browser-mcp.controls')]?.get(${JSON.stringify(args.ref)});if(!e?.isConnected||!e.matches('input[type=file]')||e.disabled||e.webkitdirectory||(!e.multiple&&${files.length}>1))throw Error('File input is stale, disabled, directory-only or single-file');return e;})()`;
 const remote=await chrome.debugger.sendCommand({tabId:t.tabId},'Runtime.evaluate',{uniqueContextId:context.uniqueId,expression,returnByValue:false});
 if(remote.exceptionDetails||!remote.result?.objectId)throw Error('File input unavailable; refresh snapshot');
 try{await guard(args.target_token);activity.check();await chrome.debugger.sendCommand({tabId:t.tabId},'DOM.setFileInputFiles',{objectId:remote.result.objectId,files});return {attached:true,file_count:files.length,submission_confirmed:false};}
 finally{try{await chrome.debugger.sendCommand({tabId:t.tabId},'Runtime.releaseObject',{objectId:remote.result.objectId});}catch{}}
}
async function privateField(t,name,args,authorized,run){
  if(!authorized)throw Error('Private field action requires the updated native host');
 const origin=new URL(t.url).origin;
 if(!origin.startsWith('https://')||origin!==args.expected_origin)throw Error('Private origin mismatch');
 if(name==='private_import'||name==='private_export')return {ready:true};
 const check=`if(location.origin!==${JSON.stringify(origin)}||!e.matches('input,textarea')||e.type==='file'||e.type==='hidden'||e.type==='checkbox'||e.type==='radio')throw Error('Private field unavailable');`;
 if(name==='private_capture')return evaluate(t,controlExpression(args.ref,check+`const value=String(e.value);if(!value||value.length>65536)throw Error('Private field empty or too large');return {origin:location.origin,private_value:value};`));
 if(typeof args.private_value!=='string'||!args.private_value||args.private_value.length>65536)throw Error('Private value unavailable');
 // Use the exact element and native setter in one document-bound evaluation.
 // The trusted site's input handlers receive the value; the agent never does.
 return evaluate(t,controlExpression(args.ref,check+`if(e.readOnly)throw Error('Readonly field');const setter=Object.getOwnPropertyDescriptor(e.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype,'value').set;setter.call(e,${JSON.stringify(args.private_value)});e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return {filled:true};`));
}
async function executeCommand(name,args,privateExport=false,run){
  if(name!=='bridge_status'){if(bridgeReloadPending)throw Error('Bridge reload accepted; reconnect before running another action.');recovery.admit(name,args);}
  assertCredentialAction(name,args);
 if(name==='list_tabs')return list();
 if(name==='bridge_status')return {browser_policy:managedPolicy.status(),recovery:recovery.state(),activity:activity.state(),action_lifecycle:actionLifecycleState(),build:BUILD,generation,extension_id:chrome.runtime.id,profile_id:profileId,transport:'extension-native-messaging',launches_browser:false,background_control:true,capabilities:['save_download','viewport','window_bounds','debugger_status','print_pdf','all_http_https_tabs','install_userscript','manage_userscript','userscript_catalog','userscript_catalog_text_files','manage_extensions','test_session','control_help','control_backup','control_reload','control_js','download_status','open_tab','navigate','snapshot','click','click_at','move','move_at','fill','select_option','drag','press_key','scroll','screenshot','evaluate_script','focus_tab','close_tab','reload','release_tab','upload_files','private_fill','private_capture','private_import','private_export','autofill']};
 if(name==='control_help'){
  return readControlAPI();
 }
 if(name==='control_backup'||name==='control_reload'){
  const epoch=activity.epoch;
  const check=()=>{checkScreenshot(run);recovery.admit(name,args);activity.assertEpoch(epoch);activity.check();};
  check();
  if(name==='control_backup'){
   const {op,expected_origin,backup}=args;
   if(!['export','import'].includes(op)||Object.keys(args).some(key=>!['op','expected_origin','backup'].includes(key))||((op==='import')!==(backup!==undefined)))throw Error('Choose one scoped backup operation.');
   if(op==='export')return {archive:ControlZip.toBase64(await ControlZip.encode(await managedUserScripts.scopedBackup(op,expected_origin,undefined,check)))};
   return managedUserScripts.scopedBackup(op,expected_origin,await ControlZip.decode(ControlZip.fromBase64(backup)),check);
  }
  if(Object.keys(args).length)throw Error('Reload takes no additional arguments.');
  await prepareControlReload(run?.requestId);
  try{check();}catch(error){await cancelControlReload();throw error;}
  // The receipt is emitted before the service worker exits.
  try{await retireReconnectForReload();}catch(error){await cancelReconnectReload();throw error;}
  setTimeout(()=>chrome.runtime.reload(),750);
  return {reloadAccepted:true};
 }
 if(name==='test_session'){
  if(Object.keys(args).some(k=>!['op','args','target_token'].includes(k)))throw Error('Unexpected test session arguments.');
  const epoch=activity.epoch;
  const check=()=>{checkScreenshot(run);recovery.admit(name,args);activity.assertEpoch(epoch);activity.check();};
  check();
  const target=args.target_token?await guard(args.target_token,run):undefined;
  return tabTests.dispatch(args.op,args.args??{},target,check);
 }
 if(name==='userscript_catalog'||name==='manage_extensions'){
  const epoch=activity.epoch;
  const check=()=>{checkScreenshot(run);recovery.admit(name,args);activity.assertEpoch(epoch);activity.check();};
  check();
  return name==='manage_extensions'?runExtensionAdmin(args,{check}):approvedUserscriptCatalog(args,check);
 }
 if(name==='open_script_manager')return openScriptManager();
 if(name==='open_tab'){if(args.active===true)throw Error('Tabs open in background; use explicit focus_tab to activate');const tab=await chrome.tabs.create({url:webURL(args.url),active:false});return {tab_id:tab.id,refreshInventoryRequired:true};}
 if(name==='save_download'){
  if(!privateExport)throw Error('Download save requires the updated native protocol');
  const epoch=activity.epoch;activity.assertEpoch(epoch);checkScreenshot(run);
  const source=await saveDownload(args,generation);
  activity.assertEpoch(epoch);checkScreenshot(run);return source;
 }
 const known=targets.get(args.target_token);
 if(known&&quarantinedTabs.has(known.tabId)){
  if(name==='release_tab')return {released:false,cleanup_pending:true};
  throw Error('Target debugger cleanup is pending; release the tab or close the exact owned tab through browser chrome');
 }
 const t=await guard(args.target_token,run);
 checkScreenshot(run);
 if(t.kind==='local-file'&&!['debugger_status','release_tab'].includes(name))throw Error('Local files support snapshot and page evaluation only');
 if(quarantinedTabs.has(t.tabId)&&name!=='release_tab')throw Error('Target debugger cleanup is pending; release the tab or close the exact owned tab through browser chrome');
 if(['viewport','window_bounds','debugger_status','print_pdf'].includes(name))return browserControl(name,t,args,run);
 if(name==='install_userscript')return installApprovedUserScript(args,t,run);
 if(name==='manage_userscript')return manageApprovedUserscript(args,t,run);
 if(name==='upload_files')return uploadFiles(t,args);
 if(['private_fill','private_capture','private_import','private_export'].includes(name))return privateField(t,name,args,privateExport,run);
 if(name==='autofill'){
  await evaluate(t,controlExpression(args.ref,`if(!e.matches('input')||!['password','text','email','tel'].includes(e.type)||e.readOnly)throw Error('Choose an editable login field');return true;`));
  await clickRef(t,args.ref,false,run);await guard(args.target_token,run);checkScreenshot(run);await pressKey(t,'ArrowDown');return {suggestions_requested:true,filled_verified:false};
 }
 if(name==='focus_tab')return focusTab(t);
 if(name==='release_tab'){
  const pending=quarantinedTabs.get(t.tabId);
  if(pending){void detachScreenshot(pending);return {released:false,cleanup_pending:true};}
  pointerPositions.delete(t.tabId);await activity.remove(t);if(attached.has(t.tabId))await chrome.debugger.detach({tabId:t.tabId});attached.delete(t.tabId);focusEmulated.delete(t.tabId);contexts.delete(t.tabId);return {released:true};
 }
 if((name==='click'||name==='fill')&&args.frame_document_id!==undefined&&args.frame_id===undefined)
  throw Error('Specify frame_id with frame_document_id from the same snapshot');
 if(name==='click'&&args.frame_id!==undefined)return frameAction(t,args,name,run);
 if(name==='click')return clickRef(t,args.ref,false,run);
 if(name==='move')return clickRef(t,args.ref,true,run);
 if(name==='click_at'||name==='move_at'){
  const {x,y}=args;if(!Number.isFinite(x)||!Number.isFinite(y))throw Error('Finite viewport coordinates required');
  const size=await evaluate(t,'({width:innerWidth,height:innerHeight})');if(x<0||y<0||x>=size.width||y>=size.height)throw Error('Coordinates outside viewport');
  await guard(args.target_token,run);return (name==='move_at'?movePoint:clickPoint)(t,{x,y},async()=>{const current=await evaluate(t,'({width:innerWidth,height:innerHeight})');if(x<0||y<0||x>=current.width||y>=current.height)throw Error('Coordinates outside viewport after pointer motion');},run);
 }
 if(name==='fill'){
  if(args.frame_id!==undefined)return frameAction(t,args,name,run);
  if(typeof args.value!=='string'||args.value.length>100000)throw Error('Bounded text required');
  const fieldPoint=await evaluate(t,controlExpression(args.ref,`if(!e.matches('input,textarea,[contenteditable=true]')||e.readOnly||(e.tagName==='INPUT'&&!['text','search','email','url','tel','password','number'].includes(e.type)))throw Error('Control is not editable text');e.focus();if(document.activeElement!==e&&e.getRootNode().activeElement!==e)throw Error('Focus failed');const r=e.getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2};`));
   await activity.show(t,fieldPoint);
   await guard(args.target_token);await evaluate(t,controlExpression(args.ref,`if(document.activeElement!==e&&e.getRootNode().activeElement!==e)throw Error('Focus changed; input cancelled');return true;`));await pressKey(t,'Control+a');await guard(args.target_token);activity.check();await chrome.debugger.sendCommand({tabId:t.tabId},'Input.insertText',{text:args.value});return {filled:true};
 }
 if(name==='select_option'){
  if(!Array.isArray(args.values)||!args.values.length||args.values.length>100||args.values.some(v=>typeof v!=='string'||v.length>10000))throw Error('One to 100 bounded option values required');
  return evaluate(t,controlExpression(args.ref,`if(e.tagName!=='SELECT')throw Error('Control is not a native select');const values=${JSON.stringify(args.values)};if(!e.multiple&&values.length!==1)throw Error('Single-select requires one value');const options=[...e.options];for(const value of values){if(!options.some(o=>o.value===value&&!o.disabled&&!o.parentElement?.disabled))throw Error('Option is missing or disabled');}for(const option of options)option.selected=values.includes(option.value);e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return {selected:true,count:values.length};`));
 }
 if(name==='drag'){
  const point=ref=>controlExpression(ref,`const r=e.getBoundingClientRect(),x=r.x+r.width/2,y=r.y+r.height/2;if(x<0||y<0||x>=innerWidth||y>=innerHeight)throw Error('Drag endpoints must be visible; scroll and snapshot first');const hit=e.getRootNode().elementFromPoint(x,y);if(hit!==e&&!e.contains(hit))throw Error('Drag endpoint is obscured');return {x,y};`);
  const from=await evaluate(t,point(args.from_ref)),to=await evaluate(t,point(args.to_ref));
  const deadline=performance.now()+12000;let pressed=false,last=from;
  await guard(args.target_token);await movePointer(t,from,deadline);
  const currentFrom=await evaluate(t,point(args.from_ref));
  if(currentFrom.x!==from.x||currentFrom.y!==from.y)throw Error('Drag source moved during pointer motion; snapshot again');
  const bounds=await evaluate(t,'({width:innerWidth,height:innerHeight})');
  try{
   // Mark before dispatch: a missing press acknowledgement does not prove that
   // the browser has not pressed the button. Cleanup must still release it.
   pressed=true;await dragMouse(t,{type:'mousePressed',...from,button:'left',buttons:1,clickCount:1},deadline);
   let movementIndex=0;const startedAt=performance.now();
   for await(const point of pacedMotion(from,to,bounds)){
    await guard(args.target_token);last={x:point.x,y:point.y};
    await dragMouse(t,{type:'mouseMoved',...last,button:'left',buttons:1},deadline,undefined,2000,{index:++movementIndex,total:POINTER_MOTION_STEPS,startedAt});
   }
  }finally{
   // Release follows the last dispatched event on the same debugger channel.
   // A timed-out movement never schedules the remaining path or a new drag.
   if(pressed)await dragMouse(t,{type:'mouseReleased',...last,button:'left',buttons:0,clickCount:1},performance.now()+2000);
  }
  return {dispatched:true};
 }
 if(name==='press_key'){if(args.ref!==undefined)return pressRefKey(t,args,run);await attach(t);await guard(args.target_token);return pressKey(t,args.key);}
 if(name==='scroll'){
  const x=args.x??0,y=args.y??600;if(!Number.isFinite(x)||!Number.isFinite(y)||Math.abs(x)>10000||Math.abs(y)>10000)throw Error('Scroll distance out of range');
  const point=await evaluate(t,args.ref?controlExpression(args.ref,`const r=e.getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2};`):'({x:innerWidth/2,y:innerHeight/2})');
  await mouse(t,{type:'mouseWheel',...point,deltaX:x,deltaY:y});return {dispatched:true};
 }
 if(name==='screenshot'){
  await attach(t,run);checkScreenshot(run);
  screenshotStage(run,'target validation');
  await guard(args.target_token,run);checkScreenshot(run);
  screenshotStage(run,'activity overlay setup');
  await activity.show(t,undefined,run);checkScreenshot(run);activity.check();
  let r,scriptHide=false;screenshotStage(run,'activity overlay hide');
  let hidden=await activity.hidden(t,true,run);checkScreenshot(run);
  if(hidden!==true){
   screenshotStage(run,'isolated overlay hide');
   hidden=await screenshotOverlayFallback(t,true,run);
   scriptHide=hidden;
  }
  if(hidden!==true)throw Error('Screenshot activity overlay hide was not acknowledged; capture was not dispatched');
  try{
    screenshotStage(run,'page capture');if(run)run.captureStartedAt=performance.now();
    try{r=await chrome.debugger.sendCommand({tabId:t.tabId},'Page.captureScreenshot',{format:'jpeg',quality:55,captureBeyondViewport:false});}
    finally{if(run)run.captureSettledAt=performance.now();}
    checkScreenshot(run);
  }
  finally{if(!run?.cancelled){screenshotStage(run,'activity overlay restore');if(scriptHide)await screenshotOverlayFallback(t,false,run);else await activity.hidden(t,false,run);}}
  checkScreenshot(run);
  // Capture can finish after navigation, including a reload at the same URL.
  screenshotStage(run,'captured document validation');await guard(args.target_token,run);checkScreenshot(run);
  if(r.data.length>850000)throw Error('Screenshot too large for native transport');return {mimeType:'image/jpeg',data:r.data};
 }
 if(name==='navigate'){activity.check();await chrome.tabs.update(t.tabId,{url:webURL(args.url)});return {dispatched:true,refreshInventoryRequired:true};}
 if(name==='reload'||name==='close_tab'){
  const empty=await evaluate(t,`[...document.querySelectorAll('[contenteditable=true],textarea,input:not([type=hidden]):not([type=checkbox]):not([type=radio])')].every(e=>!(e.value??e.innerText??'').trim())`,run);
  checkScreenshot(run);if(!empty)throw Error('Editable content exists; preserve it before reload/close');await guard(args.target_token,run);checkScreenshot(run);
  if(name==='close_tab'&&(await chrome.tabs.get(t.tabId)).active&&args.allow_active!==true)throw Error('Closing the active tab changes selection; explicit allow_active is required');
  if(name==='close_tab'){await guard(args.target_token,run);checkScreenshot(run);}
  checkScreenshot(run);activity.check();if(name==='reload')await chrome.tabs.reload(t.tabId);else {if(run)run.removalDispatched=true;await chrome.tabs.remove(t.tabId);}checkScreenshot(run);return {dispatched:true};
 }
 throw Error('Unknown tool');
}
function activeSelection(tabs){return tabs.filter(t=>t.active).map(t=>({window_id:t.windowId,tab_id:t.id})).sort((a,b)=>a.tab_id-b.tab_id);}
async function execute(name,args,privateExport=false,run){
 if(name==='bridge_status'||name==='list_tabs'||name==='control_help')return executeCommand(name,args,privateExport);
 const before=activeSelection(await chrome.tabs.query({active:true}));
 checkScreenshot(run);
 let result,error;
 const metadataOnly=name==='debugger_status'||name==='save_download'||(name==='window_bounds'&&args.action==='read');
 if(run&&metadataOnly)run.metadataOnly=true;
 const tracked=name!=='release_tab'&&!metadataOnly;
 try{
  await activity.ready;checkScreenshot(run);
  if(tracked){
   activity.check();
   const known=args.target_token?targets.get(args.target_token):null;
   if(run)run.tabId=known?.tabId??null;
   if(known&&quarantinedTabs.has(known.tabId))throw Error('Target debugger cleanup is pending; release the tab or close the exact owned tab through browser chrome');
   screenshotStage(run,'initial target validation');
   const target=args.target_token?await guard(args.target_token,run):null;
   if(run)run.tabId=target?.tabId??null;
   checkScreenshot(run);
   if(target&&quarantinedTabs.has(target.tabId))throw Error('Target debugger cleanup is pending; release the tab or close the exact owned tab through browser chrome');
   screenshotStage(run,'activity setup');await activity.begin(name,target,run);checkScreenshot(run);activity.check();
  }
  result=await executeCommand(name,args,privateExport,run);checkScreenshot(run);
 }catch(failure){error=failure;}
 finally{if(tracked){if(!error)screenshotStage(run,'activity cleanup');await activity.end(!!error,run);}}
 checkScreenshot(run);
 const after=activeSelection(await chrome.tabs.query({active:true}));
 checkScreenshot(run);
 const changed=JSON.stringify(before)!==JSON.stringify(after);
 if(error){if(changed)error.message+=' Active tab selection changed during the request (site or user activity); no focus restoration attempted.';throw error;}
 if(changed){if(!result||typeof result!=='object'||Array.isArray(result))result={value:result};result.active_selection_changed={before,after,expected:name==='focus_tab'||(name==='close_tab'&&args.allow_active===true),cause:'not_attributed',focus_restored:false};}
 return result;
}
const DIAGNOSTIC_PROTOCOL='request_phases_v1';
// Match browser_native.rs's existing single-frame budget. A catalog file can
// be bigger in storage; don't disconnect the host by sending it that frame.
const NATIVE_CATALOG_FRAME_BYTES=1_000_000;
const DIAGNOSTIC_PHASES=new Set(['received','queued','executing','checking_target','activity_setup','attaching_debugger','debugger_ready','page_dispatch','inventory_query','inventory_identity','open_selection_before','open_create_dispatched','open_create_acknowledged','open_selection_after','open_granted','activity_cleanup','response_ready']);
function requestDiagnostics(msg,originPort){
 const enabled=msg.diagnostic_protocol===DIAGNOSTIC_PROTOCOL&&typeof msg.diagnostic_token==='string'&&/^[a-f0-9]{32}$/.test(msg.diagnostic_token);
 const envelope=enabled?{request_id:msg.request_id,generation,diagnostic_token:msg.diagnostic_token}:null;
 const sent=new Set();
 return {envelope,phase(name){
  if(!enabled||!DIAGNOSTIC_PHASES.has(name)||sent.has(name))return;
  sent.add(name);
  try{originPort.postMessage({...envelope,diagnostic_phase:name});}catch{}
 }};
}
let portableSyncPending=null;
function portableSyncNative(command){
 if(!port||!profileId||portableSyncPending) return Promise.reject(Error('Centeral sync connection unavailable.'));
 const owner=port,id=crypto.randomUUID();
 const envelope={portable_sync_request:{id,generation,profile_id:profileId,command}};
 if(new TextEncoder().encode(JSON.stringify(envelope)).byteLength>1000000)return Promise.reject(Error('Portable metadata exceeds native frame limit.'));
 return new Promise((resolve,reject)=>{
  const timer=setTimeout(()=>{if(portableSyncPending?.id===id){portableSyncPending=null;reject(Error('Centeral sync outcome unknown.'));}},45000);
  portableSyncPending={id,owner,resolve,reject,timer};
  try{owner.postMessage(envelope);}
  catch{clearTimeout(timer);portableSyncPending=null;reject(Error('Centeral sync outcome unknown.'));}
 });
}
// A future one-shot alarm is already the retry owner across MV3 worker boots.
// Serialize alarm writes so an accepted reload cannot leave an older retry.
let reconnectAlarmTail=Promise.resolve(),reconnectReload=false,bootConnectPending=false,bootConnectUrgent=false;
function updateReconnectAlarm(work){
 const next=reconnectAlarmTail.then(work,work);
 reconnectAlarmTail=next.catch(()=>{});
 return next;
}
function scheduleReconnect(){return updateReconnectAlarm(()=>{
 if(!reconnectReload)return chrome.alarms.create('reconnect',{delayInMinutes:0.5});
}).catch(()=>{});}
function clearReconnectAlarm(){return updateReconnectAlarm(()=>chrome.alarms.clear('reconnect')).catch(()=>{});}
async function retireReconnectForReload(){
 reconnectReload=true;
 try{await updateReconnectAlarm(()=>chrome.alarms.clear('reconnect'));}
 catch{throw Error('Could not clear the reconnect schedule. Reload was not accepted.');}
}
async function cancelReconnectReload(){
 try{await cancelControlReload();}finally{reconnectReload=false;if(!port)void connect();}
}
async function connect(mode='explicit'){
 if(port||reconnectReload)return;
 if(connecting){if(mode!=='boot'&&bootConnectPending)bootConnectUrgent=true;return;}
 connecting=true;
 bootConnectPending=mode==='boot';bootConnectUrgent=false;
 try{
  // No connection (or profile allocation) is possible before pairing.
  // Missing/invalid pairing is a settled local state, not transport failure.
  const pairing=await readControlPairing();
  if(reconnectReload)return;
  if(mode==='boot'){
   const alarm=await chrome.alarms.get('reconnect').catch(()=>null);
   if(alarm?.scheduledTime>Date.now()&&!bootConnectUrgent)return;
  }
  bootConnectPending=false;
  if(reconnectReload)return;
  if(!profileId){const stored=await chrome.storage.local.get('profile_id');profileId=stored.profile_id||crypto.randomUUID();if(!stored.profile_id)await chrome.storage.local.set({profile_id:profileId});}
  if(reconnectReload)return;
  const originPort=await connectControl(pairing);
  if(reconnectReload){originPort.disconnect();return;}
  port=originPort;activity.connection(true);
  originPort.onMessage.addListener(msg=>{
   if(Object.hasOwn(msg,'portable_sync_reply')){
    const pending=portableSyncPending;
    if(pending?.owner===originPort&&pending.id===msg.portable_sync_reply){
     clearTimeout(pending.timer);portableSyncPending=null;
     if(Object.hasOwn(msg,'value'))pending.resolve(msg.value);else pending.reject(Error(msg.error==='Centeral sync helper unavailable'?msg.error:'Centeral sync unavailable.'));
    }
    return;
   }
   const diagnostics=requestDiagnostics(msg,originPort);
   diagnostics.phase('received');
   const respond=value=>{
    diagnostics.phase('response_ready');
    try{
     let packet={...value,...(diagnostics.envelope||{})};
     if((msg.name==='control_js'||msg.name==='userscript_catalog'&&['read_file','get'].includes(msg.arguments?.op))&&Object.hasOwn(value,'result')){
      const encoded=JSON.stringify(packet);
      if(encoded.length>NATIVE_CATALOG_FRAME_BYTES||new TextEncoder().encode(encoded).length>NATIVE_CATALOG_FRAME_BYTES)
       packet={request_id:msg.request_id,generation,...(diagnostics.envelope||{}),error:'Result exceeds the native messaging frame size.'};
     }
     originPort.postMessage(packet);
    }catch{}
   };
   const privateExport=(msg.name==='save_download'&&msg.private_export_protocol==='download_save_v1')||(['private_fill','private_capture','private_import','private_export'].includes(msg.name)&&msg.private_export_protocol==='private_field_v1');
   const admissionEpoch=activity.epoch;
   const handle=()=>{
    diagnostics.phase('executing');
    if(msg.name==='print_pdf'&&msg.pdf_stream_protocol==='pdf_chunks_v1'&&diagnostics.envelope)pdfSinks.set(msg.request_id,chunk=>originPort.postMessage({...diagnostics.envelope,pdf_chunk:chunk}));
    return executeQueuedRequest(msg,privateExport,admissionEpoch,name=>diagnostics.phase(name)).then(value=>respond({request_id:msg.request_id,result:value,generation}),error=>respond({request_id:msg.request_id,error:actionErrorValue(msg.name,error),generation})).finally(()=>pdfSinks.delete(msg.request_id));
   };
   if(msg.name==='bridge_status'||msg.name==='list_tabs'||msg.name==='download_status'){void handle();}
   else{diagnostics.phase('queued');actionQueue=actionQueue.then(handle,handle);}
  });
  originPort.onDisconnect.addListener(()=>{
   if(portableSyncPending?.owner===originPort){
    const pending=portableSyncPending;portableSyncPending=null;clearTimeout(pending.timer);
    pending.reject(Error('Centeral sync outcome unknown.'));
   }
   if(port===originPort){port=null;activity.connection(false);void scheduleReconnect();}
  });
  originPort.postMessage({hello:true,build:BUILD,generation,extension_id:chrome.runtime.id,profile_id:profileId,diagnostic_protocol:DIAGNOSTIC_PROTOCOL});
  // Keep an existing scheduled retry throughout the handshake. Once hello
  // succeeds, retire it before any later disconnect can install its successor.
  void clearReconnectAlarm();
 }catch(error){
  if(error instanceof ControlPairingUnavailable){
   // The existing explicit pairing save reloads this worker. Do not wake
   // every 30 seconds to rediscover the same absent local prerequisite.
   await clearReconnectAlarm();
  }else void scheduleReconnect();
 }finally{connecting=false;bootConnectPending=false;bootConnectUrgent=false;}
}
chrome.debugger.onEvent.addListener((source,method,p)=>{activity.event(source,method,p);if(method==='Runtime.executionContextCreated'){let m=contexts.get(source.tabId);if(!m)contexts.set(source.tabId,m=new Map());if(m.size<32)m.set(p.context.id,p.context);}else if(method==='Runtime.executionContextsCleared')contexts.delete(source.tabId);else if(method==='Runtime.executionContextDestroyed')contexts.get(source.tabId)?.delete(p.executionContextId);});
chrome.debugger.onDetach.addListener(source=>{pointerPositions.delete(source.tabId);activity.forget(source.tabId);attached.delete(source.tabId);focusEmulated.delete(source.tabId);contexts.delete(source.tabId);});
chrome.tabs.onRemoved.addListener(tabId=>{const close=closeRuns.get(tabId);if(close){close.tabRemoved=true;void cleanupClose(close);}evaluationQuarantines.delete(tabId);quarantinedTabs.delete(tabId);pointerPositions.delete(tabId);activity.forget(tabId);});
chrome.webNavigation.onCommitted.addListener(details=>{if(details.frameId===0){pointerPositions.delete(details.tabId);activity.forget(details.tabId);}});
chrome.alarms.onAlarm.addListener(a=>{if(a.name==='reconnect'&&!port)connect('due');});
chrome.runtime.onStartup.addListener(()=>{if(!port)connect();});
chrome.action.onClicked.addListener(()=>{if(!port)connect();});
importScripts('script-sync.js','centeral-script-sync.js','platform-storage.js','platform-controls.js','platform-start.js');
connect('boot');
