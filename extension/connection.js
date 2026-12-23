'use strict';
async function connectControl(){
 const {controlPairing:pairing}=await chrome.storage.local.get('controlPairing');
 if(!pairing)throw Error('Pair Control in the Connection tab.');
 const bytes=s=>new TextEncoder().encode(s);
 const key=await crypto.subtle.importKey('raw',bytes(pairing.key),{name:'HMAC',hash:'SHA-256'},false,['sign','verify']);
 const ws=new WebSocket('ws://127.0.0.1:'+pairing.port+'/control');
 const nonce=crypto.randomUUID();
 return new Promise((resolve,reject)=>{
  const timeout=setTimeout(()=>ws.close(),5000);
  let challenge,phase='challenge',message,disconnect,heartbeat;
  ws.onclose=()=>{
   clearTimeout(timeout);clearInterval(heartbeat);
   if(disconnect)disconnect();else reject(Error('Control disconnected'));
  };
  ws.onmessage=async event=>{
   try{
    const data=JSON.parse(event.data);
    if(phase==='ready'){message(data);return;}
    if(phase==='challenge'&&typeof data.challenge==='string'){
     phase='signing';challenge=data.challenge;
     const proof=await crypto.subtle.sign('HMAC',key,bytes('extension:'+challenge+':'+nonce));
     phase='proof';ws.send(JSON.stringify({nonce,proof:btoa(String.fromCharCode(...new Uint8Array(proof)))}));
     return;
    }
    if(phase!=='proof')throw Error();
    phase='checking';
    const signature=Uint8Array.from(atob(data.proof),c=>c.charCodeAt(0));
    if(!await crypto.subtle.verify('HMAC',key,signature,bytes('cli:'+challenge+':'+nonce)))throw Error();
    if(ws.readyState!==WebSocket.OPEN)return;
    clearTimeout(timeout);phase='ready';
    heartbeat=setInterval(()=>{if(ws.readyState===WebSocket.OPEN)ws.send('{"heartbeat":true}');},20000);
    resolve({postMessage:v=>ws.send(JSON.stringify(v)),disconnect:()=>ws.close(),
     onMessage:{addListener:f=>message=f},onDisconnect:{addListener:f=>disconnect=f}});
   }catch{ws.close();}
  };
 });
}
