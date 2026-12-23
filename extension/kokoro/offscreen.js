'use strict';
// Exactly one dedicated worker for the entire extension profile. No text goes
// to the network; only the worker's pinned public model assets are fetched.
let kokoroWorker=null,kokoroIdleTimer=null,kokoroSequence=0,kokoroIdleRelease=null;
const kokoroPending=new Map();
const KOKORO_IDLE_MS=20000;
function stopKokoroWorker(error){
 clearTimeout(kokoroIdleTimer);clearTimeout(kokoroIdleRelease?.timer);kokoroIdleRelease=null;
 if(kokoroWorker){kokoroWorker.terminate();kokoroWorker=null}
 for(const p of kokoroPending.values()){clearTimeout(p.timer);p.reply({error})}
 kokoroPending.clear();
 void chrome.runtime.sendMessage({type:'kokoro-offscreen-idle'}).catch(()=>{});
}
function scheduleKokoroIdle(){
 clearTimeout(kokoroIdleTimer);
 if(!kokoroPending.size&&!kokoroIdleRelease)kokoroIdleTimer=setTimeout(()=>{
  if(!kokoroWorker||kokoroPending.size)return;
  const id=++kokoroSequence;
  kokoroIdleRelease={id,timer:setTimeout(()=>stopKokoroWorker('Kokoro idle cleanup timed out'),10000)};
  kokoroWorker.postMessage({id,release:true});
 },KOKORO_IDLE_MS);
}
function getKokoroWorker(){
 if(kokoroWorker)return kokoroWorker;
 const w=new Worker(chrome.runtime.getURL('kokoro/worker.js'));
 kokoroWorker=w;
 w.onmessage=({data})=>{
  if(kokoroWorker!==w)return;
  if(kokoroIdleRelease?.id===data?.id){
   clearTimeout(kokoroIdleRelease.timer);kokoroIdleRelease=null;
   if(!kokoroPending.size)stopKokoroWorker('Kokoro idle');
   return;
  }
  const p=kokoroPending.get(data?.id);if(!p)return;
  clearTimeout(p.timer);kokoroPending.delete(data.id);
  if(data.error)p.reply({error:data.error,state:data.state});
  else{
   const bytes=new Uint8Array(data.wav);let raw='';
   if(bytes.length>16*1024*1024||String.fromCharCode(...bytes.subarray(0,4))!=='RIFF')p.reply({error:'Invalid Kokoro audio'});
   else{for(let i=0;i<bytes.length;i+=16384)raw+=String.fromCharCode(...bytes.subarray(i,i+16384));p.reply({audio:btoa(raw),state:data.state})}
  }
  scheduleKokoroIdle();
 };
 w.onerror=e=>{if(kokoroWorker===w)stopKokoroWorker('Kokoro worker failed: '+(e.message||'unknown error'))};
 return w;
}
chrome.runtime.onMessage.addListener((msg,sender,reply)=>{
 if(sender?.id!==chrome.runtime.id||sender.url!==chrome.runtime.getURL('worker.js'))return;
 if(msg?.type==='kokoro-offscreen-idle-query'){reply({busy:!!kokoroWorker});return}
 if(msg?.type!=='kokoro-offscreen-speech')return;
 if(kokoroPending.size>=8){reply({error:'Kokoro is busy; retry shortly.'});return}
 clearTimeout(kokoroIdleTimer);
 try{
  const w=getKokoroWorker(),id=++kokoroSequence;
  const timer=setTimeout(()=>stopKokoroWorker('Kokoro inference timed out; worker released.'),180000);
  kokoroPending.set(id,{reply,timer});
  w.postMessage({id,input:msg.input});
 }catch(e){reply({error:String(e?.message||e)});scheduleKokoroIdle()}
 return true;
});
