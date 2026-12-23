'use strict';
chrome.runtime.onMessage.addListener((message,sender,reply)=>{
 if(message?.type!=='control-js-run-v1'||sender?.id!==chrome.runtime.id||sender.url!==chrome.runtime.getURL('worker.js'))return;
 const frame=document.createElement('iframe');
 frame.setAttribute('sandbox','allow-scripts');
 frame.src=chrome.runtime.getURL('control-sandbox.html');
 const channel=new MessageChannel();
 let finished=false;
 const finish=value=>{
  if(finished)return;finished=true;clearTimeout(timer);
  channel.port1.close();frame.remove();reply(value);
 };
 // Leave enough time for the native host to return a receipt. In-flight
 // actions are separately guarded and never silently replayed.
 const timer=setTimeout(()=>finish({error:'Control JS execution timed out. Inspect the original receipt before retrying.'}),15000);
 channel.port1.onmessage=async ({data})=>{
  if(finished)return;
  if(data?.type==='done'){finish(data.error?{error:data.error}:{value:data.value});return;}
  if(data?.type!=='call'||!Number.isSafeInteger(data.id)||typeof data.name!=='string')return;
  try{
   const value=await chrome.runtime.sendMessage({type:'control-js-call-v1',session:message.session,name:data.name,args:data.args});
   if(!finished)channel.port1.postMessage({id:data.id,...value});
  }catch{if(!finished)channel.port1.postMessage({id:data.id,error:'Control worker unavailable; reconcile original receipt.'});}
 };
 frame.onload=()=>frame.contentWindow.postMessage({type:'control-js-start',js:message.js,docs:message.docs},'*',[channel.port2]);
 document.body.append(frame);
 return true;
});
