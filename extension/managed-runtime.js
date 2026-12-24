'use strict';

const MANAGED_TIMING=new Set(['document_start','document_end','document_idle']);
const MANAGED_PACKAGE_FIELDS=['name','namespace','origin','runAt','allFrames','entry','files'];
const MANAGED_ISOLATED_FIELDS=[...MANAGED_PACKAGE_FIELDS,'world'];
const MANAGED_STORAGE_CAPABILITY=/^[A-Za-z0-9_-]{32,128}$/;
const MANAGED_KEY=/^codex-[a-f0-9]{40}$/;
const MANAGED_HASH=/^[a-f0-9]{64}$/;
const isManagedTypescript=path=>path.endsWith('.ts')&&!path.endsWith('.d.ts');
const isManagedExecutable=path=>path.endsWith('.js')||isManagedTypescript(path);
const isManagedTypeFile=path=>path.endsWith('.ts');
const isManagedFilePath=path=>typeof path==='string'&&path.split('/').every(part=>/^[a-zA-Z0-9][a-zA-Z0-9._-]*$/.test(part));
function exactManagedObject(obj,keys){
 return obj!==null&&typeof obj==='object'&&!Array.isArray(obj)&&
  Object.keys(obj).length===keys.length&&keys.every(key=>Object.hasOwn(obj,key));
}
function isManagedWebsite(url){
 try{const parsed=new URL(url);if(parsed.username||parsed.password)return false;checkManagedOrigin(parsed.origin);return true;}catch{return false;}
}
function normalizeManagedPackage(input){
 const isolated=input!=null&&Object.hasOwn(input,'world');
 const multi=input!=null&&Object.hasOwn(input,'origins');
 const fields=isolated?MANAGED_ISOLATED_FIELDS:MANAGED_PACKAGE_FIELDS;
 if(!exactManagedObject(input,multi?[...fields,'origins']:fields))throw Error('Invalid userscript package fields.');
 const {name,namespace,origin,origins,runAt,allFrames,entry,files,world}=input;
 if(isolated&&world!=='isolated')throw Error('The only explicit package world is isolated. Omit world for page scripts.');
 const text=s=>typeof s==='string'&&s.length>0&&s.trim()===s&&!/[\u0000-\u001f\u007f]/.test(s);
 if(!text(name)||!text(namespace))throw Error('Enter a name and namespace.');
 const globalScope=origin===ALL_WEBSITES;
 if(globalScope&&multi)throw Error('All-websites scripts cannot specify individual websites.');
 if(!globalScope)checkManagedSite(origin);
 const sites=multi?checkManagedOrigins(origins,origin):[origin];
 if(isolated&&sites.some(site=>site.includes('*')))
  throw Error('Wildcard websites are available for page scripts only.');
 if(!MANAGED_TIMING.has(runAt)||typeof allFrames!=='boolean')throw Error('Choose a valid run time and frame setting.');
 if(!Array.isArray(files)||files.length<1||!isManagedFilePath(entry)||!isManagedExecutable(entry))
  throw Error('A package needs source files and a JavaScript or TypeScript entry.');
 const rows=[],paths=new Set();
 for(const file of files){
  if(!exactManagedObject(file,['path','source'])||!isManagedFilePath(file.path)||typeof file.source!=='string'||
     paths.has(file.path))
   throw Error('Use unique relative file names and text source.');
  paths.add(file.path);
  rows.push({path:file.path,source:file.source});
 }
 if(!paths.has(entry))throw Error('The lifecycle entry must name an executable file in this package.');
 // Do not change the canonical representation of existing one-site packages.
 const pkg={name,namespace,origin,runAt,allFrames,entry,files:rows,...(isolated?{world}:{}),
  ...(sites.length>1?{origins:sites}:{})};
 if(rows.some(f=>f.path===MANAGED_UI_SETTINGS))managedUISettings(pkg);
 const layout=managedUILayout(pkg).popup;
 if(layout.reactiveSettings&&!paths.has(MANAGED_UI_SETTINGS))throw Error('Reactive settings need ui/settings.json.');
 if(layout.writableSettings&&(!isolated||!layout.reactiveSettings||!paths.has(MANAGED_UI_SETTINGS)))
  throw Error('Writable settings require an isolated script and reactive settings.');
 if(globalScope&&isolated&&!layout.writableSettings)
  throw Error('Isolated all-websites packages require scoped writable settings.');
 return pkg;
}
// Optional settings surfaces are ordinary package assets, not page scripts.
const MANAGED_UI_SETTINGS='ui/settings.json';
const MANAGED_UI_ASSETS=new Set(['ui/icon.txt','ui/layout.json','ui/popup.html','ui/page.html','ui/settings.mjs','ui/popup.mjs','ui/page.mjs','ui/style.css','ui/popup.css','ui/page.css']);
// Layout is a UI-only asset. Scripts can opt out per surface.
function managedUILayout(pkg){
 const raw=pkg?.files.find(f=>f.path==='ui/layout.json')?.source;
 const value=raw===undefined?{}:JSON.parse(raw);
 if(!value||typeof value!=='object'||Array.isArray(value)||Object.keys(value).some(k=>!['popup','page'].includes(k)))
  throw Error('Invalid custom UI layout.');
 for(const [name,surface] of Object.entries(value)){
  if(!surface||typeof surface!=='object'||Array.isArray(surface)||Object.keys(surface).some(k=>k!=='header'&&(!['applySettings','reactiveSettings','writableSettings'].includes(k)||name!=='popup'))||
   Object.values(surface).some(v=>typeof v!=='boolean'))throw Error('Invalid custom UI header option.');
 }
 // Accept legacy applySettings only when reading an old checkpoint.
 // New packages use one opt-in for reactive settings and explicit script reload.
 const reactiveSettings=value.popup?.reactiveSettings===true;
 return {popup:{header:value.popup?.header!==false,reactiveSettings,writableSettings:value.popup?.writableSettings===true,allowReload:reactiveSettings||value.popup?.applySettings===true},page:{header:value.page?.header!==false}};
}
// Optional package-owned icon: no remote requests, SVG, or executable content.
function managedUIIcon(pkg){
 const value=pkg?.files.find(f=>f.path==='ui/icon.txt')?.source.trim();
 if(!value||value.length>32768||!/^data:image\/png;base64,iVBORw0KGgo[A-Za-z0-9+/]*={0,2}$/.test(value))return undefined;
 try{
  const bytes=Uint8Array.from(atob(value.slice(22)),c=>c.charCodeAt(0));
  if(bytes.length<45||String.fromCharCode(...bytes.slice(12,16))!=='IHDR')return undefined;
  const view=new DataView(bytes.buffer),width=view.getUint32(16),height=view.getUint32(20);
  if(view.getUint32(8)!==13||width<1||height<1||width>256||height>256)return undefined;
  return value;
 }catch{return undefined;}
}
function managedUIInfo(pkg){
 const files=pkg?.files??[],has=path=>files.some(f=>f.path===path);
 return {popup:has('ui/popup.html'),page:has('ui/page.html'),settings:has(MANAGED_UI_SETTINGS)};
}
function managedUISettings(pkg){
 const raw=pkg?.files.find(f=>f.path===MANAGED_UI_SETTINGS)?.source??'{}';
 if(new TextEncoder().encode(raw).length>131072)throw Error('Settings exceed 128 KiB.');
 const value=JSON.parse(raw);
 if(!value||typeof value!=='object'||Array.isArray(value))throw Error('Settings must be a JSON object.');
 return value;
}
const managedDigest=async value=>scriptSHA(new TextEncoder().encode(JSON.stringify(value)));
function normalizeManagedArtifact(pkg,output){
 if(!exactManagedObject(output,['version','compiler','files'])||![1,2,3].includes(output.version)||
    !['5.9.3','sucrase-3.35.0'].includes(output.compiler)||!Array.isArray(output.files))
  throw Error('Invalid or unsupported compiled userscript artifact.');
 const modules=output.version!==1;
 if((output.version===3&&output.compiler!=='sucrase-3.35.0')||(output.version===2&&output.compiler!=='5.9.3'))throw Error('Unsupported module artifact format.');
 if(!modules&&!pkg.files.some(f=>isManagedTypeFile(f.path)))throw Error('A JavaScript script does not accept a TypeScript script artifact.');
 const sources=new Map(pkg.files.filter(f=>(modules?isManagedExecutable:isManagedTypescript)(f.path)).map(f=>[f.path,f.source]));
 if(output.files.length!==sources.size)throw Error('Compiled files do not match this source package.');
 const emitted=new Map();
 for(const f of output.files){
  if(!exactManagedObject(f,modules?['path','code','mappings','imports']:['path','code','mappings'])||!sources.has(f.path)||emitted.has(f.path)||
     typeof f.code!=='string'||typeof f.mappings!=='string')
   throw Error('Invalid compiled userscript file.');
  if(typeof decodeManagedTsMappings!=='function')throw Error('Userscript source map support is unavailable.');
  decodeManagedTsMappings(f.mappings,f.code,sources.get(f.path));
  const row={path:f.path,code:f.code,mappings:f.mappings};
  if(modules){
   if(!Array.isArray(f.imports))throw Error('Invalid compiled module imports.');
   const specifiers=new Set();
   row.imports=f.imports.map(dependency=>{
    if(!exactManagedObject(dependency,['specifier','path'])||typeof dependency.specifier!=='string'||
        !/^\.\.?\/[a-zA-Z0-9._/-]+$/.test(dependency.specifier)||
        !sources.has(dependency.path)||specifiers.has(dependency.specifier))throw Error('Invalid compiled local module dependency.');
    specifiers.add(dependency.specifier);
    return {specifier:dependency.specifier,path:dependency.path};
   });
  }
  emitted.set(f.path,row);
 }
 return {version:output.version,compiler:output.compiler,files:[...sources.keys()].map(path=>emitted.get(path))};
}
async function prepareManagedArtifact(pkg,sourceSHA,compiled,author){
 if(compiled===undefined){
  const typed=pkg.files.some(f=>isManagedTypeFile(f.path));
  if(!author){
   if(typed)throw Error('Save the TypeScript package to generate its compiled artifact before enabling it.');
   return undefined;
  }
  if(!typed&&(typeof managedPackageMayUseCompiler!=='function'||!managedPackageMayUseCompiler(pkg)))return undefined;
  if(typeof compileManagedTypescript!=='function')throw Error('Userscript authoring is unavailable in this extension.');
  const output=await compileManagedTypescript(pkg);
  if(output===null&&!typed)return undefined;
  const emitted=normalizeManagedArtifact(pkg,output);
  const payload={...emitted,sourceSHA};
  return {...payload,sha256:await managedDigest(payload)};
 }
 if(!exactManagedObject(compiled,['version','compiler','files','sourceSHA','sha256'])||
    compiled.sourceSHA!==sourceSHA||typeof compiled.sha256!=='string'||!MANAGED_HASH.test(compiled.sha256))
  throw Error('Compiled userscript does not match this saved source revision.');
 const emitted=normalizeManagedArtifact(pkg,{version:compiled.version,compiler:compiled.compiler,files:compiled.files});
 const payload={...emitted,sourceSHA};
 if(await managedDigest(payload)!==compiled.sha256)throw Error('Compiled userscript artifact verification failed.');
 return {...payload,sha256:compiled.sha256};
}


const managedLineCount=value=>value.split(/\r\n|[\n\r\u2028\u2029]/).length;
function managedCompositeMap(debug){
 if(!debug.sections.some(f=>f.mappings!==undefined))return '';
 const root=debug.url.slice(0,-3)+'/';
 const sections=debug.sections.map(f=>({
  offset:{line:f.start-1,column:0},
  // Do not embed sourcesContent: TypeScript source (including erased
  // comments and declarations) stays in the extension's own editor.
  // An unmapped JS section prevents adjacent TS files claiming its lines.
  map:{version:3,sources:f.mappings===undefined?[]:[root+f.path],names:[],mappings:f.mappings??'A'},
 }));
 const end=debug.sections.at(-1);
 sections.push({offset:{line:end.start+end.lines-1,column:0},map:{version:3,sources:[],names:[],mappings:'A'}});
 return '\n//# sourceMappingURL=data:application/json;base64,'+btoa(JSON.stringify({version:3,file:debug.url,sections}));
}
// Optional reactive settings adapter. It adds no extension privileges and
// leaves ordinary packages' generated runtime byte-for-byte unchanged.
function managedLocalSpeechFactory(factory,capability){
 return (api,preflight)=>{
  if(preflight===true)return factory(api,true);
  const runtime=globalThis.chrome?.runtime;
  if(typeof runtime?.sendMessage!=='function')throw Error('Local speech messaging is unavailable.');
  const send=runtime.sendMessage.bind(runtime);
  async function request(input){
   if(api.signal.aborted)throw Error('Userscript has been unloaded.');
   const active=globalThis[Symbol.for('codex.bridge.package-lifecycle.1')]?.get(api.id)?.active;
   if(!active||active.context.signal!==api.signal)throw Error('Userscript revision is not active.');
   const response=await send({type:'platform-userscript-local-speech',id:api.id,capability,sha256:active.definition.sha256,input});
   if(api.signal.aborted)throw Error('Userscript has been unloaded.');
   if(!response?.value)throw Error(response?.error||'Local speech unavailable.');
   return response.value;
  }
  const scoped=Object.freeze({...api,async localSpeechDetailed(input){
   const value=await request(input);
   if(typeof value.audio!=='string')throw Error('Invalid audio response.');
   return {wav:Uint8Array.from(atob(value.audio),c=>c.charCodeAt(0)).buffer,state:value.state};
  },async localSpeech(input){
   const value=await request(input);
   if(typeof value.audio!=='string')throw Error('Invalid audio response.');
   return Uint8Array.from(atob(value.audio),c=>c.charCodeAt(0)).buffer;
  },async localSpeechModels(){
   const value=await request({op:'models'});
   if(!Array.isArray(value.data))throw Error('Invalid local model response.');
   return value;
  }});
  const hooks=factory(scoped,false);
  const bind=fn=>typeof fn==='function'?()=>fn(scoped):fn;
  return {load:bind(hooks.load),unload:bind(hooks.unload),canUnload:bind(hooks.canUnload)};
 };
}
function managedWritableSettingsFactory(factory,capability){
 return (api,preflight)=>{
  if(preflight===true)return factory(api,true);
  const runtime=globalThis.chrome?.runtime;
  if(typeof runtime?.sendMessage!=='function')throw Error('Userscript settings messaging is unavailable.');
  const send=runtime.sendMessage.bind(runtime);
  const scoped=Object.freeze({...api,async saveSettings(settings){
   if(api.signal.aborted)throw Error('Userscript has been unloaded.');
   const active=globalThis[Symbol.for('codex.bridge.package-lifecycle.1')]?.get(api.id)?.active;
   if(!active||active.context.signal!==api.signal)throw Error('Userscript revision is not active.');
   const prior=active.definition.sha256;
   const result=await send({type:'platform-userscript-settings',id:api.id,capability,sha256:prior,settings});
   if(!result||!result.value)throw Error(result?.error||'Could not save userscript settings.');
   const slot=globalThis[Symbol.for('codex.bridge.package-lifecycle.1')]?.get(api.id);
   const owner=globalThis[Symbol.for('control.userscript.settings.'+api.id)];
   if(slot?.active===active&&active.definition.sha256===prior&&result.value.sha256!==prior&&owner?.signal===api.signal){
    const apply=slot.tail.then(async()=>{
     if(slot.active!==active||active.definition.sha256!==prior)return;
     const source=JSON.stringify(settings,null,2)+'\n';
     if(await owner.update(source)){
      active.definition.assets['ui/settings.json']=source;
      active.definition.sha256=result.value.sha256;
     }
    });
    slot.tail=apply.catch(()=>{});
    await apply;
   }
   return result.value;
  }});
  const hooks=factory(scoped,false);
  const bind=fn=>typeof fn==='function'?()=>fn(scoped):fn;
  return {load:bind(hooks.load),unload:bind(hooks.unload),canUnload:bind(hooks.canUnload)};
 };
}
function managedSettingsFactory(factory){
 return (api,preflight)=>{
  if(preflight===true)return factory(api,true);
  const key=Symbol.for('control.userscript.settings.'+api.id);
  const listeners=new Set();
  let settings=api.readFile('ui/settings.json');
  const owner={
   signal:api.signal,
   async update(next){
    if(!listeners.size)return false;
    const old=settings;
    settings=next;
    try{
     const value=JSON.parse(next),previous=JSON.parse(old);
     for(const listener of listeners)await listener(value,previous);
     return true;
    }catch(error){settings=old;throw error;}
   }
  };
  const scoped=Object.freeze({...api,
   readFile:path=>path==='ui/settings.json'?settings:api.readFile(path),
   onSettingsChanged(listener){
    if(typeof listener!=='function'||api.signal.aborted)throw Error('Invalid settings listener.');
    listeners.add(listener);
    return ()=>listeners.delete(listener);
   }
  });
  const hooks=factory(scoped,false);
  globalThis[key]=owner;
  api.defer(()=>{listeners.clear();if(globalThis[key]===owner)delete globalThis[key];});
  const bind=fn=>typeof fn==='function'?()=>fn(scoped):fn;
  return {load:bind(hooks.load),unload:bind(hooks.unload),canUnload:bind(hooks.canUnload)};
 };
}
async function managedSettingsUpdate({id,origin,previousSHA,sha256,settings}){
 const error=state=>({ok:false,state,requiresReload:true});
 if(location.origin!==origin)return error('wrong_origin');
 const slot=globalThis[Symbol.for('codex.bridge.package-lifecycle.1')]?.get(id);
 if(!slot)return error('no_runtime');
 const run=async()=>{
  const active=slot.active,owner=globalThis[Symbol.for('control.userscript.settings.'+id)];
  if(!active||active.definition.sha256!==previousSHA||slot.undo||slot.residual?.blocked||
     active.context.signal.aborted||!owner||owner.signal!==active.context.signal)return error('stale_revision');
  if(typeof settings!=='string'||settings.length>131072)return error('invalid_payload');
  try{
   if(!await owner.update(settings))return error('reload_required');
   active.definition.assets['ui/settings.json']=settings;
   active.definition.sha256=sha256;
   return {ok:true,state:'settings_updated',sha256};
  }catch{return error('load_failed');}
 };
 const operation=slot.tail.then(run);
 slot.tail=operation.catch(()=>{});
 return operation;
}
// Called only after the registry proves presentation-only equivalence for
// the exact loaded hash. No hooks, reactive settings, assets or code change.
async function managedUIRevisionUpdate({id,origin,previousSHA,sha256}){
 const error=state=>({ok:false,state,requiresReload:true});
 if(location.origin!==origin)return error('wrong_origin');
 const slot=globalThis[Symbol.for('codex.bridge.package-lifecycle.1')]?.get(id);
 if(!slot)return error('no_runtime');
 const run=()=>{
  const active=slot.active;
  if(!active||active.context.signal.aborted||slot.undo||slot.residual||slot.blocked)
   return error('stale_revision');
  if(active.definition.sha256===sha256)return {ok:true,state:'unchanged',sha256};
  if(active.definition.sha256!==previousSHA)return error('stale_revision');
  active.definition.sha256=sha256;
  return {ok:true,state:'ui_revision_updated',sha256};
 };
 const operation=slot.tail.then(run);
 slot.tail=operation.catch(()=>{});
 return operation;
}
// Automatic updates are more conservative than explicit Reload. Keep the
// ordinary generated runtime unchanged for existing browser registrations.
async function managedSafeReplace(requested,factory,runtime){
 const {id,origin,previousSHA,sha256}=requested;
 const unavailable=(state,extra={})=>({ok:false,state,requiresReload:true,...extra});
 if(location.origin!==origin)return unavailable('wrong_origin');
 const slot=globalThis[Symbol.for('codex.bridge.package-lifecycle.1')]?.get(id);
 if(!slot)return {ok:true,state:'unchanged',sha256:null};
 const before=slot.tail;
 await before;
 if(slot.tail!==before||slot.undo||slot.residual)return unavailable('busy');
 const active=slot.active;
 if(!active)return {ok:true,state:'unchanged',sha256:null};
 if(active.definition.sha256===sha256)return {ok:true,state:'unchanged',sha256};
 if(active.definition.sha256!==previousSHA)return unavailable('stale_revision');
 // Verify the candidate's lexical lifecycle before touching the old copy.
 try{factory(undefined,true);}catch{return unavailable('invalid_entry');}
 // retire checks the exact old revision and calls canUnload again. If
 // unload/cleanup fails, never start the new code on top of old effects.
 const retiring=runtime({...requested,op:'retire'},null),retireTail=slot.tail;
 const retired=await retiring;
 if(!retired.ok||retired.requiresReload||retired.state!=='unloaded')return retired;
 if(slot.tail!==retireTail||slot.active||slot.undo||slot.residual)
  return unavailable('busy');
 const loaded=await runtime({...requested,op:'load'},factory);
 if(!loaded.ok||loaded.sha256!==sha256||loaded.requiresReload)
  return unavailable(loaded.state??'load_failed');
 return {...loaded,state:'replaced'};
}
function managedLifecycleCode(payload,op,opts={}){
 const definition=payload.lifecycle, safe=op==='autoReplace',applies=op==='load'||op==='replace'||op==='reload'||safe;
 const head='('+(safe?managedSafeReplace:managedPageRuntime).toString()+')(';
 const isolated=payload.script.world==='USER_SCRIPT',origins=definition.origins;
 const globalScope=definition.origin===ALL_WEBSITES;
 const sites=origins??[definition.origin],wildcard=sites.some(site=>site.includes('*'));
 const actual=opts.origin, dynamic=(globalScope||origins!==undefined||wildcard)&&actual===undefined;
 if(actual!==undefined&&(globalScope?!globalWebOrigin(actual):!sites.some(site=>managedSiteMatches(site,actual))))
  throw Error('The page is outside this userscript’s allowed websites.');
 const stringify=value=>JSON.stringify(value).replace(/[\u2028\u2029]/g,ch=>ch==='\u2028'?'\\u2028':'\\u2029');
 // Null-prototype literals make the loaded-origin lookup independent of page
 // prototypes, including for unexpected ports matched by Chromium.
 const originLookup=values=>'({__proto__:null,...'+stringify(Object.fromEntries(values))+'})[globalThis.location.origin]';
 const capability=origins===undefined?definition.storageCapability:definition.storageCapabilities?.[actual];
 if(isolated?(payload.script.worldId!==payload.script.id||
    (dynamic&&!globalScope?!definition.storageCapabilities:typeof capability!=='string'||!MANAGED_STORAGE_CAPABILITY.test(capability))):
    definition.storageCapability!==undefined||definition.storageCapabilities!==undefined)
  throw Error('Userscript execution world does not match its private storage scope.');
 if(op==='uiRevision'){
  if(!actual||!MANAGED_HASH.test(opts.previousSHA??''))throw Error('UI revision needs an exact previous revision.');
  return '('+managedUIRevisionUpdate.toString()+')('+stringify({id:payload.script.id,origin:actual,previousSHA:opts.previousSHA,sha256:payload.sha256})+');';
 }
 if(op==='settings'){
  if(!definition.reactiveSettings||!actual||!opts.previousSHA)throw Error('This package does not support reactive settings.');
  return '('+managedSettingsUpdate.toString()+')('+stringify({id:payload.script.id,origin:actual,previousSHA:opts.previousSHA,sha256:payload.sha256,settings:definition.assets['ui/settings.json']})+');';
 }
 const reactive=applies&&definition.reactiveSettings;
 const writable=applies&&isolated&&definition.writableSettings;
 const privateStorage=applies&&isolated&&!globalScope;
 const localSpeech=applies&&isolated&&definition.assets['local-speech.json']==='true'&&opts.testCapability===undefined;
 const testing=opts.testCapability!==undefined;
 if(testing&&(!actual||typeof opts.testCapability!=='string'||!/^[a-f0-9]{64}$/.test(opts.testCapability)))throw Error('Invalid test execution scope.');
 // Only temporary instances use the test storage channel. Keep saved
 // production registrations byte-for-byte identical across this update.
 const storageFactory=managedStorageFactory.toString();
 const settingsFactory=managedWritableSettingsFactory.toString();
 const adapter=(reactive?'('+managedSettingsFactory.toString()+')(':'')+
  (writable?'('+(testing?settingsFactory.replaceAll('platform-userscript-settings','control-test-settings'):settingsFactory)+')(':'')+
  (privateStorage?'('+(testing?storageFactory.replaceAll('platform-userscript-storage','control-test-storage'):storageFactory)+')(':'')+
  (localSpeech?'('+managedLocalSpeechFactory.toString()+')(':'');
 const base=managedLineCount(head+adapter);
 const url='codex-bridge://managed/'+payload.script.id+'/'+payload.sha256+'.js';
 const debug=applies?{url,sections:definition.sections.map(f=>({
  path:f.path,start:base+f.offset,lines:f.lines,...(f.mappings!==undefined?{mappings:f.mappings}:{})
 }))}:undefined;
 const request={id:payload.script.id,sha256:payload.sha256,origin:actual??definition.origin,op,
   ...(opts.transaction?{transaction:opts.transaction}:{}),
   ...(opts.previousSHA?{previousSHA:opts.previousSHA}:{}),
   ...(opts.force===true?{force:true}:{}),
   ...(applies?{assets:definition.assets,debug}:{})};
 const token=testing?JSON.stringify(opts.testCapability):isolated&&dynamic&&!globalScope?originLookup(origins.map(origin=>[origin,definition.storageCapabilities[origin]])):JSON.stringify(capability);
 const storageArgs=','+token+')';
 const factory=applies?adapter+definition.factory+(localSpeech?storageArgs:'')+(privateStorage?storageArgs:'')+(writable?storageArgs:'')+(reactive?')':''):'null';
 const serialized=stringify(request);
 const wildcardOrigin=wildcard?'('+stringify(sites)+'.some(site=>('+managedSiteMatches.toString().replace(/\n\s*/g,' ')+')(site,globalThis.location.origin))?globalThis.location.origin:null)':null;
 const json=dynamic?'({...'+serialized+',origin:'+(globalScope?'(["http:","https:"].includes(globalThis.location.protocol)?globalThis.location.origin:null)':wildcardOrigin??originLookup(origins.map(origin=>[origin,origin])))+'})':serialized;
 const map=debug?(definition.sourceMapURL??=managedCompositeMap(debug)):'';
 return head+json+','+factory+(safe?','+managedPageRuntime.toString():'')+');\n//# sourceURL='+url+map;
}
// This linker is serialized inside module packages only. Every module body
// is a compiled lexical function. Static paths were resolved during authoring;
// a managed module may also request a native dynamic import at runtime.
function managedModuleGraph(entry,definitions){
 const table=new Map(),readOnly={set:()=>false,defineProperty:()=>false,deleteProperty:()=>false,
  setPrototypeOf:()=>false,preventExtensions:()=>false};
 for(const [path,imports,body] of definitions){
  const values=Object.create(null);
  table.set(path,{path,imports,body,values,namespace:new Proxy(values,readOnly),watchers:[],state:0});
 }
 const entryModule=table.get(entry),reachable=[];
 function link(module){
  if(!module)throw Error('A compiled local module is unavailable.');
  if(module.declaration)return;
  const register=(specifiers,declare)=>{
   if(module.declaration||typeof declare!=='function'||specifiers.length!==module.imports.length||
      !specifiers.every((specifier,i)=>specifier===module.imports[i][0]))throw Error('Invalid local module registration.');
   module.declaration=declare;
  };
  module.body(Object.freeze({register}));
  if(!module.declaration)throw Error('Compiled local module did not register.');
  module.deps=module.imports.map(([,path])=>table.get(path));
  reachable.push(module);
  for(const dep of module.deps)link(dep);
 }
 link(entryModule);
 for(const module of reachable){
  const publish=(name,value)=>{
   let changed=false;
   const set=(key,next)=>{
    if(!Object.hasOwn(module.values,key)||!Object.is(module.values[key],next)){
     module.values[key]=next;changed=true;
    }
   };
   if(typeof name==='string')set(name,value);
   else if(name&&typeof name==='object')for(const key of Object.keys(name))set(key,name[key]);
   if(changed)for(const update of module.watchers)update(module.namespace);
   return typeof name==='string'?value:name;
  };
  const linked=module.declaration(publish,Object.freeze({__proto__:null,import:specifier=>import(specifier)}));
  if(!Array.isArray(linked?.setters)||linked.setters.length!==module.deps.length||typeof linked.execute!=='function')
   throw Error('Compiled local module has invalid imports or body.');
  module.setters=linked.setters;module.execute=linked.execute;
 }
 for(const module of reachable)for(let i=0;i<module.deps.length;i++){
  const dep=module.deps[i],update=module.setters[i];
  if(typeof update==='function'){
   dep.watchers.push(update);
   update(dep.namespace);
  }
 }
 function execute(module){
  if(module.state)return;
  module.state=1;
  for(const dep of module.deps)execute(dep);
  const run=module.execute;
  const value=run();
  if(value&&typeof value.then==='function')throw Error('Managed local modules cannot execute asynchronously.');
  module.state=2;
 }
 execute(entryModule);
 const {load,unload,canUnload}=entryModule.namespace;
 return {load:typeof load==='function'?load:null,unload:typeof unload==='function'?unload:null,canUnload};
}
function managedLocalModuleGraph(entry,definitions){
 const table=new Map(definitions.map(([path,imports,body])=>[path,{imports:new Map(imports),body,exports:{},state:0}]));
 function execute(path){
  const record=table.get(path);
  if(!record)throw Error('A compiled local module is unavailable.');
  if(record.state)return record.exports;
  record.state=1;
  const require=specifier=>{
   const dependency=record.imports.get(specifier);
   if(dependency===undefined)throw Error('Undeclared local module dependency.');
   return execute(dependency);
  };
  // No native require, filesystem or extension capabilities are exposed.
  // The transform supplies live export updates/getters for imported bindings.
  record.body(record.exports,require);
  record.state=2;
  return record.exports;
 }
 const {load,unload,canUnload}=execute(entry);
 return {load:typeof load==='function'?load:null,unload:typeof unload==='function'?unload:null,canUnload};
}
async function prepareManagedPackage(input,expectedSHA,artifact,{author=false,storageCapability,storageCapabilities}={}){
 const pkg=normalizeManagedPackage(input);
 if(author&&typeof BrowserPolicy!=='undefined')BrowserPolicy.compile(pkg);
 const isolated=pkg.world==='isolated',origins=pkg.origins;
 const validCapability=value=>typeof value==='string'&&MANAGED_STORAGE_CAPABILITY.test(value);
 if(isolated&&(origins!==undefined?
    storageCapability!==undefined||!exactManagedObject(storageCapabilities,origins)||
      !origins.every(origin=>validCapability(storageCapabilities[origin])):
    storageCapabilities!==undefined||!validCapability(storageCapability)))
  throw Error('An isolated userscript requires its private storage scope.');
 if(!isolated&&(storageCapability!==undefined||storageCapabilities!==undefined))
  throw Error('Page userscripts cannot receive an isolated storage capability.');
 const sha256=await managedDigest(pkg);
 if(expectedSHA!==undefined&&(typeof expectedSHA!=='string'||!MANAGED_HASH.test(expectedSHA)||sha256!==expectedSHA))
  throw Error('Userscript package SHA-256 verification failed.');
 const compiled=await prepareManagedArtifact(pkg,sha256,artifact,author);
 const id='codex-'+(await managedDigest([pkg.origin,pkg.namespace,pkg.name])).slice(0,40);
 const rendered=new Map(compiled?.files.map(file=>[file.path,file])||[]);
 const declaration=[],sections=[],assets=Object.create(null);
 const commonJS=compiled?.version===3;
 const modules=commonJS||compiled?.version===2;
 // Avoid resolving lifecycle names to pre-existing globals in the page.
 const head=modules
  ?'((__codexLink)=>(api,__codexPreflight)=>{\n"use strict";\nif(__codexPreflight===true)return;\n'+
   'return __codexLink('+JSON.stringify(pkg.entry)+',[\n'
  :'((__codexMissingUnload)=>{const load=void 0,unload=__codexMissingUnload,canUnload=void 0;'+
  'return (api,__codexPreflight)=>{\n"use strict";\n'+
  'if(__codexPreflight===true){try{if(unload===__codexMissingUnload)throw Error("The entry must define unload().");}'+
  'catch(error){if(!(error instanceof ReferenceError))throw error;}return;}\n';
 let offset=managedLineCount(head)-1;
 for(const {path,source} of pkg.files){
  if(isManagedExecutable(path)){
   const emitted=rendered.get(path),code=emitted?.code??source,lines=managedLineCount(code);
   sections.push({path,offset:offset+1,lines,...(emitted?{mappings:emitted.mappings}:{})});
   const prefix=modules?'['+JSON.stringify(path)+','+JSON.stringify(emitted.imports.map(row=>[row.specifier,row.path]))+','+(commonJS?'(exports,require)':'System')+'=>{\n':'// '+path+'\n';
   declaration.push(prefix+code+(modules?'\n}],\n':'\n;\n'));
   offset+=lines+2;
  }else if(!isManagedTypeFile(path)&&!MANAGED_UI_ASSETS.has(path))assets[path]=source;
 }
 const factory=head+declaration.join('')+(modules?']);\n})('+(commonJS?managedLocalModuleGraph:managedModuleGraph).toString()+')':
  '\nreturn {load:typeof load==="function"?load:null,unload:typeof unload==="function"?unload:null,canUnload};\n};})(Symbol())');
 const script={id,...(pkg.origin===ALL_WEBSITES?{matches:[...ALL_WEB_MATCHES]}:managedRegistrationPatterns(origins??[pkg.origin])),allFrames:pkg.allFrames,runAt:pkg.runAt,
  world:isolated?'USER_SCRIPT':'MAIN',...(isolated?{worldId:id}:{}),js:[]};
 if(script.includeGlobs)managedScriptScopes.set(script,origins??[pkg.origin]);
 const payload={name:pkg.name,namespace:pkg.namespace,sha256,bytes:new TextEncoder().encode(JSON.stringify(pkg)).byteLength,
   package:pkg,script,lifecycle:{origin:pkg.origin,assets,factory,sections,...(managedUILayout(pkg).popup.reactiveSettings?{reactiveSettings:true}:{}),...(managedUILayout(pkg).popup.writableSettings?{writableSettings:true}:{}),...(origins?{origins}:{}),
    ...(isolated?(origins?{storageCapabilities}:{storageCapability}):{})},...(compiled?{compiled}:{})};
 script.js=[{code:managedLifecycleCode(payload,'load')}];
 return payload;
}
