'use strict';
// No general chrome.* RPC. Each sandbox operation is validated against the
// live, explicit allowlist and uses the existing authorized dispatcher.
let activeControlJS=null;
let controlAPIDoc;
async function readControlAPI(){
 if(!controlAPIDoc){
  const response=await fetch(chrome.runtime.getURL('control-api.json'));
  if(!response.ok)throw Error('Live Control API documentation unavailable.');
  controlAPIDoc=await response.json();
 }
 return controlAPIDoc;
}
function validateControlArg(schema,value,path='arguments'){
 const invalid=()=>{throw Error('Invalid '+path)};
 if(schema.anyOf){
  if(!schema.anyOf.some(s=>{try{validateControlArg(s,value,path);return true}catch{return false}}))invalid();
 }
 if(schema.const!==undefined&&value!==schema.const)invalid();
 if(schema.enum&&!schema.enum.includes(value))invalid();
 if(schema.type==='object'){
  if(!value||typeof value!=='object'||Array.isArray(value))invalid();
  for(const key of schema.required??[])if(!Object.hasOwn(value,key))throw Error(path+'.'+key+' is required');
  for(const [key,item] of Object.entries(value)){
   if(Object.hasOwn(schema.properties??{},key))validateControlArg(schema.properties[key],item,path+'.'+key);
   else if(schema.additionalProperties===false)throw Error('Unknown '+path+'.'+key);
  }
 }else if(schema.type==='array'){
  if(!Array.isArray(value)||value.length<(schema.minItems??0)||value.length>(schema.maxItems??Infinity))invalid();
  if(schema.items)for(const item of value)validateControlArg(schema.items,item,path+'[]');
 }else if(schema.type==='string'){
  if(typeof value!=='string'||value.length>(schema.maxLength??Infinity)||value.length<(schema.minLength??0)||schema.pattern&&!new RegExp(schema.pattern).test(value))invalid();
 }else if(schema.type==='boolean'){if(typeof value!=='boolean')invalid();}
 else if(schema.type==='integer'||schema.type==='number'){
  if(typeof value!=='number'||!Number.isFinite(value)||schema.type==='integer'&&!Number.isSafeInteger(value)||value<(schema.minimum??-Infinity)||value>(schema.maximum??Infinity))invalid();
 }
}
function validateControlScope(name,args){
 if(!['userscript_catalog','manage_userscript','control_backup'].includes(name))return;
 if(name==='userscript_catalog'&&['list','set_global'].includes(args.op))return;
 const origin=args.expected_origin;
 const globalAllowed=name!=='manage_userscript';
 if(origin===ALL_WEBSITES){
  if(!globalAllowed||args.expected_origins!==undefined)throw Error('Invalid global scope');
 }else{
  try{checkManagedSite(origin);}catch{throw Error('Invalid website scope.');}
 }
 for(const site of args.expected_origins??[])try{checkManagedSite(site);}catch{throw Error('Invalid website scope.');}
 if(args.package){
  if(args.package.origin!==origin||args.package.origins!==undefined||args.package.world!==undefined&&args.package.world!=='isolated')throw Error('Package scope differs from the approved scope.');
 }
}
async function runControlJS(message,epoch){
 if(activeControlJS)throw Error('Control JS execution is already active.');
 recovery.admit('control_js',message.arguments??{});activity.assertEpoch(epoch);activity.check();
 const args=message.arguments??{};
 if(typeof args.js!=='string'||args.js.length>500000||Object.keys(args).some(k=>!['js','target_token'].includes(k)))throw Error('Supply JS and optional target token.');
 const doc=await readControlAPI();
 const session={id:crypto.randomUUID(),parent:message.request_id,epoch,doc,target:args.target_token,tail:Promise.resolve(),receipts:[],accept:true,serial:0};
 activeControlJS=session;let releaseOffscreen;
 try{
  releaseOffscreen=await acquireControlOffscreen();
  const response=await chrome.runtime.sendMessage({type:'control-js-run-v1',session:session.id,js:args.js,docs:doc});
  session.accept=false;
  // A dispatched operation can outlive the sandbox; retain the normal action
  // queue until that exact chain settles, rather than retrying it.
  await session.tail;
  if(!response||response.error)return {state:'error',error:response?.error??'Sandbox returned no result.',receipts:session.receipts};
  return {state:'completed',value:response.value,receipts:session.receipts};
 }finally{
  session.accept=false;await session.tail;activeControlJS=null;
  await releaseOffscreen?.();
 }
}
chrome.runtime.onMessage.addListener((message,sender,reply)=>{
 if(message?.type!=='control-js-call-v1'||sender?.id!==chrome.runtime.id||sender.url!==chrome.runtime.getURL(MANAGED_TS_OFFSCREEN))return;
 const session=activeControlJS;
 if(!session?.accept||message.session!==session.id){reply({error:'Control JS session expired.'});return;}
 const operation=async()=>{
  if(!session.accept)throw Error('Control JS session expired.');
  activity.assertEpoch(session.epoch);activity.check();
  const {name}=message,args=message.args;
  if(name==='sha256'){
   if(typeof args?.text!=='string')throw Error('Supply text to hash.');
   return {state:'completed',result:await scriptSHA(new TextEncoder().encode(args.text))};
  }
  const definition=session.doc.tools.find(t=>t.name===name);
  if(!definition)throw Error('Unknown or unavailable Control operation; use help().');
  if(!args||typeof args!=='object'||Array.isArray(args))throw Error('Operation arguments must be an object.');
  const actual={...args},fields=definition.inputSchema.properties;
  const id=session.parent+'-js-'+(++session.serial);
  if(Object.hasOwn(fields,'request_id'))actual.request_id=id;
  if(Object.hasOwn(fields,'expected_generation'))actual.expected_generation=generation;
  if(Object.hasOwn(fields,'target_token')&&!actual.target_token&&session.target)actual.target_token=session.target;
  validateControlArg(definition.inputSchema,actual);validateControlScope(name,actual);
  delete actual.request_id;delete actual.expected_generation;
  const receipt={action:name,request_id:id,state:'dispatched'};
  session.receipts.push(receipt);
  try{
   const result=await executeQueuedRequest({name,arguments:actual,request_id:id,expected_generation:generation},false,session.epoch);
   receipt.state='completed';return {state:'completed',result,generation,request_id:id};
  }catch(error){receipt.state='error';return {state:'error',error:actionErrorValue(name,error),generation,request_id:id};}
 };
 const result=session.tail.then(operation);
 session.tail=result.catch(()=>{});
 result.then(value=>reply({value}),error=>reply({error:String(error.message||error).slice(0,400)}));
 return true;
});
