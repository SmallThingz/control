'use strict';

// MySync projection: never include capabilities, revision history, bridge
// preferences, credentials or raw mutable storage in the exported snapshot.
async function scriptSnapshot(records, autoRun) {
 const scripts=[];
 for(const [id,{payload,enabled}] of records){
  const pkg=payload.package;
  if(!pkg)throw Error('Convert legacy scripts to packages before syncing.');
  const {factory,assets,reactiveSettings}=payload.lifecycle;
  const files=pkg.files.map(file=>{
   if(file.path!==MANAGED_UI_SETTINGS)return file;
   return {path:file.path,source:'{}'};
  });
  const resources={...assets};
  if(Object.hasOwn(resources,MANAGED_UI_SETTINGS))resources[MANAGED_UI_SETTINGS]='{}';
  scripts.push({id,enabled,package:{...pkg,files},assets:resources,
   factory:reactiveSettings?'('+managedSettingsFactory.toString()+')('+factory+')':factory});
 }
 return {catalog:{version:1,autoRun,scripts}};
}
