 'use strict';
function createRecoveryGate(){
 const KEY='recovery_gate_v1',RESOLUTION_KEY='recovery_resolution_v1';
 const allowed=new Set(),bootGeneration=generation;
 const targetActions=new Set(['viewport','debugger_status','print_pdf','snapshot','click','click_at','move','move_at','fill','select_option','drag','press_key','scroll','screenshot','navigate','private_import','private_capture','private_fill','private_export']);
 let initialized=false,failed=false,policy=null,resolved=null,persisted=false;
 function validate(raw){
  if(raw===undefined||raw===null)return null;
  if(typeof raw!=='object'||Array.isArray(raw))throw Error('Invalid recovery record');
  const fields=['version','incident_id','expected_profile_id','previous_generation','unknown_request_ids'];
  if(Object.keys(raw).length!==fields.length||fields.some(k=>!Object.hasOwn(raw,k))||raw.version!==1)throw Error('Invalid recovery record');
  const uuid=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
  if(typeof raw.incident_id!=='string'||typeof raw.expected_profile_id!=='string'||typeof raw.previous_generation!=='string'||!/^[a-z0-9-]{1,80}$/.test(raw.incident_id)||!uuid.test(raw.expected_profile_id)||!uuid.test(raw.previous_generation))throw Error('Invalid recovery identity');
  if(!Array.isArray(raw.unknown_request_ids)||!raw.unknown_request_ids.length||raw.unknown_request_ids.length>32||raw.unknown_request_ids.some(id=>typeof id!=='string'||!/^[A-Za-z0-9_.:-]{1,160}$/.test(id))||new Set(raw.unknown_request_ids).size!==raw.unknown_request_ids.length)throw Error('Invalid recovery custody');
  return {version:1,incident_id:raw.incident_id,expected_profile_id:raw.expected_profile_id,previous_generation:raw.previous_generation,unknown_request_ids:[...raw.unknown_request_ids].sort()};
 }
 const ready=(async()=>{
  try{
   const stored=await chrome.storage.local.get([KEY,RESOLUTION_KEY,'profile_id']);
   if(Object.hasOwn(stored,KEY)&&stored[KEY]===null)throw Error('Invalid persisted recovery record');
   const prior=validate(stored[KEY]),bootstrap=validate(RECOVERY_BOOTSTRAP);
   if(prior&&bootstrap&&JSON.stringify(prior)!==JSON.stringify(bootstrap))throw Error('Recovery custody conflict');
   policy=prior||bootstrap;
   const savedResolution=validate(stored[RESOLUTION_KEY]),localResolution=validate(RECOVERY_RESOLUTION);
   if(!policy&&(savedResolution||localResolution))throw Error('Recovery resolution has no incident');
   if(!policy)return;
   if(stored.profile_id!==policy.expected_profile_id)throw Error('Recovery profile mismatch');
   for(const resolution of [savedResolution,localResolution]){
    if(resolution&&JSON.stringify(resolution)!==JSON.stringify(policy))throw Error('Recovery resolution does not match incident');
   }
   const resolution=savedResolution||localResolution;
   // Keep the original incident and await persistence before enabling any actions.
   await chrome.storage.local.set(resolution?{[KEY]:policy,[RESOLUTION_KEY]:resolution}:{[KEY]:policy});
   persisted=true;
   if(resolution){resolved=policy;policy=null;}
  }catch{failed=true;}
  finally{initialized=true;}
 })();
 function assertReady(){if(!initialized||failed)throw Error('Recovery gate unavailable; no page action dispatched');if(policy&&generation!==bootGeneration)throw Error('Recovery generation changed; no page action dispatched');}
 function assertTarget(tabId){assertReady();if(policy&&!allowed.has(tabId))throw Error('Recovery mode quarantines existing tabs; use a newly acknowledged background tab');}
 function admit(name,args){
  assertReady();if(!policy)return;
  if(name==='bridge_status'||name==='list_tabs')return;
  if(name==='download_status'&&args.expected_origin!==undefined){downloadSaveOrigin(args.expected_origin);downloadRequest(args);return;}
  if(name==='save_download'&&downloadSaveRecoveryGrant(args))return;
  if(name==='open_tab'){if(args.active===true)throw Error('Recovery permits only background creation');return;}
  if(!targetActions.has(name)&&!(name==='window_bounds'&&args.action==='read'))throw Error('Action unavailable in recovery mode');
  const target=targets.get(args.target_token);if(!target)throw Error('Unknown target token; refresh list_tabs');assertTarget(target.tabId);
 }
 function grant(tab,run){
  assertReady();if(!policy)return;
  if(run.cancelled||performance.now()>=run.expiresAt||generation!==bootGeneration||!Number.isSafeInteger(tab?.id)||tab.id<0||tab.active!==false)throw Error('Background creation not acknowledged within recovery scope');
  allowed.add(tab.id);
 }
 function inspectable(tabId){assertReady();return !policy||allowed.has(tabId);}
 function state(){return {ready:initialized&&!failed,persisted,restricted:!!policy||failed||!initialized,mode:!initialized?'initializing':failed?'blocked':policy?'new_background_tabs_only':'normal',allowed_tab_count:allowed.size,incident_id:policy?.incident_id??null,previous_generation:policy?.previous_generation??null,unknown_request_ids:policy?[...policy.unknown_request_ids]:[],resolved_incident:resolved?{incident_id:resolved.incident_id,previous_generation:resolved.previous_generation,terminal_request_ids:[...resolved.unknown_request_ids]}:null};}
 return {ready,admit,grant,inspectable,assertReady,assertTarget,state};
}
