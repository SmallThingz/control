'use strict';

async function admitBackgroundRoutine({cleanup=false}={}){
 await recovery.ready;
 await activity.ready;
 if(recovery.state().restricted)throw Error('Background workflows are unavailable during Bridge recovery.');
 if(!cleanup){
  if(bridgeReloadPending)throw Error('Bridge reload is pending.');
  activity.check();
 }
}
const automationEngine=createAutomationEngine({
 api:chrome,
 admit:admitBackgroundRoutine,
 // This profile deliberately has no local scheduler authority. Definitions
 // may be kept as inert drafts without creating an alarm.
 canSchedule:()=>false,
 storeRunSummary:(summary,id)=>platformStorage.scope('automation',id).kv.put('last-run',summary),
});
const platformStorage=createPlatformStorage({
 onChange:change=>chrome.runtime.sendMessage({type:'platform-storage-changed',...change}).catch(()=>{}),
 authorizeOwner:async(kind,id)=>kind==='userscript'
  ?(await managedUserScripts.scopedOwners()).some(row=>row.storageId===id)
  :kind==='automation'&&await automationEngine.ownsAutomation(id),
});
const bridgePlatform=createBridgePlatform({
 automation:automationEngine,managed:managedUserScripts,storage:platformStorage,
 admit:admitBackgroundRoutine,
 backupAdmit:async()=>{await admitBackgroundRoutine({cleanup:true});if(bridgeReloadPending||activity.state().current)throw Error('Finish the current browser operation before importing or exporting.');},
 preferences:{
  async read(){await activity.ready;const row=await chrome.storage.local.get('control_popup_tab');return {paused:activity.state().paused,popupTab:row.control_popup_tab==='connection'?'connection':'userscripts'};},
  async apply({paused,popupTab}){await chrome.storage.local.set({control_popup_tab:popupTab});await activity.setPaused(paused);}
 },
});
function bridgePlatformBusy(){return automationEngine.isBusy()||bridgePlatform.isBusy();}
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
void recovery.ready.then(()=>automationEngine.startup())
 .catch(error=>console.warn('Browser Bridge workflows:',String(error?.message||error).slice(0,180)));

// Every worker boot reconciles future registrations. An extension reload is
// not a page reload: do not touch existing MAIN-world instances. Transfer
// only explicitly retired isolated instances from a controlled reload.
void recovery.ready.then(async()=>{
 if(recovery.state().restricted)return;
 await tabTests.startup().catch(error=>console.warn("Test session recovery:",String(error?.message||error).slice(0,180)));
 await managedUserScripts.restoreEnabled();
 await managedUserScripts.resumeExtensionReload();
}).catch(error=>console.warn('Control reload continuity:',String(error?.message||error).slice(0,180)));
