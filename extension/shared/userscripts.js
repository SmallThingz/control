'use strict';

const platformStorageAreas=new Set(['kv','indexedDB','files']);
const platformStorageEncoder=new TextEncoder();
class PlatformStorageError extends Error {
 constructor(code,message){super(message);this.code=code;}
}
function platformStorageInvalid(message){throw new PlatformStorageError('invalid_request',message);}
function platformStorageOwner(kind,id){
 if(typeof id!=='string'||kind!=='userscript'||!(id.length===46&&/^codex-[0-9a-f]{40}$/.test(id)))
  platformStorageInvalid('Choose an exact userscript identity.');
 return [kind,id];
}
function platformStorageFields(value,allowed,required=[]){
 if(!value||typeof value!=='object'||Array.isArray(value)||Object.keys(value).some(key=>!allowed.includes(key))||
    required.some(key=>!Object.hasOwn(value,key)))platformStorageInvalid('Invalid storage request fields.');
}
function platformStorageCollection(collection){
 if(typeof collection!=='string'||!collection||!/[a-z0-9]/i.test(collection[0])||/[^a-z0-9._-]/i.test(collection))
  platformStorageInvalid('Choose a local collection name.');
 return collection;
}
function platformStorageKey(area,key){
 if(typeof key!=='string'||!key||/[\u0000-\u001f\u007f]/.test(key))
  platformStorageInvalid('Choose a valid storage key.');
 if(area==='files'&&!key.split('/').every(part=>part&&/[a-z0-9]/i.test(part[0])&&!/[^a-z0-9._-]/i.test(part)))
  platformStorageInvalid('Files use relative paths without traversal.');
 return key;
}
function platformStorageRequest(args){
  const {op,area,collection,cursor,key,encoding}=args;
  if(op!=='usage'&&!platformStorageAreas.has(area))platformStorageInvalid('Choose KV, IndexedDB, or Files storage.');
  if(op==='usage'){
   platformStorageFields(args,['op']);
   return {};
  }
  if(collection!==undefined&&area!=='indexedDB')platformStorageInvalid('Only IndexedDB uses collections.');
  const bucket=area==='indexedDB'&&(collection!==undefined||op!=='list')?platformStorageCollection(collection):'';
  if(op==='list'){
   platformStorageFields(args,['op','area','collection','cursor','limit']);
   const limit=args.limit??25;
   if(!Number.isSafeInteger(limit)||limit<1)platformStorageInvalid('Choose a positive item count.');
   // Bound one response; nextCursor still exposes every stored row.
   const pageSize=Math.min(limit,256);
   let after;
   if(cursor!==undefined){
    let marker;
    try{if(typeof cursor==='string')marker=JSON.parse(cursor);}catch{}
    if(!Array.isArray(marker)||marker.length!==2||(area==='indexedDB'?(bucket&&bucket!==marker[0]):marker[0]!==''))
     platformStorageInvalid('Invalid storage page cursor.');
    after=[area==='indexedDB'?platformStorageCollection(marker[0]):'',platformStorageKey(area,marker[1])];
   }
   return {bucket,pageSize,after};
  }
  if(!['get','put','delete'].includes(op))platformStorageInvalid('Unsupported storage operation.');
  platformStorageKey(area,key);
  platformStorageFields(args,op==='put'?['op','area','collection','key','value','encoding']:['op','area','collection','key'],op==='put'?['value']:[]);
  if(encoding!==undefined&&area!=='files')platformStorageInvalid('Only files accept an encoding.');
  return {bucket};
}
function platformStorableJSON(value){
 // Iterative validation rejects cycles/accessors without imposing depth or item quotas.
 const ancestors=new WeakSet(),stack=[{value,leave:false}];
 while(stack.length){
  const item=stack.pop(),node=item.value;
  if(item.leave){ancestors.delete(node);continue;}
  if(node===null||typeof node==='boolean'||typeof node==='string'||typeof node==='number'&&Number.isFinite(node))continue;
  if(!node||typeof node!=='object'||!Array.isArray(node)&&![Object.prototype,null].includes(Object.getPrototypeOf(node)))
   platformStorageInvalid('Use finite JSON data.');
  if(ancestors.has(node))platformStorageInvalid('JSON values must not contain cycles.');
  if(Object.getOwnPropertySymbols(node).length)platformStorageInvalid('Use plain JSON fields.');
  const names=Object.getOwnPropertyNames(node),array=Array.isArray(node);
  if(array&&(Object.keys(node).length!==node.length||names.length!==node.length+1))platformStorageInvalid('Use dense JSON arrays.');
  ancestors.add(node);stack.push({value:node,leave:true});
  for(const name of names){
   if(array&&name==='length')continue;
   if(array&&(!/^(0|[1-9][0-9]*)$/.test(name)||Number(name)>=node.length))platformStorageInvalid('Use dense JSON arrays.');
   const data=Object.getOwnPropertyDescriptor(node,name);
   if(!data.enumerable||!Object.hasOwn(data,'value'))platformStorageInvalid('Use plain JSON object fields.');
   stack.push({value:data.value,leave:false});
  }
 }
 return JSON.stringify(value);
}
function platformStorageFile(value,encoding){
 if(typeof value!=='string'||!['utf8','base64'].includes(encoding))platformStorageInvalid('Use UTF-8 text or base64 file content.');
 if(encoding==='utf8'){
  if(!value.isWellFormed())platformStorageInvalid('Use well-formed UTF-8 file text.');
  return {value,bytes:platformStorageEncoder.encode(value).length,encoding};
 }
 if(value.length%4||!/^[A-Za-z0-9+/]*={0,2}$/.test(value))platformStorageInvalid('Use canonical base64 file content.');
 const padding=value.endsWith('==')?2:value.endsWith('=')?1:0;
 const bytes=new Uint8Array(value.length/4*3-padding);
 let offset=0;
 for(let i=0;i<value.length;i+=32768){
  const fragment=value.slice(i,i+32768);
  let binary;
  try{binary=atob(fragment);}catch{platformStorageInvalid('Use canonical base64 file content.');}
  if(btoa(binary)!==fragment)platformStorageInvalid('Use canonical base64 file content.');
  for(let j=0;j<binary.length;j++)bytes[offset++]=binary.charCodeAt(j);
 }
 return {value:bytes,bytes:bytes.length,encoding};
}
function platformStorageMetadata(row){
 const [, ,area,collection,key]=row.pk;
 return {key,...(area==='indexedDB'?{collection}:{}),bytes:row.bytes,updatedAt:row.updatedAt,
  ...(area==='files'?{encoding:row.encoding}:{})};
}
function platformStorageBase64(bytes){
 const parts=[];
 for(let i=0;i<bytes.length;i+=24576){
  const end=Math.min(i+24576,bytes.length);
  let binary='';
  for(let j=i;j<end;j+=8192)binary+=String.fromCharCode(...bytes.subarray(j,Math.min(j+8192,end)));
  parts.push(btoa(binary));
 }
 return parts.join('');
}
function platformStorageValue(row){
 if(row.encoding==='utf8')return row.value;
 if(row.encoding==='base64')return platformStorageBase64(row.value);
 return JSON.parse(row.value);
}
function platformStorageResultError(error){
 if(error instanceof PlatformStorageError)return {code:error.code,message:error.message};
 if(error?.name==='QuotaExceededError')return {code:'browser_quota',message:'The browser has no space for this storage change.'};
 return {code:'unavailable',message:'Local storage is unavailable. No change was confirmed.'};
}

// Serialized into the site's MAIN world. Never give this state extension
// capabilities: the website can observe and modify its own page realm.
async function managedPageRuntime(requested, factory){
 'use strict';
 const {id,sha256,origin,op,transaction}=requested;
 if(globalThis.location.origin!==origin)return {ok:false,state:'wrong_origin'};
 const storeKey=Symbol.for('codex.bridge.package-lifecycle.1');
 let store=globalThis[storeKey];
 if(!(store instanceof Map)){
  store=new Map();
  Object.defineProperty(globalThis,storeKey,{value:store,configurable:true});
 }
 let slot=store.get(id);
 if(!slot){slot={tail:Promise.resolve(),active:null,undo:null,residual:null};store.set(id,slot);}
 // A document can retain the preceding runtime across an extension update.
 if(slot.blocked===true){
  slot.blocked=false;
  slot.residual??={blocked:true,unloadState:'failed',warning:'An earlier userscript failed to unload. Some page effects may remain.'};
 }
 function originalLocation(definition,error,phase){
  const debug=definition?.debug;
  if(!debug?.url||!Array.isArray(debug.sections))return undefined;
  let stack;
  try{stack=typeof error?.stack==='string'?error.stack.slice(0,8192):'';}catch{return undefined;}
  const identifier=debug.url+':';
  for(const frame of stack.split('\n').slice(0,24)){
   if(!frame.trimStart().startsWith('at '))continue;
   const at=frame.indexOf(identifier);
   if(at<0)continue;
   const match=/^(\d{1,7}):(\d{1,7})(?:\)|\s|$)/.exec(frame.slice(at+identifier.length));
   if(!match)continue;
   const line=+match[1],col=+match[2]-1;
   const source=debug.sections.find(f=>line>=f.start&&line<f.start+f.lines);
   if(!source||col<0)continue;
   const row=line-source.start;
   if(source.mappings===undefined)return {path:source.path,line:row+1,column:col+1,phase};
   const mapped=mappedPoint(source.mappings,row,col);
   if(mapped)return {path:source.path,line:mapped[0]+1,column:mapped[1]+1,phase};
  }
 }
 function mappedPoint(mappings,line,column){
  // Authoring validated this VLQ map. Decode only as far as the reported
  // position; export coordinates, never the original stack or page URLs.
  const alphabet='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  const rows=mappings.split(';');
  let originalLine=0,originalCol=0,source=0,found;
  for(let i=0;i<=line&&i<rows.length;i++){
   let gen=0;
   for(const part of rows[i].split(',')){
    if(!part)continue;
    const values=[];
    let value=0,shift=0;
    for(const ch of part){
     const digit=alphabet.indexOf(ch);
     if(digit<0||shift>30)return;
     value+=(digit&31)*2**shift;
     if(digit&32){shift+=5;continue;}
     values.push((value&1?-1:1)*Math.floor(value/2));value=0;shift=0;
    }
    gen+=values[0]??0;
    if(i===line&&gen>column)return found;
    if(values.length<4){if(i===line)found=undefined;continue;}
    source+=values[1];originalLine+=values[2];originalCol+=values[3];
    if(i===line)found=source===0&&originalLine>=0&&originalCol>=0?[originalLine,originalCol]:undefined;
   }
  }
  return found;
 }
 const brief=e=>{try{return String(e?.message||e||'').slice(0,240);}catch{return '';}};
 const report=(state,extra)=>({
  ok:true,state,sha256:slot.active?.definition.sha256??null,canUnload:slot.active?.capability??null,
  ...(slot.residual?{warning:slot.residual.warning,unloadState:slot.residual.unloadState}:{}),
  ...(slot.residual?.sourceLocation||slot.active?.probeLocation
    ?{sourceLocation:slot.residual?.sourceLocation||slot.active.probeLocation}:{}),...extra
 });
 const error=(state,extra)=>({...report(state,extra),ok:false});
 async function probe(record){
  const hook=record?.hooks.canUnload;
  let value;
  record.probeLocation=undefined;
  try{
   value=typeof hook==='function'?hook(record.context):undefined;
   if(value&&typeof value.then==='function'){
    let timer;
    try{value=await Promise.race([value,new Promise(resolve=>{timer=setTimeout(resolve,1200);})]);}
    finally{clearTimeout(timer);}
   }
  }catch(e){value=undefined;record.probeLocation=originalLocation(record.definition,e,'canUnload');}
  return (record.capability=typeof value==='boolean'?value:null);
 }
 async function stop(record){
  record.abort.abort();
  let unloadState='unloaded',detail='',sourceLocation;
  try{
   if(await record.hooks.unload(record.context)===false)unloadState='declined';
  }catch(e){unloadState='failed';detail=brief(e)||'Unload failed.';sourceLocation=originalLocation(record.definition,e,'unload');}
  const cleanup=await record.cleanup();
  if(cleanup){
   unloadState='failed';
   detail=[detail,cleanup.detail].filter(Boolean).join(' ').slice(0,240);
   sourceLocation??=cleanup.sourceLocation;
  }
  if(unloadState==='unloaded')return null;
  const warning=unloadState==='declined'
   ? 'The previous userscript declined to unload. Some page effects may remain.'
   : 'The previous userscript could not fully unload. Some page effects may remain.';
  return {unloadState,warning,detail:detail||undefined,sourceLocation};
 }
 function noteResidual(problem,blocked=false){
  // Never silently retry an already attempted disposer. Explicit reload may
  // proceed, but uncertain old effects stay visible in status and its receipt.
  if(problem)slot.residual={...problem,blocked};
 }
 function instantiate(definition,build){
  const abort=new AbortController(), deferred=[];
  const defer=fn=>{
   if(typeof fn!=='function')throw Error('defer requires a cleanup function.');
   if(abort.signal.aborted)throw Error('Userscript is unloading.');
   deferred.push(fn);
   return fn;
  };
  const context=Object.freeze({
   id,origin,platform:definition.platform==='android'?'android':'desktop',signal:abort.signal,defer,
   readFile(path){
    if(typeof path!=='string'||!Object.hasOwn(definition.assets,path))throw Error('Unknown userscript file.');
    return definition.assets[path];
   },
   listen(target,type,listener,options){
    if(abort.signal.aborted)throw Error('Userscript is unloading.');
    target.addEventListener(type,listener,options);
    const capture=typeof options==='boolean'?options:!!options?.capture;
    defer(()=>target.removeEventListener(type,listener,capture));
   },
  });
  const cleanup=async()=>{
   let failed;
   while(deferred.length)try{await deferred.pop()();}catch(e){
    failed??={detail:brief(e)||'Cleanup failed.',sourceLocation:originalLocation(definition,e,'cleanup')};
   }
   return failed;
  };
  const record={definition,abort,context,cleanup,capability:null};
  try{
   const hooks=build(context);
   if(typeof hooks?.unload!=='function')throw Error('The entry must define unload().');
   record.hooks=hooks;
  }catch(e){record.instantiateError=e;}
  return record;
 }
 async function start(record){
  try{
   if(Object.hasOwn(record,'instantiateError')){
    record.abort.abort();
    const cleanup=await record.cleanup();
    return {state:'invalid_entry',failure:brief(record.instantiateError)||'Could not initialize the userscript.',
      sourceLocation:originalLocation(record.definition,record.instantiateError,'entry')||cleanup?.sourceLocation,cleanup};
   }
   const cleanup=await record.hooks.load?.(record.context);
   if(typeof cleanup==='function')record.context.defer(cleanup);
   return null;
  }catch(e){
   return {state:'load_failed',failure:brief(e)||'Load failed.',
    sourceLocation:originalLocation(record.definition,e,'load'),cleanup:await stop(record)};
  }
 }
 async function apply(){
  if(op==='status'){
   if(slot.active)await probe(slot.active);
   return report(slot.active?'loaded':slot.residual?.blocked?'blocked':'unloaded');
  }
  if(op==='commit'){
   if(slot.undo?.transaction===transaction)slot.undo=null;
   return report('committed');
  }
  if(op==='rollback'){
   const change=slot.undo;
   if(!change||change.transaction!==transaction)return report('unchanged');
   slot.undo=null;
   const active=slot.active;
   slot.active=null;
   if(active){
    const problem=await stop(active);
    if(problem){
     noteResidual(problem,true);
     return error('rollback_failed',{previousRestored:false,requiresReload:true});
    }
   }
   // Never restart old raw statements implicitly after an attempted update.
   return report('rolled_back',{
    previousRestored:false,requiresReload:!!change.previousSHA,
    ...(change.previousSHA?{warning:'The previous userscript was not restarted.'}:{})
   });
  }

  const previous=slot.active;
  const forced=op==='reload'||(op==='retire'&&requested.force===true);
  if(slot.undo)return error('pending_update',{warning:'Another update is still being reconciled.'});
  if(slot.residual?.blocked&&!forced){
   if(op==='replace'||op==='retire')return report('reload_required',{requiresReload:true});
   return error('blocked',{requiresReload:true});
  }
  if(op==='unload'||op==='retire'){
   if(!previous)return report('unchanged');
   if(op==='retire'&&requested.previousSHA&&previous.definition.sha256!==requested.previousSHA)return error('stale_revision');
   if(op==='retire'&&!forced&&await probe(previous)!==true)
    return report('reload_required',{requiresReload:true,warning:'Reload is required to change the running frame scope.'});
   slot.active=null;
   const problem=await stop(previous);
   if(problem){
    noteResidual(problem,true);
    return error('unload_failed',{...problem,requiresReload:true});
   }
   if(transaction)slot.undo={transaction,previousSHA:previous.definition.sha256};
   return report('unloaded');
  }

  if(!['load','replace','reload'].includes(op))return error('invalid_operation');
  if(op!=='reload'&&previous?.definition.sha256===sha256)return report('unchanged');
  if(op==='load'&&previous)return error('revision_loaded',{requiresReload:true});
  if(op==='replace'&&previous&&requested.previousSHA&&previous.definition.sha256!==requested.previousSHA)
   return error('stale_revision');
  if(op==='replace'&&previous&&await probe(previous)!==true)
   return report('reload_required',{requiresReload:true,warning:'Reload is required before this userscript can be activated.'});

  // Parsing the injection happens before this function. Executing its raw
  // entry, however, may write to the page, so never instantiate until old
  // authority is resolved and the old runtime's cleanup has been attempted.
  // Inspect lexical binding without evaluating raw source. A top-level
  // const/let unload can still be in its TDZ until the raw entry initializes.
  try{factory(undefined,true);}
  catch(e){return error('invalid_entry',{detail:brief(e)||'The entry must define unload().'});}
  let teardown=null;
  if(previous){
   slot.active=null;
   teardown=await stop(previous);
   if(teardown)noteResidual(teardown,true);
  }
  const candidate=instantiate(requested,factory);
  const failure=await start(candidate);
  if(failure){
   const mayRemain=failure.cleanup||failure.state==='invalid_entry';
   if(mayRemain)noteResidual({
    unloadState:'failed',warning:'The new userscript did not initialize cleanly. Some page effects may remain.',
    sourceLocation:failure.cleanup?.sourceLocation||failure.sourceLocation
   },true);
   return error(failure.state,{
    detail:failure.failure,previousRestored:false,requiresReload:!!(previous||mayRemain),
    ...(failure.sourceLocation?{sourceLocation:failure.sourceLocation}:{})
   });
  }
  slot.active=candidate;
  if(slot.residual)slot.residual.blocked=false;
  slot.undo=transaction?{transaction,previousSHA:previous?.definition.sha256}:null;
  if(op==='reload')return report(slot.residual?'reloaded_with_warning':'reloaded',{
   ...(previous&&!teardown&&!slot.residual?{unloadState:'unloaded'}:{})
  });
  return report(previous?(slot.residual?'replaced_with_warning':'replaced'):'loaded');
 }
 const operation=slot.tail.then(apply);
 slot.tail=operation.catch(()=>{});
 return operation;
}
// Serialize this adapter only into capability-bearing USER_SCRIPT worlds.
// The capability is neither present in the MAIN world nor added to api or
// the retained lifecycle record. Never bridge it through DOM or postMessage.
function managedStorageFactory(factory,capability,runtime=globalThis.chrome?.runtime){
 return (api,preflight)=>{
  if(preflight===true)return factory(api,true);
  if(typeof runtime?.sendMessage!=='function')throw Error('Isolated userscript storage messaging is unavailable.');
  const send=runtime.sendMessage.bind(runtime);
  const listeners=new Set();
  let port=null,reconnect=null,retry=250;
  function disconnect(){
   clearTimeout(reconnect);reconnect=null;
   const previous=port;port=null;
   try{previous?.disconnect();}catch{}
  }
  function connect(){
   if(port||reconnect||!listeners.size||api.signal.aborted)return;
   try{
    const current=runtime.connect({name:'platform-userscript-storage-watch'});
    port=current;
    current.onMessage.addListener(message=>{
     if(port!==current||message?.type!=='changed'||api.signal.aborted)return;
     retry=250;
     for(const listener of listeners)try{Promise.resolve(listener()).catch(()=>{});}catch{}
    });
    current.onDisconnect.addListener(()=>{
     if(port!==current)return;
     port=null;
     // Consume lastError on normal worker disconnect.
     void runtime.lastError;
     scheduleReconnect();
    });
    current.postMessage({capability});
   }catch{disconnect();scheduleReconnect();}
  }
  function scheduleReconnect(){
   if(reconnect||!listeners.size||api.signal.aborted)return;
   reconnect=setTimeout(()=>{reconnect=null;connect();},retry);
   retry=Math.min(retry*2,10000);
  }
  api.defer(()=>{listeners.clear();disconnect();});
  const storage=Object.freeze({
   subscribe(listener){
    if(typeof listener!=='function'||api.signal.aborted)throw Error('Invalid storage subscriber.');
    listeners.add(listener);connect();
    return ()=>{listeners.delete(listener);if(!listeners.size)disconnect();};
   },
   async request(input){
   if(!input||typeof input!=='object'||Array.isArray(input))throw TypeError('Supply one userscript storage request.');
   const response=await send({type:'platform-userscript-storage',capability,storage:input});
   if(response?.error&&typeof response.error.code==='string'&&typeof response.error.message==='string'){
    const error=Error(response.error.message);
    error.code=response.error.code;
    throw error;
   }
   if(!response||!Object.hasOwn(response,'value'))throw Error('No response from isolated userscript storage.');
   return response.value;
  }});
  const scoped=Object.freeze({...api,storage});
  const hooks=factory(scoped,false);
  const bind=fn=>typeof fn==='function'?()=>fn(scoped):fn;
  return {load:bind(hooks.load),unload:bind(hooks.unload),canUnload:bind(hooks.canUnload)};
 };
}

// WebView supplies a private message object in each script's isolated world.
// The native listener chooses the owner. A message can never select a script.
function webViewUserscript(definition, factory, channel, track=false) {
 const pending=new Map(), watchers=new Set();
 let seq=0,visible=true,loaded=false;
 const report=()=>channel.postMessage('live:'+JSON.stringify({running:visible&&loaded}));
 async function invoke({token,message}){
  if(!track||!visible||!loaded||globalThis.location.origin!==definition.origin)return;
  const active=globalThis[Symbol.for('codex.bridge.package-lifecycle.1')]?.get(definition.id)?.active;
  const handler=globalThis[Symbol.for('control.userscript.ui.'+definition.id)];
  let response;
  try{
   if(!active||active.context.signal.aborted||active.definition.sha256!==definition.sha256||
      typeof handler!=='function')throw Error();
   const value=JSON.stringify((await handler(message))??null);
   if(value.length>16384)throw Error();
   response={token,value:JSON.parse(value)};
  }catch{response={token};}
  if(visible&&loaded)channel.postMessage('live:'+JSON.stringify(response));
 }
 channel.onmessage=({data})=>{
  const reply=JSON.parse(data);
  if(reply.token){void invoke(reply);return;}
  if(reply.changed){for(const notify of watchers)notify({type:'changed'});return;}
  const accept=pending.get(reply.id);
  if(accept){pending.delete(reply.id);accept(reply);}
 };
 const runtime={
  connect(){
   let watcher;
   return {postMessage(){},disconnect(){watchers.delete(watcher);},
    onMessage:{addListener(fn){watcher=fn;watchers.add(fn);}},onDisconnect:{addListener(){}}};
  },
  async sendMessage({storage:request}){
   const {op,area,collection,key,value,encoding}=request;
   platformStorageRequest(request);
   const args={...request};
   if(op==='put'){
    if(area==='files'){
     const file=platformStorageFile(value,encoding??'utf8');
     args.bytes=file.bytes;args.encoding=file.encoding;
    }else{
     args.value=platformStorableJSON(value);
     args.bytes=platformStorageEncoder.encode(args.value).length;
    }
   }
   const id=++seq;
   const reply=await new Promise((resolve,reject)=>{
    const timer=setTimeout(()=>{pending.delete(id);reject(Error('Storage timed out.'));},15000);
    pending.set(id,result=>{clearTimeout(timer);resolve(result);});
    try{channel.postMessage(JSON.stringify({id,args}));}
    catch(e){pending.delete(id);clearTimeout(timer);reject(e);}
   });
   if(op==='get'&&area!=='files'&&reply.value?.found)reply.value.item.value=JSON.parse(reply.value.item.value);
   return reply;
  }
 };
 const run=()=>managedPageRuntime({...definition,platform:'android',op:'load'},managedStorageFactory(factory,null,runtime))
  .then(result=>{
   loaded=result.ok;
   if(!loaded)console.error('Control userscript',result);
   if(track&&visible&&loaded)report();
  });
 if(definition.runAt==='document_idle'&&document.readyState!=='complete')addEventListener('load',run,{once:true});
 else void run();
 if(track)addEventListener('pageshow',()=>{
  visible=true;
  if(loaded)report();
 });
 addEventListener('pagehide',event=>{
  visible=false;
  if(track&&loaded)report();
  if(!event.persisted)void managedPageRuntime({...definition,op:'unload'});
 });
}
function webViewSiteMatches(site,origin){
 try{
  const actual=new URL(origin);
  if(actual.origin!==origin||!['http:','https:'].includes(actual.protocol)||actual.hostname.includes('*'))return false;
  if(site==="all-websites"||site===origin)return true;
  if(!site.includes('*')||actual.port||!site.startsWith(actual.protocol+'//'))return false;
  const pattern=site.slice(actual.protocol.length+2),host=actual.hostname;
  const leading=pattern.startsWith('*'),trailing=pattern.endsWith('*');
  let body=pattern.slice(leading?1:0,trailing?-1:undefined);
  const boundary=leading&&body.startsWith('.');
  if(boundary)body=body.slice(1);
  if(trailing&&body.endsWith('.')&&host.endsWith('.'))return false;
  if(boundary)return trailing?(host.startsWith(body)||host.includes('.'+body)):(host===body||host.endsWith('.'+body));
  if(leading&&trailing)return host.includes(body);
  return leading?host.endsWith(body):trailing&&host.startsWith(body);
 }catch{return false;}
}
