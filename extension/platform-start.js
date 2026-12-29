'use strict';

async function admitBackgroundRoutine({cleanup=false}={}){
 await recovery.ready;
 await activity.ready;
 if(recovery.state().restricted)throw Error('Workspace actions are unavailable during Bridge recovery.');
 if(!cleanup){
  if(bridgeReloadPending)throw Error('Bridge reload is pending.');
  activity.check();
 }
}
const platformStorage=createPlatformStorage({
 onChange:change=>{
  void bridgePlatform.migrationReady.then(()=>bridgePlatform.centeral.status()).then(status=>{if(!status.selected)return bridgePlatform.git.changed(true);});
  return chrome.runtime.sendMessage({type:'platform-storage-changed',...change}).catch(()=>{});
 },
 authorizeOwner:async(kind,id)=>kind==='userscript'
  ?(await managedUserScripts.scopedOwners()).some(row=>row.storageId===id)
  :false,
});
const bridgePlatform=createBridgePlatform({
 managed:managedUserScripts,storage:platformStorage,session:chrome.storage.session,alarms:chrome.alarms,
 centralStorage:chrome.storage.local,centralNative:portableSyncNative,
 admit:admitBackgroundRoutine,
 backupAdmit:async()=>{await admitBackgroundRoutine({cleanup:true});if(bridgeReloadPending||activity.state().current)throw Error('Finish the current browser operation before importing or exporting.');},
 preferences:{
  async read(){await activity.ready;const row=await chrome.storage.local.get('control_popup_tab');return {paused:activity.state().paused,popupTab:row.control_popup_tab==='connection'?'connection':'userscripts'};},
  async apply({paused,popupTab}){await chrome.storage.local.set({control_popup_tab:popupTab});await activity.setPaused(paused);}
 },
});
chrome.storage.onChanged.addListener((changes,area)=>{
 if(area==='local'&&(SCRIPT_CATALOG_KEY in changes||SCRIPT_GLOBAL_KEY in changes))
  void bridgePlatform.migrationReady.then(()=>bridgePlatform.centeral.status()).then(status=>status.selected?bridgePlatform.centeral.changed():bridgePlatform.git.changed());
});
chrome.alarms.onAlarm.addListener(event=>{
 void bridgePlatform.migrationReady.then(()=>bridgePlatform.centeral.status()).then(status=>{
  if(status.selected)return bridgePlatform.centeral.onAlarm(event);
  return bridgePlatform.git.onAlarm(event);
 });
});
function bridgePlatformBusy(){return bridgePlatform.isBusy();}
installManagedStorageMessages(chrome,platformStorage,managedUserScripts.scopedOwners);
installManagedSettingsMessages(chrome,managedUserScripts);
installManagedLocalSpeechMessages(chrome,managedUserScripts);
installLocalSpeechMenu(chrome,managedUserScripts,managedLive,{admit:async()=>{await recovery.ready;if(bridgeReloadPending||recovery.state().restricted)throw Error('Control is unavailable');},credential:credentialRoute});
installPlatformStorageInspector(chrome.runtime,platformStorage);
chrome.runtime.onMessage.addListener((msg,sender,reply)=>{
 if(msg?.type!=='bridge-platform'||userscriptControlSender(sender)!=='manager')return;
 void bridgePlatform.dispatch(msg,{human:true})
  .then(value=>reply({value}),error=>onManagerError(reply,error));
 return true;
});

const managedPolicy=BrowserPolicy.install(chrome,managedUserScripts);
// Every worker boot reconciles future registrations. An extension reload is
// not a page reload: do not touch existing MAIN-world instances. Transfer
// only explicitly retired isolated instances from a controlled reload.
void recovery.ready.then(async()=>{
 if(recovery.state().restricted)return;
 await tabTests.startup().catch(error=>console.warn("Test session recovery:",String(error?.message||error).slice(0,180)));
 await managedUserScripts.restoreEnabled();
 await managedUserScripts.resumeExtensionReload();
}).catch(error=>console.warn('Control reload continuity:',String(error?.message||error).slice(0,180))).finally(managedPolicy.sync);
