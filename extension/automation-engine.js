'use strict';

function createAutomationRunStore({indexedDB=globalThis.indexedDB,keyRange=globalThis.IDBKeyRange}={}){
 let opening;
 function open(){
  if(!indexedDB||!keyRange)return Promise.reject(Error('Automation run history requires IndexedDB.'));
  if(!opening)opening=new Promise((resolve,reject)=>{
   const request=indexedDB.open('codex-bridge-automation-runs-v1',1);
   request.onupgradeneeded=()=>{
    const rows=request.result.createObjectStore('runs',{keyPath:'id'});
    rows.createIndex('byTime',['startedAt','id'],{unique:true});
    rows.createIndex('byStatus','status');
   };
   request.onsuccess=()=>{
    const db=request.result;
    db.onversionchange=()=>{db.close();opening=undefined;};
    resolve(db);
   };
   request.onerror=()=>reject(request.error??Error('Run history could not be opened.'));
   request.onblocked=()=>reject(Error('Close other Bridge windows to upgrade run history.'));
  }).catch(error=>{opening=undefined;throw error;});
  return opening;
 }
 async function transact(mode,action){
  const db=await open();
  return new Promise((resolve,reject)=>{
   const tx=db.transaction('runs',mode);
   let result;
   tx.oncomplete=()=>resolve(result);
   tx.onabort=()=>reject(tx.error??Error('Run history transaction failed.'));
   try{action(tx.objectStore('runs'),value=>{result=value;});}
   catch(error){try{tx.abort();}catch{}reject(error);}
  });
 }
 const put=row=>transact('readwrite',rows=>{rows.put(row);});
 const migrate=legacy=>legacy.length?transact('readwrite',rows=>{
  // Repeating migration after a crash must not replace a newer final status.
  for(const row of legacy){
   const request=rows.get(row.id);
   request.onsuccess=()=>{if(!request.result)rows.put(row);};
  }
 }):Promise.resolve();
 const running=()=>transact('readonly',(rows,finish)=>{
  const request=rows.index('byStatus').getAll('running');
  request.onsuccess=()=>finish(request.result);
 });
 function list({cursor,limit=50}={}){
  if(!Number.isSafeInteger(limit)||limit<1)throw Error('Choose a positive history page size.');
  const pageSize=Math.min(limit,100);
  let range=null;
  if(cursor!==undefined){
   let marker;
   try{marker=JSON.parse(cursor);}catch{throw Error('Invalid run history cursor.');}
   if(!Array.isArray(marker)||marker.length!==2||!Number.isSafeInteger(marker[0])||marker[0]<0||
      typeof marker[1]!=='string'||!/^run-[0-9a-f-]{36}$/.test(marker[1]))
    throw Error('Invalid run history cursor.');
   range=keyRange.upperBound(marker,true);
  }
  return transact('readonly',(rows,finish)=>{
   const items=[];
   let last;
   const request=rows.index('byTime').openCursor(range,'prev');
   request.onsuccess=()=>{
    const entry=request.result;
    if(!entry){finish({items,nextCursor:null});return;}
    if(items.length===pageSize){finish({items,nextCursor:JSON.stringify(last)});return;}
    items.push(entry.value);last=entry.key;entry.continue();
   };
  });
 }
 const exportHistory=()=>transact('readonly',(rows,finish)=>{
  const request=rows.getAll();request.onsuccess=()=>finish(request.result);
 });
 const restoreHistory=(items,write)=>transact(write?'readwrite':'readonly',(rows,finish)=>{
  let remaining=items.length;
  if(!remaining){finish(0);return;}
  let added=0;
  for(const row of items){
   const req=rows.get(row.id);
   req.onsuccess=()=>{
    if(req.result&&JSON.stringify(req.result)!==JSON.stringify(row)){rows.transaction.abort();return;}
    if(!req.result){added++;if(write)rows.add(row);}
    if(!--remaining)finish(added);
   };
  }
 });
 return {put,migrate,running,list,exportHistory,restoreHistory};
}

// Browser routines are declarative and independently approved. They never use
// debugger, native command dispatch, page-provided code, inputs or credentials.
function createAutomationEngine({
 api=globalThis.chrome,
 admit=()=>{},
 canSchedule=()=>false,
 storeRunSummary=()=>{},
 runStore=createAutomationRunStore(),
 now=Date.now,
 clock=()=>performance.now(),
 sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms)),
 uuid=()=>crypto.randomUUID(),
}={}){
 const KEY='bridge_automations_v1', PREFIX='bridge-automation:';
 const RUN_MS=12000;
 const ID=/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
 const SENSITIVE=/^(?:account|accounts|admin|api|auth|billing|cart|checkout|console|credentials|dashboard|download|export|import|invite|login|logout|oauth|payment|private|reset|secure|security|session|settings|signin|signout|signup|sso|token|unsubscribe|upload|users|vault)(?:[-_\.]|$)/i;
 const MUTATION=/^(?:add|approve|buy|cancel|change|confirm|create|delete|disable|enable|grant|install|join|modify|pay|provision|purchase|reject|remove|revoke|send|submit|terminate|uninstall|update)(?:[-_\.]|$)/i;
 const LOGIN_HOST=/^(?:accounts?|admin|auth|billing|console|dashboard|identity|idp|login|manage|oauth|secure|signin|sso|vault)\./i;
 const SENSITIVE_SELECTOR=/[.#](?:password|passcode|secret|token|csrf|credential|api[-_]?key|auth|session|billing|payment|ssh)(?:[-_ ]|$)/i;
 const SAFE_SELECTOR=/^(?:(?:article|aside|div|footer|h[1-6]|header|li|main|nav|ol|p|section|span|table|td|tr|ul)|[.#][A-Za-z_][A-Za-z0-9_-]{0,47})(?: (?:(?:article|aside|div|footer|h[1-6]|header|li|main|nav|ol|p|section|span|table|td|tr|ul)|[.#][A-Za-z_][A-Za-z0-9_-]{0,47}))?$/;
 let tail=Promise.resolve(),boot,job=null;
 const own=(o,k)=>Object.prototype.hasOwnProperty.call(o,k);
 const failure=(code,message)=>Object.assign(new Error(message),{workflowError:code});
 const records=()=>({version:1,automations:[],schedules:[]});
 const isObject=value=>Boolean(value)&&typeof value==='object'&&!Array.isArray(value);
 const isToken=value=>typeof value==='string'&&ID.test(value);
 const idOK=(kind,id)=>typeof id==='string'&&id.startsWith(kind+'-')&&isToken(id.slice(kind.length+1));
 const exact=(obj,keys)=>{
  if(!isObject(obj)||!Object.keys(obj).every(key=>keys.includes(key)))throw failure('invalid_fields','Unexpected workflow fields.');
 };
 const title=value=>{
  if(typeof value!=='string'||value.trim()!==value||!value||value.length>100||/[\u0000-\u001f\u007f]/.test(value))
   throw failure('invalid_title','Enter a workflow title of 1–100 characters.');
  return value;
 };
 function withLock(fn){
  const next=tail.then(fn);
  tail=next.catch(()=>{});
  return next;
 }
 function allowedURL(raw,expected){
  try{
   if(typeof raw!=='string'||!raw||/[\\\u0000-\u0020\u007f]/.test(raw))throw Error();
   const url=new URL(raw);
   if(!['http:','https:'].includes(url.protocol)||url.username||url.password)throw Error();
   // Browser permission and exact-origin checks remain mandatory.
   // Read-only workflows must not navigate to action or credential endpoints.
   if(LOGIN_HOST.test(url.hostname)||url.pathname.split('/').some(part=>{
    const decoded=decodeURIComponent(part);return SENSITIVE.test(decoded)||MUTATION.test(decoded)||decoded.includes('/');
   }))throw Error();
   for(const [key] of url.searchParams)
    if(SENSITIVE.test(key)||MUTATION.test(key)||/^(?:code|state|key|secret|password|access_token|refresh_token|id_token|api_key|client_secret|redirect(?:_uri)?|return(?:_to)?)$/i.test(key))throw Error();
   if(expected!==undefined&&url.origin!==expected)throw Error();
   return url.href;
  }catch{throw failure('unsafe_url','Use an HTTP(S) page on the approved origin, without credentials or sensitive action routes.');}
 }
 function automationSpec(value){
  exact(value,['id','title','origin','steps']);
  if(value.id!==undefined&&!idOK('auto',value.id))throw failure('invalid_id','Invalid automation ID.');
  if(typeof value.origin!=='string'||allowedURL(value.origin)!==value.origin+'/')
   throw failure('invalid_origin','Enter one exact HTTP(S) origin without a path.');
  if(!Array.isArray(value.steps)||!value.steps.length||value.steps[0]?.op!=='navigate')
   throw failure('invalid_steps','Start the workflow with Navigate.');
  const steps=value.steps.map(step=>{
   if(step?.op==='navigate'){
    exact(step,['op','url']);return {op:'navigate',url:allowedURL(step.url,value.origin)};
   }
   if(step?.op==='assert_present'){
    exact(step,['op','selector']);
    if(typeof step.selector!=='string'||(!SAFE_SELECTOR.test(step.selector)||SENSITIVE_SELECTOR.test(step.selector)))
     throw failure('invalid_selector','Use a simple ID, class or supported element selector.');
    return {op:'assert_present',selector:step.selector};
   }
   throw failure('invalid_step','Only navigation and read-only presence checks are supported.');
  });
  return {id:value.id,title:title(value.title),origin:value.origin,steps};
 }
 function scheduleSpec(value){
  exact(value,['id','title','automationId','everyMinutes']);
  if(value.id!==undefined&&!idOK('slot',value.id)||!idOK('auto',value.automationId))
   throw failure('invalid_id','Invalid scheduled event ID.');
  const everyMinutes=value.everyMinutes;
  if(!Number.isInteger(everyMinutes)||everyMinutes<5||everyMinutes>10080)
   throw failure('invalid_frequency','Choose an interval from 5 to 10,080 minutes.');
  return {id:value.id,title:title(value.title),automationId:value.automationId,everyMinutes};
 }
 function verifyBackup(backup){
  exact(backup,['version','automations','schedules']);
  if(backup.version!==1||!Array.isArray(backup.automations)||!Array.isArray(backup.schedules))
   throw failure('invalid_backup','Automation backup has an unsupported format.');
  const automations=backup.automations.map(automationSpec),schedules=backup.schedules.map(scheduleSpec);
  const ids=new Set(automations.map(row=>row.id));
  if(ids.size!==automations.length||ids.has(undefined)||new Set(schedules.map(row=>row.id)).size!==schedules.length||
    schedules.some(row=>!row.id||!ids.has(row.automationId)))
   throw failure('invalid_backup','Automation backup contains duplicate records or missing references.');
  return {version:1,automations,schedules};
 }
 async function load(){
  const state=(await api.storage.local.get(KEY))[KEY];
  if(state===undefined)return records();
  if(!state||state.version!==1||state.runs!==undefined&&!Array.isArray(state.runs))
   throw failure('invalid_state','Automation storage is invalid.');
  // Validate durable input before applying even a previously approved record.
  const spec=verifyBackup(serializableSpec(state));
  if(state.automations.some(row=>!isToken(row.revision)||typeof row.approved!=='boolean')||
    state.schedules.some(row=>!isToken(row.revision)||typeof row.enabled!=='boolean'||
     (row.enabled&&(!isToken(row.automationRevision)||!Number.isSafeInteger(row.nextRunAt)||row.nextRunAt<0))))
   throw failure('invalid_state','Automation approval state is invalid.');
  return {...state,automations:state.automations.map((row,i)=>({...row,...spec.automations[i]})),
   schedules:state.schedules.map((row,i)=>({...row,...spec.schedules[i]}))};
 }
 function serializableSpec(state){
  if(!Array.isArray(state?.automations)||!Array.isArray(state?.schedules))
   throw failure('invalid_state','Automation storage is invalid.');
  return {version:1,automations:state.automations.map(({id,title,origin,steps})=>({id,title,origin,steps})),
   schedules:state.schedules.map(({id,title,automationId,everyMinutes})=>({id,title,automationId,everyMinutes}))};
 }
 const save=state=>api.storage.local.set({[KEY]:state});
 function find(rows,id,revision){
  const row=rows.find(value=>value.id===id);
  if(!row||row.revision!==revision)throw failure('stale','Record changed or was removed. Refresh first.');
  return row;
 }
 const allowedSchedule=()=>canSchedule()===true;
 const alarmName=id=>PREFIX+id;
 const dueNext=(row,t)=>row.nextRunAt>t?row.nextRunAt:
  row.nextRunAt+(1+Math.floor((t-row.nextRunAt)/(row.everyMinutes*60000)))*row.everyMinutes*60000;
 const enabledTask=(state,row)=>row.enabled&&state.automations.some(task=>
  task.id===row.automationId&&task.revision===row.automationRevision&&task.approved);
 function disabled(row){
  return {...row,revision:uuid(),enabled:false,nextRunAt:null,automationRevision:null};
 }
 async function syncAlarm(row){
  if(!allowedSchedule())return;
  const name=alarmName(row.id);
  if(!row.enabled){try{await api.alarms.clear(name);}catch{}return;}
  if(!Number.isSafeInteger(row.nextRunAt))return;
  const alarm=await api.alarms.get(name);
  const time=now();
  // Leave an already-due alarm for its pending event on a worker cold start.
  // When Chrome lost the alarm, rearm once without replaying elapsed slots.
  if(row.nextRunAt<=time&&alarm)return;
  const when=row.nextRunAt<=time?time+60000:row.nextRunAt;
  if(!alarm||Math.abs(alarm.scheduledTime-when)>1000)await api.alarms.create(name,{when});
 }
 function startup(){
  if(!boot){
   boot=withLock(async()=>{
    let state=await load(),changed=false;
    if(state.runs!==undefined){
     await runStore.migrate(state.runs);
     state={...state};delete state.runs;changed=true;
    }
    const interrupted=await runStore.running();
    if(interrupted.length){
     const finishedAt=now();
     for(const row of interrupted)await runStore.put({...row,status:'interrupted',finishedAt,closed:false,
      error:'The browser bridge stopped. A tab may have been left open; this run will not be replayed.'});
    }
    if(allowedSchedule()){
     const schedules=state.schedules.map(row=>{
      if(!row.enabled||enabledTask(state,row))return row;
      changed=true;return disabled(row);
     });
     state={...state,schedules};
    }
    if(changed)await save(state);
    if(allowedSchedule())for(const row of state.schedules)await syncAlarm(row);
   });
   boot.catch(()=>{boot=undefined;});
  }
  return boot;
 }

 async function requireAdmission(context){
  try{await admit(context);}catch{throw failure('bridge_paused','Browser control is paused or unavailable.');}
 }
 function assertTime(current){
  if(clock()>=current.until)throw failure('timeout','The workflow timed out.');
 }
 function wasHandedOff(current){
  return current.tabId!==null&&(current.unsafeCreation||current.touched.has(current.tabId));
 }
 async function ownedTab(current){
  if(wasHandedOff(current))throw failure('tab_released','You took over the workflow tab; it was left alone.');
  let tab;
  try{tab=await api.tabs.get(current.tabId);}catch{throw failure('tab_missing','The workflow tab is no longer available.');}
  if(wasHandedOff(current)||tab.id!==current.tabId||tab.windowId!==current.windowId||tab.active!==false||tab.incognito)
   throw failure('tab_released','The workflow no longer owns the inactive tab.');
  return tab;
 }
 async function callerCheck(check){
  if(check)try{await check();}catch{throw failure('request_ended','The caller is no longer authorized to continue the workflow.');}
 }
 async function guard(current){
  assertTime(current);
  await callerCheck(current.check);
  await requireAdmission({trigger:current.row.trigger,automationId:current.row.automationId});
  const origin=new URL(current.task.origin);
  if(!await api.permissions.contains({origins:[origin.protocol+'//'+origin.hostname+'/*']}))
   throw failure('permission_required','Grant Control access to the approved website before running the workflow.');
  assertTime(current);
  if(wasHandedOff(current))throw failure('tab_released','You took over the workflow tab; it was left alone.');
 }
 async function documentFor(current,url,previousURL){
  for(;;){
   await guard(current);
   const tab=await ownedTab(current);
   if(tab.status==='complete'&&!tab.pendingUrl){
    if(tab.url===url){
     const frame=await api.webNavigation.getFrame({tabId:tab.id,frameId:0});
     if(frame?.url===url&&frame.documentId&&(!frame.documentLifecycle||frame.documentLifecycle==='active')){
      await guard(current);return frame.documentId;
     }
    }else if(tab.url!==previousURL&&tab.url!=='about:blank'){
     throw failure('redirect','The page left the exact approved URL.');
    }
   }
   await sleep(70);
  }
 }
 // Chrome runs this fixed, read-only function in the isolated main document.
 function readPresence(expectedURL,selector){
  if(location.href!==expectedURL||window!==window.top)return null;
  const el=document.querySelector(selector);
  if(!el||!['ARTICLE','ASIDE','DIV','FOOTER','H1','H2','H3','H4','H5','H6','HEADER','LI','MAIN','NAV','OL','P',
   'SECTION','SPAN','TABLE','TD','TR','UL'].includes(el.tagName)||
   el.closest('form,dialog,[contenteditable],[role="dialog"],[role="alertdialog"]'))return false;
  const style=getComputedStyle(el);
  return el.getClientRects().length>0&&style.visibility==='visible'&&style.opacity!=='0'&&location.href===expectedURL;
 }
 async function checkPresence(current,url,documentId,selector){
  await guard(current);
  const tab=await ownedTab(current);
  const frame=await api.webNavigation.getFrame({tabId:tab.id,frameId:0});
  if(tab.url!==url||tab.pendingUrl||frame?.url!==url||frame.documentId!==documentId)
   throw failure('document_changed','The approved document changed.');
  await guard(current);
  const results=await api.scripting.executeScript({
   world:'ISOLATED',target:{tabId:tab.id,documentIds:[documentId]},func:readPresence,args:[url,selector],
  });
  await guard(current);
  await ownedTab(current);
  if(results.length!==1||results[0].frameId!==0||results[0].documentId!==documentId||results[0].result===null)
   throw failure('document_changed','The approved document changed.');
  if(results[0].result!==true)
   throw failure('not_present','The selected visible page element was not found.');
 }
 async function verifyClosed(current){
  if(current.removed)return true;
  return !(await api.tabs.query({})).some(tab=>tab.id===current.tabId);
 }
 async function cleanup(current){
  if(current.tabId===null)return false;
  if(current.removed)return true;
  if(wasHandedOff(current))return false;
  try{
   await requireAdmission({trigger:current.row.trigger,automationId:current.row.automationId,cleanup:true});
   await ownedTab(current);
   // Do not retry removal when its result is uncertain.
   await api.tabs.remove(current.tabId);
   return await verifyClosed(current);
  }catch{
   try{return await verifyClosed(current);}catch{return false;}
  }
 }

 const runRow=(task,trigger,status)=>({id:'run-'+uuid(),automationId:task.id,revision:task.revision,trigger,
  status,startedAt:now(),finishedAt:null,stepsCompleted:0,closed:false,error:null});
 async function reserve(state,task,trigger,check){
  if(job)throw failure('busy','A workflow is already running.');
  if(!task.approved)throw failure('not_approved','Approve this exact automation revision before running it.');
  await callerCheck(check);
  await requireAdmission({trigger,automationId:task.id});
  const row=runRow(task,trigger,'running');
  const current={row,task,check,until:clock()+RUN_MS,touched:new Set(),tabId:null,windowId:null,removed:false};
  job=current;
  try{
   await runStore.put(row);return current;
  }catch(error){job=null;throw error;}
 }
 async function execute(current){
  let checked=0,error=null;
  const assertions=[];
  try{
   let url=current.test?.url??null,documentId=current.test?.documentId??null;
   for(const step of current.task.steps){
    await guard(current);
    if(step.op==='navigate'){
     const after=step.url;
     if(current.tabId===null){
      const targetWindow=api.windows?.getLastFocused?await api.windows.getLastFocused({windowTypes:['normal']}):null;
      if(targetWindow&&(targetWindow.incognito||!Number.isInteger(targetWindow.id)))
       throw failure('invalid_window','A regular browser window is required.');
      await guard(current);
      const tab=await api.tabs.create({url:after,active:false,...(targetWindow?{windowId:targetWindow.id}:{})});
      if(!Number.isInteger(tab?.id)||!Number.isInteger(tab.windowId))throw failure('not_opened','The browser did not confirm a workflow tab.');
      current.tabId=tab.id;current.windowId=tab.windowId;
      if(tab.active)current.touched.add(tab.id);
     }else{
      const tab=await ownedTab(current);
      if(tab.url!==url||tab.pendingUrl)throw failure('document_changed','The approved page changed before navigation.');
      const frame=await api.webNavigation.getFrame({tabId:tab.id,frameId:0});
      if(frame?.url!==url||frame.documentId!==documentId)throw failure('document_changed','The approved document changed before navigation.');
      await guard(current);
      await ownedTab(current);
      if(current.test){
       const results=await api.scripting.executeScript({world:'ISOLATED',target:{tabId:tab.id,documentIds:[documentId]},func:()=>!document.querySelector('input:not([type=hidden]),textarea,[contenteditable=true]')||Array.from(document.querySelectorAll('input:not([type=hidden]),textarea,[contenteditable=true]')).every(el=>el.matches('[type=checkbox],[type=radio]')?!el.checked:!(el.value??el.textContent??'').trim())});
       if(results.length!==1||results[0].documentId!==documentId||results[0].result!==true)throw failure('unsaved_input','Preserve editable data before navigating the test tab.');
       await guard(current);await ownedTab(current);
      }
      await api.tabs.update(tab.id,{url:after});
     }
     documentId=await documentFor(current,after,url);url=after;
    }else{
     try{await checkPresence(current,url,documentId,step.selector);assertions.push(true);}
     catch(error){if(error?.workflowError==='not_present')assertions.push(false);throw error;}
    }
    checked+=1;
   }
  }catch(cause){error=cause?.workflowError?cause.message:'The browser did not confirm a workflow step.';}
  if(current.test){
   if(job===current)job=null;
   return {...current.row,status:error?'failed':'completed',finishedAt:now(),closed:false,stepsCompleted:checked,error,test:true,tabId:current.tabId,assertions};
  }
  let closed=false;
  try{closed=await cleanup(current);}catch{}
  if(current.tabId!==null&&!closed&&!error)error='The workflow tab was left open because cleanup could not be verified.';
  const final={...current.row,status:error?'failed':'completed',finishedAt:now(),closed,stepsCompleted:checked,error};
  try{
   await withLock(async()=>runStore.put(final));
   try{await storeRunSummary({id:final.id,status:final.status,stepsCompleted:checked,closed,finishedAt:final.finishedAt,assertions},final.automationId);}catch{}
   return final;
  }catch{return {...final,persisted:false};}
  finally{if(job===current)job=null;}
 }
 function markTaken(tabId){
  if(!job)return;
  // Remember activations even if they happen before tabs.create resolves.
  if(job.touched.size>=64&&job.tabId===null)job.unsafeCreation=true;
  else if(job.tabId===null||job.tabId===tabId)job.touched.add(tabId);
 }
 api.tabs.onActivated?.addListener(event=>markTaken(event.tabId));
 api.tabs.onDetached?.addListener(markTaken);
 api.tabs.onReplaced?.addListener((_,removedId)=>markTaken(removedId));
 api.tabs.onRemoved?.addListener(tabId=>{if(job?.tabId===tabId)job.removed=true;});

 async function onAlarm(alarm){
  if(typeof alarm?.name!=='string'||!alarm.name.startsWith(PREFIX)||!allowedSchedule())return;
  const id=alarm.name.slice(PREFIX.length);
  if(!idOK('slot',id))return;
  await startup();
  const current=await withLock(async()=>{
   if(!allowedSchedule())return null;
   let state=await load();
   const row=state.schedules.find(item=>item.id===id);
   if(!row?.enabled)return null;
   if(!enabledTask(state,row)){
    const off=disabled(row);
    await save({...state,schedules:state.schedules.map(item=>item===row?off:item)});
    await syncAlarm(off);return null;
   }
   const time=now();
   if(row.nextRunAt>time){
    await syncAlarm(row);return null;
   }
   // Claim this time slot before any browser call. One run at most on wake,
   // with no future replay of old or concurrent time slots.
   const next={...row,nextRunAt:dueNext(row,time)};
   state={...state,schedules:state.schedules.map(item=>item===row?next:item)};
   await save(state);await syncAlarm(next);
   const task=state.automations.find(item=>item.id===row.automationId);
   try{return await reserve(state,task,'schedule');}
   catch(error){
    const skipped={...runRow(task,'schedule','skipped'),finishedAt:time,
     error:error?.workflowError?error.message:'The scheduled workflow could not start.'};
    await runStore.put(skipped);
    return null;
   }
  });
  if(current)await execute(current);
 }
 api.alarms?.onAlarm?.addListener(alarm=>{void onAlarm(alarm).catch(()=>{});});

 function assertScheduleAuthority(human){
  if(!human||!allowedSchedule())throw failure('schedule_hold','Scheduled execution requires approved local schedule control.');
 }
 async function syncSchedules(rows){
  if(allowedSchedule())for(const row of rows)await syncAlarm(row);
 }
 async function operate(op,args,human,check){
  await callerCheck(check);
  let state=await load();
  switch(op){
   case 'list_automations':exact(args,[]);return state.automations;
   case 'list_schedules':exact(args,[]);return state.schedules;
   case 'schedules_status':exact(args,[]);return {canEnable:allowedSchedule()};
   case 'list_runs':exact(args,['cursor','limit']);return runStore.list(args);
   case 'get_automation':exact(args,['id','revision']);return find(state.automations,args.id,args.revision);
   case 'export_spec':exact(args,[]);return serializableSpec(state);
   case 'export_workspace':{
    exact(args,[]);if(job)throw failure('busy','Finish the current workflow before exporting.');
    return {spec:serializableSpec(state),history:await runStore.exportHistory(),
     approvals:state.automations.map(({id,revision,approved})=>({id,revision,approved})),
     events:state.schedules.map(({id,revision,enabled,automationRevision,nextRunAt})=>({id,revision,enabled,automationRevision,nextRunAt}))};
   }
   case 'validate_history':
   case 'restore_history':{
    exact(args,['history']);
    if(!human||job||!Array.isArray(args.history))throw failure('invalid_backup','Invalid run history restore.');
    const ids=new Set();
    for(const row of args.history){
     if(!isObject(row)||!idOK('run',row.id)||ids.has(row.id)||!idOK('auto',row.automationId)||!isToken(row.revision)||
        !['manual','schedule'].includes(row.trigger)||!['completed','failed','skipped','interrupted'].includes(row.status)||
        !Number.isSafeInteger(row.startedAt)||row.startedAt<0||!Number.isSafeInteger(row.finishedAt)||row.finishedAt<row.startedAt||
        !Number.isSafeInteger(row.stepsCompleted)||row.stepsCompleted<0||typeof row.closed!=='boolean'||
        !(row.error===null||typeof row.error==='string'))throw failure('invalid_backup','Invalid completed run record.');
     exact(row,['id','automationId','revision','trigger','status','startedAt','finishedAt','stepsCompleted','closed','error']);ids.add(row.id);
    }
    return runStore.restoreHistory(args.history,op==='restore_history');
   }
   case 'validate_spec':
   case 'restore_spec':{
    exact(args,['backup','approvals','events']);
    if(!human)throw failure('restore_required','Automation restore requires a trusted local action.');
    const spec=verifyBackup(args.backup);
    if(args.approvals!==undefined||args.events!==undefined){
     for(const [metadata,definitions,kind] of [[args.approvals,spec.automations,'auto'],[args.events,spec.schedules,'schedule']]){
      if(!Array.isArray(metadata)||metadata.length!==definitions.length||new Set(metadata.map(row=>row?.id)).size!==definitions.length||
       metadata.some(row=>!definitions.some(item=>item.id===row?.id)||!isToken(row.revision)||
        (kind==='auto'?typeof row.approved!=='boolean':typeof row.enabled!=='boolean')))
       throw failure('invalid_backup','Invalid workflow state metadata.');
     }
    }
    if(job)throw failure('busy','Finish the current workflow before restoring.');
    const existing=serializableSpec(state);
    function plan(incoming,current){
     const indexed=new Map(current.map(row=>[row.id,row]));
     return incoming.filter(row=>{
      const prior=indexed.get(row.id);
      if(!prior)return true;
      if(JSON.stringify(prior)!==JSON.stringify(row))
       throw failure('backup_conflict','The backup conflicts with a saved workflow or scheduled event. Existing definitions were kept.');
      return false;
     });
    }
    const automations=plan(spec.automations,existing.automations);
    const schedules=plan(spec.schedules,existing.schedules);
    if(op==='validate_spec')return {automations:automations.length,schedules:schedules.length,
     automationIds:spec.automations.map(row=>row.id)};
    const addedAutomations=automations.map(row=>({...row,revision:args.approvals?.find(item=>item.id===row.id)?.revision??uuid(),approved:false}));
    const addedSchedules=schedules.map(row=>({...disabled(row),revision:args.events?.find(item=>item.id===row.id)?.revision??uuid()}));
    if(addedAutomations.length||addedSchedules.length)await save({...state,
     automations:[...state.automations,...addedAutomations],schedules:[...state.schedules,...addedSchedules]});
    return {automations:addedAutomations,schedules:addedSchedules};
   }
   case 'save_automation':{
    exact(args,['automation','expectedRevision']);
    const spec=automationSpec(args.automation);
    const previous=spec.id?find(state.automations,spec.id,args.expectedRevision):null;
    if(!previous&&args.expectedRevision!==undefined)
     throw failure('invalid_record','A new automation cannot have an expected revision.');
    if(previous&&previous.id===job?.task.id)throw failure('busy','This automation is running.');
    const row={...spec,id:spec.id??'auto-'+uuid(),revision:uuid(),approved:false};
    const affected=state.schedules.filter(item=>item.automationId===row.id&&item.enabled);
    if(affected.length)assertScheduleAuthority(human);
    const scheduleChanges=affected.map(disabled);
    state={...state,automations:[row,...state.automations.filter(item=>item.id!==row.id)],
     schedules:state.schedules.map(item=>scheduleChanges.find(update=>update.id===item.id)??item)};
    await save(state);await syncSchedules(scheduleChanges);
    return row;
   }
   case 'approve_automation':{
    exact(args,['id','revision']);
    if(!human)throw failure('approval_required','Only a local user can approve a workflow revision.');
    const previous=find(state.automations,args.id,args.revision);
    const row={...previous,approved:true};
    await save({...state,automations:state.automations.map(item=>item===previous?row:item)});
    return row;
   }
   case 'delete_automation':{
    exact(args,['id','revision']);
    const row=find(state.automations,args.id,args.revision);
    if(row.id===job?.task.id)throw failure('busy','This automation is running.');
    const affected=state.schedules.filter(item=>item.automationId===row.id&&item.enabled);
    if(affected.length)assertScheduleAuthority(human);
    await save({...state,automations:state.automations.filter(item=>item!==row),
     schedules:state.schedules.filter(item=>item.automationId!==row.id)});
    await syncSchedules(affected.map(disabled));
    return row;
   }
   case 'run_automation':
    exact(args,['id','revision']);return reserve(state,find(state.automations,args.id,args.revision),'manual',check);
   case 'save_schedule':{
    exact(args,['schedule','expectedRevision']);
    const spec=scheduleSpec(args.schedule);
    const previous=spec.id?find(state.schedules,spec.id,args.expectedRevision):null;
    if(!previous&&args.expectedRevision!==undefined)
     throw failure('invalid_record','A new schedule cannot have an expected revision.');
    if(!state.automations.some(row=>row.id===spec.automationId))throw failure('missing_automation','Choose a saved automation.');
    if(previous?.enabled)assertScheduleAuthority(human);
    const row=disabled({...spec,id:spec.id??'slot-'+uuid()});
    await save({...state,schedules:[row,...state.schedules.filter(item=>item.id!==row.id)]});
    if(previous?.enabled)await syncAlarm(row);
    return row;
   }
   case 'set_schedule_enabled':{
    exact(args,['id','revision','enabled']);
    assertScheduleAuthority(human);
    if(typeof args.enabled!=='boolean')throw failure('invalid_state','Choose whether to enable the scheduled event.');
    const previous=find(state.schedules,args.id,args.revision);
    if(previous.enabled===args.enabled)return previous;
    const task=state.automations.find(item=>item.id===previous.automationId);
    if(args.enabled&&!task?.approved)throw failure('not_approved','Approve this automation revision before enabling it.');
    const row=args.enabled?{...previous,revision:uuid(),enabled:true,
     nextRunAt:now()+previous.everyMinutes*60000,automationRevision:task.revision}:disabled(previous);
    const next={...state,schedules:state.schedules.map(item=>item===previous?row:item)};
    await save(next);
    try{await syncAlarm(row);return row;}
    catch{
     if(row.enabled)await save({...next,schedules:next.schedules.map(item=>item===row?disabled(row):item)});
     throw failure('alarm_unavailable','The browser did not confirm the scheduled event; execution was left disabled.');
    }
   }
   case 'delete_schedule':{
    exact(args,['id','revision']);
    const row=find(state.schedules,args.id,args.revision);
    if(row.enabled)assertScheduleAuthority(human);
    await save({...state,schedules:state.schedules.filter(item=>item!==row)});
    if(row.enabled)await syncAlarm(disabled(row));
    return row;
   }
   default:throw failure('invalid_op','Unknown workflow action.');
  }
 }
 async function rpc(op,args={},{human=false,check}={}){
  await startup();
  const result=await withLock(()=>operate(op,args,human===true,check));
  if(op==='run_automation')return execute(result);
  return result;
 }
 async function runTest(input,revision,target,check){
  await startup();
  const current=await withLock(async()=>{
   if(job)throw failure('busy','A workflow is already running.');
   const task={...automationSpec(input),revision};
   if(!target||new URL(target.url).origin!==task.origin)throw failure('scope','Test workflow scope differs from the tab.');
   await callerCheck(check);await requireAdmission({trigger:'test',automationId:task.id});
   const tab=await api.tabs.get(target.tabId),frame=await api.webNavigation.getFrame({tabId:target.tabId,frameId:0});
   if(tab.active!==false||tab.incognito||tab.pendingUrl||tab.url!==target.url||frame?.documentId!==target.identity.documentId||frame.url!==target.url)
    throw failure('document_changed','Choose the exact inactive test document.');
   const row=runRow(task,'test','running');
   return job={row,task,check,until:clock()+RUN_MS,touched:new Set(),tabId:tab.id,windowId:tab.windowId,removed:false,test:{url:target.url,documentId:frame.documentId}};
  });
  return execute(current);
 }
 return {rpc,startup,validateTest:automationSpec,runTest,isBusy:()=>job!==null,ownsAutomation:async id=>{
  if(!idOK('auto',id))return false;
  await startup();return withLock(async()=>(await load()).automations.some(item=>item.id===id));
 }};
}
