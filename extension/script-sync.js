'use strict';

// Only the manager can enable sync. Never include capabilities, revision
// history, bridge preferences or credentials in the exported snapshot.
async function scriptSnapshot(records, autoRun, storage) {
 const scripts=[],settings=Object.create(null);
 for(const [id,{payload,enabled}] of records){
  const pkg=payload.package;
  if(!pkg)throw Error('Convert legacy scripts to packages before syncing.');
  const {factory,assets,reactiveSettings}=payload.lifecycle;
  const files=pkg.files.map(file=>{
   if(file.path!==MANAGED_UI_SETTINGS)return file;
   if(storage)settings[id]=file.source;
   return {path:file.path,source:'{}'};
  });
  const resources={...assets};
  if(Object.hasOwn(resources,MANAGED_UI_SETTINGS))resources[MANAGED_UI_SETTINGS]='{}';
  scripts.push({id,enabled,package:{...pkg,files},assets:resources,
   factory:reactiveSettings?'('+managedSettingsFactory.toString()+')('+factory+')':factory});
 }
 return {catalog:{version:1,autoRun,scripts},...(storage?{data:{version:1,settings,storage}}:{})};
}

function githubRepository(name){
 if(typeof name!=='string'||!/^[-a-z0-9]+\/[a-z0-9_.-]+$/i.test(name)||/\/\.{1,2}$/.test(name))
  throw Error('Use owner/repository for GitHub.');
 return name;
}
async function githubSync({repo,dataRepo,token,share,ack,publicAck},snapshot,identities={}){
 const include=share===true;
 if(include&&ack!==true)throw Error('Confirm sharing your data first.');
 if(typeof token!=='string'||!/^[!-~]+$/.test(token))throw Error('Enter a GitHub token with repository contents access.');
 async function target(name){
  const base='https://api.github.com/repos/'+githubRepository(name);
  async function request(path='',body,method='POST'){
   const response=await fetch(base+path,{redirect:'error',credentials:'omit',cache:'no-store',signal:AbortSignal.timeout(30000),
    headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
    ...(body?{method,body:JSON.stringify(body)}:{})});
   if(!response.ok)throw Error('GitHub '+name+' returned '+response.status+'. Check access and initialize the default branch.');
   return response.json();
  }
  const info=await request();
  if(!Number.isSafeInteger(info.id)||info.id<=0||!info.default_branch)throw Error('Invalid GitHub repository metadata.');
  if(identities[name]!==undefined&&identities[name]!==info.id)
   throw Error('Repository identity changed. Disable sync and review the destination.');
  identities[name]=info.id;
  const confirmed=publicAck?.name===name && publicAck.id===info.id;
  const ref='/heads/'+info.default_branch.split('/').map(encodeURIComponent).join('/');
  const head=(await request('/git/ref'+ref)).object.sha;
  return {name,id:info.id,needsWarning:info.private!==true&&!confirmed,async write(files,sensitive){
   const parent=await request('/git/commits/'+head);
   async function checkDestination(){
    const latest=await request();
    if(latest.id!==info.id||latest.default_branch!==info.default_branch||sensitive&&latest.private!==true&&!confirmed)
     throw Error('Repository, branch or visibility changed. Review the destination.');
   }
   await checkDestination();
   const tree=await request('/git/trees',{base_tree:parent.tree.sha,tree:Object.entries(files).map(([path,value])=>
    ({path,type:'blob',mode:'100644',content:JSON.stringify(value)+'\n'}))});
   if(tree.sha===parent.tree.sha)return;
   const commit=await request('/git/commits',{message:'Sync Control userscripts',parents:[head],tree:tree.sha});
   await checkDestination();
   await request('/git/refs'+ref,{sha:commit.sha,force:false},'PATCH');
  }};
 }
 const source=await target(repo);
 const separate=include && dataRepo && githubRepository(dataRepo).toLowerCase()!==repo.toLowerCase();
 const destination=separate?await target(dataRepo):source;
 if(include&&destination.needsWarning)return {warning:{name:destination.name,id:destination.id}};
 const {catalog,data}=await snapshot(include);
 const files={'userscripts.json':catalog};
 if(include&&!separate)files['data.json']=data;
 await source.write(files,include&&!separate);
 if(separate){
  try{await destination.write({'data.json':data},true);}
  catch(error){throw Error('Scripts pushed. Data sync incomplete. '+error.message);}
 }
 return {count:catalog.scripts.length};
}

// Tokens and acknowledgements expire with the browser session. The alarm
// survives service-worker suspension during a debounce or an interrupted push.
function createScriptAutoSync({session,alarms,serialize,sync}){
 const key='control.git',alarm='control.git.flush';
 let timer,scripts=0,data=0;
 const revision=config=>config.share?scripts+data:scripts;
 const read=async()=>(await session.get(key))[key];
 const save=config=>session.set({[key]:config});
 const status=async()=>{
  const config=await read();
  if(!config)return {enabled:false};
  const {repo,dataRepo,share,error}=config;
  return {enabled:true,repo,dataRepo,share,error};
 };
 async function flush(){
  clearTimeout(timer);timer=undefined;
  return serialize(async()=>{
   const config=await read();
   if(!config||config.paused)return;
   const before=revision(config);
   await alarms.create(alarm,{delayInMinutes:2});
   try{
    const result=await sync(config);
    if(result.warning)throw Error(result.warning.name+' is public. Disable sync and review data sharing.');
    if(config.error)await save({...config,error:''});
    if(before===revision(config))await alarms.clear(alarm);
   }catch(error){
    // Permission and visibility changes need user intervention. Retry
    // transient failures even if the worker goes to sleep in the meantime.
    const paused=/\b(?:401|403|404)\b|public|identity changed|visibility changed/i.test(error.message);
    await save({...config,paused,error:(paused?'Sync paused. ':'')+String(error.message).slice(0,240)});
    if(paused)await alarms.clear(alarm);
   }
  });
 }
 async function changed(storageOnly=false){
  if(storageOnly)++data;else ++scripts;
  const config=await read();
  if(!config||config.paused||storageOnly&&!config.share)return;
  await alarms.create(alarm,{delayInMinutes:1});
  if(!timer)timer=setTimeout(()=>void flush(),2000);
 }
 return {
  status,changed,
  onAlarm:event=>event.name===alarm?flush():undefined,
  enable:args=>serialize(async()=>{
   if(await read())throw Error('Disable sync before changing repositories.');
   const {repo,token}=args,share=args.share===true;
   const config={repo,token,share,identities:{},dataRepo:share?args.dataRepo||'':'',ack:share&&args.ack===true,
    publicAck:share?args.publicAck:null};
   const before=revision(config),result=await sync(config);
   if(result.warning)return result;
   await save(config);
   if(before!==revision(config))await changed();
   return result;
  }),
  // The caller already owns the same backup/sync serialization lane.
  // Stop future GitHub work but keep the old session profile for rollback.
  pauseForCenteral:async()=>{
   clearTimeout(timer);timer=undefined;
   const config=await read();if(config)await save({...config,paused:true,centralSuspended:true});
   await alarms.clear(alarm);
  },
  disable:()=>serialize(async()=>{
   clearTimeout(timer);timer=undefined;
   await session.remove(key);
   await alarms.clear(alarm);
   return {enabled:false};
  })
 };
}
