'use strict';
// Frame controls bind to the browser's exact documentId, not a URL or index.
// Chrome's host permission grants the extension access to cross-origin HTTPS
// frames without giving the parent page access to their DOM.
async function availableFrame(t,args,run){
 if(!Number.isInteger(args.frame_id)||args.frame_id<1||
    typeof args.frame_document_id!=='string'||!args.frame_document_id)
  throw Error('Use frame_id and frame_document_id from the current main snapshot');
 await guard(args.target_token,run);
 const frames=await chrome.webNavigation.getAllFrames({tabId:t.tabId});
 checkScreenshot(run);
 const f=frames?.find(item=>item.frameId===args.frame_id&&item.documentId===args.frame_document_id);
 if(!f)throw Error('Iframe changed; refresh the main snapshot');
 if(scope(f.url)!=='web'||credentialRoute(f.url))
  throw Error('This iframe is not available for browser control');
 const url=new URL(f.url);
 if(!await chrome.permissions.contains({origins:[url.protocol+'//'+url.hostname+'/*']}))
  throw Error('Iframe host permission is not granted');
 checkScreenshot(run);
 await guard(args.target_token,run);
 return f;
}
async function listAccessibleFrames(t,run){
 const frames=await chrome.webNavigation.getAllFrames({tabId:t.tabId}).catch(()=>null);
 checkScreenshot(run);
 await guard([...targets].find(([,v])=>v===t)?.[0],run);
 if(!frames)return [];
 const rows=await Promise.all((frames||[]).filter(f=>Number.isInteger(f.frameId)&&f.frameId>0)
  .slice(0,32).map(async f=>{
   const allowed=scope(f.url)==='web'&&!credentialRoute(f.url);
   let permitted=false;
   if(allowed){
    const url=new URL(f.url);
    permitted=await chrome.permissions.contains({origins:[url.protocol+'//'+url.hostname+'/*']}).catch(()=>false);
   }
   return {
    frame_id:f.frameId,
    frame_document_id:f.documentId||null,
    parent_frame_id:f.parentFrameId,
    ...summary(f.url),
    available:allowed&&permitted&&typeof f.documentId==='string'
   };
  }));
 checkScreenshot(run);
 await guard([...targets].find(([,v])=>v===t)?.[0],run);
 return rows;
}
async function frameSnapshot(t,args,run){
 const f=await availableFrame(t,args,run);
 const result=await chrome.scripting.executeScript({
  target:{tabId:t.tabId,documentIds:[f.documentId]},world:'MAIN',
  injectImmediately:true,func:pageSnapshot,args:[f.url,true]
 });
 checkScreenshot(run);
 if(result?.length!==1||result[0].frameId!==f.frameId||
    result[0].documentId!==f.documentId)
  throw Error('Iframe identity changed; refresh snapshot');
 await availableFrame(t,args,run);
 const data=result[0].result;
 if(!data||typeof data!=='object'||Array.isArray(data))
  throw Error('Invalid iframe snapshot');
 return {...data,frame_id:f.frameId,frame_document_id:f.documentId,
  frame_origin:new URL(f.url).origin,input_source:'frame_dom_exact_document'};
}
function frameControlAction(expectedUrl,ref,action,value){
 if(location.href!==expectedUrl||globalThis.top===globalThis)
  return {rejected:'changed'};
 if(typeof ref!=='string'||!/^[-a-f0-9]+:e\d+$/.test(ref))
  return {rejected:'ref'};
 const e=globalThis[Symbol.for('browser-mcp.controls')]?.get(ref);
 if(!e?.isConnected||!e.getClientRects().length||e.disabled||e.readOnly)
  return {rejected:'unavailable'};
 e.scrollIntoView({block:'nearest',inline:'nearest'});
 const b=e.getBoundingClientRect();
 const x=b.x+b.width/2,y=b.y+b.height/2;
 let hit=document.elementFromPoint(x,y);
 // Follow only the visible hit through open shadow roots, not the target's
 // root directly: an overlay outside the root must still block the action.
 for(let depth=0;hit?.shadowRoot&&depth<32;depth++){
  const next=hit.shadowRoot.elementFromPoint(x,y);
  if(!next||next===hit)break;
  hit=next;
 }
 let matchesHit=!!hit&&(hit===e||e.contains(hit));
 for(let n=hit,depth=0;!matchesHit&&n&&depth<64;n=n.assignedSlot||n.parentNode||n.host,depth++)matchesHit=n===e;
 if(!matchesHit)return {rejected:'obscured'};
 if(action==='click'){
  if(!e.matches('button,a,summary,label,input,[role=button],[role=checkbox],[role=link],[role=switch]'))
   return {rejected:'not-clickable'};
  e.click();return {dispatched:true,kind:'iframe_dom_click'};
 }
 if(action==='fill'){
  if(typeof value!=='string'||value.length>100000||
     !e.matches('input,textarea,[contenteditable=true]'))return {rejected:'not-editable'};
  if(e.matches('input')&&!['text','search','email','url','tel','password','number'].includes(e.type))
   return {rejected:'input-type'};
  e.focus();
  if(e.isContentEditable){
   e.textContent=value;
   e.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:value}));
  }else{
   const proto=e.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
   Object.getOwnPropertyDescriptor(proto,'value').set.call(e,value);
   e.dispatchEvent(new Event('input',{bubbles:true}));
   e.dispatchEvent(new Event('change',{bubbles:true}));
  }
  return {filled:true,kind:'iframe_dom_fill'};
 }
 return {rejected:'unsupported'};
}
const FRAME_REFUSALS=Object.freeze({
 changed:'Iframe document changed',
 ref:'Invalid iframe ref',
 unavailable:'Stale or unavailable iframe control',
 obscured:'Iframe control is obscured',
 'not-clickable':'Not a clickable iframe control',
 'not-editable':'Not an editable iframe control',
 'input-type':'Unsupported iframe input type',
 unsupported:'Unsupported iframe action'
});
function unknownFrameAction(){
 const error=Error('Iframe action outcome unknown; reconcile without replay.');
 error.frameActionUnknown=true;
 return error;
}
async function frameAction(t,args,name,run){
 if(!['click','fill'].includes(name))throw Error('Unsupported iframe action');
 if(name==='fill'&&(typeof args.value!=='string'||args.value.length>100000))
  throw Error('Bounded input required');
 const f=await availableFrame(t,args,run);
 let data;
 try{
  const result=await chrome.scripting.executeScript({
   target:{tabId:t.tabId,documentIds:[f.documentId]},world:'MAIN',
   injectImmediately:true,func:frameControlAction,
   args:[f.url,args.ref,name,name==='fill'?args.value:null]
  });
  checkScreenshot(run);
  if(result?.length!==1||result[0].frameId!==f.frameId||
     result[0].documentId!==f.documentId)throw unknownFrameAction();
  data=result[0].result;
 }catch{throw unknownFrameAction();}
 // Only an exact, recognized preflight receipt proves the requested input
 // was not dispatched. Missing or ambiguous results remain uncertain.
 if(data&&typeof data==='object'&&Object.keys(data).length===1&&
    typeof data.rejected==='string'&&Object.hasOwn(FRAME_REFUSALS,data.rejected)){
  const error=Error(FRAME_REFUSALS[data.rejected]);
  error.frameActionRefusal=data.rejected;
  throw error;
 }
 if(!data||typeof data!=='object'||Object.keys(data).length!==2||
    (name==='click'?(data.dispatched!==true||data.kind!=='iframe_dom_click'):
     (data.filled!==true||data.kind!=='iframe_dom_fill')))throw unknownFrameAction();
 try{await availableFrame(t,args,run);}catch{throw unknownFrameAction();}
 return data;
}
