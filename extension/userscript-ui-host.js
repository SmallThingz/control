'use strict';
globalThis.mountUserscriptUI=async function(mount,id,site,surface,options={}){
 async function request(op,args={}){
  const r=await chrome.runtime.sendMessage({type:'userscript-ui',op,id,...args});
  if(!r||r.error)throw Error(r?.error??'Settings unavailable.');
  return r.value;
 }
 const data=await request('read',{site});
 const shell=document.createElement('section');shell.className='script-ui-shell '+surface+'-surface';
 const body=document.createElement('div');body.className='script-ui-body';
 const status=document.createElement('p');status.className='script-ui-error';status.hidden=true;status.setAttribute('role','alert');
 let sha=data.sha256,closed=false,queued=0,operations=Promise.resolve();
 const frame=document.createElement('iframe');
 frame.title=data.name+' settings';frame.setAttribute('sandbox','allow-scripts allow-forms');
 frame.src=chrome.runtime.getURL('userscript-ui-sandbox.html');
 frame.className='script-ui-frame';
 frame.style.cssText='width:100%;height:1px;border:0;display:block;color-scheme:light dark';
 const channel=new MessageChannel();
 let refreshing=false,checking=false,dirty=false,draft=false,draftRevision=0,ready=false;
 const changes=(updates,area)=>{
  if(closed||area!=='local'||!updates.managed_userscripts_v1)return;
  const find=value=>value?.scripts?.find(row=>row.package?.name===data.name&&row.sha256===sha);
  if(find(updates.managed_userscripts_v1.newValue))return;
  dirty=true;void refreshChanged();
 };
 async function refreshChanged(){
  if(!dirty||closed||queued||checking||refreshing||!ready)return;
  dirty=false;checking=true;
  try{
   const latest=await request('read',{site});
   if(latest.sha256===sha||closed)return;
   if(queued||refreshing){dirty=true;return;}
   if(draft){
    status.hidden=false;status.textContent='Settings changed elsewhere. Your unsaved edits are retained; refresh to load the latest settings.';
    return;
   }
   await navigate('refresh');
  }
  catch(error){if(!closed){status.hidden=false;status.textContent=error.message;}}
  finally{checking=false;if(dirty&&!queued&&!refreshing&&!closed)void refreshChanged();}
 }
 chrome.storage.onChanged.addListener(changes);
 const close=()=>{closed=true;chrome.storage.onChanged.removeListener(changes);channel.port1.close();shell.remove();};
 async function navigate(action){
  if(closed)return;
  if(queued||refreshing)throw Error('Wait for the current settings operation.');
  if(action==='back'){await options.back?.();return;}
  if(action==='fullSettings'&&surface==='popup'){await openUserscriptUIPage(id,data.site);return;}
  if(action!=='refresh')throw Error('Unknown settings navigation.');
  refreshing=true;
  try{
   if(options.refresh)await options.refresh();
   else {await mountUserscriptUI(mount,id,site,surface,options);close();}
  }finally{refreshing=false;}
 }
 channel.port1.onmessage=async ({data:message})=>{
  if(closed)return;
  if(message?.type==='ready'){ready=true;void refreshChanged();return;}
  if(message?.type==='draft'){draft=message.value===true;draftRevision++;return;}
  if(message?.type==='resize'&&Number.isFinite(message.height)){
   const height=Math.max(1,Math.min(100000,Math.ceil(message.height)));
   if(frame.style.height!==height+'px')frame.style.height=height+'px';return;
  }
  if(!['save','message','navigate','reload'].includes(message?.type)||!Number.isSafeInteger(message.id))return;
  const reply=value=>{if(!closed)channel.port1.postMessage({id:message.id,...value});};
  if(message.type==='navigate'){
   try{await navigate(message.action);reply({value:true});}catch(error){reply({error:String(error.message)});}
   return;
  }
  if(refreshing){reply({error:'Settings are being refreshed.'});return;}
  // A status request and a user's immediate toggle may arrive together.
  // Preserve their arrival order and always use the last acknowledged revision.
  const revision=draftRevision;
  queued++;
  operations=operations.then(async()=>{
   if(closed)return;
   try{
    const value=message.type==='save'
     ?await request('save',{sha256:sha,settings:message.settings,binding:data.binding})
     :message.type==='reload'
     ?await request('reload',{sha256:sha,binding:data.binding})
     :await request('message',{sha256:sha,binding:data.binding,frameId:message.frameId,documentId:message.documentId,message:message.message});
    if(message.type==='save'){
     sha=value.sha256;
     if(draftRevision===revision)draft=false;
     status.hidden=true;status.textContent='';
    }
    reply({value});
   }catch(error){reply({error:String(error.message)});}
  }).finally(()=>{queued--;void refreshChanged();});

 };
 frame.addEventListener('load',()=>frame.contentWindow.postMessage({type:'userscript-ui-init',html:data.html,css:data.css,js:data.js,settings:data.settings,site:data.site,surface,writable:data.ui.settings},'*',[channel.port2]),{once:true});
 // Header belongs to this custom settings surface, not the normal
 // Control popup header. The package can opt out independently per view.
 if(data.layout?.header!==false){
  const header=document.createElement('header');header.className='script-ui-header';
  const title=document.createElement('strong');title.textContent=data.name;title.title=data.name;
  const right=document.createElement('div');right.className='script-ui-actions';
  const action=(label,path,run)=>{
   const b=document.createElement('button');b.type='button';b.title=label;b.setAttribute('aria-label',label);
   b.innerHTML='<svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="'+path+'"/></svg>';
   b.onclick=()=>{if(!closed)Promise.resolve().then(run).catch(error=>{if(!closed){status.hidden=false;status.textContent=error.message;}});};
   return b;
  };
  const back=action('Back','M14 6l-6 6 6 6M8 12h12',()=>navigate('back'));
  if(surface==='popup')right.append(action('Full settings','M13 4h7v7M20 4l-9 9M10 5H5a1 1 0 0 0-1 1v13a1 1 0 0 0 1 1h13a1 1 0 0 0 1-1v-5',()=>navigate('fullSettings')));
  const refresh=action('Refresh settings','M20 11a8 8 0 1 0-2 7M20 4v7h-7',async()=>{
   refresh.disabled=true;
   try{await navigate('refresh');}finally{refresh.disabled=false;}
  });
  right.append(refresh);header.append(back,title,right);shell.append(header);
 }
 shell.addEventListener('keydown',event=>{
  if(event.key==='Escape'&&!event.defaultPrevented&&surface==='popup'){
   event.preventDefault();void navigate('back').catch(()=>{});
  }
 });
 body.append(status,frame);shell.append(body);mount.replaceChildren(shell);
 return {name:data.name,close};
};
globalThis.userscriptGear=function(name){
 const b=document.createElement('button');b.type='button';b.title='Custom settings';b.setAttribute('aria-label','Custom settings for '+name);
 b.className='script-custom-gear';b.innerHTML='<svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="1.7"><path d="m10 3 4 0 .7 2.4 2 .9 2.2-1.2 2 3.4-1.8 1.8v2.4l1.8 1.8-2 3.4-2.2-1.2-2 .9-.7 2.4h-4l-.7-2.4-2-.9-2.2 1.2-2-3.4 1.8-1.8v-2.4L3.1 8.5l2-3.4 2.2 1.2 2-.9z"/><circle cx="12" cy="11.5" r="3"/></svg>';
 return b;
};
globalThis.openUserscriptUIPage=async function(id,site){
 const url=new URL(chrome.runtime.getURL('userscript-ui.html'));url.searchParams.set('id',id);
 if(site)url.searchParams.set('site',site);
 await chrome.tabs.create({url:url.href});
};
