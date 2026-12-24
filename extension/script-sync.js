'use strict';

// Only the manager can initiate a sync. Never serialize capabilities, revision
// history, bridge preferences or the credentials used for this request.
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
async function githubSync({repo,dataRepo,token,share,ack,publicAck},snapshot){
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
