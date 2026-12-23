'use strict';
const CONTROL_OFFSCREEN_URL='typescript-offscreen.html';
let controlOffscreenTail=Promise.resolve(),controlOffscreenLeases=0;
function serializeControlOffscreen(fn){
 const p=controlOffscreenTail.then(fn);controlOffscreenTail=p.catch(()=>{});return p;
}
async function controlOffscreenExists(){
 return !!(await chrome.runtime.getContexts({contextTypes:['OFFSCREEN_DOCUMENT'],documentUrls:[chrome.runtime.getURL(CONTROL_OFFSCREEN_URL)]})).length;
}
async function closeControlOffscreenIfIdle(){
 return serializeControlOffscreen(async()=>{
  if(controlOffscreenLeases||!await controlOffscreenExists())return;
  const state=await chrome.runtime.sendMessage({type:'kokoro-offscreen-idle-query'}).catch(()=>null);
  if(!state?.busy)await chrome.offscreen.closeDocument().catch(()=>{});
 });
}
async function acquireControlOffscreen(){
 await serializeControlOffscreen(async()=>{
  if(!await controlOffscreenExists())await chrome.offscreen.createDocument({url:CONTROL_OFFSCREEN_URL,reasons:['WORKERS','IFRAME_SCRIPTING'],justification:'Run local Kokoro speech and explicit Control authoring in dedicated workers.'});
  controlOffscreenLeases++;
 });
 let released=false;
 return async()=>{if(released)return;released=true;controlOffscreenLeases--;await closeControlOffscreenIfIdle()};
}
chrome.runtime.onMessage.addListener((msg,sender)=>{
 if(msg?.type==='kokoro-offscreen-idle'&&sender?.id===chrome.runtime.id&&sender.url===chrome.runtime.getURL(CONTROL_OFFSCREEN_URL))void closeControlOffscreenIfIdle().catch(()=>{});
});
