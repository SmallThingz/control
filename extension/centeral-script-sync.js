'use strict';
// Private own-account Control sync. The authenticated native host invokes the
// separately packaged Centeral helper; no GitHub credentials or raw storage.
const CENTERAL_SYNC_KEY='control.centeral.scripts.v1', CENTERAL_SYNC_ALARM='control.centeral.scripts.refresh';
const CENTERAL_CHUNK=49152, CENTERAL_ENCODER=new TextEncoder(), CENTERAL_DECODER=new TextDecoder('utf-8',{fatal:true});
const centralBytes=text=>CENTERAL_ENCODER.encode(text);
const centralBase64=bytes=>btoa(String.fromCharCode(...bytes));
const centralUnbase64=text=>Uint8Array.from(atob(text),c=>c.charCodeAt(0));
const centralSame=(a,b)=>sameScriptCatalog(a,b);
const centralOwner=id=>typeof id==='string'&&/^[a-f0-9]{64}$/.test(id);
async function centralBlob(bytes){
 if(!bytes.length||bytes.length>64*1024*1024)throw Error('Portable script size exceeds supported sync payload.');
 return {sha256:await scriptSHA(bytes),bytes:bytes.length,parts:Math.ceil(bytes.length/CENTERAL_CHUNK)};
}
function centralBlobEqual(a,b){return !!a&&!!b&&a.sha256===b.sha256&&a.bytes===b.bytes&&a.parts===b.parts;}
function centralProjectionEqual(a,b){return centralSame(a,b);}
function centralSettingName(key){
 const name=key.slice(key.lastIndexOf('/')+1);
 if(!/^(?:[a-f0-9]{2})+$/.test(name))throw Error('Invalid portable setting key.');
 return CENTERAL_DECODER.decode(Uint8Array.from(name.match(/../g),x=>parseInt(x,16)));
}
async function createCentralProjection(managed,plan){
 const [rows,autoRun]=await managed.syncRecords();
 const packaged=new Map([...rows].filter(([,row])=>!!row.payload.package));
 const snapshot=await scriptSnapshot(packaged,autoRun,null);
 const records=Object.create(null),payloads=new Map();let excluded=rows.size-packaged.size;
 records.auto_run={kind:'auto_run',value:autoRun};
 for(const row of snapshot.catalog.scripts){
  const current=rows.get(row.id);if(!current)throw Error('Userscripts changed. Retry sync.');
  const bytes=centralBytes(JSON.stringify({id:row.id,package:row.package,assets:row.assets,factory:row.factory}));
  const reference=await centralBlob(bytes);
  records['script/'+row.id+'/package']={kind:'package',value:reference};
  records['script/'+row.id+'/enabled']={kind:'enabled',value:row.enabled};
  payloads.set(reference.sha256,bytes);
  const settings=managedUISettings(current.payload.package);
  const projected=await plan({op:'settings',id:row.id,settings});
  Object.assign(records,projected.records);excluded+=projected.excluded;
  for(const [hash,text] of Object.entries(projected.blobs))payloads.set(hash,centralBytes(text));
 }
 return {records,payloads,excluded,rows};
}

function createCenteralScriptSync({managed,storage,alarms,serialize,admit,native,pauseLegacy}){
 let timer=null,running=false,changedDuringSync=false;
 const readState=async()=>(await storage.get(CENTERAL_SYNC_KEY))[CENTERAL_SYNC_KEY];
 const save=state=>storage.set({[CENTERAL_SYNC_KEY]:state});
 const plan=request=>native({op:'plan',request});
 async function readValue(key){
  const value=await native({op:'read',key});
  if(value.kind!=='value'||typeof value.found!=='boolean'||typeof value.data!=='string')throw Error('Invalid Centeral read.');
  return value.found?centralUnbase64(value.data):null;
 }
 async function readBlob(writer,reference){
  if(!centralOwner(writer)||!reference||!centralOwner(reference.sha256)||!Number.isSafeInteger(reference.bytes)||
     reference.bytes<1||reference.bytes>64*1024*1024||reference.parts!==Math.ceil(reference.bytes/CENTERAL_CHUNK))
   throw Error('Invalid portable payload.');
  const bytes=new Uint8Array(reference.bytes);
  for(let i=0;i<reference.parts;i++){
   const chunk=await readValue('writer/'+writer+'/blob/'+reference.sha256+'/'+i);
   if(!chunk||chunk.length!==Math.min(CENTERAL_CHUNK,bytes.length-i*CENTERAL_CHUNK))throw Error('Centeral payload pending.');
   bytes.set(chunk,i*CENTERAL_CHUNK);
  }
  if(await scriptSHA(bytes)!==reference.sha256)throw Error('Centeral payload changed.');
  return bytes;
 }
 async function readWriter(account,writer,previous){
  const bytes=await readValue('writer/'+writer+'/index');
  if(bytes===null)return previous??null; // absence is never a tombstone
  const headText=CENTERAL_DECODER.decode(bytes);
  if(previous?.head===headText)return previous;
  const head=await plan({op:'decode_head',account,writer,text:headText});
  const index=head.body.kind==='inline'?head.body.value:
   await plan({op:'open_index',head,text:CENTERAL_DECODER.decode(await readBlob(writer,head.body.value))});
  if(previous)await plan({op:'accept_index',previous:previous.index,next:index});
  return {head:headText,index};
 }
 async function getWriters(binding,state){
  const writers={...(state.writers||{})};
  for(const writer of binding.active_devices){
   const current=await readWriter(binding.account,writer,writers[writer]);
   if(current)writers[writer]=current;
  }
  return writers;
 }
 async function write(key,bytes){
  const result=await native({op:'write',key,data:centralBase64(bytes)});
  if(result.kind!=='written'||result.status!=='applied')throw Error('Centeral write requires reconciliation.');
 }
 function stagedBlob(writes,writer,reference,bytes){
  if(!bytes||bytes.length!==reference.bytes)throw Error('Portable local payload changed.');
  for(let i=0;i<reference.parts;i++)
   writes.push({key:'writer/'+writer+'/blob/'+reference.sha256+'/'+i,
    data:centralBase64(bytes.subarray(i*CENTERAL_CHUNK,(i+1)*CENTERAL_CHUNK))});
 }
 async function stagePending(state,index,previous,projection){
  const writes=[],added=new Set();
  for(const [key,entry] of Object.entries(index.records)){
   const value=entry.value;
   if(!['package','setting_blob'].includes(value.kind))continue;
   const reference=value.value;
   if(centralBlobEqual(previous?.records[key]?.value?.value,reference)||added.has(reference.sha256))continue;
   stagedBlob(writes,index.writer,reference,projection.payloads.get(reference.sha256));added.add(reference.sha256);
  }
  const encoded=await plan({op:'encode_index',index});
  if(encoded.blob!==null){const bytes=centralBytes(encoded.blob),reference=await centralBlob(bytes);stagedBlob(writes,index.writer,reference,bytes);}
  writes.push({key:'writer/'+index.writer+'/index',data:centralBase64(centralBytes(encoded.head))});
  const pending={index,head:encoded.head,writes};
  await save({...state,pending}); // exact original receipt before any dispatch
  return pending;
 }
 async function applyRemote(merged,binding,projection,previous,priorRefs){
  const resolved=key=>merged[key]?.value;
  let conflicts=Object.values(merged).filter(r=>r.value===null).length;
  const blocked=new Set(),appliedRefs={...priorRefs};let rows=projection.rows;
  async function payload(key,reference){
   for(const candidate of merged[key]?.resolution?.candidates||[]){
    if(!binding.active_devices.includes(candidate.writer)||!centralBlobEqual(candidate.entry.value.value,reference))continue;
    return readBlob(candidate.writer,reference);
   }
   throw Error('Centeral payload pending.');
  }
  const ids=new Set(Object.keys(merged).filter(k=>/^script\/codex-[a-f0-9]{40}\/package$/.test(k)).map(k=>k.split('/')[1]));
  for(const id of ids){
   const key='script/'+id+'/package',record=resolved(key);
   if(record?.kind!=='package')continue; // no implicit deletion, retain conflicts
   let current=rows.get(id);
   const local=projection.records[key];
   const changedLocally=previous&&local&&!centralProjectionEqual(previous[key],local);
   if(changedLocally&&!centralBlobEqual(local.value,record.value)){conflicts++;blocked.add(key);continue;}
   const settingsPrefix='script/'+id+'/setting/';
   const currentSettings=current?managedUISettings(current.payload.package):{};
   const settings={...currentSettings};let settingsChanged=false;
   for(const settingKey of Object.keys(merged).filter(k=>k.startsWith(settingsPrefix))){
    const value=resolved(settingKey);if(!value)continue;
    const local=projection.records[settingKey];
    if(previous&&local&&!centralProjectionEqual(previous[settingKey],local)&&!centralProjectionEqual(local,value)){conflicts++;blocked.add(settingKey);continue;}
    if(centralProjectionEqual(local,value))continue;
    let portable;
    if(value.kind==='setting')portable=value.value;
    else if(value.kind==='setting_blob'){
     const text=CENTERAL_DECODER.decode(await payload(settingKey,value.value));
     portable=(await plan({op:'read_setting_blob',reference:value.value,text})).value;
    }else continue; // deletion requires explicit review
    const name=centralSettingName(settingKey);
    if(!Object.hasOwn(settings,name)||!centralSame(settings[name],portable)){settings[name]=portable;settingsChanged=true;}
   }
   const remembered=appliedRefs[id];
   const sameDefinition=centralBlobEqual(local?.value,record.value)||
    (remembered&&centralBlobEqual(remembered.remote,record.value)&&centralBlobEqual(remembered.local,local?.value));
   if(!current||!sameDefinition){
    // A definition received from another device is never a live revision
    // update. Preserve enabled local code until the user explicitly retires
    // and reviews it; newly imported code starts disabled.
    if(current?.enabled){conflicts++;blocked.add(key);continue;}
    const row=JSON.parse(CENTERAL_DECODER.decode(await payload(key,record.value)));
    if(row.id!==id||!row.package?.files)throw Error('Portable script identity changed.');
    const normalized=normalizeManagedPackage(row.package);
    if(await userscriptSiteID(normalized.origin,normalized.namespace,normalized.name)!==id)throw Error('Portable script identity changed.');
    const pkg={...normalized,files:row.package.files.map(file=>file.path===MANAGED_UI_SETTINGS?{...file,source:JSON.stringify(settings,null,2)+'\n'}:file)};
    // Existing registry owns validation, compilation, exact previous revision,
    // permission checks, live retirement and rollback. Never bypass it.
    await managed.portableSaveDefinition(id,current?.payload.sha256??null,pkg);
    [rows]=await managed.syncRecords();current=rows.get(id);
    if(!current)throw Error('Portable script registration changed.');
   }else if(settingsChanged&&current){
    await managed.portableSaveSettings(id,current.payload.sha256,settings);
    [rows]=await managed.syncRecords();current=rows.get(id);
   }
   // Enabled/global values are portable preferences, not runtime
   // authorization. Import never grants site access, enables a new definition,
   // changes global auto-run, or executes a live script.
  }
  return {conflicts,blocked,appliedRefs};
 }
 async function conflictReceipt(key,resolution){return scriptSHA(centralBytes(JSON.stringify({key,resolution})));}
 async function conflictSummaries(merged){
  const results=[];
  for(const [key,row] of Object.entries(merged))if(row.value===null)
   results.push({key,receipt:await conflictReceipt(key,row.resolution),candidates:row.resolution.candidates.map(c=>({writer:c.writer,value:c.entry.value}))});
  return results;
 }
 function retainedCandidate(state,receipt,candidate){
  return state.conflictHistory?.[receipt]?.candidates?.find(row=>row.writer===candidate.writer&&centralSame(row.entry,candidate.entry));
 }
 async function retainedBody(state,receipt,candidate,binding){
  const value=candidate.entry.value;
  if(!['package','setting_blob'].includes(value.kind))return null;
  const cached=retainedCandidate(state,receipt,candidate);
  if(Array.isArray(cached?.chunks)){
   const reference=value.value,bytes=new Uint8Array(reference.bytes);let offset=0;
   for(const chunk of cached.chunks){
    const raw=centralUnbase64(chunk);
    if(raw.length!==Math.min(CENTERAL_CHUNK,bytes.length-offset))throw Error('Retained conflict payload invalid.');
    bytes.set(raw,offset);offset+=raw.length;
   }
   if(offset!==bytes.length||await scriptSHA(bytes)!==reference.sha256)throw Error('Retained conflict payload invalid.');
   return bytes;
  }
  if(!binding.active_devices.includes(candidate.writer))throw Error('Retained conflict version unavailable.');
  return readBlob(candidate.writer,value.value);
 }
 async function archiveConflicts(state,binding,merged){
  let changed=false;const history={...state.conflictHistory};
  for(const [key,row] of Object.entries(merged)){
   if(row.value!==null)continue;
   const receipt=await conflictReceipt(key,row.resolution),original=history[receipt];
   const candidates=[];
   for(const candidate of row.resolution.candidates){
    const prior=retainedCandidate(state,receipt,candidate);
    if(prior&&Array.isArray(prior.chunks)){candidates.push(prior);continue;}
    const value=candidate.entry.value;let chunks=[];
    if(['package','setting_blob'].includes(value.kind)){
     try{
      const bytes=await retainedBody(state,receipt,candidate,binding);
      for(let at=0;at<bytes.length;at+=CENTERAL_CHUNK)chunks.push(centralBase64(bytes.subarray(at,at+CENTERAL_CHUNK)));
     }catch{chunks=null;}
    }
    candidates.push({writer:candidate.writer,entry:candidate.entry,chunks});
   }
   const record={key,candidates};
   if(!centralSame(original,record)){history[receipt]=record;changed=true;}
  }
  if(!changed)return state;
  const next={...state,conflictHistory:history};
  await save(next); // conflict-only durability; ordinary sync adds no archive write
  return next;
 }
 async function reviewConflict(key,receipt){
  const state=await readState();if(!state?.enabled||state.pending)throw Error('Centeral review unavailable.');
  let binding;
  try{
   binding=await native({op:'bind',expected_account:state.account});
   if(binding.kind!=='bound'||binding.account!==state.account)throw Error('Centeral account changed.');
   const writers=await getWriters(binding,state);
   const merged=await plan({op:'merge',account:binding.account,indexes:Object.values(writers).map(x=>x.index)});
   const row=merged[key];
   if(!row||row.value!==null||await conflictReceipt(key,row.resolution)!==receipt)throw Error('Conflict changed. Refresh first.');
   const candidates=[];
   for(const candidate of row.resolution.candidates){
    const value=candidate.entry.value;let detail=value.value??null;
    if(['package','setting_blob'].includes(value.kind)){
     let bytes;try{bytes=await retainedBody(state,receipt,candidate,binding);}catch{candidates.push({writer:candidate.writer,value,detail:'Version unavailable.',available:false});continue;}
     detail=bytes.length<=256*1024?CENTERAL_DECODER.decode(bytes):'Large definition: '+value.value.sha256;
     if(value.kind==='package'&&bytes.length<=256*1024){
      const parsed=JSON.parse(detail);detail=JSON.stringify(parsed.package,null,2); // source only, not executable factory
     }
    }
    candidates.push({writer:candidate.writer,value,detail,available:true});
   }
   return {key,receipt,candidates,complete:candidates.every(c=>c.available)};
  }finally{if(binding)await native({op:'close'}).catch(()=>{});}
 }
 async function sync(choice=null){
  let state=await readState();if(!state?.enabled)return;
  await admit(); // existing manager/backup admission; no page authority
  running=true;changedDuringSync=false;
  let binding;
  try{
   binding=await native({op:'bind',expected_account:state.account??null});
   if(binding.kind!=='bound'||!centralOwner(binding.account)||!centralOwner(binding.local_device)||
      !Array.isArray(binding.active_devices)||!binding.active_devices.includes(binding.local_device)||
      new Set(binding.active_devices).size!==binding.active_devices.length||
      binding.active_devices.some(x=>!centralOwner(x)))throw Error('Invalid Centeral account binding.');
   if(state.account&&state.account!==binding.account)throw Error('Centeral account changed.');
   state={...state,account:binding.account,writer:binding.local_device};
   const writers=await getWriters(binding,state),own=writers[binding.local_device];
   if(state.pending){
    if(!own||own.head!==state.pending.head)throw Error('Previous Centeral write needs reconciliation.');
    state={...state,pending:null,writerIndex:own.index,writers};await save(state);
   }
   const observed=Object.values(writers).map(x=>x.index);
   const local=await createCentralProjection(managed,plan);
   let previous=state.projection;
   let index=own?.index??await plan({op:'empty',account:binding.account,writer:binding.local_device});
   if(!previous&&observed.length){
    if(!own||!state.writerIndex||!centralSame(state.writerIndex,own.index))
     throw Error('Existing Centeral scripts need migration review.');
    previous=Object.fromEntries(Object.entries(own.index.records).map(([key,entry])=>[key,entry.value]));
   }
   const edits={};
   if(!previous&&!observed.length)Object.assign(edits,local.records); // desktop seed
   else if(previous)for(const [key,value] of Object.entries(local.records))
    if(!centralProjectionEqual(previous[key],value)&&!centralProjectionEqual(state.reviewSuppression?.[key],value))edits[key]=value;
   // Missing local keys are not inferred deletions. Existing remote conflicts
   // remain until a real explicit conflict choice is made.
   const editContext=Object.values(state.writers||{}).map(x=>x.index);
   let authored;
   if(choice){
    const currentMerged=await plan({op:'merge',account:binding.account,indexes:observed});
    const row=currentMerged[choice.key];
    if(!row||row.value!==null||await conflictReceipt(choice.key,row.resolution)!==choice.receipt)
     throw Error('Conflict changed. Refresh first.');
    const picked=row.resolution.candidates.find(c=>c.writer===choice.writer);
    if(!picked||picked.entry.value.kind==='tombstone')throw Error('Choose a retained definition or setting.');
    const localValue=local.records[choice.key];
    if(localValue&&!row.resolution.candidates.some(c=>centralProjectionEqual(c.entry.value,localValue)))
     throw Error('Save the new local change before resolving this conflict.');
    const history=[];
    for(const candidate of row.resolution.candidates){
     const value=candidate.entry.value;let chunks=[];
     if(['package','setting_blob'].includes(value.kind)){
      const bytes=await retainedBody(state,choice.receipt,candidate,binding);
      for(let at=0;at<bytes.length;at+=CENTERAL_CHUNK)chunks.push(centralBase64(bytes.subarray(at,at+CENTERAL_CHUNK)));
      if(candidate===picked)local.payloads.set(value.value.sha256,bytes);
     }
     history.push({writer:candidate.writer,entry:candidate.entry,chunks});
    }
    // Preserve both exact inputs before the new causal choice is dispatched.
    const retained={...state.conflictHistory,[choice.receipt]:{key:choice.key,candidates:history}};
    state={...state,conflictHistory:retained,reviewSuppression:{...state.reviewSuppression,[choice.key]:localValue??null}};
    await save(state);
    const selected=await plan({op:'author',index,key:choice.key,value:picked.entry.value,observed:row.resolution,explicit_conflict_choice:true});
    authored={...selected,conflicts:[]};
   }else authored=await plan({op:'author_batch',index,indexes:editContext,edits});
   if(authored.changed){
    index=authored.index;
    const pending=await stagePending({...state,writers},index,own?.index,local);
    for(const entry of pending.writes)await write(entry.key,centralUnbase64(entry.data));
    const actual=await readWriter(binding.account,binding.local_device,own);
    if(!actual||actual.head!==pending.head)throw Error('Centeral write requires reconciliation.');
    writers[binding.local_device]=actual;
    state={...state,pending:null,writerIndex:index,writers};
    await save(state);
   }
   const merged=await plan({op:'merge',account:binding.account,indexes:Object.values(writers).map(x=>x.index)});
   state=await archiveConflicts(state,binding,merged);
   const outcome=await applyRemote(merged,binding,local,previous,state.appliedRefs);
   const applied=await createCentralProjection(managed,plan);
   // A conflict must not turn an unsynced local edit into the next baseline.
   const projection={...applied.records};
   for(const [key,row] of Object.entries(merged)){
    if(row.value?.kind!=='package'||outcome.blocked.has(key)||!applied.records[key])continue;
    outcome.appliedRefs[key.split('/')[1]]={remote:row.value.value,local:applied.records[key].value};
   }
   for(const key of new Set([...outcome.blocked,...authored.conflicts])){
    if(previous&&Object.hasOwn(previous,key))projection[key]=previous[key];else delete projection[key];
   }
   const portablePreferences=Object.fromEntries(Object.entries(merged).filter(([key,row])=>
    (key==='auto_run'||key.endsWith('/enabled'))&&row.value!==null).map(([key,row])=>[key,row.value]));
   await save({...state,writers,projection,appliedRefs:outcome.appliedRefs,portablePreferences,conflictReviews:await conflictSummaries(merged),conflicts:outcome.conflicts+authored.conflicts.length,
    excluded:applied.excluded,error:''});
  }catch(error){
   // Reload the durable receipt: a pending side-effect must survive failure.
   const current=await readState();
   await save({...state,...current,error:error?.message==='Centeral sync helper unavailable'?'Install or update Centeral desktop.':'Centeral sync needs attention.'});
  }finally{
   if(binding)await native({op:'close'}).catch(()=>{});
   running=false;
   // At most one follow-up to reconcile a real local change during this sync.
   if(changedDuringSync){changedDuringSync=false;void changed();}
  }
 }
 async function flush(){clearTimeout(timer);timer=null;return serialize(sync);}
 async function changed(){const state=await readState();if(!state?.enabled||state.pending)return;
  if(running){changedDuringSync=true;return;}if(!timer)timer=setTimeout(()=>void flush(),1500);}
 async function status(){const state=await readState();return {enabled:state?.enabled===true,selected:!!state,migrationPending:state?.migrationPending===true,
  conflicts:state?.conflicts||0,conflictReviews:state?.conflictReviews||[],excluded:state?.excluded||0,error:state?.error||'',pending:!!state?.pending};}
 return {status,changed,flush,
  prepareMigration:configured=>serialize(async()=>{
   if(!await readState()&&await configured()){await pauseLegacy();await save({enabled:false,migrationPending:true});}
  }),
  review:(key,receipt)=>serialize(()=>reviewConflict(key,receipt)),
  resolve:choice=>serialize(async()=>{await sync(choice);return status();}),
  onAlarm:async event=>{if(event.name===CENTERAL_SYNC_ALARM&&!(await readState())?.pending)return flush();},
  enable:()=>serialize(async()=>{
   await admit();await pauseLegacy();
   const prior=await readState();await save({...prior,enabled:true,migrationPending:false});
   await alarms.create(CENTERAL_SYNC_ALARM,{periodInMinutes:5});
   await sync();return status();
  }),
  disable:()=>serialize(async()=>{
   clearTimeout(timer);timer=null;changedDuringSync=false;
   const prior=await readState();if(prior)await save({...prior,enabled:false});
   await alarms.clear(CENTERAL_SYNC_ALARM);return status();
  })
 };
}
