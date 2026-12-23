'use strict';
const button=document.getElementById('grant'),status=document.getElementById('grant-status');
const section=document.getElementById('management');
const scope={permissions:['management']};
let granting=false;
async function refreshManagement(){
 const permitted=await chrome.permissions.contains(scope);
 button.disabled=granting||permitted;
 if(permitted)status.textContent='Allowed';
}
if(chrome.runtime?.getManifest()?.optional_permissions?.includes('management')){
 section.hidden=false;
 void refreshManagement().catch(()=>{status.textContent='Permission unavailable.';});
 button.addEventListener('click',async()=>{
  if(granting)return;
  granting=true;button.disabled=true;status.textContent='';
  // This direct click invokes Brave's own permission prompt.
  try{const allowed=await chrome.permissions.request(scope);status.textContent=allowed?'Allowed':'Not granted';}
  catch{status.textContent='Permission was not changed.';}
  finally{granting=false;await refreshManagement().catch(()=>{});}
 });
 chrome.permissions.onAdded?.addListener(()=>{void refreshManagement().catch(()=>{});});
 chrome.permissions.onRemoved?.addListener(()=>{status.textContent='';void refreshManagement().catch(()=>{});});
}
