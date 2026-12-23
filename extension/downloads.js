'use strict';
// Fixed metadata-only download observation. Raw DownloadItems never leave this module.
const DOWNLOAD_STATUS_MS=3000,DOWNLOAD_WINDOW_MS=3600000,DOWNLOAD_AGE_MS=86400000;
const DOWNLOAD_ERRORS=Object.freeze({
 invalid:'Download status requires a recent bounded window and exact safe basenames.',
 generation:'Download status generation changed; refresh bridge status.',
 unavailable:'Download status unavailable; no download change attempted.',
 timeout:'Download status timed out; discard late results. No download change attempted.'
});
const DOWNLOAD_REASONS=new Set(['FILE_FAILED','FILE_ACCESS_DENIED','FILE_NO_SPACE','FILE_NAME_TOO_LONG','FILE_TOO_LARGE','FILE_VIRUS_INFECTED','FILE_TRANSIENT_ERROR','FILE_BLOCKED','FILE_SECURITY_CHECK_FAILED','FILE_TOO_SHORT','FILE_HASH_MISMATCH','FILE_SAME_AS_SOURCE','NETWORK_FAILED','NETWORK_TIMEOUT','NETWORK_DISCONNECTED','NETWORK_SERVER_DOWN','NETWORK_INVALID_REQUEST','SERVER_FAILED','SERVER_NO_RANGE','SERVER_BAD_CONTENT','SERVER_UNAUTHORIZED','SERVER_CERT_PROBLEM','SERVER_FORBIDDEN','SERVER_UNREACHABLE','SERVER_CONTENT_LENGTH_MISMATCH','SERVER_CROSS_ORIGIN_REDIRECT','USER_CANCELED','USER_SHUTDOWN','CRASH']);
function downloadFailure(code){const error=Error(DOWNLOAD_ERRORS[code]);error.downloadStatusCode=code;return error;}
function downloadStatusError(error){return Object.hasOwn(DOWNLOAD_ERRORS,error?.downloadStatusCode)?DOWNLOAD_ERRORS[error.downloadStatusCode]:DOWNLOAD_ERRORS.unavailable;}
function downloadRequest(args){
 const now=Date.now(),after=Date.parse(args.started_after),before=Date.parse(args.started_before);
 const iso=value=>typeof value==='string'&&/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$/.test(value);
 const names=args.basenames,limit=args.max_results;
 if(!iso(args.started_after)||!iso(args.started_before)||!Number.isFinite(after)||!Number.isFinite(before)||
    new Date(after).toISOString()!==args.started_after||new Date(before).toISOString()!==args.started_before||
    after>=before||before>now||after<now-DOWNLOAD_AGE_MS||before-after>DOWNLOAD_WINDOW_MS||
    !Array.isArray(names)||names.length<1||names.length>8||new Set(names).size!==names.length||
    names.some(name=>typeof name!=='string'||name!==name.trim()||!/^[A-Za-z0-9][A-Za-z0-9 ._()+-]{0,179}$/.test(name))||
    !Number.isInteger(limit)||limit<1||limit>20)throw downloadFailure('invalid');
 const escaped=names.map(name=>name.replace(/[.*+?^${}()|[\]\\]/g,'\\$&'));
 return {after,before,names:new Set(names),limit,query:{startedAfter:args.started_after,startedBefore:args.started_before,
  filenameRegex:'(?:^|[/\\\\])(?:'+escaped.join('|')+')$',orderBy:['-startTime'],limit:limit+1}};
}
function downloadRows(raw,request,decorate){
 if(!Array.isArray(raw))throw downloadFailure('unavailable');
 const downloads=[];
 for(const item of raw.slice(0,request.limit+1)){
  if(!item||typeof item.filename!=='string'||item.filename.length>32768||
     !(item.filename.startsWith('/')||/^[A-Za-z]:[\\/]/.test(item.filename)))continue;
  const basename=(item.filename.startsWith('/')?item.filename.split('/'):item.filename.split(/[\\/]/)).pop(),started=Date.parse(item.startTime);
  if(!request.names.has(basename)||!Number.isFinite(started)||started<request.after||started>request.before||
     !['in_progress','interrupted','complete'].includes(item.state)||item.incognito===true)continue;
  const bytes=value=>Number.isSafeInteger(value)&&value>=0?value:null;
  // Only approved caller labels and fixed enums can enter the native response/cache.
  downloads.push({basename:[...request.names].find(name=>name===basename),state:item.state,
   bytes_received:bytes(item.bytesReceived),total_bytes:bytes(item.totalBytes),
   reason:item.error===undefined?null:DOWNLOAD_REASONS.has(item.error)?item.error:'other'});
  if(decorate&&decorate(item,downloads[downloads.length-1],request)===false)downloads.pop();
  if(downloads.length===request.limit)break;
 }
 return {downloads,search_limit_reached:raw.length>=request.limit+1};
}
async function downloadStatus(args,expectedGeneration,decorate){
 if(typeof expectedGeneration!=='string'||expectedGeneration!==generation)throw downloadFailure('generation');
 const request=downloadRequest(args);
 if(typeof chrome.downloads?.search!=='function')throw downloadFailure('unavailable');
 const expires=performance.now()+DOWNLOAD_STATUS_MS;let timer;
 const deadline=new Promise((_,reject)=>{timer=setTimeout(()=>reject(downloadFailure('timeout')),DOWNLOAD_STATUS_MS);});
 // A late API response has no side effects and cannot publish another result.
 const search=Promise.resolve().then(()=>chrome.downloads.search(request.query)).catch(()=>{throw downloadFailure('unavailable');});
 try{
  const raw=await Promise.race([search,deadline]);
  if(performance.now()>=expires)throw downloadFailure('timeout');
  if(expectedGeneration!==generation)throw downloadFailure('generation');
  return downloadRows(raw,request,decorate);
 }catch(error){throw downloadFailure(Object.hasOwn(DOWNLOAD_ERRORS,error?.downloadStatusCode)?error.downloadStatusCode:'unavailable');}
 finally{clearTimeout(timer);}
}
