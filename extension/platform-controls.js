'use strict';
const PLATFORM_BACKUP='codex-bridge-platform';
const automationOps=new Set(['list_automations','get_automation','save_automation','approve_automation','delete_automation',
 'run_automation','list_schedules','schedules_status','save_schedule','set_schedule_enabled','delete_schedule','list_runs']);
const automationReads=new Set(['list_automations','get_automation','list_schedules','schedules_status','list_runs']);

function createBridgePlatform({automation,managed,storage,admit,backupAdmit=admit,preferences}) {
 let backupTail=Promise.resolve(),backupBusy=false;
 const serialize=fn=>{const result=backupTail.then(async()=>{backupBusy=true;try{return await fn();}finally{backupBusy=false;}});backupTail=result.catch(()=>{});return result;};
 const workflow=(op,args={},options={})=>automation.rpc(op,args,options);
 const records=(value,key)=>Array.isArray(value)?value:Array.isArray(value?.[key])?value[key]:[];
 async function inventory(){
  const [scripts,scriptStores,workflows,schedules]=await Promise.all([
   managed.summary(),managed.scopedOwners(),workflow('list_automations'),workflow('list_schedules'),
  ]);
  const automations=records(workflows,'automations');
  const owners=[...scriptStores.map(({storageId:id})=>({kind:'userscript',id})),
   ...automations.map(({id})=>({kind:'automation',id}))];
  return {scripts:scripts.items,automations,schedules:records(schedules,'schedules'),owners};
 }
 async function summary(){
  const {scripts,automations,schedules,owners}=await inventory();
  return {scripts:scripts.length,automations:automations.length,schedules:schedules.length,
   storageOwners:owners.length,activeRuns:automation.isBusy()?1:0};
 }
 async function exportData(){
  await backupAdmit();
  if(automation.isBusy())throw Error('Finish the current workflow before exporting.');
  const {owners}=await inventory();
  const [catalog,workflows,data,settings]=await Promise.all([
   managed.exportWorkspace(),workflow('export_workspace'),storage.exportBackup(owners),preferences.read(),
  ]);
  return {format:PLATFORM_BACKUP,version:2,userscripts:catalog.userscripts,workflows,storage:data,
   settings:{...settings,autoRun:catalog.autoRun}};
 }
 async function restore(backup){
  if(!backup||typeof backup!=='object'||Array.isArray(backup))throw Error('Choose a Browser Bridge backup.');
  if(!exactManagedObject(backup,['format','version','userscripts','workflows','storage','settings'])||
      backup.format!==PLATFORM_BACKUP||backup.version!==2)throw Error('Unsupported Browser Bridge backup format.');
  await backupAdmit();
  if(automation.isBusy())throw Error('Wait for the current automation run before restoring.');
  const settings=backup.settings,work=backup.workflows;
  if(!exactManagedObject(settings,['autoRun','paused','popupTab'])||typeof settings.autoRun!=='boolean'||typeof settings.paused!=='boolean'||
     !['userscripts','connection'].includes(settings.popupTab)||!exactManagedObject(work,['spec','history','approvals','events']))
   throw Error('Invalid workspace settings.');
  const scripts=await managed.prepareRestore(backup.userscripts);
  const workflowArgs={backup:work.spec,approvals:work.approvals,events:work.events};
  const workflowPlan=await workflow('validate_spec',workflowArgs,{human:true});
  await workflow('validate_history',{history:work.history},{human:true});
  const {owners}=await inventory();
  const allowed=new Map(owners.map(row=>[row.kind+':'+row.id,row]));
  for(const [kind,ids] of [['userscript',scripts.storageIds],['automation',workflowPlan?.automationIds||[]]])
   for(const id of ids)allowed.set(kind+':'+id,{kind,id});
  const storePlan=await storage.planBackup(backup.storage,[...allowed.values()]);
  await backupAdmit();
  const result={status:'restored',scripts:0,automations:0,schedules:0,storageOwners:0,completed:[]};
  // On a fresh workspace, populate durable data before registering auto-run scripts.
  // Existing workspaces retain their current registrations until final verification.
  const before=await managed.summary();
  if(!before.items.length&&before.globalEnabled)await managed.global(false,true);
  try{
   result.scripts=(await scripts.apply()).added;
   result.completed.push('userscripts');
   await backupAdmit();
   const changes=await workflow('restore_spec',workflowArgs,{human:true});
   result.automations=records(changes,'automations').length;
   result.schedules=records(changes,'schedules').length;
   result.completed.push('automations');
   await backupAdmit();
   const applied=await storage.applyBackup(storePlan);
   result.storageOwners=applied.addedOwners;
   result.completed.push('storage');
   result.runs=await workflow('restore_history',{history:work.history},{human:true});
   result.completed.push('history');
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
 return {
  isBusy:()=>backupBusy,
  async dispatch(msg,{human=false,check}={}){
   if(!msg||typeof msg.op!=='string')throw Error('Choose a Browser Bridge operation.');
   const {op,args={}}=msg;
   if(automationOps.has(op)){
    if(!automationReads.has(op)){await admit();await check?.();}
    return workflow(op,args,{human,check});
   }
   if(!human)throw Error('This operation requires the Browser Bridge manager.');
   if(op==='summary')return summary();
   if(op==='backup.export')return serialize(async()=>({archive:ControlZip.toBase64(await ControlZip.encode(await exportData()))}));
   if(op==='backup.restore')return serialize(async()=>restore(await ControlZip.decode(ControlZip.fromBase64(msg.archive))));
   throw Error('Unsupported Browser Bridge operation.');
  },
 };
}
