'use strict';

(() => {
 const $=id=>document.getElementById(id);
 const views=['home','scripts','automations','schedules'];
 const titles={home:'Home',scripts:'Userscripts',automations:'Automations',schedules:'Scheduled Events'};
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
 let workflow=[],runs=[],events=[],schedulePolicy=false;
 let workVersion=0,eventVersion=0,runVersion=0,workDraft=null,eventDraft=null;
 let runCursor=null,runPage=0,runPageCursors=[null],runLoading=false,runError='';
 const pending=new Set();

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
  if(previous==='automations'&&view!==previous)showWorkStorage(null);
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
  else if(view==='automations'){
   if(previous!==view)setWorkPane('list');
   void loadWork();void loadRuns();
  }
  else if(view==='schedules')void loadEvents();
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
   for(const key of ['scripts','automations','schedules']) {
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
   backupPending.name+' · Restore scripts, revisions, storage, history and preferences. Existing conflicting records are not overwritten. Workflow approvals and active events require separate permission.':'';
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
   const summary=[['scripts','script'],['automations','automation'],['schedules','event']].filter(([key])=>Number.isSafeInteger(result?.[key])&&result[key]>0).map(([key,kind])=>count(result[key],kind));
   notify(summary.length?'Restored '+summary.join(', ')+'.':'Backup verified. No new items.');
  }catch(error){inline('backup-error',safeMessage(error));if(!$('workspace-backup-dialog').open)notify(safeMessage(error),true);}
  finally{backupBusy=false;backupState();}
 });

 function recordRow(label,detail){
  const li=element('li'),row=element('div',null,'record');row.append(desc(label,detail));li.append(row);return {li,row};
 }
 function workflowName(id){return workflow.find(item=>item.id===id)?.title||'Unavailable automation';}
 const freshWork='@new',workDrafts=new Map();
 let workSelected=null,workLoaded=false,workError='';
 let workPane='list',workPage='steps',workListScroll=0,workBackTarget=null,workStorageOwner=null;
 const selectedWork=()=>workflow.find(item=>item.id===workSelected);
 const hostname=value=>{try{return new URL(value).hostname;}catch{return '';}}
 const workSteps=steps=>steps?.map(step=>({op:step.op,value:step.url??step.selector??''}))??[{op:'navigate',value:''}];
 function draftFrom(item){
  return {id:item?.id,revision:item?.revision,title:item?.title??'',origin:item?.origin??'',steps:workSteps(item?.steps)};
 }
 function workRows(){
  const list=$('work-list'),q=$('work-search').value.trim().toLowerCase();
  const {workflow:focused,workOwner,workPane:focusedPage}=document.activeElement?.dataset??{};
  const records=workflow.filter(item=>!q||(workPane==='edit'&&item.id===workSelected)||
   item.title.toLowerCase().includes(q)||item.origin.toLowerCase().includes(q));
  if(workDrafts.has(freshWork)){
   const draft=workDrafts.get(freshWork);
   records.unshift({id:freshWork,title:draft.title||'New automation',origin:draft.origin});
  }
  list.replaceChildren(...records.map(item=>{
   const li=element('li',null,'work-item'),draft=workDrafts.get(item.id);
   const selected=workPane==='edit'&&item.id===workSelected,metadata=selected&&workPage==='settings'&&!narrowLayout.matches;
   const title=metadata?'Selected automation':draft?.title||item.title;
   const site=metadata?'':hostname(draft?.origin??item.origin);
   const row=button('',()=>{
    if(selected)backToWorkList(item.id);
    else openWork(item.id);
   },{className:'script-row',title});
   row.dataset.workflow=item.id;
   row.setAttribute('aria-expanded',String(selected));
   const badge=element('span',metadata?'›':(site[0]||'+').toUpperCase(),'site-icon');badge.setAttribute('aria-hidden','true');
   const copy=element('span',null,'row-copy');
   copy.append(element('span',title,'row-name'));
   if(site)copy.append(element('span',site,'row-scope'));
   row.append(badge,copy);
   if(draft||!item.approved)row.append(element('span',draft?'Edited':'Review','row-status'));
   li.append(row);
   if(selected){
    const pages=element('ul',null,'work-pages');pages.setAttribute('aria-label','Automation pages');
    for(const [page,label] of [['steps','Steps'],['settings','Settings']]){
     const child=element('li'),entry=button(label,()=>showWorkPage(page),{className:'source-file'});
     entry.dataset.workOwner=item.id;entry.dataset.workPane=page;
     entry.setAttribute('aria-controls','work-'+page);
     if(page===workPage)entry.setAttribute('aria-current','page');
     child.append(entry);pages.append(child);
    }
    li.append(pages);
   }
   return li;
  }));
  const cnt=$('work-count');cnt.textContent=String(workflow.length);cnt.setAttribute('aria-label',count(workflow.length,'automation'));
  inline('work-empty',workError||(!workLoaded?'Loading automations…':records.length?'':q?'No matching automations.':'No automations yet.'));
  if(focused||workOwner){
   const selector=workOwner
    ?`[data-work-owner="${CSS.escape(workOwner)}"][data-work-pane="${CSS.escape(focusedPage)}"]`
    :`[data-workflow="${CSS.escape(focused)}"]`;
   list.querySelector(selector)?.focus({preventScroll:true});
  }
 }
 function workControls(){
  const saved=selectedWork(),draft=workDrafts.has(workSelected),conflict=!!(draft&&saved&&workDraft?.revision!==saved.revision);
  const busy=pending.has('work-form')||!!(saved&&pending.has('work:'+saved.id));
  $('work-new').disabled=!workLoaded;
  inline('work-state',conflict?'Saved revision changed':'');
  $('work-title').readOnly=busy;$('work-origin').readOnly=busy;
  $('work-save').disabled=busy||!draft||conflict;
  $('work-discard').hidden=!draft;$('work-discard').disabled=busy;
  $('work-delete').hidden=!saved;$('work-delete').disabled=busy||conflict;
  $('work-menu').hidden=!saved&&!draft;
  const run=$('work-execute');run.hidden=!saved;run.disabled=busy||draft||conflict;
  run.textContent=saved?.approved?'Run':'Approve';
  run.title=draft?'Save changes before running.':'';
  run.setAttribute('aria-label',saved?run.textContent+' '+saved.title:run.textContent);
  if(workDraft){
   $('step-add').disabled=busy;
   for(const input of $('step-list').querySelectorAll('input'))input.readOnly=busy;
   for(const control of $('step-list').querySelectorAll('select,button'))control.disabled=busy||control.dataset.first==='true';
  }
 }
 function selectWork(id,redraw=true){
  const saved=workflow.find(item=>item.id===id);
  workSelected=saved||workDrafts.has(id)?id:null;
  workDraft=workSelected?(workDrafts.get(workSelected)??draftFrom(saved)):null;
  $('work-form').hidden=workPane!=='edit'||!workDraft;
  $('work-menu').open=false;
  inline('work-error');
  if(workDraft){
   $('work-title').value=workDraft.title;
   $('work-origin').value=workDraft.origin;
   stepRows();
  }
  if(redraw){updateWorkPage();workRows();workControls();}
 }
 function showWorkStorage(id){
  if(workStorageOwner===id)return;
  const mount=$('work-storage'),inspector=globalThis.bridgeStorageInspector;
  if(id&&!inspector?.show)return;
  workStorageOwner=id;mount.hidden=!id;
  if(id)inspector.show({kind:'automation',id,mount});
  else inspector?.hide?.(mount);
 }
 function updateWorkPage(){
  const editing=workPane==='edit'&&!!workDraft,settings=editing&&workPage==='settings';
  $('work-form').hidden=!editing;
  $('work-settings').hidden=!settings;
  $('work-steps').hidden=!editing||settings;
  showWorkStorage(active==='automations'&&settings?selectedWork()?.id??null:null);
 }
 function showWorkPage(page,focus=true){
  if(workPane!=='edit'||!workDraft)return;
  workPage=page;
  setSidebar('automations',false,true);
  updateWorkPage();workRows();window.scrollTo(0,0);
  if(focus&&narrowLayout.matches)$('work-'+page).focus({preventScroll:true});
 }
 function setWorkPane(pane,sidebarOpen=pane==='list'){
  workPane=pane;
  setSidebar('automations',sidebarOpen,pane!=='list');
  $('work-back').hidden=pane==='list';
  $('work-placeholder').hidden=pane!=='list';
  $('work-detail').hidden=pane==='list';
  $('work-history-open').setAttribute('aria-current',String(pane==='history'));
  $('work-history').hidden=pane!=='history';
  $('work-menu').open=false;
  updateWorkPage();workRows();workControls();
 }
 function openWorkPane(pane,origin,sidebarOpen=false){
  if(workPane==='list')workListScroll=window.scrollY;
  if(origin)workBackTarget=origin;
  setWorkPane(pane,sidebarOpen);window.scrollTo(0,0);
 }
 function openWork(id,origin=id){
  selectWork(id,false);
  if(!workDraft)return;
  const creating=origin==='work-new';
  workPage=creating?'settings':'steps';
  openWorkPane('edit',origin,narrowLayout.matches&&!creating);
  const row=$('work-list').querySelector('[aria-expanded="true"]');
  (creating?$('work-title'):row)?.focus({preventScroll:true});
 }
 function backToWorkList(origin=workBackTarget){
  setWorkPane('list');
  if(active!=='automations')return;
  const target=$('work-list').querySelector(`[data-workflow="${CSS.escape(origin ?? '')}"]`)
    ??$(origin)??$('work-search');
  target.focus({preventScroll:true});window.scrollTo(0,workListScroll);
 }
 $('work-back').addEventListener('click',()=>backToWorkList());
 narrowLayout.addEventListener('change',()=>{
  if(active==='automations'&&workPane==='edit')workRows();
 });
 function markWork(){
  if(!workDraft||!workSelected)return;
  const saved=selectedWork(),hadDraft=workDrafts.has(workSelected);
  const remains=!saved||workDraft.revision!==saved.revision||
   workDraft.title!==saved.title||workDraft.origin!==saved.origin||
   JSON.stringify(workDraft.steps)!==JSON.stringify(workSteps(saved.steps));
  if(remains)workDrafts.set(workSelected,workDraft);
  else workDrafts.delete(workSelected);
  if(remains!==hadDraft)workRows();
  workControls();
 }
 function runRows(){
  const status={running:'Running',completed:'Completed',failed:'Failed',interrupted:'Interrupted'};
  $('work-run-count').textContent=runs.length?'Page '+(runPage+1):'';
  $('work-run-previous').hidden=runPage===0;
  $('work-run-next').hidden=!runCursor;
  $('work-run-previous').disabled=runLoading;
  $('work-run-next').disabled=runLoading;
  $('work-runs').replaceChildren(...runs.map(item=>{
   const summary=[timestamp(item.startedAt),item.trigger==='schedule'?'Scheduled':'Manual',Number.isSafeInteger(item.stepsCompleted)?count(item.stepsCompleted,'step'):'',item.error].filter(Boolean).join(' · ');
   const {li,row}=recordRow(workflowName(item.automationId),summary);
   row.classList.add('run-record');row.append(element('span',status[item.status]??'Unknown','record-status'));return li;
  }));
  inline('runs-empty',runError||(runs.length?'':'No runs yet.'));
 }
 async function loadWork(){
  const request=++workVersion;
  try{
   const values=await rpc('list_automations');if(request!==workVersion)return;
   workflow=listed(values).slice().sort((a,b)=>byRank(a.title,b.title));workLoaded=true;workError='';
   const saved=selectedWork(),dirty=workDrafts.has(workSelected);
   if(workSelected&&!saved&&!dirty){
    selectWork(null);
    if(workPane==='edit')backToWorkList();
   }
   else if(saved&&!dirty&&workDraft?.revision!==saved.revision)selectWork(saved.id);
   else {workRows();workControls();}
   runRows();
  }catch(error){if(request===workVersion){workError=safeMessage(error);workRows();}}
 }
 async function loadRuns(cursor=null,move=0){
  const request=++runVersion;
  runLoading=true;runRows();
  try{
   const page=await rpc('list_runs',{...(cursor?{cursor}:{}),limit:50});
   if(request!==runVersion)return;
   if(!page||!Array.isArray(page.items)||!(page.nextCursor===null||typeof page.nextCursor==='string'))
    throw Error('Run history could not be read.');
   runs=page.items;runCursor=page.nextCursor;runError='';
   if(move>0){runPageCursors.length=runPage+1;runPageCursors.push(cursor);runPage++;}
   else if(move<0)runPage--;
   else {runPage=0;runPageCursors=[null];}
  }catch(error){if(request===runVersion)runError=safeMessage(error);}
  finally{if(request===runVersion){runLoading=false;runRows();}}
 }
 async function workAction(item,op){
  const key='work:'+item.id;if(pending.has(key)||workDrafts.has(item.id))return;
  if(op==='approve_automation'){
   const allowed=await confirmation('Approve this revision?',item.title+' can open a new background tab on '+item.origin+' and run the saved steps. Edits need new approval.','Approve');
   if(!allowed)return;
  }
  pending.add(key);workControls();notify('');
  try{
   const outcome=await rpc(op,{id:item.id,revision:item.revision});
   if(op==='run_automation'){
    const complete=outcome?.status==='completed',running=outcome?.status==='running';
    if(active==='automations'&&workPane==='edit'&&workSelected===item.id){
     openWorkPane('history');
     (narrowLayout.matches?$('work-back'):$('work-history')).focus({preventScroll:true});
    }
    notify(complete?'Automation completed.':running?'Automation started.':outcome?.error||'The run did not complete.',!complete&&!running);
   }
  }catch(error){notify(safeMessage(error),true);}
  finally{pending.delete(key);await Promise.all([loadWork(),loadRuns()]);workControls();}
 }
 $('work-search').addEventListener('input',workRows);
 $('work-history-open').addEventListener('click',()=>{
  if(workPane==='history'){backToWorkList();return;}
  openWorkPane('history','work-history-open');
  if(narrowLayout.matches)$('work-back').focus({preventScroll:true});
  void loadRuns();
 });
 $('work-refresh').addEventListener('click',()=>void loadRuns());
 $('work-run-next').addEventListener('click',()=>{if(runCursor&&!runLoading)void loadRuns(runCursor,1);});
 $('work-run-previous').addEventListener('click',()=>{if(runPage>0&&!runLoading)void loadRuns(runPageCursors[runPage-1],-1);});
 $('work-execute').addEventListener('click',()=>{
  const item=selectedWork();if(item)void workAction(item,item.approved?'run_automation':'approve_automation');
 });

 const wrapField=input=>{const wrap=element('span',null,'field');wrap.append(input);return wrap;};
 function stepType(field,data){
  const selector=data.op==='assert_present';
  field.type=selector?'text':'url';field.placeholder=selector?'#results':'https://example.com/';
 }
 function stepRows(focusIndex){
  const inputs=workDraft.steps.map((step,index)=>{
   const li=element('li',null,'step-row'),number=element('span',String(index+1),'step-num');
   number.setAttribute('aria-hidden','true');
   const select=element('select'),value=element('input');
   select.setAttribute('aria-label','Step '+(index+1)+' action');
   value.setAttribute('aria-label','Step '+(index+1)+' value');
   value.maxLength=550;value.required=true;value.spellcheck=false;
   select.append(option('navigate','Open page'),option('assert_present','Check element'));
   select.value=step.op;select.dataset.first=String(index===0);stepType(value,step);value.value=step.value;
   select.addEventListener('change',()=>{step.op=select.value;step.value='';value.value='';stepType(value,step);markWork();value.focus();});
   value.addEventListener('input',()=>{step.value=value.value;markWork();});
   const remove=button('×',()=>{
    workDraft.steps.splice(index,1);markWork();stepRows(Math.min(index,workDraft.steps.length-1));
   },{accessible:'Remove step '+(index+1)});
   remove.dataset.first=String(index===0);
   li.append(number,wrapField(select),wrapField(value),remove);
   return li;
  });
  $('step-list').replaceChildren(...inputs);workControls();
  if(Number.isInteger(focusIndex))inputs[focusIndex]?.querySelector('input').focus();
 }
 $('work-new').addEventListener('click',()=>{
  if(!workDrafts.has(freshWork))workDrafts.set(freshWork,draftFrom());
  openWork(freshWork,'work-new');
 });
 $('work-title').addEventListener('input',event=>{if(workDraft){workDraft.title=event.target.value;markWork();}});
 $('work-origin').addEventListener('input',event=>{if(workDraft){workDraft.origin=event.target.value;markWork();}});
 $('step-add').addEventListener('click',()=>{
  if(!workDraft)return;
  workDraft.steps.push({op:'assert_present',value:''});markWork();stepRows(workDraft.steps.length-1);
 });
 $('work-form').addEventListener('keydown',event=>{
  if((event.ctrlKey||event.metaKey)&&event.key.toLowerCase()==='s'){
   event.preventDefault();if(!$('work-save').disabled)$('work-form').requestSubmit();
  }
 });
 // Required fields remain part of the same form in both editor pages.
 // Reveal the first invalid input before the browser tries to focus it.
 $('work-form').addEventListener('invalid',event=>{
  const field=event.target;
  if(workPane!=='edit'||field!==$('work-form').querySelector('input:invalid,select:invalid'))return;
  const page=$('work-settings').contains(field)?'settings':'steps';
  if(page!==workPage)showWorkPage(page,false);
 },true);
 $('work-form').addEventListener('submit',async event=>{
  event.preventDefault();
  if(!workDraft||$('work-save').disabled||pending.has('work-form'))return;
  const key=workSelected,{id,revision,steps,title,origin}=workDraft;
  const automation={...(id?{id}:{}),title:title.trim(),origin:origin.trim(),
   steps:steps.map(({op,value})=>op==='navigate'?{op,url:value.trim()}:{op,selector:value.trim()})};
  pending.add('work-form');workControls();inline('work-error');
  try{
   const item=await rpc('save_automation',{automation,...(revision?{expectedRevision:revision}:{})});
   if(!item?.id)throw Error('The browser did not confirm the save. Refresh before retrying.');
   workDrafts.delete(key);workflow=[item,...workflow.filter(saved=>saved.id!==item.id)].sort((a,b)=>byRank(a.title,b.title));
   if(workSelected===key)selectWork(item.id);
   await loadWork();
  }catch(error){
   if(workSelected===key&&active==='automations'&&workPane==='edit')inline('work-error',safeMessage(error));
   else notify(safeMessage(error),true);
  }finally{pending.delete('work-form');workControls();}
 });
 $('work-discard').addEventListener('click',async()=>{
  const key=workSelected;if(!workDrafts.has(key))return;
  if(!await confirmation('Discard these changes?','The last saved automation, if any, stays unchanged.','Discard'))return;
  workDrafts.delete(key);selectWork(key===freshWork?null:key);
  if(key===freshWork)backToWorkList();
 });
 $('work-delete').addEventListener('click',async()=>{
  const item=selectedWork();if(!item||pending.has('work-form'))return;
  $('work-menu').open=false;
  if(!await confirmation('Delete this automation?','The saved steps and linked events will be removed. Open tabs stay untouched.','Delete'))return;
  const {id,revision}=item;pending.add('work-form');workControls();
  try{
   await rpc('delete_automation',{id,revision});workDrafts.delete(id);await loadWork();
  }catch(error){inline('work-error',safeMessage(error));}
  finally{pending.delete('work-form');workControls();}
 });
 $('work-menu').addEventListener('keydown',event=>{
  if(event.key==='Escape'&&$('work-menu').open){event.preventDefault();$('work-menu').open=false;$('work-menu').querySelector('summary').focus();}
 });
 document.addEventListener('click',event=>{if($('work-menu').open&&!$('work-menu').contains(event.target))$('work-menu').open=false;});
 window.addEventListener('beforeunload',event=>{if(workDrafts.size){event.preventDefault();event.returnValue='';}});

 const intervalLabel=minutes=>minutes%1440===0?count(minutes/1440,'day'):minutes%60===0?count(minutes/60,'hour'):count(minutes,'minute');
 const weekDay=new Intl.DateTimeFormat(undefined,{weekday:'short'});
 const monthName=new Intl.DateTimeFormat(undefined,{month:'short'});
 const shortDay=new Intl.DateTimeFormat(undefined,{month:'short',day:'numeric'});
 const fullDay=new Intl.DateTimeFormat(undefined,{dateStyle:'full'});
 const localTime=new Intl.DateTimeFormat(undefined,{timeStyle:'short'});
 let eventDate='';
 const validDate=date=>Number.isFinite(date.getTime());
 const dateKey=date=>validDate(date)?[date.getFullYear(),date.getMonth()+1,date.getDate()].join('-'):'';
 function calendarStrip(enabled){
  const now=new Date(),days=Array.from({length:7},(_,i)=>new Date(now.getFullYear(),now.getMonth(),now.getDate()+i));
  const focus=document.activeElement?.dataset.day;
  const counts=new Map();
  for(const entry of enabled){
   const key=dateKey(new Date(entry.nextRunAt??NaN));
   if(key)counts.set(key,(counts.get(key)??0)+1);
  }
  if(eventDate&&!days.some(day=>dateKey(day)===eventDate))eventDate='';
  $('schedule-range').textContent=shortDay.format(days[0])+' – '+shortDay.format(days.at(-1));
  const rail=$('schedule-days');
  rail.replaceChildren(...days.map((date,index)=>{
   const key=dateKey(date),upcoming=counts.get(key)??0,li=element('li');
   const control=button('',()=>{eventDate=eventDate===key?'':key;eventRows();},{
    className:'schedule-day',accessible:fullDay.format(date)+(index===0?', today':'')+', '+count(upcoming,'event'),
   });
   control.dataset.day=key;control.setAttribute('aria-pressed',String(eventDate===key));
   if(index===0)control.setAttribute('aria-current','date');
   control.append(element('span',index===0?'Today':weekDay.format(date),'day-week'),
    element('strong',String(date.getDate()),'day-num'),element('span',upcoming?upcoming+' due':'—','day-count'));
   li.append(control);return li;
  }));
  if(focus)[...rail.querySelectorAll('button')].find(n=>n.dataset.day===focus)?.focus({preventScroll:true});
  return days.find(day=>dateKey(day)===eventDate);
 }
 function eventRows(){
  const focus=document.activeElement?.dataset.action;
  $('event-new').disabled=!workflow.length;
  inline('schedules-policy',schedulePolicy?'':'This profile can save event drafts, but cannot enable recurring runs.');
  const enabled=events.filter(item=>item.enabled).sort((a,b)=>(a.nextRunAt??Infinity)-(b.nextRunAt??Infinity));
  const paused=events.filter(item=>!item.enabled);
  const filter=calendarStrip(enabled);
  const upcoming=filter?enabled.filter(item=>dateKey(new Date(item.nextRunAt??NaN))===eventDate):enabled;
  $('schedule-upcoming-title').textContent=filter?shortDay.format(filter):'Upcoming';
  $('schedule-clear-date').hidden=!filter;
  const rowFor=item=>{
   const linked=workflow.find(entry=>entry.id===item.automationId);
   const when=new Date(item.nextRunAt??NaN),scheduled=item.enabled&&validDate(when);
   const detail=[linked?.title??'Unavailable automation','Every '+intervalLabel(item.everyMinutes),scheduled?localTime.format(when):''].filter(Boolean).join(' · ');
   const {li,row}=recordRow(item.title,detail);
   const marker=element(scheduled?'time':'span',null,'schedule-marker');
   if(scheduled){
    marker.dateTime=when.toISOString();
    marker.append(element('strong',String(when.getDate())),element('span',monthName.format(when)));
   }else{
    marker.setAttribute('aria-hidden','true');
    if(item.enabled)marker.textContent='→';else marker.classList.add('schedule-pause');
   }
   row.prepend(marker);row.classList.add('schedule-record');
   const busy=pending.has('event:'+item.id),actions=element('div',null,'record-actions');
   const edit=button('Edit',()=>editEvent(item),{disabled:busy,accessible:'Edit '+item.title});
   edit.dataset.action=item.id+':edit';
   const label=item.enabled?'Pause':'Enable';
   const change=button(label,()=>void changeEvent(item),{
    className:item.enabled?'':'primary',disabled:busy||!schedulePolicy||(!item.enabled&&!linked?.approved),
    title:!schedulePolicy?'Activation is unavailable in this browser profile.':!item.enabled&&!linked?.approved?'Approve the automation first.':undefined,
    accessible:label+' '+item.title
   });
   change.dataset.action=item.id+':enabled';actions.append(edit,change);row.append(actions);return li;
  };
  $('event-upcoming').replaceChildren(...upcoming.map(rowFor));
  $('event-list').replaceChildren(...paused.map(rowFor));
  $('schedule-paused-count').textContent=paused.length?count(paused.length,'event'):'';
  inline('event-upcoming-empty',upcoming.length?'':filter?'Nothing scheduled on this date.':'No upcoming runs.');
  inline('event-empty',paused.length?'':workflow.length?'No paused events.':'Create an automation before adding an event.');
  if(focus)for(const list of [$('event-upcoming'),$('event-list')]){
   const node=[...list.querySelectorAll('button')].find(n=>n.dataset.action===focus);
   if(node){node.focus({preventScroll:true});break;}
  }
 }
 $('schedule-clear-date').addEventListener('click',()=>{
  eventDate='';eventRows();
  const toggle=sidebarControls.get('schedules');
  if(toggle.getClientRects().length&&toggle.getAttribute('aria-expanded')==='false')toggle.focus();
  else $('schedule-days').querySelector('button')?.focus();
 });
 async function loadEvents(){
  const request=++eventVersion;
  try{
   const [automations,schedules,status]=await Promise.all([rpc('list_automations'),rpc('list_schedules'),rpc('schedules_status')]);
   if(request!==eventVersion)return;
   workflow=listed(automations).slice().sort((a,b)=>byRank(a.title,b.title));
   events=listed(schedules).slice().sort((a,b)=>byRank(a.title,b.title));
   schedulePolicy=status?.canEnable===true;eventRows();
  }catch(error){if(request===eventVersion)inline('event-upcoming-empty',safeMessage(error));}
 }
 function editEvent(item){
  eventDraft={id:item?.id,revision:item?.revision};
  $('event-dialog-title').textContent=item?'Edit event':'New event';
  $('event-title').value=item?.title??'';$('event-interval').value=String(item?.everyMinutes??60);
  $('event-automation').replaceChildren(...workflow.map(entry=>option(entry.id,entry.title+(entry.approved?'':' · Needs approval'))));
  if(item)$('event-automation').value=item.automationId;
  $('event-delete').hidden=!item;inline('event-error');$('event-dialog').showModal();$('event-title').focus();
 }
 $('event-new').addEventListener('click',()=>editEvent());
 $('event-form').addEventListener('submit',async event=>{
  event.preventDefault();if(!eventDraft||pending.has('event-form'))return;
  const submit=event.currentTarget.querySelector('[type=submit]'),{id,revision}=eventDraft;
  const schedule={...(id?{id}:{}),title:$('event-title').value.trim(),automationId:$('event-automation').value,everyMinutes:$('event-interval').valueAsNumber};
  pending.add('event-form');submit.disabled=true;inline('event-error');
  try{
   await rpc('save_schedule',{schedule,...(revision?{expectedRevision:revision}:{})});
   $('event-dialog').close();await loadEvents();
  }catch(error){inline('event-error',safeMessage(error));}
  finally{pending.delete('event-form');submit.disabled=false;}
 });
 $('event-delete').addEventListener('click',async()=>{
  const {id,revision}=eventDraft??{};if(!id||pending.has('event-form'))return;
  if(!await confirmation('Delete this event?','The event will not start future runs. Its automation stays saved.','Delete'))return;
  pending.add('event-form');$('event-delete').disabled=true;
  try{await rpc('delete_schedule',{id,revision});$('event-dialog').close();await loadEvents();}
  catch(error){inline('event-error',safeMessage(error));}
  finally{pending.delete('event-form');$('event-delete').disabled=false;}
 });
 async function changeEvent(item){
  const id='event:'+item.id;if(pending.has(id))return;
  const enabled=!item.enabled;
  if(enabled){
   if(!schedulePolicy)return;
   const approved=await confirmation('Enable this event?',item.title+' will run every '+intervalLabel(item.everyMinutes)+' in a background tab when this browser is available.','Enable');
   if(!approved)return;
  }
  pending.add(id);eventRows();notify('');
  try{
   await rpc('set_schedule_enabled',{id:item.id,revision:item.revision,enabled});
  }catch(error){notify(safeMessage(error),true);}
  finally{pending.delete(id);await loadEvents();}
 }

 document.addEventListener('bridge-platform-script-list',()=>{
  if(active==='home')void loadSummary();
 });
 document.addEventListener('visibilitychange',()=>{
  if(document.visibilityState==='visible'&&active==='home')void loadSummary();
 });
 $('event-new').disabled=true;navigate(activeFromURL(),false);
})();
