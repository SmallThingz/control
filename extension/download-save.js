'use strict';
// Ephemeral grants are issued only by an explicitly origin-scoped observation.
const DOWNLOAD_SAVE_TTL_MS=300000,DOWNLOAD_SAVE_MAX_GRANTS=128;
const downloadSaveGrants=new Map();
const DOWNLOAD_SAVE_ERRORS=Object.freeze({
 invalid:'Download saving requires an exact HTTPS source origin and a current download token.',
 stale:'Download token is stale or unavailable; observe the scoped download again.',
 changed:'Download changed or is not a complete safe file; observe it again.',
 generation:'Download save generation changed; refresh bridge status.',
 unavailable:'Download save unavailable; no file copy attempted.',
 timeout:'Download save timed out; discard late results. No file copy attempted.'
});
function downloadSaveFailure(code){const error=Error(DOWNLOAD_SAVE_ERRORS[code]);error.downloadSaveCode=code;return error;}
function downloadSaveError(error){return Object.hasOwn(DOWNLOAD_SAVE_ERRORS,error?.downloadSaveCode)?DOWNLOAD_SAVE_ERRORS[error.downloadSaveCode]:DOWNLOAD_SAVE_ERRORS.unavailable;}
function downloadSaveOrigin(value){
 if(typeof value!=='string'||value.length>2048)throw downloadSaveFailure('invalid');
 try{const u=new URL(value);if(u.protocol==='https:'&&u.origin===value&&!u.username&&!u.password)return value;}catch{}
 throw downloadSaveFailure('invalid');
}
function downloadSavePrune(){
 const now=performance.now();
 for(const [token,grant] of downloadSaveGrants)if(grant.expires<=now||grant.generation!==generation)downloadSaveGrants.delete(token);
}
function downloadSaveIdentity(item,request,origin){
 if(!item||!Number.isSafeInteger(item.id)||item.id<0||item.state!=='complete'||item.exists!==true||item.incognito===true||item.danger!=='safe'||item.error!==undefined||
    typeof item.filename!=='string'||item.filename.length>32768||!item.filename.startsWith('/')||/[\x00-\x1f\x7f]/.test(item.filename)||
    typeof item.startTime!=='string'||item.startTime.length>64||
    !Number.isSafeInteger(item.fileSize)||item.fileSize<0||item.bytesReceived!==item.fileSize||
    !(item.totalBytes===item.fileSize||item.totalBytes===-1))return null;
 const basename=item.filename.split('/').pop(),started=Date.parse(item.startTime);
 if(!request.names.has(basename)||!Number.isFinite(started)||started<request.after||started>request.before)return null;
 // Keep URL identity private, including signed query strings. Only its exact origin authorizes issuance.
 for(const key of ['url','finalUrl']){
  if(typeof item[key]!=='string'||item[key].length>32768)return null;
  try{const u=new URL(item[key]);if(u.protocol!=='https:'||u.username||u.password||(key==='url'&&u.origin!==origin))return null;}catch{return null;}
 }
 return {id:item.id,path:item.filename,size:item.fileSize,basename,start_time:item.startTime,url:item.url,final_url:item.finalUrl};
}
async function downloadSaveStatus(args,expectedGeneration){
 if(args.expected_origin===undefined)return downloadStatus(args,expectedGeneration);
 const origin=downloadSaveOrigin(args.expected_origin);
 downloadSavePrune();
 return downloadStatus(args,expectedGeneration,(item,row,request)=>{
  if(typeof item.url!=='string'||item.url.length>32768)return false;
  try{const source=new URL(item.url);if(source.protocol!=='https:'||source.origin!==origin||source.username||source.password)return false;}catch{return false;}
  const identity=downloadSaveIdentity(item,request,origin);
  if(!identity)return;
  while(downloadSaveGrants.size>=DOWNLOAD_SAVE_MAX_GRANTS)downloadSaveGrants.delete(downloadSaveGrants.keys().next().value);
  const token=crypto.randomUUID();
  downloadSaveGrants.set(token,{identity,request,origin,generation:expectedGeneration,expires:performance.now()+DOWNLOAD_SAVE_TTL_MS});
  row.download_token=token;
 });
}
async function saveDownload(args,expectedGeneration){
 if(typeof expectedGeneration!=='string'||expectedGeneration!==generation)throw downloadSaveFailure('generation');
 downloadSavePrune();
 if(typeof args.download_token!=='string'||!/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(args.download_token))throw downloadSaveFailure('invalid');
 const grant=downloadSaveGrants.get(args.download_token);
 if(!grant)throw downloadSaveFailure('stale');
 // Claim before the await: concurrent requests and late responses cannot reuse a grant.
 downloadSaveGrants.delete(args.download_token);
 if(typeof chrome.downloads?.search!=='function')throw downloadSaveFailure('unavailable');
 const expires=performance.now()+DOWNLOAD_STATUS_MS;let timer;
 const deadline=new Promise((_,reject)=>{timer=setTimeout(()=>reject(downloadSaveFailure('timeout')),DOWNLOAD_STATUS_MS);});
 const search=Promise.resolve().then(()=>chrome.downloads.search({id:grant.identity.id})).catch(()=>{throw downloadSaveFailure('unavailable');});
 try{
  const raw=await Promise.race([search,deadline]);
  if(performance.now()>=expires)throw downloadSaveFailure('timeout');
  if(expectedGeneration!==generation)throw downloadSaveFailure('generation');
  if(performance.now()>=grant.expires)throw downloadSaveFailure('stale');
  if(!Array.isArray(raw)||raw.length!==1)throw downloadSaveFailure('changed');
  const current=downloadSaveIdentity(raw[0],grant.request,grant.origin);
  if(!current||Object.keys(grant.identity).some(key=>current[key]!==grant.identity[key]))throw downloadSaveFailure('changed');
  // Only the authenticated native protocol may receive this object; it must strip it before journaling/publication.
  return {download_save_source:{path:current.path,size:current.size,download_id:current.id,basename:current.basename,start_time:current.start_time}};
 }catch(error){throw downloadSaveFailure(Object.hasOwn(DOWNLOAD_SAVE_ERRORS,error?.downloadSaveCode)?error.downloadSaveCode:'unavailable');}
 finally{clearTimeout(timer);}
}
function downloadSaveRecoveryGrant(args){
 const grant=downloadSaveGrants.get(args.download_token);
 return !!grant&&grant.generation===generation&&grant.expires>performance.now()&&typeof grant.origin==='string';
}
