'use strict';
const byID=id=>document.getElementById(id);
const popupTabKey='control_popup_tab';
let restoreOpenFiles=()=>{};
const tabs=['userscripts','connection'].map(name=>({
 name,tab:byID('tab-'+name),panel:byID('panel-'+name),
}));
let activeTab=null,storedTab,tabWrites=0,popupInteracted=false;
function retainPopupIntent(){popupInteracted=true;}
function selectTab(name,persist=true){
 if(persist)retainPopupIntent();
 const selected=tabs.find(entry=>entry.name===name)??tabs[0];
 if(activeTab!==selected||!byID('custom-popup').hidden){
  closeCustomUI();
  activeTab=selected;
  for(const entry of tabs){
   const active=entry===selected;
   entry.tab.setAttribute('aria-selected',String(active));
   entry.tab.tabIndex=active?0:-1;
   entry.panel.hidden=!active;
  }
  if(selected.name==='userscripts')restoreOpenFiles();
 }
 if(persist&&storedTab!==selected.name){
  storedTab=selected.name;
  const write=++tabWrites;
  void chrome.storage.local.set({[popupTabKey]:selected.name}).catch(()=>{
   if(write===tabWrites)storedTab=undefined;
  });
 }
}
selectTab('userscripts',false);
document.addEventListener('pointerdown',retainPopupIntent,true);
document.addEventListener('keydown',retainPopupIntent,true);
void chrome.storage.local.get(popupTabKey).then(row=>{
 if(!tabWrites)storedTab=row[popupTabKey];
 if(!popupInteracted)selectTab(row[popupTabKey]??localStorage.getItem('control.popup.tab'),false);
}).catch(()=>{});
for(const [index,{name,tab}] of tabs.entries()){
 tab.addEventListener('click',()=>selectTab(name));
 tab.addEventListener('keydown',event=>{
  let next;
  if(event.key==='Home')next=0;
  else if(event.key==='End')next=tabs.length-1;
  else if(event.key==='ArrowLeft')next=(index+tabs.length-1)%tabs.length;
  else if(event.key==='ArrowRight')next=(index+1)%tabs.length;
  else return;
  event.preventDefault();
  selectTab(tabs[next].name);
  tabs[next].tab.focus();
 });
}

const control=byID('control'),status=byID('connection');
const version=byID('control-version');
if(version)version.textContent='Version '+chrome.runtime.getManifest().version;
let current=null,busy=false,pairingReady=false,paired=false,pairingBusy=false,viewerConnected=true,reloading=false;
let activityOwner=null,activityRevision=-1;
const pairingForm=byID('pair-control'),pairPort=byID('cli-port'),pairKey=byID('cli-key'),pairSubmit=byID('pair-submit'),reload=byID('bridge-reload');
const pairSettings=byID('pair-settings');
let pairDisclosureChosen=false;
// A native summary activation may precede the async saved pairing metadata.
// Respect it (pointer or keyboard click), without changing native disclosure.
pairSettings.querySelector('summary').addEventListener('click',()=>{pairDisclosureChosen=true;});
function pairingControls(){
 const unavailable=busy||pairingBusy||reloading||!viewerConnected;
 pairPort.disabled=pairKey.disabled=pairSubmit.disabled=!pairingReady||unavailable;
 reload.disabled=unavailable;
 pairingForm.setAttribute('aria-busy',String(pairingBusy||reloading||!pairingReady));
 pairKey.required=!paired;pairKey.placeholder=paired?'Unchanged':'';
 pairSubmit.textContent=pairingBusy?'Working…':paired?'Save and reconnect':'Pair';
}
function render(state){
 current=state;
 control.setAttribute('aria-checked',String(!state.paused));
 control.disabled=busy||pairingBusy||reloading||!viewerConnected;
 pairingControls();
 const exceptional=!viewerConnected?'Disconnected':state.recovery?.restricted?'Recovery active':!state.connected?'Disconnected':'';
 status.textContent=!viewerConnected?'Disconnected':pairingBusy?'Updating connection…':reloading?'Reloading…':exceptional||(state.paused?'Paused':'Connected');
 status.dataset.problem=String(!!exceptional);
 if(viewerConnected&&state.storageError)warn('Could not persist the pause setting.','connection');
}
// Only the original activity-view port can establish the current worker
// generation. A one-off reply cannot revive a disconnected owner or
// override a newer port snapshot. Local busy rendering remains immediate.
function renderRemote(state,fromPort=false){
 if(!viewerConnected||!state||typeof state.viewOwner!=='string'||
    !Number.isSafeInteger(state.viewRevision)||state.viewRevision<0)return;
 if(fromPort&&activityOwner===null)activityOwner=state.viewOwner;
 if(state.viewOwner!==activityOwner||state.viewRevision<=activityRevision)return;
 activityRevision=state.viewRevision;
 render(state);
}
function warn(value,panel='userscripts'){
 const notice=byID(panel==='connection'?'connection-error':'popup-error');
 notice.hidden=!value;notice.textContent=value;
}
async function request(type,extra){
 const response=await chrome.runtime.sendMessage({type,...extra});
 if(!response||response.error)throw Error(response?.error||'Browser control is unavailable.');
 renderRemote(response.value);
}
control.addEventListener('click',async()=>{
 if(!current||busy||pairingBusy||reloading||!viewerConnected)return;
 busy=true;render(current);warn('','connection');
 try{await request('activity-pause',{paused:!current.paused});}catch(error){if(viewerConnected)warn(error.message,'connection');}
 finally{busy=false;if(viewerConnected)render(current);}
});
async function openManager(scriptId,{file}={}){
 const url=new URL(chrome.runtime.getURL('/manager.html'));
 if(scriptId)url.searchParams.set('script_id',scriptId);
 else url.searchParams.set('view','home');
 if(file)url.searchParams.set('file',file);
 const existing=(await chrome.tabs.query({currentWindow:true})).find(tab=>tab.url===url.href||tab.pendingUrl===url.href);
 if(existing)await chrome.tabs.update(existing.id,{active:true});
 else await chrome.tabs.create({url:url.href});
}
byID('control-home').addEventListener('click',()=>{
 void openManager().catch(error=>warn(error.message,byID('panel-connection').hidden?'userscripts':'connection'));
});
const port=chrome.runtime.connect({name:'activity-view'});
port.onMessage.addListener(state=>renderRemote(state,true));
port.onDisconnect.addListener(()=>{
 viewerConnected=false;
 if(current)render({...current,connected:false,current:null});
 else{control.disabled=true;pairingControls();status.textContent='Disconnected';status.dataset.problem='true';}
 warn('Connection view disconnected. Reopen this popup to reconnect.','connection');
});
// The admitted activity-view port delivers its current snapshot once.
// There is no duplicate initial one-off status request or stale reply.

var customUI,customTicket=0;
function closeCustomUI(){
 customTicket++;customUI?.close();customUI=null;
 byID('custom-popup').hidden=true;document.querySelector('.popup-header').hidden=false;byID('custom-mount').replaceChildren();
}
async function showCustomUI(item,site){
 retainPopupIntent();closeCustomUI();const ticket=++customTicket;
 byID('panel-userscripts').hidden=true;
 byID('custom-popup').hidden=false;document.querySelector('.popup-header').hidden=true;
 const mount=document.createElement('div');mount.textContent='Loading settings...';byID('custom-mount').replaceChildren(mount);
 const back=()=>{
  selectTab('userscripts');
  siteList.querySelector('li[data-script-id="'+item.id+'"] [data-script-control="custom-settings"]')?.focus({preventScroll:true});
  refreshSite();
 };
 try{const ui=await mountUserscriptUI(mount,item.id,site,'popup',{back,refresh:()=>showCustomUI(item,site)});
  if(ticket!==customTicket){ui.close();return;}customUI=ui;
 }catch(error){if(ticket===customTicket){
  const button=document.createElement('button');button.type='button';button.textContent='Back';button.onclick=back;
  const message=document.createElement('p');message.textContent=error.message;
  mount.replaceChildren(button,message);
 }}
}
document.addEventListener('keydown',event=>{if(event.key==='Escape'&&!event.defaultPrevented&&!byID('custom-popup').hidden){event.preventDefault();selectTab('userscripts');refreshSite();}});
const siteList=byID('site-scripts'),siteEmpty=byID('site-empty');
let siteItems=null,scriptBusy=false,siteRevision=0;
let expandedScript=null;
const filePositions=new Map();
const filePanelMotion=new WeakMap();
const fileRowHeight=24,visibleFileRows=16;
let stateTimer=0;
function siteIcon(item){
 const box=document.createElement('span');box.className='popup-site-icon';box.setAttribute('aria-hidden','true');
 let origin;
 try{const url=new URL(item.origin??item.scope);if(['http:','https:'].includes(url.protocol))origin=url;}catch{}
 box.textContent=(origin?.hostname.charAt(0)||item.name?.charAt(0)||'S').toUpperCase();
 if(item.icon||origin){
  const img=document.createElement('img');img.alt='';img.hidden=true;
  const endpoint=new URL(chrome.runtime.getURL('/_favicon/'));
  if(origin)endpoint.searchParams.set('pageUrl',origin.origin+'/');endpoint.searchParams.set('size','16');
  img.addEventListener('load',()=>{img.hidden=false;},{once:true});
  img.addEventListener('error',()=>img.remove(),{once:true});
  img.src=item.icon||endpoint.href;box.append(img);
 }
 return box;
}
function fileTree(files){
 const roots=[],folders=new Map();
 for(const {path} of files){
  const parts=path.split('/'),name=parts.pop();
  let siblings=roots,prefix='';
  for(const dir of parts){
   prefix+=dir+'/';
   let folder=folders.get(prefix);
   if(!folder){
    folder={key:prefix,name:dir,children:[]};
    folders.set(prefix,folder);siblings.push(folder);
   }
   siblings=folder.children;
  }
  siblings.push({key:path,name});
 }
 return roots;
}
function treeIcon(folder){
 const icon=document.createElementNS('http://www.w3.org/2000/svg','svg');
 icon.setAttribute('viewBox','0 0 16 16');icon.setAttribute('aria-hidden','true');
 const path=document.createElementNS(icon.namespaceURI,'path');
 path.setAttribute('d',folder?'M1.5 4.5h5l1.5 2h6.5v6h-13z':'M4 2h5l3 3v9H4z M9 2v3h3');
 icon.append(path);return icon;
}
function createFilePanel(item,files){
 const panel=document.createElement('div'),toolbar=document.createElement('div');
 const count=document.createElement('span'),edit=document.createElement('button'),actions=document.createElement('div'),settings=document.createElement('button');
 const list=document.createElement('div'),space=document.createElement('div'),rows=document.createElement('div');
 panel.id='files-'+item.id;panel.className='script-files';
 toolbar.className='script-files-toolbar';
 count.textContent=files.length+(files.length===1?' file':' files');
 edit.type='button';edit.textContent='Edit script';edit.dataset.scriptControl='editor';
 edit.addEventListener('click',()=>void openManager(item.id).catch(error=>warn(error.message)));
 actions.className='script-files-actions';
 settings.type='button';settings.className='script-settings';settings.dataset.scriptControl='settings';
 settings.title='Script settings';settings.setAttribute('aria-label','Settings for '+item.name);
 settings.innerHTML='<svg viewBox="0 0 16 16" aria-hidden="true"><path d="M3 4h10M3 8h10M3 12h10M6 2v4M10 6v4M7 10v4"/></svg>';
 settings.addEventListener('click',()=>void openManager(item.id,{file:'@settings'}).catch(error=>warn(error.message)));
 actions.append(edit,settings);toolbar.append(count,actions);panel.append(toolbar);
 if(!files.length)return {panel};

 const roots=fileTree(files),previous=filePositions.get(item.id);
 const state=previous?.sha256===item.sha256?previous:{sha256:item.sha256,top:0,index:0,open:new Set()};
 filePositions.set(item.id,state);
 list.className='script-file-list';list.tabIndex=0;list.dataset.scriptControl='files';
 list.setAttribute('role','tree');list.setAttribute('aria-label','Files in '+item.name);
 list.style.setProperty('--file-row-height',fileRowHeight+'px');
 space.className='script-file-space';space.setAttribute('role','presentation');
 rows.className='script-file-window';rows.setAttribute('role','presentation');
 space.append(rows);list.append(space);panel.append(list);

 const visible=[];
 let renderedFirst=-1,renderedLast=-1,renderedIndex=-1;
 function rebuildTree(){
  visible.length=0;
  function visit(siblings,level,parent){
   for(let i=0;i<siblings.length;i++){
    const node=siblings[i],index=visible.length;
    visible.push({node,level,parent,position:i+1,size:siblings.length});
    if(node.children&&state.open.has(node.key))visit(node.children,level+1,index);
   }
  }
  visit(roots,1,-1);
  renderedFirst=-1;
  list.style.blockSize=Math.min(visible.length,visibleFileRows)*fileRowHeight+'px';
  space.style.blockSize=visible.length*fileRowHeight+'px';
 }
 rebuildTree();
 const rowId=index=>panel.id+'-'+index;
 function renderFiles(){
  const height=list.clientHeight;
  if(!height)return;
  state.top=list.scrollTop;
  const visibleFirst=Math.floor(state.top/fileRowHeight);
  const visibleLast=Math.min(visible.length-1,Math.ceil((state.top+height)/fileRowHeight)-1);
  const first=Math.max(0,visibleFirst-1),last=Math.min(visible.length-1,visibleLast+1);
  state.index=Math.max(visibleFirst,Math.min(visibleLast,state.index));
  if(first===renderedFirst&&last===renderedLast&&state.index===renderedIndex)return;
  renderedFirst=first;renderedLast=last;renderedIndex=state.index;
  const fragment=document.createDocumentFragment();
  for(let index=first;index<=last;index++){
   const {node,level,position,size}=visible[index];
   const row=document.createElement('button'),caret=document.createElement('span'),name=document.createElement('span');
   const folder=!!node.children;
   row.type='button';row.tabIndex=-1;row.id=rowId(index);row.className='script-file';row.dataset.index=String(index);
   row.style.setProperty('--tree-indent',Math.min(level-1,8)*12+'px');
   row.title=folder?node.key.slice(0,-1):node.key;
   row.setAttribute('role','treeitem');row.setAttribute('aria-selected',String(index===state.index));
   row.setAttribute('aria-level',String(level));row.setAttribute('aria-posinset',String(position));
   row.setAttribute('aria-setsize',String(size));
   if(folder)row.setAttribute('aria-expanded',String(state.open.has(node.key)));
   caret.className='script-tree-caret';caret.setAttribute('aria-hidden','true');
   name.className='script-tree-name';name.textContent=node.name;
   row.append(caret,treeIcon(folder),name);fragment.append(row);
  }
  rows.style.transform='translateY('+first*fileRowHeight+'px)';
  rows.replaceChildren(fragment);list.setAttribute('aria-activedescendant',rowId(state.index));
 }
 function move(index){
  state.index=Math.max(0,Math.min(visible.length-1,index));
  const y=state.index*fileRowHeight;
  if(y<list.scrollTop)list.scrollTop=y;
  else if(y+fileRowHeight>list.scrollTop+list.clientHeight)list.scrollTop=y+fileRowHeight-list.clientHeight;
  renderFiles();
 }
 function choose(index){
  const entry=visible[index];
  if(!entry)return;
  const {node}=entry;
  if(!node.children){
   void openManager(item.id,{file:node.key}).catch(error=>warn(error.message));
   return;
  }
  if(state.open.has(node.key))state.open.delete(node.key);
  else state.open.add(node.key);
  rebuildTree();move(index);
 }
 list.addEventListener('scroll',renderFiles,{passive:true});
 list.addEventListener('click',event=>{
  const row=event.target.closest('.script-file');
  if(!row)return;
  list.focus({preventScroll:true});choose(Number(row.dataset.index));
 });
 list.addEventListener('keydown',event=>{
  let next=state.index;
  const {node,parent}=visible[next];
  switch(event.key){
   case 'ArrowDown':next++;break;
   case 'ArrowUp':next--;break;
   case 'PageDown':next+=visibleFileRows;break;
   case 'PageUp':next-=visibleFileRows;break;
   case 'Home':next=0;break;
   case 'End':next=visible.length-1;break;
   case 'ArrowRight':
    if(!node.children)return;
    if(!state.open.has(node.key)){event.preventDefault();choose(next);return;}
    next++;break;
   case 'ArrowLeft':
    if(node.children&&state.open.has(node.key)){event.preventDefault();choose(next);return;}
    if(parent<0)return;
    next=parent;break;
   case 'Enter':case ' ':event.preventDefault();choose(next);return;
   default:return;
  }
  event.preventDefault();move(next);
 });
 return {panel,restore(){if(list.clientHeight){list.scrollTop=state.top;renderFiles();}}};
}
function animateFilePanel(panel,opening,finish){
 if(!panel||matchMedia('(prefers-reduced-motion: reduce)').matches||typeof panel.animate!=='function'){
  finish?.();return;
 }
 const full=panel.getBoundingClientRect().height;
 filePanelMotion.get(panel)?.cancel();
 if(!full){finish?.();return;}
 const shown={height:full+'px',opacity:1},hidden={height:'0px',opacity:.65};
 panel.style.overflow='clip';
 const animation=panel.animate(opening?[hidden,shown]:[shown,hidden],
  {duration:opening?150:120,easing:'cubic-bezier(.2,.75,.25,1)',fill:opening?'none':'forwards'});
 filePanelMotion.set(panel,animation);
 void animation.finished.then(()=>{
  if(!panel.isConnected||filePanelMotion.get(panel)!==animation)return;
  filePanelMotion.delete(panel);
  panel.style.removeProperty('overflow');
  finish?.();
 },()=>{});
}
function renderSite(data,restoreFocus,animateOpenId){
 siteItems=data;
 const items=Array.isArray(data?.items)?data.items:[];
 const focus=document.activeElement;
 const focusedRow=focus?.closest('li[data-script-id]');
 if(!restoreFocus&&focusedRow)restoreFocus={id:focusedRow.dataset.scriptId,control:focus.dataset.scriptControl};
 if(expandedScript&&!items.some(item=>item.id===expandedScript))expandedScript=null;
 restoreOpenFiles=()=>{};
 siteList.hidden=!items.length;siteEmpty.hidden=!!items.length;
 siteEmpty.textContent=data?.available===false?'Userscripts unavailable':data?.globalEnabled===false?
  'Userscripts paused':'No matching userscripts';
 let restore;
 siteList.replaceChildren(...items.map(item=>{
  const li=document.createElement('li'),line=document.createElement('div'),open=document.createElement('button');
  const name=document.createElement('span'),toggle=document.createElement('button'),thumb=document.createElement('span');
  const rerun=document.createElement('button');
  const disclosure=document.createElement('span');
  const expanded=expandedScript===item.id,files=Array.isArray(item.files)?item.files:[];
  li.className='popup-script';li.dataset.scriptId=item.id;
  line.className='popup-script-line';
  disclosure.className='script-disclosure';disclosure.setAttribute('aria-hidden','true');
  open.type='button';open.className='script-open';open.dataset.scriptControl='accordion';
  open.setAttribute('aria-expanded',String(expanded));open.setAttribute('aria-controls','files-'+item.id);
  name.className='script-name';name.textContent=item.name;name.title=item.name;
  open.append(disclosure,siteIcon(item),name);
  open.addEventListener('click',()=>{
   const focusState={id:item.id,control:'accordion'};
   if(expandedScript!==item.id){
    expandedScript=item.id;renderSite(siteItems,focusState,item.id);return;
   }
   expandedScript=null;
   const panel=li.querySelector('.script-files');
   open.setAttribute('aria-expanded','false');
   open.focus({preventScroll:true});
   if(panel){panel.inert=true;panel.setAttribute('aria-hidden','true');}
   animateFilePanel(panel,false,()=>{if(!expandedScript)renderSite(siteItems,focusState);});
  });
  toggle.type='button';toggle.className='switch';toggle.setAttribute('role','switch');
  toggle.dataset.scriptControl='toggle';
  toggle.setAttribute('aria-label','Auto-run '+item.name);
  toggle.setAttribute('aria-checked',String(!!item.enabled));
  const unavailable=scriptBusy||data.available===false||item.conflict===true;
  toggle.disabled=unavailable;
  toggle.title=item.enabled?'Turn auto-run off':'Turn auto-run on';
  if(data.globalEnabled===false&&!item.enabled)toggle.title='Enable for when global auto-run resumes';
  if(data.globalEnabled!==false){
   if(item.enabled&&!item.registered)toggle.title='Auto-run enabled; browser access pending';
   else if(item.kind!=='legacy')toggle.title=item.enabled?'Turn off and unload in this tab':'Turn on and load in this tab';
  }
  thumb.setAttribute('aria-hidden','true');toggle.append(thumb);
  toggle.addEventListener('click',()=>void enableSite(item));

  rerun.type='button';rerun.className='script-reload';rerun.setAttribute('aria-label','Reload script '+item.name);
  rerun.dataset.scriptControl='reload';
  rerun.title='Reload script in this tab';
  rerun.disabled=unavailable||data.globalEnabled===false||item.reloadable===false||item.kind==='legacy';
  const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');
  svg.setAttribute('viewBox','0 0 16 16');svg.setAttribute('aria-hidden','true');
  const path=document.createElementNS(svg.namespaceURI,'path');
  path.setAttribute('d','M13.5 7a5.6 5.6 0 1 0-.2 2.8M13.7 3.45v3.85H9.85');
  svg.append(path);rerun.append(svg);
  rerun.addEventListener('click',()=>void reloadSite(item));
  line.append(open,rerun);
  if(item.ui?.popup||item.ui?.page){
   const gear=userscriptGear(item.name);gear.dataset.scriptControl='custom-settings';
   gear.addEventListener('click',()=>void showCustomUI(item,data.site??item.origin));line.append(gear);
  }
  line.append(toggle);li.append(line);
  if(expanded){
   const {panel,restore:restoreFiles}=createFilePanel(item,files);
   li.append(panel);if(restoreFiles)restoreOpenFiles=restoreFiles;
  }else{
   const panel=document.createElement('div');panel.id='files-'+item.id;panel.hidden=true;li.append(panel);
  }
  if(restoreFocus?.id===item.id)restore=li.querySelector(`[data-script-control="${restoreFocus.control}"]`)??open;
  return li;
 }));
 restoreOpenFiles();restore?.focus({preventScroll:true});
 if(animateOpenId&&animateOpenId===expandedScript)animateFilePanel(byID('files-'+animateOpenId),true);
}
async function scriptRequest(op,extra={}){
 const response=await chrome.runtime.sendMessage({type:'userscript-manager',op,...extra});
 if(!response||response.error)throw Error(response?.error||'Userscripts are unavailable.');
 return response.value;
}
async function enableSite(item){
 if(scriptBusy||!siteItems)return;
 const enabled=!item.enabled;
 scriptBusy=true;++siteRevision;renderSite(siteItems);warn('');liveMessage('');
 try{
  siteItems=await scriptRequest('enable',{id:item.id,sha256:item.sha256,enabled});
  const {outcome,liveError}=siteItems;
  if(liveError)warn(liveError);
  else if(outcome?.requiresReload)warn('Auto-run saved. Reload this page to apply the change.');
  else if(outcome?.ok===false)warn('Auto-run saved. The tab did not confirm the script change.');
  else if(outcome)liveMessage(enabled?'Script loaded in this tab':'Script unloaded from this tab',true);
 }
 catch(error){warn(error.message);}
 finally{scriptBusy=false;renderSite(siteItems,{id:item.id,control:'toggle'});}
}
function liveMessage(message,clear=false){
 clearTimeout(stateTimer);
 const el=byID('script-state');
 if(!el)return;
 el.hidden=!message;el.textContent=message;
 if(clear)stateTimer=setTimeout(()=>{el.hidden=true;},2600);
}
async function reloadSite(item){
 if(scriptBusy||!siteItems)return;
 scriptBusy=true;++siteRevision;renderSite(siteItems);warn('');liveMessage('Reloading script…');
 try{
  const reply=await scriptRequest('reload',{id:item.id,sha256:item.sha256});
  const outcome=reply?.result??reply;
  const frames=Array.isArray(outcome?.frames)?outcome.frames:outcome?[outcome]:[];
  if(outcome?.ok===false||!frames.length||frames.some(frame=>frame.ok!==true))
   throw Error('The tab did not confirm script reload.');
  if(frames.some(frame=>frame.requiresReload||frame.state==='reload_required'))
   throw Error('Reload was not applied.');
  const retained=frames.some(frame=>frame.warning||frame.state==='reloaded_with_warning'||['declined','failed'].includes(frame.unloadState));
  liveMessage(retained?'Reloaded; earlier effects may remain.':'Script reloaded',!retained);
 }catch(error){liveMessage('');warn(error.message);}
 finally{scriptBusy=false;renderSite(siteItems,{id:item.id,control:'reload'});}
}
function refreshSite(){
 if(scriptBusy)return;
 const age=++siteRevision;
 void scriptRequest('popup-list').then(data=>{
  if(age===siteRevision){warn('');renderSite(data);}
 }).catch(error=>{
  if(age!==siteRevision)return;
  renderSite({items:siteItems?.items??[],available:false,globalEnabled:siteItems?.globalEnabled});
  warn(error.message||'Could not load userscripts.');
 });
}
chrome.storage?.onChanged?.addListener((changes,where)=>{
 if(where==='local'&&Object.keys(changes).some(key=>/script/i.test(key)))refreshSite();
});
reload.addEventListener('click',async()=>{
 if(reloading||busy||pairingBusy||!viewerConnected)return;
 reloading=true;pairingControls();if(current)render(current);warn('','connection');
 try{
  const response=await chrome.runtime.sendMessage({type:'bridge-reload'});
  if(!viewerConnected)return;
  if(response?.error||response?.value?.ok===false)throw Error(response.error||'Bridge reload was not accepted.');
  if(response?.value?.ok!==true)throw Error('No reload confirmation. Check the Bridge before trying again.');
  status.textContent='Reloading…';status.dataset.problem='false';
 }catch(error){if(!viewerConnected)return;warn(error.message,'connection');reloading=false;pairingControls();if(current)render(current);}
});
refreshSite();

// The authorized background handler returns only the port and key-valid bit.
// The popup never reads the saved credential at all.
pairingControls();
void chrome.runtime.sendMessage({type:'bridge-pairing-info'}).then(response=>{
 if(!viewerConnected)return;
 if(response?.error||!response?.value)throw Error('Could not read saved pairing settings.');
 const row=response.value;
 const validPort=Number.isInteger(row.port)&&row.port>=1&&row.port<=65535;
 paired=validPort&&row.paired===true;
 if(validPort)pairPort.value=String(row.port);
 byID('pair-endpoint').textContent=paired?'127.0.0.1:'+row.port:'';
 if(!pairDisclosureChosen)pairSettings.open=!paired;
 pairingReady=true;pairingControls();
}).catch(()=>{if(!viewerConnected)return;pairingReady=true;pairingControls();warn('Could not read saved pairing settings.','connection');});
pairingForm.addEventListener('submit',async event=>{
 event.preventDefault();
 if(!pairingReady||pairingBusy||reloading||busy||!viewerConnected)return;
 const key=pairKey.value.trim(),port=pairPort.valueAsNumber;
 if(!Number.isInteger(port)||port<1||port>65535||(!paired&&!key)||key&&(key.length<32||key.length>256||/\s/.test(key))){
  warn('Enter a valid port and pairing key.','connection');return;
 }
 pairingBusy=true;pairingControls();if(current)render(current);warn('','connection');
 try{
  const response=await chrome.runtime.sendMessage({type:'bridge-pair',pairing:{port,key}});
  if(!viewerConnected)return;
  if(response?.value?.ok!==true)throw Error(response?.error||'Pairing was not confirmed. Try again.');
  pairKey.value='';status.textContent='Reconnecting…';status.dataset.problem='false';
 }catch(error){
  if(!viewerConnected)return;
  pairingBusy=false;pairingControls();if(current)render(current);
  warn(error.message,'connection');
 }
});
