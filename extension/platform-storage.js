'use strict';
function createPlatformStorage({authorizeOwner,indexedDB=globalThis.indexedDB,keyRange=globalThis.IDBKeyRange,
 database='codex-platform-storage-v1',now=Date.now,onChange=()=>{}}={}){
 if(typeof authorizeOwner!=='function')throw new Error('A trusted storage owner resolver is required.');
 const subscribers=new Set();
 function notify(owner){
  const change=Object.freeze({kind:owner[0],id:owner[1]});
  try{Promise.resolve(onChange(change)).catch(()=>{});}catch{}
  for(const listener of subscribers)try{Promise.resolve(listener(change)).catch(()=>{});}catch{}
 }
 function subscribe(listener){
  subscribers.add(listener);return ()=>subscribers.delete(listener);
 }
 let opening;
 function open(){
  if(opening)return opening;
  let abandoned=false;
  const ready=new Promise((resolve,reject)=>{
   const request=indexedDB.open(database,1);
   request.onupgradeneeded=()=>{
    request.result.createObjectStore('rows',{keyPath:'pk'});
    request.result.createObjectStore('usage',{keyPath:'pk'});
   };
   request.onblocked=()=>{abandoned=true;reject(new PlatformStorageError('unavailable','Local storage is busy.'));};
   request.onerror=()=>reject(request.error);
   request.onsuccess=()=>{
    const db=request.result;
    if(abandoned){db.close();return;}
    db.onversionchange=()=>{db.close();if(opening===ready)opening=undefined;};
    db.onclose=()=>{if(opening===ready)opening=undefined;};
    resolve(db);
   };
  });
  opening=ready;
  void ready.catch(()=>{if(opening===ready)opening=undefined;});
  return ready;
 }
 const requestValue=request=>new Promise((resolve,reject)=>{
  request.onsuccess=()=>resolve(request.result);
  request.onerror=()=>reject(request.error);
 });
 async function transaction(stores,mode,execute){
  const db=await open();
  return new Promise((resolve,reject)=>{
   const tx=db.transaction(stores,mode);
   let result,failure;
   tx.oncomplete=()=>resolve(result);
   tx.onabort=()=>reject(failure||tx.error||new PlatformStorageError('unavailable','Local storage transaction was interrupted.'));
   Promise.resolve().then(()=>execute(tx)).then(value=>{result=value;},error=>{
    failure=error;
    try{tx.abort();}catch{reject(error);}
   });
  });
 }
 async function ownerAllowed(owner){
  if(await authorizeOwner(...owner)!==true)throw new PlatformStorageError('unknown_owner','No matching local userscript.');
 }
 function usageValue(usage){
  return {bytes:usage?.bytes??0,entries:usage?.entries??0,maxBytes:null,maxEntries:null};
 }
 function makeRow(pk,value,encoding){
  const area=pk[2];
  let row;
  if(area==='files')row={pk,...platformStorageFile(value,encoding??'utf8'),updatedAt:now()};
  else{
   const serial=platformStorableJSON(value);
   row={pk,value:serial,bytes:platformStorageEncoder.encode(serial).length,updatedAt:now()};
  }
  return row;
 }
 async function perform(owner,args){
  const {op,area,key,value,encoding,cursor}=args;
  const {bucket,pageSize,after}=platformStorageRequest(args);
  if(op==='usage'){
   await ownerAllowed(owner);
   const usage=await transaction('usage','readonly',tx=>requestValue(tx.objectStore('usage').get(owner)));
   return usageValue(usage);
  }
  const prefix=[...owner,area];
  if(op==='list'){
   const boundPrefix=bucket||area!=='indexedDB'?[...prefix,bucket]:prefix;
   const lower=after?[...prefix,...after]:boundPrefix;
   await ownerAllowed(owner);
   const rows=await transaction('rows','readonly',tx=>new Promise((resolve,reject)=>{
    const found=[];
    const request=tx.objectStore('rows').openCursor(keyRange.bound(lower,[...boundPrefix,[]],cursor!==undefined,true));
    request.onerror=()=>reject(request.error);
    request.onsuccess=()=>{
     const entry=request.result;
     if(!entry||found.length>pageSize){resolve(found);return;}
     found.push(platformStorageMetadata(entry.value));
     entry.continue();
    };
   }));
   const more=rows.length>pageSize;
   if(more)rows.pop();
   const last=rows.at(-1);
   return {items:rows,nextCursor:more?JSON.stringify([last.collection??'',last.key]):null};
  }
  const pk=[...prefix,bucket,key];
  if(op==='get'){
   await ownerAllowed(owner);
   const row=await transaction('rows','readonly',tx=>requestValue(tx.objectStore('rows').get(pk)));
   return row?{found:true,item:{...platformStorageMetadata(row),value:platformStorageValue(row)}}:{found:false};
  }
  const row=op==='put'?makeRow(pk,value,encoding):null;
  await ownerAllowed(owner);
  const result=await transaction(['rows','usage'],'readwrite',async tx=>{
   const rows=tx.objectStore('rows'),usage=tx.objectStore('usage'),global=['total'];
   const [prior,owned,total]=await Promise.all([requestValue(rows.get(pk)),requestValue(usage.get(owner)),requestValue(usage.get(global))]);
   if(!row&&!prior)return {deleted:false};
   const bytes=(row?.bytes??0)-(prior?.bytes??0),count=Number(!!row)-Number(!!prior);
   const next={pk:owner,bytes:(owned?.bytes??0)+bytes,entries:(owned?.entries??0)+count};
   const aggregate={pk:global,bytes:(total?.bytes??0)+bytes,entries:(total?.entries??0)+count};
   await Promise.all([requestValue(row?rows.put(row):rows.delete(pk)),requestValue(next.entries?usage.put(next):usage.delete(owner)),
    requestValue(aggregate.entries?usage.put(aggregate):usage.delete(global))]);
   return row?{item:platformStorageMetadata(row)}:{deleted:true};
  });
  if(row||result.deleted)notify(owner);
  return result;
 }
 function scope(kind,id){
  const owner=platformStorageOwner(kind,id),call=args=>perform(owner,args);
  const list=(area,options={})=>{
   platformStorageFields(options,area==='indexedDB'?['collection','cursor','limit']:['cursor','limit']);
   return call({...options,area,op:'list'});
  };
  const basic=area=>Object.freeze({get:key=>call({area,op:'get',key}),delete:key=>call({area,op:'delete',key}),list:options=>list(area,options)});
  return Object.freeze({usage:()=>call({op:'usage'}),request:call,
   kv:Object.freeze({...basic('kv'),put:(key,value)=>call({area:'kv',op:'put',key,value})}),
   indexedDB:Object.freeze({get:(collection,key)=>call({area:'indexedDB',op:'get',collection,key}),
    put:(collection,key,value)=>call({area:'indexedDB',op:'put',collection,key,value}),
    delete:(collection,key)=>call({area:'indexedDB',op:'delete',collection,key}),list:options=>list('indexedDB',options)}),
   files:Object.freeze({...basic('files'),put:(key,value,encoding)=>call({area:'files',op:'put',key,value,encoding})}),
  });
 }
 function inspect(msg){
  platformStorageFields(msg,['type','kind','id','op','area','collection','key','cursor','limit'],['type','kind','id','op']);
  const {type,kind,id,...args}=msg;
  if(type!=='platform-storage'||!['usage','list','get'].includes(args.op))platformStorageInvalid('Inspector access is read-only.');
  return perform(platformStorageOwner(kind,id),args);
 }

 const plans=new WeakMap();
 function backupOwners(units){
  if(!Array.isArray(units))platformStorageInvalid('Choose a list of backup owners.');
  const owners=new Map();
  for(const unit of units){
   platformStorageFields(unit,['kind','id'],['kind','id']);
   const owner=platformStorageOwner(unit.kind,unit.id);
   const key=JSON.stringify(owner);
   if(owners.has(key))platformStorageInvalid('Duplicate storage owner in backup scope.');
   owners.set(key,owner);
  }
  return owners;
 }
 function exportRow(row){
  const [kind,id,area]=row.pk;
  const {key,collection,encoding}=platformStorageMetadata(row);
  return {kind,id,area,key,...(collection?{collection}:{}),...(encoding?{encoding}:{}),
   // Binary archive transport bounds UTF-8 escaping; UTF-8 and binary files remain distinct.
   value:encoding==='utf8'?platformStorageBase64(platformStorageEncoder.encode(row.value)):platformStorageValue(row)};
 }
 async function exportBackup(units){
  const owners=[...backupOwners(units).values()];
  for(const owner of owners)await ownerAllowed(owner);
  const entries=await transaction('rows','readonly',async tx=>{
   const found=[];
   for(const owner of owners)await new Promise((resolve,reject)=>{
    const request=tx.objectStore('rows').openCursor(keyRange.bound(owner,[...owner,[]],false,true));
    request.onerror=()=>reject(request.error);
    request.onsuccess=()=>{
     const current=request.result;
     if(!current){resolve();return;}
     try{found.push(exportRow(current.value));current.continue();}catch(error){reject(error);}
    };
   });
   return found;
  });
  return {version:1,entries};
 }
 function restoreRow(row,owners){
  platformStorageFields(row,['kind','id','area','collection','key','value','encoding'],['kind','id','area','key','value']);
  const owner=platformStorageOwner(row.kind,row.id);
  if(!owners.has(JSON.stringify(owner)))platformStorageInvalid('Backup contains storage outside the selected units.');
  const {area,collection,key,encoding}=row;
  if(!platformStorageAreas.has(area)||area!=='indexedDB'&&collection!==undefined||area!=='files'&&encoding!==undefined)
   platformStorageInvalid('Invalid storage backup area.');
  const pk=[...owner,area,area==='indexedDB'?platformStorageCollection(collection):'',platformStorageKey(area,key)];
  let value=row.value;
  if(area==='files'){
   if(!['utf8','base64'].includes(encoding))platformStorageInvalid('A backup file requires its original encoding.');
   if(encoding==='utf8'){
    const data=platformStorageFile(value,'base64').value;
    try{value=new TextDecoder('utf-8',{fatal:true,ignoreBOM:true}).decode(data);}
    catch{platformStorageInvalid('Invalid UTF-8 file content in backup.');}
   }
  }
  return makeRow(pk,value,encoding);
 }
 function sameRow(prior,row){
  if(prior.bytes!==row.bytes||prior.encoding!==row.encoding)return false;
  if(row.encoding!=='base64')return prior.value===row.value;
  return row.value.every((byte,i)=>byte===prior.value[i]);
 }
 async function restoreTransaction(batch,write){
  if(!batch.length)return {added:0,unchanged:0,addedOwners:0};
  return transaction(['rows','usage'],write?'readwrite':'readonly',async tx=>{
   const rows=tx.objectStore('rows'),usage=tx.objectStore('usage'),global=['total'];
   const priorTotal=await requestValue(usage.get(global));
   const total={pk:global,bytes:priorTotal?.bytes??0,entries:priorTotal?.entries??0};
   const changed=new Map(),additions=[];
   let unchanged=0;
   for(const row of batch){
    const prior=await requestValue(rows.get(row.pk));
    if(prior){
     if(!sameRow(prior,row))throw new PlatformStorageError('conflict','Storage backup conflicts with a saved entry; nothing was overwritten.');
     unchanged++;
     continue;
    }
    const owner=row.pk.slice(0,2),key=JSON.stringify(owner);
    let next=changed.get(key);
    if(!next){
     const existing=await requestValue(usage.get(owner));
     next={pk:owner,bytes:existing?.bytes??0,entries:existing?.entries??0};changed.set(key,next);
    }
    next.bytes+=row.bytes;next.entries++;total.bytes+=row.bytes;total.entries++;
    additions.push(row);
   }
   if(write&&additions.length){
    await Promise.all([...additions.map(row=>requestValue(rows.add(row))),
     ...[...changed.values()].map(row=>requestValue(usage.put(row))),requestValue(usage.put(total))]);
   }
   return {added:additions.length,unchanged,addedOwners:changed.size};
  });
 }
 async function planBackup(backup,units){
  platformStorageFields(backup,['version','entries'],['version','entries']);
  if(backup.version!==1||!Array.isArray(backup.entries))
   platformStorageInvalid('Invalid storage backup.');
  const owners=backupOwners(units),seen=new Set(),batch=[];
  for(const entry of backup.entries){
   const row=restoreRow(entry,owners),key=JSON.stringify(row.pk);
   if(seen.has(key))platformStorageInvalid('Duplicate storage key in backup.');
   seen.add(key);batch.push(row);
  }
  const plan=Object.freeze(await restoreTransaction(batch,false));
  plans.set(plan,batch);
  return plan;
 }
 async function applyBackup(plan){
  const batch=plans.get(plan);
  if(!batch)platformStorageInvalid('Validate the storage backup before applying it.');
  const allowed=new Set();
  for(const row of batch){
   const owner=row.pk.slice(0,2),key=JSON.stringify(owner);
   if(!allowed.has(key)){await ownerAllowed(owner);allowed.add(key);}
  }
  const result=await restoreTransaction(batch,true);
  if(result.added)for(const key of allowed)notify(JSON.parse(key));
  return result;
 }
 return Object.freeze({scope,inspect,exportBackup,planBackup,applyBackup,subscribe,async close(){const db=await opening?.catch(()=>null);db?.close();opening=undefined;subscribers.clear();}});
}

function installPlatformStorageInspector(runtime,storage){
 const manager=new URL(runtime.getURL('manager.html'));
 const origin=manager.protocol+'//'+manager.host;
 function trusted(sender){
  if(sender?.id!==runtime.id||sender.origin!==origin||typeof sender.url!=='string')return false;
  try{
   const page=new URL(sender.url),params=page.searchParams;
   if(params.has('site')){
    if(params.get('view')!=='storage'||!/^codex-[a-f0-9]{40}$/.test(params.get('script_id')||''))return false;
    checkManagedOrigin(params.get('site'));
   }
   return page.protocol===manager.protocol&&page.host===manager.host&&page.pathname===manager.pathname&&
    !page.username&&!page.password&&!page.hash&&[...params.keys()].every(key=>['script_id','file','view','site'].includes(key)&&params.getAll(key).length===1)&&
    (!params.has('view')||['home','scripts','storage'].includes(params.get('view')));
  }catch{return false;}
 }
 runtime.onMessage.addListener((message,sender,reply)=>{
  if(message?.type!=='platform-storage'||!trusted(sender))return;
  Promise.resolve().then(()=>storage.inspect(message)).then(value=>reply({value}),error=>reply({error:platformStorageResultError(error)}));
  return true;
 });
}
