// Run the extension's actual connection adapter against the loopback test CLI.
import {readFileSync} from 'node:fs';
import {runInThisContext} from 'node:vm';
import assert from 'node:assert/strict';
const port=Number(process.argv[2]);
const Socket=globalThis.WebSocket;
globalThis.WebSocket=class extends Socket{
 constructor(url){super(url,{headers:{Origin:'chrome-extension://test'}})}
};
globalThis.chrome={storage:{local:{get:async()=>({controlPairing:{key:'fixture'.repeat(5),port}})}}};
runInThisContext(readFileSync(new URL('../extension/connection.js',import.meta.url),'utf8'));
runInThisContext(readFileSync(new URL('../extension/control-client.js',import.meta.url),'utf8'));
const connection=await connectControl();
connection.onDisconnect.addListener(()=>process.exit(1));
connection.onMessage.addListener(async msg=>{
 let result={};
 if(msg.name==='control_js'){
  assert.equal(msg.arguments.js,'control.tabs()');
  const control=createControl(async name=>({state:'completed',result:name}),()=>{});
  result=await control.tabs();
 }else assert.equal(msg.name,'bridge_status');
 connection.postMessage({request_id:msg.request_id,generation:'fixture',result});
 if(msg.name==='control_js')setTimeout(()=>process.exit(0),100);
});
connection.postMessage({hello:true,extension_id:'test',profile_id:'profile',generation:'fixture'});
