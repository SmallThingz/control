'use strict';
// Browser privileges belong to the worker. Packages describe effects as data.
// No callbacks, raw request contents, or Chrome objects cross into the page.
const BrowserPolicy=(()=>{
 const file='browser-policy.json', first=1700000, limit=1000;
 const privacy={
  networkPredictionEnabled:'network', webRTCIPHandlingPolicy:'network',
  hyperlinkAuditingEnabled:'websites',thirdPartyCookiesAllowed:'websites',
  topicsEnabled:'websites',fledgeEnabled:'websites',adMeasurementEnabled:'websites'
 };
 const settings=['camera','microphone','location','notifications','autoVerify','popups','cookies','images','javascript','sound','automaticDownloads'];
 const headers=/^(?:user-agent|accept|accept-language|referer|cache-control|pragma|dnt|save-data|device-memory|dpr|viewport-width|viewport-height|width|downlink|ect|rtt|sec-ch-[a-z0-9-]+|x-[a-z0-9-]+)$/;
 const object=v=>v&&typeof v==='object'&&!Array.isArray(v);
 function check(test,message){if(!test)throw Error(file+': '+message);}
 function keys(value,allowed){
  check(object(value)&&Object.keys(value).every(k=>allowed.includes(k)),'Unknown policy property.');
 }
 function section(data){
  keys(data,['requestHeaders','deny','blockWorkers','blockContent','blockResources']);
  const operations=[];
  if(data.requestHeaders!==undefined){
   check(object(data.requestHeaders),'Expected a requestHeaders object.');
   for(const [key,value] of Object.entries(data.requestHeaders)){
    const header=key.toLowerCase();
    check(headers.test(header)&&!/^x-(?:forwarded|real-ip|auth|api-key|csrf|xsrf|http-method|original-url)/.test(header),'Unsupported request header '+key);
    check(!operations.some(op=>op.header===header),'Duplicate request header.');
    check(value===null||typeof value==='string'&&/^[ -~]{1,2048}$/.test(value),'Use printable header text or null to remove.');
    operations.push(value===null?{header,operation:'remove'}:{header,operation:'set',value});
   }
  }
  if(data.blockWorkers!==undefined)check(typeof data.blockWorkers==='boolean','Invalid worker policy.');
  for(const [key,test] of [
   ['deny',k=>/^[a-z][a-z0-9-]{0,63}$/.test(k)],
   ['blockContent',k=>settings.includes(k)],
   ['blockResources',k=>['image','font','media','object','ping','websocket','script','sub_frame','stylesheet','xmlhttprequest'].includes(k)]
  ])if(data[key]!==undefined)check(Array.isArray(data[key])&&data[key].length<=64&&data[key].every(k=>typeof k==='string'&&test(k)),'Invalid '+key);
  return {...data,operations};
 }
 function compile(pkg){
  const asset=pkg.files.find(f=>f.path===file);
  if(!asset)return null;
  check(asset.source.length<=32768,'Policy too large.');
  const data=JSON.parse(asset.source);
  keys(data,['version','settings','default','features','privacy','customUserAgent']);
  check(data.version===1,'Expected version 1.');
  const global=pkg.origin==='all-websites',sites=pkg.origins??[pkg.origin];
  check(global||sites.every(s=>!s.includes('*')),'Use exact origins or all-websites.');
  if(data.settings!==undefined)check(typeof data.settings==='boolean','Invalid settings flag.');
  const prefs=data.settings?managedUISettings(pkg):{};
  check(data.features===undefined||data.settings&&object(data.features),'Features require settings.');
  const groups=Object.entries(data.features??{}).map(([k,v])=>{
   check(/^[A-Za-z][A-Za-z0-9_]*$/.test(k)&&Object.hasOwn(prefs.features??{},k)&&typeof prefs.features[k]==='boolean','Unknown settings feature '+k);
   return [k,section(v)];
  });
  const base=section(data.default??{});
  if(data.customUserAgent!==undefined){
   check(data.settings&&data.customUserAgent===true,'A custom user agent requires settings.');
   if(prefs.userAgent){
    check(typeof prefs.userAgent==='string'&&/^[ -~]{1,512}$/.test(prefs.userAgent),'Invalid user agent.');
    base.operations.push({header:'user-agent',operation:'set',value:prefs.userAgent});
   }
  }
  if(data.privacy!==undefined){
   check(global,'Browser privacy settings need all-websites scope.');
   keys(data.privacy,Object.keys(privacy));
   for(const [name,value] of Object.entries(data.privacy))
    check(name==='webRTCIPHandlingPolicy'?['disable_non_proxied_udp','default_public_interface_only','default_public_and_private_interfaces'].includes(value):value===false,'Unsupported privacy setting '+name);
  }
  const overrides=global?prefs.sites??{}:{};
  check(object(overrides)&&Object.keys(overrides).length<=200,'Invalid site overrides.');
  for(const [host,site] of Object.entries(overrides)){
   check(/^[a-z0-9.-]+$/.test(host)&&new URL('https://'+host).hostname===host&&object(site),'Invalid site override.');
  }
  const rules=[],blocks=new Map();
  function plan(condition,local,pattern,priority){
   if(!(local.enabled??prefs.enabled??true))return;
   const request=new Map(),deny=new Set(),resources=new Set(),response=[];
   let workers=false;
   const active=[base,...groups.filter(([k])=>local.features?.[k]??prefs.features[k]).map(([,v])=>v)];
   for(const group of active){
    for(const item of group.operations)request.set(item.header,item);
    for(const feature of group.deny??[])deny.add(feature);
    for(const type of group.blockResources??[])resources.add(type);
    workers||=group.blockWorkers;
    for(const key of group.blockContent??[]){
     if(!pattern||key==='autoVerify'&&prefs.browserPrivacy===false)continue;
     if(!blocks.has(key))blocks.set(key,new Set());
     blocks.get(key).add(pattern);
    }
   }
   if(workers)response.push({header:'content-security-policy',operation:'append',value:"worker-src 'none'"});
   if(deny.size)response.push({header:'permissions-policy',operation:'append',value:[...deny].map(k=>k+'=()').join(', ')});
   if(request.size)rules.push({priority,condition:{...condition,resourceTypes:['main_frame','sub_frame','stylesheet','script','image','font','object','xmlhttprequest','ping','csp_report','media','websocket','other']},action:{type:'modifyHeaders',requestHeaders:[...request.values()]}});
   if(response.length)rules.push({priority,condition:{...condition,resourceTypes:['main_frame','sub_frame']},action:{type:'modifyHeaders',responseHeaders:response}});
   if(resources.size)rules.push({priority,condition:{...condition,resourceTypes:[...resources]},action:{type:'block'}});
  }
  const escape=s=>s.replace(/[.*+?^${}()|[\]\\]/g,'\\$&');
  if(global){
   const excluded=Object.keys(overrides);
   // Chrome contentSettings has no neutral, more-specific override. Release
   // the wildcard block when an exception exists. Document policies remain.
   plan({regexFilter:'^(https?|wss?)://',...(excluded.length?{excludedRequestDomains:excluded}:{})},{},excluded.length?null:'<all_urls>',1);
   for(const [host,local] of Object.entries(overrides)){
    plan({regexFilter:'^(https?|wss?)://'+escape(host)+'(:[0-9]+)?/'},local,'*://'+host+'/*',2);
   }
  }else for(const site of sites){
   const u=new URL(site);
   check(!(base.blockContent?.length||groups.some(([,g])=>g.blockContent?.length)),'Native content settings require all-websites scope. Use deny for a single origin.');
   plan({regexFilter:'^'+(u.protocol==='https:'?'(https|wss)':'(http|ws)')+'://'+escape(u.host)+'/'},{},null,3);
  }
  check(rules.length<=limit,'Too many rules.');
  return {rules,blocks,privacy:prefs.enabled===false||prefs.browserPrivacy===false?{}:data.privacy??{}};
 }
 function install(browser,registry){
  const key='control_browser_policy_owners_v1',dnr=browser.declarativeNetRequest;
  let tail=Promise.resolve(),status={pending:true};
  async function apply(){
   const plans=[],warnings=[];
   try{
    for(const pkg of await registry.policySources()){
     try{const plan=compile(pkg);if(plan)plans.push(plan);}
     catch(e){warnings.push(pkg.name+': '+e.message);}
    }
   }catch{warnings.push('Userscript registry unavailable. Releasing browser rules.');}
   const rules=[],blocks=new Map(),controls={};
   for(const plan of plans){
    if(rules.length+plan.rules.length>limit){warnings.push('Browser policy rule limit reached.');continue;}
    for(const rule of plan.rules)rules.push({...rule,id:first+rules.length});
    Object.assign(controls,plan.privacy);
    for(const [k,patterns] of plan.blocks){
     if(!blocks.has(k))blocks.set(k,new Set());
     for(const p of patterns)blocks.get(k).add(p);
    }
   }
   const old=(await browser.storage.local.get(key))[key]??{privacy:[],blocks:[]};
   const owned={privacy:[...new Set([...old.privacy,...Object.keys(controls)])],blocks:[...new Set([...old.blocks,...blocks.keys()])]};
   await browser.storage.local.set({[key]:owned});
   const keep={privacy:[],blocks:[]};
   let installed=0;
   if(dnr){
    const previous=(await dnr.getDynamicRules()).filter(r=>r.id>=first&&r.id<first+limit);
    const ids=previous.map(r=>r.id);
    try{
     if(ids.length||rules.length)await dnr.updateDynamicRules({removeRuleIds:ids,addRules:rules});
     installed=rules.length;
    }catch(e){
     if(ids.length)await dnr.updateDynamicRules({removeRuleIds:ids});
     warnings.push('Header rules: '+e.message);
    }
   }else if(rules.length)warnings.push('Network rules unavailable.');
   for(const k of owned.privacy){
    const api=browser.privacy?.[privacy[k]]?.[k];
    if(!api){warnings.push(k+' unsupported');continue;}
    try{
     if(!Object.hasOwn(controls,k)){await api.clear({scope:'regular'});continue;}
     keep.privacy.push(k);
     const current=await api.get({});
     if(current.value!==controls[k])await api.set({value:controls[k],scope:'regular'});
     if((await api.get({})).value!==controls[k])warnings.push(k+' controlled elsewhere');
    }catch{if(!keep.privacy.includes(k))keep.privacy.push(k);warnings.push(k+' unavailable');}
   }
   for(const k of owned.blocks){
    const api=browser.contentSettings?.[k];
    if(!api){warnings.push(k+' unsupported');continue;}
    try{
     await api.clear({scope:'regular'});
     for(const primaryPattern of blocks.get(k)??[])await api.set({primaryPattern,setting:'block',scope:'regular'});
     if(blocks.has(k))keep.blocks.push(k);
    }catch{keep.blocks.push(k);warnings.push(k+' unavailable');}
   }
   await browser.storage.local.set({[key]:keep});
   status={scripts:plans.length,rules:installed,privacy:keep.privacy,content:keep.blocks,warnings};
  }
  const sync=()=>tail=tail.then(apply).catch(e=>{status={warnings:[e.message]};console.warn('Browser policy:',e.message);});
  browser.storage.onChanged.addListener((changes,area)=>{
   if(area==='local'&&(changes[SCRIPT_CATALOG_KEY]||changes[SCRIPT_GLOBAL_KEY]))void sync();
  });
  browser.permissions.onRemoved.addListener(sync);
  browser.permissions.onAdded.addListener(sync);
  return {sync,status:()=>status};
 }
 return {compile,install};
})();
