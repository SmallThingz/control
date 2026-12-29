'use strict';
const PLATFORM_BACKUP='codex-bridge-platform';

function createBridgePlatform({managed,storage,admit,backupAdmit=admit,preferences,session,alarms,centralStorage=session,centralNative=async()=>{throw Error("Centeral unavailable.");}}) {
 let backupTail=Promise.resolve(),backupBusy=false;
 const serialize=fn=>{const result=backupTail.then(async()=>{backupBusy=true;try{return await fn();}finally{backupBusy=false;}});backupTail=result.catch(()=>{});return result;};
 async function inventory(){
  const [scripts,stores]=await Promise.all([managed.summary(),managed.scopedOwners()]);return {scripts:scripts.items,owners:stores.map(({storageId:id})=>({kind:'userscript',id}))};
 }
 async function summary(){
  const {scripts,owners}=await inventory();return {scripts:scripts.length,storageOwners:owners.length};
 }
 async function exportData(){
  await backupAdmit();
  const {owners}=await inventory();
  const [catalog,data,settings]=await Promise.all([
   managed.exportWorkspace(),storage.exportBackup(owners),preferences.read(),
  ]);
  return {format:PLATFORM_BACKUP,version:3,userscripts:catalog.userscripts,storage:data,
   settings:{...settings,autoRun:catalog.autoRun}};
 }
 async function restore(backup){
  if(!backup||typeof backup!=='object'||Array.isArray(backup))throw Error('Choose a Browser Bridge backup.');
  if(backup.version===2&&backup.format===PLATFORM_BACKUP){delete backup.workflows;backup.version=3;backup.storage.entries=backup.storage.entries.filter(row=>row.kind==='userscript');}
  if(!exactManagedObject(backup,['format','version','userscripts','storage','settings'])||
      backup.format!==PLATFORM_BACKUP||backup.version!==3)throw Error('Unsupported Browser Bridge backup format.');
  await backupAdmit();
  const settings=backup.settings;
  if(!exactManagedObject(settings,['autoRun','paused','popupTab'])||typeof settings.autoRun!=='boolean'||typeof settings.paused!=='boolean'||
     !['userscripts','connection'].includes(settings.popupTab))
   throw Error('Invalid workspace settings.');
  const scripts=await managed.prepareRestore(backup.userscripts);
  const {owners}=await inventory();
  const allowed=new Map(owners.map(row=>[row.kind+':'+row.id,row]));
  for(const id of scripts.storageIds)allowed.set('userscript:'+id,{kind:'userscript',id});
  const storePlan=await storage.planBackup(backup.storage,[...allowed.values()]);
  await backupAdmit();
  const result={status:'restored',scripts:0,storageOwners:0,completed:[]};
  // On a fresh workspace, populate durable data before registering auto-run scripts.
  // Existing workspaces retain their current registrations until final verification.
  const before=await managed.summary();
  if(!before.items.length&&before.globalEnabled)await managed.global(false,true);
  try{
   result.scripts=(await scripts.apply()).added;
   result.completed.push('userscripts');
   await backupAdmit();
   const applied=await storage.applyBackup(storePlan);
   result.storageOwners=applied.addedOwners;
   result.completed.push('storage');
   const current=await managed.summary();
   if(current.globalEnabled!==settings.autoRun)await managed.global(settings.autoRun,current.globalEnabled);
   await preferences.apply({paused:settings.paused,popupTab:settings.popupTab});
   result.completed.push('settings');
   return result;
  }catch(error){
   if(!result.completed.length){if(!before.items.length&&before.globalEnabled)await managed.global(true,false).catch(()=>{});throw error;}
   // Don't roll back live chrome registrations that may already have run.
   // A subsequent restore rechecks ownership and skips identical records.
   return {...result,status:'partially_restored',message:String(error?.message||error).slice(0,250)};
  }
 }
 async function snapshot(include){
  const [records,enabled]=await managed.syncRecords();
  if(!include)return scriptSnapshot(records,enabled,null);
  // The registry can change between reading the packages and resolving
  // storage owners. Never export a newly installed script's private data.
  const owners=await managed.scopedOwners();
  for(const {id,origin} of owners){
   const pkg=records.get(id)?.payload.package;
   if(!pkg||!(pkg.origins??[pkg.origin]).includes(origin))
    throw Error('Userscripts changed. Retry sync.');
  }
  const data=await storage.exportBackup(owners.map(({storageId:id})=>({kind:'userscript',id})));
  return scriptSnapshot(records,enabled,data);
 }
 const git=createScriptAutoSync({session,alarms,serialize,async sync(config){
  await backupAdmit();
  return githubSync(config,snapshot,config.identities);
 }});
 const centeral=createCenteralScriptSync({managed,storage:centralStorage,alarms,serialize,admit:backupAdmit,
  native:centralNative,pauseLegacy:git.pauseForCenteral});
 const migrationReady=centeral.prepareMigration(async()=>(await git.status()).enabled);
 return {
  isBusy:()=>backupBusy,
  git,centeral,migrationReady,
  async dispatch(msg,{human=false,check}={}){
   if(!msg||typeof msg.op!=='string')throw Error('Choose a Browser Bridge operation.');
   const {op,args={}}=msg;
   await migrationReady;
   if(!human)throw Error('This operation requires the Browser Bridge manager.');
   if(op==='summary')return summary();
   if(op==='git.status')return git.status();
   if(op==='git.enable'){if((await centeral.status()).selected)throw Error('Centeral is selected.');return git.enable(args);}
   if(op==='git.disable')return git.disable();
  if(op==='centeral.status')return centeral.status();
  if(op==='centeral.enable')return centeral.enable();
  if(op==='centeral.disable')return centeral.disable();
  if(op==='centeral.refresh')return centeral.flush().then(()=>centeral.status());
  if(op==='centeral.review')return centeral.review(args.key,args.receipt);
  if(op==='centeral.resolve')return centeral.resolve(args);
   if(op==='backup.export')return serialize(async()=>({archive:ControlZip.toBase64(await ControlZip.encode(await exportData()))}));
   if(op==='backup.restore')return serialize(async()=>restore(await ControlZip.decode(ControlZip.fromBase64(msg.archive))));
   throw Error('Unsupported Browser Bridge operation.');
  },
 };
}
