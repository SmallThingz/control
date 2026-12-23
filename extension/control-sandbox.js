'use strict';
// This page has an opaque sandbox origin and no extension API. The dedicated
// worker can be terminated even when submitted JS is stuck in a synchronous loop.
function sandboxWorker(){
 'use strict';
 self.onmessage=async event=>{
  const {js,docs,port}=event.data;
  self.onmessage=null;
  let serial=0;
  const pending=new Map();
  port.onmessage=({data})=>{
   const p=pending.get(data.id);if(!p)return;
   pending.delete(data.id);data.error?p.reject(Error(data.error)):p.resolve(data.value);
  };
  const rpc=(name,args={})=>new Promise((resolve,reject)=>{
   const id=++serial;pending.set(id,{resolve,reject});port.postMessage({type:'call',id,name,args});
  });
  const checked=r=>{if(r.state!=='completed'||r.error)throw Error(JSON.stringify(r));return r.result};
  const help=async name=>name===undefined?structuredClone(docs):structuredClone(docs.tools.find(t=>t.name===name)??null);
  const call=(name,args={})=>rpc(name,args);
  const sha256=async text=>checked(await rpc('sha256',{text}));
  const identity=row=>({script_id:row.id,expected_origin:row.origin,source_sha256:row.sha256});
  const catalog=(op,args={})=>call('userscript_catalog',{op,...args});
  const userscripts=Object.freeze({
   list:()=>catalog('list'),
   versions:row=>catalog('versions',identity(row)),
   retain:(row,label='')=>catalog('retain_version',{...identity(row),label}),
   restoreVersion:(row,version_sha256)=>catalog('restore_version',{...identity(row),version_sha256}),
   deleteVersion:(row,version_sha256)=>catalog('delete_version',{...identity(row),version_sha256}),
   get:row=>catalog('get',identity(row)),
   save:async(pkg,previous)=>{
    if(pkg.origins!==undefined||pkg.world!==undefined&&pkg.world!=='isolated')throw Error('Native save accepts one exact site or all-websites, with page or isolated execution.');
    const p={name:pkg.name,namespace:pkg.namespace,origin:pkg.origin,runAt:pkg.runAt,allFrames:pkg.allFrames,entry:pkg.entry,files:pkg.files.map(f=>({path:f.path,source:f.source})),...(pkg.world==='isolated'?{world:pkg.world}:{})};
    return catalog('save',{expected_origin:p.origin,source_sha256:await sha256(JSON.stringify(p)),package:p,...(previous?{previous_sha256:previous}:{})});
   },
   enable:(row,enabled)=>catalog('set_enabled',{...identity(row),enabled}),
   remove:row=>catalog('remove',identity(row)),
   read:(row,path)=>catalog('read_file',{...identity(row),...(row.origins?{expected_origins:row.origins}:{}),path}),
   write:(row,path,text)=>catalog('write_file',{...identity(row),...(row.origins?{expected_origins:row.origins}:{}),path,text}),
   live:(op,row,target_token,expected_origin)=>call('manage_userscript',{op,script_id:row.id,source_sha256:row.sha256,target_token,expected_origin}),
   backup:scope=>call('control_backup',{op:'export',expected_origin:scope}),
   restore:(scope,archive)=>call('control_backup',{op:'import',expected_origin:scope,backup:archive})
  });
  const control=createControl(call,help,{sha256,userscripts,
   tests:(op,args={},target_token)=>call('test_session',{op,args,...(target_token?{target_token}:{})}),
   automations:(op,args={})=>call('automation_workflows',{op,args})});
  try{
   const AsyncFunction=Object.getPrototypeOf(async function(){}).constructor;
   let execute;
   // Choose expression or function-body syntax before executing anything.
   try{execute=new AsyncFunction('control','help','"use strict";return (\n'+js+'\n);');}
   catch(error){if(!(error instanceof SyntaxError))throw error;execute=new AsyncFunction('control','help','"use strict";\n'+js);}
   const result=await execute(control,help);
   port.postMessage({type:'done',value:result===undefined?null:JSON.parse(JSON.stringify(result))});
  }catch(error){port.postMessage({type:'done',error:String(error?.message||error).slice(0,2000)});}
 };
}
window.addEventListener('message',event=>{
 if(event.source!==parent||event.data?.type!=='control-js-start'||event.ports.length!==1)return;
 const port=event.ports[0];
 // Only the extension-owned parent can create this non-web-accessible frame.
 const blob=new Blob([createControl.toString(),'\n('+sandboxWorker.toString()+')()'],{type:'text/javascript'});
 const url=URL.createObjectURL(blob);
 const worker=new Worker(url);
 URL.revokeObjectURL(url);
 worker.onerror=()=>parent.postMessage({type:'control-js-worker-error'},'*');
 window.addEventListener('pagehide',()=>worker.terminate(),{once:true});
 worker.postMessage({...event.data,port},[port]);
},{once:true});
