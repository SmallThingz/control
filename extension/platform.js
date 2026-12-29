'use strict';

(() => {
 const $=id=>document.getElementById(id);
 const views=['home','scripts'];
 const titles={home:'Home',scripts:'Userscripts'};
 const sections=new Map([...document.querySelectorAll('[data-workspace-view]')].map(node=>[node.dataset.workspaceView,node]));
 const sidebarControls=new Map([...document.querySelectorAll('[data-sidebar-toggle]')].map(button=>[
  button.closest('[data-workspace-view]').dataset.workspaceView,button,
 ]));
 const narrowLayout=matchMedia('(max-width: 760px)');
 const actionDocks=[...document.querySelectorAll('[data-narrow-action],[data-narrow-back]')].map(control=>{
  const workspace=control.closest('.section-workspace');
  const home=document.createComment('desktop control');
  control.before(home);
  const dock=workspace.querySelector(control.hasAttribute('data-narrow-back')?'[data-mobile-back]':'[data-mobile-actions]');
  return {control,home,dock};
 });
 function dockActions(){
  const focused=document.activeElement;
  for(const {control,home,dock} of actionDocks){
   if(narrowLayout.matches)dock.append(control);
   else home.after(control);
  }
  if(actionDocks.some(({control})=>control.contains(focused)))focused.focus({preventScroll:true});
 }
 narrowLayout.addEventListener('change',dockActions);
 dockActions();
 const formatTime=new Intl.DateTimeFormat(undefined,{dateStyle:'medium',timeStyle:'short'});
 let active,toastTimer,summaryVersion=0,backupPending=null,backupBusy=false;

 const element=(tag,text,className)=>{
  const node=document.createElement(tag);
  if(text!=null)node.textContent=text;
  if(className)node.className=className;
  return node;
 };
 const button=(label,callback,{className,disabled=false,title,accessible}={})=>{
  const node=element('button',label,className);node.type='button';node.disabled=disabled;
  if(title)node.title=title;
  if(accessible)node.setAttribute('aria-label',accessible);
  node.addEventListener('click',callback);return node;
 };
 const option=(value,label)=>Object.assign(element('option',label),{value});
 const safeMessage=error=>String((typeof error==='string'?error:error?.message)||'Control is not responding.').slice(0,420);
 const timestamp=value=>Number.isFinite(value)&&Math.abs(value)<=8.64e15?formatTime.format(value):'';
 const count=(n,kind)=>Number.isSafeInteger(n)&&n>=0?`${n} ${kind}${n===1?'':'s'}`:'—';
 const byRank=(a,b)=>a.localeCompare(b,undefined,{sensitivity:'base',numeric:true});
 const listed=value=>Array.isArray(value)?value:[];
 const desc=(title,copy)=>{
  const node=element('div',null,'record-copy');node.append(element('strong',title));
  if(copy)node.append(element('span',copy));return node;
 };
 function inline(id,message=''){
  const node=$(id);node.hidden=!message;node.textContent=message;
 }
 function notify(message,error=false){
  clearTimeout(toastTimer);
  const n=$('platform-notice');$('platform-notice-message').textContent=message;n.hidden=!message;n.dataset.error=String(error);
  if(message&&!error)toastTimer=setTimeout(()=>{n.hidden=true;},3200);
 }
 async function send(type,op,args={}){
  const reply=await chrome.runtime.sendMessage({type,op,...args});
  if(!reply||reply.error)throw Error(typeof reply?.error==='string'?reply.error:reply?.error?.message||'Control is not responding.');
  return reply.value;
 }
 $('platform-notice-dismiss').addEventListener('click',()=>notify(''));
 const rpc=(op,args)=>send('bridge-platform',op,args===undefined?{}:op==='backup.restore'?args:{args});
 if(!window.controlAndroid)setupSync();
 function setupSync(){
  const field=key=>$('sync-'+key),toggle=field('enabled'),token=field('token'),share=field('share');
  const repo=field('repo'),destination=field('destination'),ack=field('ack'),notice=field('status');
  const centeralToggle=$('centeral-sync-enabled'),centeralStatus=$('centeral-sync-status'),
   centeralRefresh=$('centeral-sync-refresh'),centeralConflicts=$('centeral-sync-conflicts');
  let warning,busy=false,centeralBusy=false,centralSelected=false;
  function renderCenteral(status){
   centralSelected=status.selected===true;
   centeralToggle.checked=status.enabled===true;
   centeralToggle.disabled=centeralBusy;
   centeralRefresh.disabled=centeralBusy||!status.enabled;
   field('form').hidden=centralSelected;
   centeralStatus.textContent=status.pending?'Previous sync needs reconciliation.':
    status.error|| (status.migrationPending?'GitHub paused. Enable Centeral to sync.':status.conflicts?'Changes need review.':status.excluded?'Credential-like settings stay local.':'');
   if(centralSelected)token.value='';
   centeralConflicts.replaceChildren();
   centeralConflicts.hidden=!status.conflictReviews?.length;
   for(const conflict of status.conflictReviews||[]){
    const item=document.createElement('details'),summary=document.createElement('summary');
    summary.textContent='Review '+(conflict.key.endsWith('/package')?'script definition':conflict.key.endsWith('/enabled')?'auto-run preference':'setting');
    item.append(summary);centeralConflicts.append(item);
    item.addEventListener('toggle',async()=>{
     if(!item.open||item.dataset.loaded)return;item.dataset.loaded='1';
     try{
      const review=await rpc('centeral.review',{key:conflict.key,receipt:conflict.receipt});
      for(const candidate of review.candidates){
       const row=document.createElement('div'),label=document.createElement('strong'),source=document.createElement('pre'),button=document.createElement('button');
       label.textContent='Device '+candidate.writer.slice(0,8);
       source.textContent=typeof candidate.detail==='string'?candidate.detail:JSON.stringify(candidate.detail,null,2);
       button.type='button';button.textContent='Keep this version';button.disabled=candidate.value.kind==='tombstone'||!review.complete;
       button.onclick=()=>void changeCenteral('centeral.resolve',{key:review.key,receipt:review.receipt,writer:candidate.writer});
       row.append(label,source,button);item.append(row);
      }
     }catch(error){const notice=document.createElement('span');notice.textContent=error.message;item.append(notice);}
    });
   }
  }
  async function refreshCenteral(){
   try{if(!centeralBusy)renderCenteral(await rpc('centeral.status'));}
   catch(error){centeralStatus.textContent=error.message;}
  }
  async function changeCenteral(op,args){
   centeralBusy=true;centeralToggle.disabled=centeralRefresh.disabled=true;
   centeralStatus.textContent='Synchronizing…';
   try{const state=await rpc(op,args);centeralBusy=false;renderCenteral(state);}
   catch(error){centeralBusy=false;centeralStatus.textContent=error.message;await refreshCenteral();}
  }
  centeralToggle.onchange=()=>void changeCenteral(centeralToggle.checked?'centeral.enable':'centeral.disable');
  centeralRefresh.onclick=()=>void changeCenteral('centeral.refresh');
  void refreshCenteral();
  function clearWarning(){
   warning=null;field('warning').hidden=true;field('public').checked=false;
  }
  function lock(active){
   for(const input of field('form').elements)input.disabled=busy||active;
   toggle.disabled=busy||centralSelected;
   token.hidden=active||centralSelected;
  }
  function render({enabled,repo:name,dataRepo,share:include,error}){
   clearWarning();
   toggle.checked=enabled;
   share.checked=ack.checked=enabled&&include;
   field('data').hidden=!share.checked;
   repo.value=enabled?name:localStorage.getItem('control.repo')||'';
   destination.value=enabled?dataRepo:localStorage.getItem('control.dataRepo')||'';
   token.value='';
   notice.textContent=error||'';
   lock(enabled);
  }
  async function refresh(){
   if(centralSelected)return;
   try{const status=await rpc('git.status');if(!busy&&!centralSelected)render(status);}
   catch(error){notice.textContent=error.message;}
  }
  for(const input of [repo,destination,share,ack,token])input.oninput=()=>{
   clearWarning();
   notice.textContent='';
   if(input!==ack)ack.checked=false;
  };
  share.onchange=()=>{field('data').hidden=!share.checked;};
  field('form').onsubmit=event=>event.preventDefault();
  toggle.onchange=async()=>{
   if(centralSelected){toggle.checked=false;return;}
   const enable=toggle.checked;
   if(enable&&!field('form').reportValidity()){toggle.checked=false;return;}
   if(enable&&share.checked&&!ack.checked){
    toggle.checked=false;notice.textContent='Confirm data sharing first.';ack.focus();return;
   }
   busy=true;lock(!enable);notice.textContent=enable?'Connecting…':'Stopping…';
   try{
    if(!enable){render(await rpc('git.disable'));return;}
    const args={repo:repo.value.trim(),token:token.value.trim(),share:share.checked,ack:ack.checked,
     dataRepo:destination.value.trim(),publicAck:field('public').checked?warning:null};
    const result=await rpc('git.enable',args);
    if(result.warning){
     clearWarning();warning=result.warning;
     field('warning').querySelector('span').textContent=warning.name+' is public. Anyone can read this data. Publish anyway.';
     field('warning').hidden=false;
     toggle.checked=false;notice.textContent='Nothing uploaded.';return;
    }
    localStorage.setItem('control.repo',args.repo);
    if(args.share)localStorage.setItem('control.dataRepo',args.dataRepo);
    render({enabled:true,...args});
   }catch(error){toggle.checked=!enable;notice.textContent=error.message;}
   finally{busy=false;lock(toggle.checked);}
  };
  chrome.storage.onChanged.addListener((changes,area)=>{
   if(area==='session'&&changes['control.git']&&!busy)void refresh();
   if(area==='local'&&changes['control.centeral.scripts.v1']&&!centeralBusy)void refreshCenteral();
  });
  void refresh();
 }
 function activeFromURL(){
  const url=new URL(location.href),v=url.searchParams.get('view');
  if(v==='storage'&&!url.searchParams.has('script_id')){url.searchParams.delete('view');history.replaceState(null,'',url);}
  if(url.searchParams.has('script_id'))return 'scripts';
  return views.includes(v)?v:'home';
 }
 function setSidebar(view,open,hasDetail){
  const button=sidebarControls.get(view);if(!button)return;
  const panel=sections.get(view);
  panel.dataset.sidebarOpen=String(open);
  button.setAttribute('aria-expanded',String(open));
  if(hasDetail!==undefined){
   panel.dataset.detailOpen=String(hasDetail);
   button.hidden=!hasDetail;
  }
 }
 for(const [view,button] of sidebarControls){
  button.addEventListener('click',()=>setSidebar(view,button.getAttribute('aria-expanded')!=='true'));
 }
 document.addEventListener('bridge-platform-script-sidebar',event=>{
  const {open,hasDetail}=event.detail;
  setSidebar('scripts',open??(sections.get('scripts').dataset.sidebarOpen==='true'),hasDetail);
 });
 function navigate(view,changeHistory=true,settings=false){
  if(!views.includes(view))return;
  const previous=active;
  const url=new URL(location.href);
  const settingsRoute=url.searchParams.get('view')==='home';
  const showSettings=view==='home'&&(changeHistory?settings:settingsRoute);
  const moved=changeHistory&&(view!==active||view==='home'&&showSettings!==settingsRoute);
  if(moved){
   url.search='';url.hash='';
   if(view!=='home'||showSettings)url.searchParams.set('view',view);
   history.pushState(null,'',url);
  }
  active=view;
  for(const [id,panel] of sections)panel.hidden=id!==view;
  document.title=view==='home'?'Control':titles[view]+' — Control';
  if(view==='home'){
   void loadSummary();
   if(showSettings){
    const heading=$('home-settings-title');heading.scrollIntoView({block:'start'});heading.focus({preventScroll:true});
   }else if(changeHistory){
    window.scrollTo(0,0);$('home-title').focus({preventScroll:true});
   }
  }
  else if(view==='scripts')document.dispatchEvent(new CustomEvent('bridge-platform-editor-route'));
  if(view!=='home'&&moved){
   window.scrollTo(0,0);
   if(!sections.get(view).contains(document.activeElement))$('platform-views').focus({preventScroll:true});
  }
 }
 document.addEventListener('click',event=>{
  const link=event.target.closest('a[data-view]');
  if(!link||event.defaultPrevented||event.button||event.metaKey||event.altKey||event.ctrlKey||event.shiftKey)return;
  event.preventDefault();navigate(link.dataset.view,true,link.hasAttribute('data-home-settings'));
 });
 window.addEventListener('popstate',()=>navigate(activeFromURL(),false));
 async function loadSummary(){
  const ticket=++summaryVersion;
  try {
   const values=await rpc('summary');
   if(ticket!==summaryVersion)return;
   for(const key of ['scripts']) {
    const value=values?.[key];$('home-'+key).textContent=Number.isSafeInteger(value)&&value>=0?String(value):'—';
   }
   $('home-status').textContent=values?.activeRuns>0?count(values.activeRuns,'background run')+' in progress.':'';
  }catch(error){if(ticket===summaryVersion)$('home-status').textContent=safeMessage(error);}
 }
 function confirmation(title,copy,verb){
  const modal=$('platform-confirm');modal.returnValue='';
  $('platform-confirm-title').textContent=title;$('platform-confirm-copy').textContent=copy;
  $('platform-confirm-verb').textContent=verb;modal.showModal();
  return new Promise(resolve=>modal.addEventListener('close',()=>resolve(modal.returnValue==='confirm'),{once:true}));
 }
 for(const control of document.querySelectorAll('button[data-close]'))control.addEventListener('click',()=>$(control.dataset.close).close());

 function backupState(){
  const review=!!backupPending;
  $('backup-review').hidden=!review;$('backup-review-description').textContent=review?
   backupPending.name+' · Restore scripts, revisions, storage, history and preferences. Existing conflicting records are not overwritten.':'';
  for(const id of ['backup-close','workspace-export','workspace-import','backup-discard','backup-confirm'])$(id).disabled=backupBusy;
 }
 $('workspace-backup').addEventListener('click',()=>{
  backupPending=null;inline('backup-error');backupState();$('workspace-backup-dialog').showModal();
 });
 $('backup-close').addEventListener('click',()=>$('workspace-backup-dialog').close());
 $('workspace-backup-dialog').addEventListener('cancel',event=>{if(backupBusy)event.preventDefault();});
 $('workspace-import').addEventListener('click',()=>$('workspace-backup-file').click());
 $('backup-discard').addEventListener('click',()=>{backupPending=null;inline('backup-error');backupState();$('workspace-import').focus();});
 $('workspace-backup-file').addEventListener('change',async event=>{
  const file=event.target.files?.[0];event.target.value='';if(!file||backupBusy)return;
  backupBusy=true;backupPending=null;inline('backup-error');backupState();
  try {
   if(!/\.zip$/i.test(file.name)||file.size>128*1024*1024+1024)throw Error('Choose a compressed Control ZIP backup.');
   const bytes=new Uint8Array(await file.arrayBuffer());
   const data=await ControlZip.decode(bytes);
   if(!data||typeof data!=='object'||Array.isArray(data))throw Error('Choose a Control backup.');
   backupPending={name:file.name.slice(0,160),archive:ControlZip.toBase64(bytes)};
  }catch(error){inline('backup-error',safeMessage(error));}
  finally{backupBusy=false;backupState();if(backupPending)$('backup-confirm').focus();}
 });
 $('workspace-export').addEventListener('click',async()=>{
  if(backupBusy)return;
  backupBusy=true;backupState();inline('backup-error');
  try {
   const saved=await chrome.storage.local.get('control_popup_tab');
   if(saved.control_popup_tab===undefined){
    const tab=localStorage.getItem('control.popup.tab');
    if(['userscripts','connection'].includes(tab))await chrome.storage.local.set({control_popup_tab:tab});
   }
   const payload=await rpc('backup.export');
   if(!payload||typeof payload!=='object')throw Error('The backup could not be exported.');
   const zip=new Blob([ControlZip.fromBase64(payload.archive)],{type:'application/zip'});
   const url=URL.createObjectURL(zip);
   const download=element('a');download.href=url;download.download='control-backup.zip';download.click();
   setTimeout(()=>URL.revokeObjectURL(url),2000);notify('Backup exported.');
  }catch(error){inline('backup-error',safeMessage(error));}
  finally{backupBusy=false;backupState();}
 });
 $('backup-confirm').addEventListener('click',async()=>{
  if(!backupPending||backupBusy)return;
  backupBusy=true;backupState();inline('backup-error');
  try {
   const result=await rpc('backup.restore',{archive:backupPending.archive});
   backupPending=null;$('workspace-backup-dialog').close();
   document.dispatchEvent(new CustomEvent('bridge-platform-restored'));
   navigate(active,false);
   if(result?.status==='partially_restored'){
    notify(result.message?'Partial restore: '+safeMessage(result.message):'The backup was only partly restored. Check your workspace before trying again.',true);return;
   }
   if(result?.status!=='restored')throw Error('The browser did not confirm the restore. Review saved items before retrying.');
   const summary=[['scripts','script']].filter(([key])=>Number.isSafeInteger(result?.[key])&&result[key]>0).map(([key,kind])=>count(result[key],kind));
   notify(summary.length?'Restored '+summary.join(', ')+'.':'Backup verified. No new items.');
  }catch(error){inline('backup-error',safeMessage(error));if(!$('workspace-backup-dialog').open)notify(safeMessage(error),true);}
  finally{backupBusy=false;backupState();}
 });

 document.addEventListener('bridge-platform-script-list',()=>{
  if(active==='home')void loadSummary();
 });
 document.addEventListener('visibilitychange',()=>{
  if(document.visibilityState==='visible'&&active==='home')void loadSummary();
 });
 navigate(activeFromURL(),false);
})();
