import {createScriptEditor} from './editor.js';

const $=id=>document.getElementById(id);
const editor=$('editor'),list=$('scripts'),dialog=$('confirm'),input=$('input-dialog');
const detail=$('script-detail'),sidebarButton=document.querySelector('#workspace-scripts [data-sidebar-toggle]');
const branch=$('script-children'),branchDock=$('script-branch-dock'),settingsPane=$('script-settings');
const storageMount=$('script-settings-storage'),settingsKey='@settings';
const siteList=$('script-site-list'),saveButton=$('save');
const fileMenu=$('file-menu'),fileMore=$('file-more');
const codeEditor=createScriptEditor($('source'),{onChange:markSource});
const fresh='@new',drafts=new Map(),fileSelection=new Map(),targetSelection=new Map(),liveNotes=new Map(),diagnostics=new Map();
const siteEdits=new Map(),storageSiteSelection=new Map(),settingsSelection=new Set(),folderState=new Map();
const executable=path=>/\.(?:js|ts)$/i.test(path)&&!/\.d\.ts$/i.test(path);
const fileType=path=>/\.d\.ts$/i.test(path)?'TYPES':(/\.([a-z0-9]{1,5})$/i.exec(path)?.[1]??'TEXT').toUpperCase();
const fileName=/^[a-zA-Z0-9][a-zA-Z0-9._-]*(?:\/[a-zA-Z0-9][a-zA-Z0-9._-]*)*$/;
const timing={document_start:'document-start',document_end:'document-end',document_idle:'document-idle'};
const entrySource='function load(context) {\n  \n}\n\nfunction unload(context) {\n  \n}\n';
const tsSource='function load(context: typeof api): void {\n  \n}\n\nfunction unload(context: typeof api): void {\n  \n}\n';
const rawSource='// Runs when this script is activated.\n\nfunction unload(context) {\n  \n}\n';
let state={items:[],available:false},selected=null,busy=false,ready=false,submitInput=null,reloadAfterAction=false,toast=0,branchTimer;
const row=()=>state.items.find(r=>r.id===selected);
const origin=r=>r?.origin??r?.scope??'';
const origins=r=>r?.origins??(origin(r)?[origin(r)]:[]);
const sameSites=(a,b)=>a.length===b.length&&a.every((site,index)=>site===b[index]);
const host=r=>{if(origin(r)===ALL_WEBSITES)return 'All websites';try{return new URL(origin(r)).host;}catch{return '';}};
const opt=(value,label)=>Object.assign(document.createElement('option'),{value,textContent:label});
const isEdited=id=>drafts.has(id)||siteEdits.has(id);
const routeItem=id=>settingsSelection.has(id)?settingsKey:fileSelection.get(id);

function notice(message,error=false){
 clearTimeout(toast);
 const n=$('notification');n.hidden=!message;n.textContent=message||'';n.dataset.error=String(error);
 if(message&&!error)toast=setTimeout(()=>{n.hidden=true;},3200);
}
async function request(op,args={}){
 const reply=await chrome.runtime.sendMessage({type:'userscript-manager',op,...args});
 if(!reply||reply.error){
  const error=Error((typeof reply?.error==='string'?reply.error:reply?.error?.message)||'Browser Bridge is not responding.');
  error.diagnostics=reply?.diagnostics??reply?.error?.diagnostics??[];
  throw error;
 }
 return reply.value;
}
function icon(box,item){
 const label=host(item);
 box.replaceChildren(document.createTextNode((label.charAt(0)||'+').toUpperCase()));
 if(!item.icon&&(!label||origin(item)===ALL_WEBSITES))return;
 const image=document.createElement('img');
 image.alt='';image.hidden=true;
 image.addEventListener('load',()=>{image.hidden=false;},{once:true});
 image.addEventListener('error',()=>image.remove(),{once:true});
 const url=new URL(chrome.runtime.getURL('/_favicon/'));
 url.searchParams.set('pageUrl',origin(item)+'/');url.searchParams.set('size','32');
 image.src=item.icon||url.href;box.append(image);
}
function currentDraft(){
 if(drafts.has(selected))return drafts.get(selected);
 const r=row();if(!r)return null;
 if(r.kind==='legacy')return {kind:'legacy',sha256:r.sha256,source:r.source};
 const {name,namespace,runAt,allFrames,entry,files,world}=r;
 const sites=origins(r);
 return {kind:'package',sha256:r.sha256,package:{name,namespace,origin:origin(r),runAt,allFrames,entry,files,
  ...(sites.length>1?{origins:sites}:{}),...(world==='isolated'?{world}:{})}};
}
function draftOrigins(draft,item){
 if(draft?.package)return origins(draft.package);
 if(draft?.kind==='legacy')try{
  const meta=readUserScriptHeader(draft.source);
  const sites=(meta.matches??[meta.fields.get('match')]).filter(site=>site?.endsWith('/*')).map(site=>new URL(site).origin);
  if(sites.length)return sites;
 }catch{/* Keep the saved website visible while unfinished source is invalid. */}
 return origins(item);
}
function dirty(fn){
 let current=drafts.get(selected);
 if(!current){const original=currentDraft();if(!original)return;current=structuredClone(original);drafts.set(selected,current);}
 fn(current);
}
function fileOf(pkg){return pkg.files.find(f=>f.path===fileSelection.get(selected))??pkg.files.find(f=>f.path===pkg.entry)??pkg.files[0];}
function flag(r){return isEdited(r.id)?'Edited':r.conflict?'Conflict':r.enabled?(state.globalEnabled===false?'Paused':r.registered?'On':'Pending'):'Off';}
let liveRevision=0;
const liveKey=(id,tabId)=>JSON.stringify([id,tabId]);
const chosenTab=()=>{const tabId=Number($('target').value);return Number.isSafeInteger(tabId)&&tabId>0?tabId:null;};
function classify(result){
 const outcome=result?.result??result;
 const frames=Array.isArray(outcome?.frames)&&outcome.frames.length?outcome.frames:outcome?[outcome]:[];
 const active=frames.filter(frame=>frame.sha256!=null||typeof frame.canUnload==='boolean');
 const canUnload=active.some(f=>f.canUnload===false)?false:active.length&&active.every(f=>f.canUnload===true)?true:null;
 const pending=outcome?.requiresReload===true||frames.some(f=>f.requiresReload===true||f.state==='reload_required'||
  (f.ok===true&&typeof f.sha256==='string'&&typeof outcome.sha256==='string'&&f.sha256!==outcome.sha256));
 const retained=frames.some(f=>f.state==='reloaded_with_warning'||['declined','failed'].includes(f.unloadState));
 const fails=frames.filter(f=>f.ok===false);
 const note={canUnload,pending,revision:active.find(f=>typeof f.sha256==='string')?.sha256};
 if(fails.length||outcome?.ok===false){
  const count=Array.isArray(outcome?.frames)?fails.length:0;
  return {...note,level:'error',detail:pending?'The action failed. Check the selected tab before reloading.':
   count?'Not confirmed in '+count+' '+(count===1?'frame':'frames')+'.':'The browser did not confirm the script action.'};
 }
 if(pending)return {...note,level:'warning',detail:active.length?
  'Reload required; the previous revision is still active.':'Reload required in the selected tab.'};
 if(retained)return {...note,level:'warning',detail:'Reloaded; earlier effects may remain.'};
 if(frames.some(f=>f.warning||f.state==='retained_effects'||f.state==='unloaded_with_warning'))return {...note,level:'warning',detail:'Earlier script effects may remain.'};
 return note;
}
function storedOutcome(item){
 const previous=item.outcome??state.outcome?.[item.id];
 return previous?classify(previous):null;
}
function noteFor(item){
 const compile=(diagnostics.get(item.id)??[]).filter(d=>d.code!==null);
 if(compile.length)return {level:'error',detail:compile.length+' TypeScript '+(compile.length===1?'diagnostic':'diagnostics')+'. Open the script to inspect.'};
 const local=[...liveNotes.values()].filter(n=>n.id===item.id&&n.level);
 const candidates=[...local,storedOutcome(item)].filter(n=>n?.level);
 return candidates.find(n=>n.level==='error')??candidates.at(0)??(
  item.conflict?{level:'error',detail:'Registered and saved scripts differ.'}:null);
}
function issueIcon(note){
 const node=document.createElement('span');
 node.className='row-issue';node.dataset.level=note.level;node.title=note.detail;
 const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');
 svg.setAttribute('viewBox','0 0 16 16');svg.setAttribute('aria-hidden','true');
 const path=document.createElementNS(svg.namespaceURI,'path');
 path.setAttribute('d',note.level==='error'?'M8 13.7a5.7 5.7 0 1 0 0-11.4 5.7 5.7 0 0 0 0 11.4M8 4.6v4M8 11h.01':'m8 2-6.1 11h12.2L8 2Zm0 3.5V9m0 2h.01');
 const text=document.createElement('span');text.className='visually-hidden';text.textContent=(note.level==='error'?'Error: ':'Warning: ')+note.detail;
 svg.append(path);node.append(svg,text);return node;
}
function actionIcon(d){
 const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');
 svg.setAttribute('viewBox','0 0 16 16');svg.setAttribute('aria-hidden','true');
 const path=document.createElementNS(svg.namespaceURI,'path');path.setAttribute('d',d);svg.append(path);
 return svg;
}
function keepResult(item,tabId,result){const note={id:item.id,...classify(result)};liveNotes.set(liveKey(item.id,tabId),note);return note;}
function keepError(item,tabId){
 liveNotes.set(liveKey(item.id,tabId),{id:item.id,canUnload:null,level:'error',detail:'Script action failed. Check status before retrying.'});
}
async function statusLive(){
 const item=row(),tabId=chosenTab();
 if(busy||!state.available||!item||!tabId)return;
 const ticket=++liveRevision;
 try{
  const result=await request('status',{id:item.id,sha256:item.sha256,tabId});
  if(ticket!==liveRevision||selected!==item.id||chosenTab()!==tabId||busy)return;
  keepResult(item,tabId,result);rows();controls();
 }catch{/* Advisory; actual operation failure is surfaced separately. */}
}
function rows(){
 const query=$('search').value.trim().toLowerCase(),focused=document.activeElement;
 const focusedId=focused?.dataset?.id,focusedGear=focused?.dataset?.settingsFor;
 const nestedFocus=branch.contains(focused),scriptScroll=list.scrollTop;
 const pending=drafts.get(fresh)?.package;
 const items=(pending?[{id:fresh,...pending},...state.items]:state.items)
  .filter(r=>r.id===selected||!query||r.name.toLowerCase().includes(query)||origins(r).some(site=>site.includes(query)));
 let selectedRow;
 branchDock.append(branch);
 list.replaceChildren(...items.map(r=>{
  const li=document.createElement('li'),line=document.createElement('div'),button=document.createElement('button'),settings=document.createElement('button');
  const favicon=document.createElement('span'),copy=document.createElement('span'),name=document.createElement('span');
  const status=document.createElement('span');
  const active=r.id===selected,note=noteFor(r);
  line.className='script-item';line.toggleAttribute('data-selected',active);
  button.className='script-row';button.type='button';button.dataset.id=r.id;
  button.setAttribute('aria-current',String(active));button.setAttribute('aria-expanded',String(active));
  if(active){selectedRow=li;button.setAttribute('aria-controls',branch.id);}
  if(note)button.title=note.detail;
  const caret=document.createElement('span');caret.className='script-row-caret';caret.setAttribute('aria-hidden','true');caret.textContent='›';
  favicon.className='site-icon';favicon.setAttribute('aria-hidden','true');icon(favicon,r);
  copy.className='row-copy';name.className='row-name';name.textContent=r.name;
  copy.append(name);
  if(!note)button.title=r.name;
  status.className='row-status';status.textContent=flag(r);status.toggleAttribute('data-quiet',/^(On|Off)$/.test(status.textContent));
  button.append(caret,favicon,copy,status);if(note)button.append(issueIcon(note));
  settings.className='icon-button script-settings-button';settings.type='button';settings.dataset.settingsFor=r.id;
  settings.setAttribute('aria-label','Settings for '+r.name);settings.title='Settings';
  settings.setAttribute('aria-controls',settingsPane.id);
  settings.setAttribute('aria-current',String(active&&settingsSelection.has(r.id)));
  settings.append(actionIcon('M3 4h10M3 8h10M3 12h10M6 2v4M10 6v4M7 10v4'));
  line.append(button);
  if(r.ui?.popup||r.ui?.page){
   const gear=userscriptGear(r.name);
   gear.addEventListener('click',event=>{event.stopPropagation();void openUserscriptUIPage(r.id).catch(error=>notice(error.message,true));});
   line.append(gear);
  }
  line.append(settings);li.append(line);return li;
 }));
 if(selectedRow){branch.dataset.scriptBranch=selected;selectedRow.append(branch);}
 else delete branch.dataset.scriptBranch;
 list.scrollTop=scriptScroll;
 if(nestedFocus&&selectedRow)focused?.focus({preventScroll:true});
 else if(focusedGear)[...list.querySelectorAll('button[data-settings-for]')].find(button=>button.dataset.settingsFor===focusedGear)?.focus({preventScroll:true});
 else if(focusedId)[...list.querySelectorAll('button[data-id]')].find(button=>button.dataset.id===focusedId)?.focus({preventScroll:true});
 $('count').textContent=String(state.items.length);$('count').setAttribute('aria-label',state.items.length+(state.items.length===1?' script':' scripts'));
 $('library-empty').textContent=query?'No matching scripts.':'No userscripts yet.';$('library-empty').hidden=!!items.length;
}
function controls(){
 const current=row(),draft=currentDraft(),pkg=draft?.package,edited=isEdited(selected),blocked=busy||!ready;
 let legacy;
 if(draft?.kind==='legacy')try{legacy=readUserScriptHeader(draft.source).fields;}catch{}
 $('new').disabled=blocked;
 $('script-back').disabled=busy;
 $('global').checked=state.globalEnabled===true;$('global').disabled=blocked||!state.available||typeof state.globalEnabled!=='boolean';
 codeEditor.setReadOnly(blocked||!draft);saveButton.disabled=blocked||!draft||!edited;
 $('script-editor-save').hidden=!edited;
 $('script-scope').disabled=blocked||!pkg||pkg.world==='isolated';
 $('script-site-add').disabled=blocked||!draft||$('script-scope').value==='all';
 for(const field of siteList.querySelectorAll('input,button'))field.disabled=blocked||!draft||
  (field.classList.contains('script-site-remove')&&siteList.children.length===1);
 $('enable-label').hidden=!current;$('enable').checked=!!current?.enabled;
 $('enable').disabled=blocked||!current||edited||!state.available||current.conflict===true;
 $('remove').hidden=!current;$('remove').disabled=blocked||!current||(!state.available&&current.enabled);
 $('run-at').disabled=blocked||(!pkg&&!legacy);$('frames').disabled=$('run-at').disabled;
 $('run-at').value=pkg?.runAt??Object.keys(timing).find(key=>timing[key]===legacy?.get('run-at'))??'';
 $('frames').checked=pkg?.allFrames??(!!legacy&&!legacy.has('noframes'));
 const execution=$('world');execution.value=pkg?.world==='isolated'?'isolated':'';
 execution.querySelector('[value=isolated]').textContent=pkg?.origin===ALL_WEBSITES?'Isolated (own settings)':'Isolated (private storage)';
 execution.disabled=blocked||!pkg||!!current||(siteEdits.get(selected)??draftOrigins(draft,current))[0]===ALL_WEBSITES;
 execution.title=current?'The execution world is set when creating a script.':'';
 $('add-file').disabled=blocked||!pkg;
 $('file-more').hidden=!pkg;
 const activeFile=pkg&&fileOf(pkg);$('make-entry').disabled=blocked||!activeFile||activeFile.path===pkg.entry||!executable(activeFile.path);
 $('delete-file').hidden=!pkg;
 $('delete-file').disabled=blocked||!activeFile||activeFile.path===pkg.entry||pkg?.files.length<=1;
 const targets=current?.targets??[],tabId=chosenTab(),seen=current&&tabId?liveNotes.get(liveKey(current.id,tabId)):null;
 $('lifecycle').hidden=!current;
 $('target').disabled=blocked||!targets.length;
 $('enable').title=tabId&&current?.kind==='package'?'Change auto-run and apply it to the selected tab':'Auto-run on matching pages';
 const unavailable=blocked||!state.available||edited||!targets.length||!tabId;
 $('load').disabled=unavailable||state.globalEnabled===false||seen?.pending===true;
 $('unload').disabled=unavailable||current?.kind==='legacy';
 $('reload').disabled=unavailable||state.globalEnabled===false;
 const status=$('unload-state');
 status.textContent=seen?.pending?'Reload required':seen?.canUnload===false?'Effects may remain':'';
 status.hidden=!status.textContent;
 status.title=seen?.detail??(seen?.revision&&seen.revision!==current?.sha256?'A previous revision is running.':
  'Clean unload depends on the script and selected document.');
 $('reload').title=seen?.canUnload===true?'Rerun the saved script without navigating the page':
  'Rerun the saved script; earlier effects may remain. This does not navigate the page.';
}

function diagnosticsFor(id,items){
 const bounded=Array.isArray(items)?items.slice(0,24).filter(d=>typeof d?.message==='string').map(d=>({
  message:d.message.slice(0,260),path:typeof d.path==='string'?d.path.slice(0,120):'',
  line:Number.isSafeInteger(d.line)&&d.line>0?d.line:0,column:Number.isSafeInteger(d.column)&&d.column>0?d.column:0,
  length:Number.isSafeInteger(d.length)&&d.length>0?d.length:0,code:Number.isSafeInteger(d.code)?d.code:null,disableJump:d.disableJump===true
 })):[];
 if(bounded.length)diagnostics.set(id,bounded);else diagnostics.delete(id);
}
function jumpTo(d){
 const pkg=currentDraft()?.package;
 if(pkg?.files.some(file=>file.path===d.path))openScriptPane(d.path);
 if(d.line)codeEditor.reveal(d);
}
function showDiagnostics(){
 const box=$('diagnostics'),items=diagnostics.get(selected)??[];
 const draft=currentDraft(),path=draft?.package?fileOf(draft.package)?.path:'userscript.js';
 codeEditor.setDiagnostics(items.filter(d=>d.line&&!d.disableJump&&(!d.path||d.path===path)));
 box.hidden=!items.length;
 box.replaceChildren(...items.map(d=>{
  const li=document.createElement('li'),button=document.createElement('button');
  const point=d.path+(d.line?':'+d.line+(d.column?':'+d.column:''):'');
  button.type='button';button.disabled=d.disableJump;button.textContent=[point,d.code===null?'':'TS'+d.code,d.message].filter(Boolean).join(' · ');
  button.addEventListener('click',()=>jumpTo(d));li.append(button);return li;
 }));
}
function followFileLink(result,params=new URLSearchParams(location.search)){
 const id=params.get('script_id'),path=params.get('file');
 const match=result.items.find(entry=>entry.id===id);
 if(!match)return null;
 const settings=path===settingsKey||params.get('view')==='storage';
 if(settings)settingsSelection.add(id);else settingsSelection.delete(id);
 if(params.get('view')==='storage'){
  const site=params.get('site');
  if(match.storageSites?.some(entry=>entry.origin===site))storageSiteSelection.set(id,site);
  else storageSiteSelection.delete(id);
 }
 if(!settings&&path&&match.files?.some?.(file=>file.path===path)){
  fileSelection.set(id,path);
  for(let i=path.indexOf('/');i>=0;i=path.indexOf('/',i+1))folderState.set(id+'\0'+path.slice(0,i+1),true);
 }
 return id;
}
function fileTree(paths){
 const roots=[],folders=new Map();
 for(const path of paths){
  const parts=path.split('/'),name=parts.pop();
  let siblings=roots,prefix='';
  for(const part of parts){
   prefix+=part+'/';
   let folder=folders.get(prefix);
   if(!folder){folder={path:prefix,name:part,children:[]};folders.set(prefix,folder);siblings.push(folder);}
   siblings=folder.children;
  }
  siblings.push({path,name});
 }
 return roots;
}
function renderFiles(draft,file,settings){
 const files=$('file-list'),active=document.activeElement,focused=active?.dataset?.file??active?.dataset?.folder;
 if(!draft){files.replaceChildren();return;}
 const scroll=files.scrollTop;
 const pkg=draft.package,paths=pkg?pkg.files.map(item=>item.path):['userscript.js'];
 const chosen=file?.path??paths[0];
 let restore;
 function build(model){
  const li=document.createElement('li');
  if(model.children){
   const panel=document.createElement('details'),summary=document.createElement('summary'),nested=document.createElement('ul');
   panel.className='script-folder';summary.dataset.folder=model.path;summary.textContent=model.name;
   const key=selected+'\0'+model.path;
   panel.open=folderState.get(key)??chosen.startsWith(model.path);
   summary.addEventListener('click',()=>folderState.set(key,!panel.open));
   nested.append(...model.children.map(build));panel.append(summary,nested);li.append(panel);
   if(model.path===focused)restore=summary;
   return li;
  }
  const button=document.createElement('button'),type=document.createElement('span'),name=document.createElement('span');
  button.className='source-file';button.type='button';button.dataset.file=model.path;
  button.title=model.path;button.setAttribute('aria-label',model.path);
  button.setAttribute('aria-current',String(!settings&&model.path===chosen));
  type.className='file-type';type.textContent=fileType(model.path);type.setAttribute('aria-hidden','true');
  name.className='file-name';name.textContent=model.name;
  button.append(type,name);
  if(model.path===pkg?.entry){
   const entry=document.createElement('span');entry.className='entry-label';entry.textContent='Entry';
   entry.setAttribute('aria-hidden','true');button.setAttribute('aria-description','Entry file');button.append(entry);
  }
  if(model.path===focused)restore=button;
  li.append(button);return li;
 }
 files.replaceChildren(...fileTree(paths).map(build));
 files.scrollTop=scroll;
 restore?.focus({preventScroll:true});
}
function scriptSidebar(open,hasDetail){
 document.dispatchEvent(new CustomEvent('bridge-platform-script-sidebar',{detail:{open,hasDetail}}));
}
const motionAllowed=()=>!matchMedia('(prefers-reduced-motion: reduce)').matches;
function clearBranchMotion(){
 clearTimeout(branchTimer);branch.removeAttribute('data-script-opening');branch.removeAttribute('data-script-closing');
}
function animateBranch(kind,done){
 clearBranchMotion();
 if(!motionAllowed()||!branch.getClientRects().length){done?.();return;}
 branch.toggleAttribute('data-script-'+kind,true);
 branchTimer=setTimeout(()=>{clearBranchMotion();done?.();},155);
}
branch.addEventListener('animationend',event=>{
 if(event.target===branch&&branch.hasAttribute('data-script-opening'))clearBranchMotion();
});
function activeStorage(item){
 const sites=item?.storageSites??[];
 return sites.find(site=>site.origin===storageSiteSelection.get(item.id))??sites[0];
}
function showSiteStorage(item,focus=false){
 if(!item||origin(item)===ALL_WEBSITES){globalThis.bridgeStorageInspector?.hide?.(storageMount);return;}
 const scope=activeStorage(item);
 void globalThis.bridgeStorageInspector?.show?.({kind:'userscript',id:scope?.id??item.id,mount:storageMount,focus});
}
function renderSites(values,item){
 const owner=selected??'';
 if(siteList.dataset.owner!==owner){siteList.dataset.owner=owner;siteList.replaceChildren();}
 const active=activeStorage(item),hasScopes=(item?.storageSites?.length??0)>1;
 for(let index=0;index<values.length;index++){
  let line=siteList.children[index];
  if(!line){
   line=document.createElement('li');line.className='script-site';
   const field=document.createElement('input'),storage=document.createElement('button'),remove=document.createElement('button');
   field.type='text';field.inputMode='url';field.placeholder='https://example.com';field.spellcheck=false;field.autocomplete='off';
   field.setAttribute('aria-describedby','site-help');field.className='script-site-value';
   storage.type=remove.type='button';storage.className='icon-button script-site-storage';remove.className='icon-button script-site-remove';
   storage.append(actionIcon('M3 4a5 2 0 0 0 10 0c0-1.1-2.2-2-5-2S3 2.9 3 4v8c0 1.1 2.2 2 5 2s5-.9 5-2V4M3 8c0 1.1 2.2 2 5 2s5-.9 5-2'));
   remove.append(actionIcon('m4 4 8 8m0-8-8 8'));
   line.append(field,storage,remove);siteList.append(line);
  }
  const [field,storage,remove]=line.children,site=values[index];
  field.setAttribute('aria-label','Website '+(index+1));
  if(field.value!==site){field.removeAttribute('aria-invalid');field.value=site;}
  remove.setAttribute('aria-label','Remove website '+(index+1));remove.title='Remove website';
  const scope=hasScopes&&item.storageSites.find(entry=>entry.origin===site);
  storage.hidden=!scope;storage.dataset.site=scope?.origin??'';
  storage.setAttribute('aria-label','Show storage for website '+(index+1));storage.title='Show website storage';
  storage.setAttribute('aria-pressed',String(!!scope&&scope.origin===active?.origin));
 }
 while(siteList.children.length>values.length)siteList.lastElementChild.remove();
}
function form({focusStorage=false}={}){
 const draft=currentDraft(),current=row(),pkg=draft?.package,settings=!!draft&&settingsSelection.has(selected);
 $('script-placeholder').hidden=!!draft;detail.hidden=!draft;editor.hidden=!draft||settings;settingsPane.hidden=!settings;
 $('script-back').hidden=!draft;
 const saveMount=$(settings?'script-settings-save':'script-editor-save');
 if(saveButton.parentElement!==saveMount)saveMount.append(saveButton);
 scriptSidebar(draft?undefined:true,!!draft);
 const inspector=globalThis.bridgeStorageInspector;
 if(settings&&current&&!detail.closest('.section-workspace').hidden)showSiteStorage(current,focusStorage);
 else inspector?.hide?.(storageMount);
 if(!draft){renderFiles(null,null,false);controls();return;}
 if(settings){
  const sites=siteEdits.get(selected)??draftOrigins(draft,current),globalScope=sites[0]===ALL_WEBSITES;
  $('script-scope').value=globalScope?'all':'sites';
  siteList.hidden=$('script-site-add').hidden=globalScope;
  $('site-help').hidden=true;
  renderSites(globalScope?[]:sites,current);
 }
 if(settings)void refreshVersions();
 const file=pkg&&fileOf(pkg);
 if(file)fileSelection.set(selected,file.path);
 renderFiles(draft,file,settings);
 if(!settings){
  codeEditor.open({key:selected,path:file?.path??'userscript.js',source:file?.source??draft.source??'',
   files:pkg?.files??[],readOnly:busy||!ready,world:pkg?.world==='isolated'&&pkg.origin===ALL_WEBSITES?'isolated-settings':pkg?.world});
  showDiagnostics();
 }
 const targets=current?.targets??[];
 const duplicateTitles=new Map();for(const t of targets)duplicateTitles.set(t.title,(duplicateTitles.get(t.title)??0)+1);
 $('target').replaceChildren(...targets.map(t=>opt(String(t.tabId),(t.title||'Open page')+(duplicateTitles.get(t.title)>1?' #'+t.tabId:''))));
 const desired=targetSelection.get(selected);
 if(targets.some(t=>String(t.tabId)===desired))$('target').value=desired;
 else if(targets.length>1)$('target').selectedIndex=-1;
 controls();
}
function render(prefer,options){
 const previous=selected;
 if(prefer!==undefined)selected=prefer;
 if(selected!==fresh&&!row()||selected===fresh&&!drafts.has(fresh))selected=null;
 if(selected!==previous){clearBranchMotion();scriptSidebar(!selected);}
 $('permission-note').hidden=!ready||state.available;rows();form(options);
 if(selected&&selected!==previous&&options?.animate)animateBranch('opening');
}
function writeScriptRoute(id,file,{replace=false}={}){
 const url=new URL(location.href);
 url.search='';
 if(id&&id!==fresh){
  url.searchParams.set('script_id',id);
  if(file)url.searchParams.set('file',file);
 }else url.searchParams.set('view','scripts');
 if(url.href!==location.href){
  if(replace)history.replaceState(null,'',url);else history.pushState(null,'',url);
 }
}
function setState(result,prefer){
 state=result;document.dispatchEvent(new CustomEvent('bridge-platform-script-list',{detail:result.items.map(({id,name})=>({id,name}))}));render(prefer);if(result.warning)notice(result.warning,true);
}
async function act(fn){
 if(busy||!ready)return;
 busy=true;controls();notice('');
 try{await fn();}catch(error){notice(error.message||'Operation failed.',true);}
 finally{busy=false;controls();if(reloadAfterAction){reloadAfterAction=false;refresh();}}
}
function markSource(nextValue){
 const draft=currentDraft();if(!draft)return;
 const file=draft.package&&fileOf(draft.package);
 const value=typeof nextValue==='string'?nextValue:codeEditor.getValue();
 dirty(next=>{if(file)next.package.files.find(f=>f.path===file.path).source=value;else next.source=value;});
 if(diagnostics.delete(selected))rows();showDiagnostics();controls();
 const tag=list.querySelector('[aria-current="true"] .row-status');if(tag){tag.textContent='Edited';tag.removeAttribute('data-quiet');}
}
function alterTiming(){
 const draft=currentDraft();if(!draft)return;
 const runAt=$('run-at').value,allFrames=$('frames').checked;
 try {
  if(draft.kind==='legacy'){const value=editUserScriptTiming(draft.source,timing[runAt],allFrames);dirty(next=>{next.source=value;});rows();controls();}
  else{dirty(next=>{next.package.runAt=runAt;next.package.allFrames=allFrames;});rows();controls();}
 }catch(error){notice(error.message,true);controls();}
}

function askConfirm(title,copy,verb){
 $('confirm-title').textContent=title;$('confirm-copy').textContent=copy;$('confirm-action').textContent=verb;
 dialog.returnValue='';dialog.showModal();
 return new Promise(resolve=>dialog.addEventListener('close',()=>resolve(dialog.returnValue==='confirm'),{once:true}));
}
function inputForm(site,callback){
 submitInput=callback;
 $('input-title').textContent=site?'New script':'Add file';
 $('input-label').textContent=site?'Name':'File name';
 $('input-name').value='';$('input-name').placeholder=site?'My script':'helpers.js';
 $('input-site-wrap').hidden=!site;$('input-scope').value='sites';$('input-site').required=site;$('input-site').value='';$('input-site').hidden=false;document.querySelector('label[for="input-site"]').hidden=false;$('input-world').disabled=false;
 $('input-mode').value='typescript';$('input-world').value='';$('input-submit').textContent=site?'Create':'Add';$('input-error').hidden=true;
 input.showModal();$('input-name').focus();
}
function siteOrigin(text){
 if(text.endsWith('/*'))text=text.slice(0,-2);
 if(text.includes('*'))return checkManagedSite((text.includes('://')?text:'https://'+text).toLowerCase());
 if(/%2a/i.test(text))throw Error('Use an exact website or a hostname wildcard.');
 const url=new URL(text.includes('://')?text:'https://'+text);
 if(!['http:','https:'].includes(url.protocol)||!url.hostname||/[%*]/.test(url.hostname)||url.username||url.password||url.pathname!=='/'||url.search||url.hash)
  throw Error('Enter one HTTP or HTTPS website without a path or wildcard.');
 return url.origin;
}
function openScriptPane(key){
 const draft=currentDraft();if(!draft||busy)return;
 const settings=key===settingsKey,wasSettings=settingsSelection.has(selected);
 if(settings)settingsSelection.add(selected);
 else {settingsSelection.delete(selected);fileSelection.set(selected,key);}
 if(settings||row()?.files?.some(file=>file.path===key)||draft.kind==='legacy')
  writeScriptRoute(selected,key,{replace:!settings&&!wasSettings});
 closeFileMenu();
 const narrow=!!sidebarButton.getClientRects().length;
 if(narrow)scriptSidebar(false);
 render();
 if(narrow){
  if(settings)$('script-execution-heading').focus({preventScroll:true});
  else codeEditor.focus();
 }
 if(settings)void statusLive();
}
function openScriptSettings(id,{focusStorage=false,site}={}){
 if(!id||busy)return;
 const item=state.items.find(r=>r.id===id);
 if(!item&&!drafts.has(id))return;
 closeFileMenu();
 if(focusStorage){
  if(item?.storageSites?.some(entry=>entry.origin===site))storageSiteSelection.set(id,site);
  else storageSiteSelection.delete(id);
 }
 settingsSelection.add(id);writeScriptRoute(id,settingsKey);
 scriptSidebar(false);render(id,{focusStorage,animate:true});scriptSidebar(false);
 if(!focusStorage)$('script-execution-heading').focus({preventScroll:true});
 void statusLive();
}
$('input-form').addEventListener('submit',event=>{
 event.preventDefault();
 try{
  submitInput?.($('input-name').value.trim(),$('input-scope').value==='all'?ALL_WEBSITES:$('input-site').value.trim(),$('input-mode').value,$('input-world').value);input.close();
  if(editor.getClientRects().length)codeEditor.focus();
  else list.querySelector('button[data-id][aria-expanded="true"]')?.focus();
 }
 catch(error){$('input-error').hidden=false;$('input-error').textContent=error.message;}
});
$('input-cancel').addEventListener('click',()=>input.close());
input.addEventListener('close',()=>{submitInput=null;});
list.addEventListener('click',event=>{
 const settings=event.target.closest('button[data-settings-for]');
 if(settings){openScriptSettings(settings.dataset.settingsFor);return;}
 const button=event.target.closest('button[data-id]');if(!button||busy)return;
 closeFileMenu();
 const clicked=button.dataset.id;
 const focusRow=()=>[...list.querySelectorAll('button[data-id]')].find(node=>node.dataset.id===clicked)?.focus({preventScroll:true});
 if(selected===clicked){
  if(branch.hasAttribute('data-script-closing'))return;
  animateBranch('closing',()=>{if(selected===clicked){writeScriptRoute(null);render(null);focusRow();}});
 }else{
  writeScriptRoute(clicked,routeItem(clicked));render(clicked);
  scriptSidebar(true);animateBranch('opening');focusRow();
 }
});
$('script-back').addEventListener('click',()=>{
 if(busy)return;
 const previous=selected;
 writeScriptRoute(null);render(null);
 const button=[...list.querySelectorAll('button[data-id]')].find(row=>row.dataset.id===previous);
 (button??(previous===fresh?$('new'):$('scripts-title'))).focus();
});
$('search').addEventListener('input',rows);
$('new').addEventListener('click',()=>{
 if(drafts.has(fresh)){render(fresh);scriptSidebar(true);list.querySelector('button[data-id="@new"]')?.focus();return;}
 inputForm(true,(name,site,mode,world)=>{
  if(!name)throw Error('Enter a name.');
 let target;try{target=site===ALL_WEBSITES?ALL_WEBSITES:siteOrigin(site);}catch{throw Error('Enter a website or host wildcard (e.g. *.example.com or example.*).');}
  if(target===ALL_WEBSITES&&world==='isolated')throw Error('All websites requires the page world.');
  const filename=mode==='typescript'?'entry.ts':'main.js';
  drafts.set(fresh,{kind:'package',package:{name,namespace:'codex-local',origin:target,runAt:'document_start',
    allFrames:false,entry:filename,...(world==='isolated'?{world}:{}),files:[{path:filename,source:mode==='typescript'?tsSource:mode==='raw'?rawSource:entrySource}]}});
  render(fresh);scriptSidebar(true);animateBranch('opening');
 });
});
$('add-file').addEventListener('click',()=>inputForm(false,name=>{
 const pkg=currentDraft()?.package;
 if(!pkg||!fileName.test(name))throw Error('Enter a relative file name.');
 if(pkg.files.some(f=>f.path===name))throw Error('This file already exists.');
 dirty(next=>{
  next.package.files.push({path:name,source:''});
 });
 for(let i=name.indexOf('/');i>=0;i=name.indexOf('/',i+1))folderState.set(selected+'\0'+name.slice(0,i+1),true);
 openScriptPane(name);
}));
$('file-list').addEventListener('click',event=>{
 const button=event.target.closest('button[data-file]');if(button)openScriptPane(button.dataset.file);
});
const siteFields=()=>[...siteList.querySelectorAll('.script-site-value')];
function changeSites(values){
 const draft=currentDraft(),item=row();
 if(!draft||busy)return;
 if(sameSites(values,draftOrigins(draft,item)))siteEdits.delete(selected);
 else siteEdits.set(selected,values);
 renderSites(values[0]===ALL_WEBSITES?[]:values,item);rows();controls();
}
$('input-scope').addEventListener('change',()=>{
 const globalScope=$('input-scope').value==='all';
 $('input-site').hidden=globalScope;$('input-site').required=!globalScope;
 document.querySelector('label[for="input-site"]').hidden=globalScope;
 if(globalScope)$('input-world').value='';$('input-world').disabled=globalScope;
});
$('script-scope').addEventListener('change',()=>{
 const draft=currentDraft();if(!draft?.package||draft.package.world==='isolated')return;
 const globalScope=$('script-scope').value==='all';
 const sites=draftOrigins(draft,row()).filter(site=>site!==ALL_WEBSITES);
 changeSites(globalScope?[ALL_WEBSITES]:sites.length?sites:['']);
 form();
});
siteList.addEventListener('input',event=>{
 if(!event.target.matches('.script-site-value'))return;
 event.target.removeAttribute('aria-invalid');
 changeSites(siteFields().map(field=>field.value));
});
$('script-site-add').addEventListener('click',()=>{
 changeSites([...siteFields().map(field=>field.value),'']);siteFields().at(-1)?.focus();
});
siteList.addEventListener('click',event=>{
 const button=event.target.closest('button');if(!button||busy)return;
 if(button.matches('.script-site-storage')){
  const item=row(),site=button.dataset.site;
  if(!item?.storageSites?.some(entry=>entry.origin===site))return;
  storageSiteSelection.set(item.id,site);renderSites(siteFields().map(field=>field.value),item);
  showSiteStorage(item,true);return;
 }
 if(!button.matches('.script-site-remove')||siteList.children.length<=1)return;
 const index=[...siteList.children].indexOf(button.parentElement),values=siteFields().map(field=>field.value);
 values.splice(index,1);changeSites(values);siteFields()[Math.min(index,values.length-1)]?.focus();
});
$('make-entry').addEventListener('click',()=>{
 const pkg=currentDraft()?.package;if(!pkg)return;
 const file=fileOf(pkg);if(!executable(file.path))return;
 dirty(next=>{
  next.package.entry=file.path;
 });closeFileMenu();render();fileMore.focus({preventScroll:true});
});
$('delete-file').addEventListener('click',()=>{
 const pkg=currentDraft()?.package,file=pkg&&fileOf(pkg);
 if(!file||file.path===pkg.entry)return;
 closeFileMenu();
 let removed=false;
 void act(async()=>{
  if(!await askConfirm('Delete file?',file.path,'Delete'))return;
  dirty(next=>{next.package.files=next.package.files.filter(f=>f.path!==file.path);});
  const next=fileOf(currentDraft().package);
  if(!settingsSelection.has(selected))writeScriptRoute(selected,next.path,{replace:true});
  removed=true;render();
 }).then(()=>{
  if(!removed){$('delete-file').focus({preventScroll:true});return;}
  const next=fileSelection.get(selected);
  ([...$('file-list').querySelectorAll('[data-file]')].find(button=>button.dataset.file===next)??$('add-file')).focus({preventScroll:true});
 });
});
$('world').addEventListener('change',()=>{
 if(row()||currentDraft()?.kind!=='package')return;
 const world=$('world').value;
 dirty(next=>{if(world==='isolated')next.package.world=world;else delete next.package.world;});
 form();
});
$('run-at').addEventListener('change',alterTiming);
$('frames').addEventListener('change',alterTiming);
$('target').addEventListener('change',()=>{targetSelection.set(selected,$('target').value);controls();void statusLive();});
editor.addEventListener('submit',event=>{
 event.preventDefault();if(!selected||saveButton.disabled)return;
 void act(async()=>{
  const draft=currentDraft(),id=selected===fresh?undefined:selected,item=row();
  const existing=draftOrigins(draft,item),inputValues=siteEdits.get(selected)??existing,seen=new Set(),nextSites=[];
  for(const [index,value] of inputValues.entries()){
   let site,problem;
   try{site=value===ALL_WEBSITES&&draft.kind==='package'&&inputValues.length===1?ALL_WEBSITES:siteOrigin(value.trim());}
   catch{problem='Enter a website or host wildcard (e.g. *.example.com or example.*).';}
   if(site&&seen.has(site))problem='Each allowed website can only be listed once.';
   if(problem){
    settingsSelection.add(selected);scriptSidebar(false);render();
    const field=siteFields()[index];
    if(field){field.setAttribute('aria-invalid','true');field.disabled=false;field.focus();}
    throw Error(problem);
   }
   seen.add(site);nextSites.push(site);
  }
  const [nextSite]=nextSites;
  if(!nextSite)throw Error('Add at least one allowed website.');
  const moveSite=!!id&&!sameSites(nextSites,origins(item));
  let data;
  if(draft.kind==='legacy')data={source:sameSites(nextSites,existing)?draft.source:editUserScriptMatches(draft.source,nextSites)};
  else{
   const {origins:previousSites,...packageFields}=draft.package;
   data={package:{...packageFields,origin:nextSite,...(nextSites.length>1?{origins:nextSites}:{})}};
  }
  const before=selected;let result;
  ++liveRevision;
  try{result=await request('save',{id,sha256:draft.sha256,...data,...(moveSite?{moveSite:true}:{})});}
  catch(error){diagnosticsFor(before,error.diagnostics);showDiagnostics();rows();throw error;}
  diagnostics.delete(before);
  const saved=result.id??id??result.items.find(r=>r.name===draft.package?.name&&origin(r)===nextSite)?.id;
  if(saved&&saved!==before){
   if(fileSelection.has(before))fileSelection.set(saved,fileSelection.get(before));
   if(settingsSelection.has(before))settingsSelection.add(saved);
   if(storageSiteSelection.has(before))storageSiteSelection.set(saved,storageSiteSelection.get(before));
   fileSelection.delete(before);settingsSelection.delete(before);targetSelection.delete(before);storageSiteSelection.delete(before);
  }
  siteEdits.delete(before);siteFields().forEach(field=>field.removeAttribute('aria-invalid'));
  drafts.delete(before);setState(result,saved);
  if(saved)writeScriptRoute(saved,routeItem(saved),{replace:true});
  if(result.warning)return;
  if(result.autoUpdate){
   const {applied,failed,deferred}=result.autoUpdate;
   if(deferred||failed)notice(((deferred||0)+(failed||0))+' instance(s) need a page refresh.',!!failed);
   return;
  }

 });
});
detail.addEventListener('keydown',event=>{
 if((event.ctrlKey||event.metaKey)&&event.key.toLowerCase()==='s'){event.preventDefault();if(!saveButton.disabled)editor.requestSubmit();}
});
$('global').addEventListener('change',()=>{
 const enabled=$('global').checked,expected=state.globalEnabled;
 void act(async()=>{setState(await request('global',{enabled,expected}));});
});
$('enable').addEventListener('change',()=>{
 const current=row(),enabled=$('enable').checked,tabId=chosenTab();if(!current)return;
 ++liveRevision;
 void act(async()=>{
  const result=await request('enable',{id:current.id,sha256:current.sha256,enabled,tabId});
  const note=result.outcome&&tabId?keepResult(current,tabId,result.outcome):null;
  setState(result);
  if(result.liveError)notice(result.liveError,true);
  else if(note?.level==='error'||note?.level==='warning')notice(note.detail,note.level==='error');
 });
});
$('remove').addEventListener('click',()=>{
 const current=row();if(!current)return;
 void act(async()=>{
  if(!await askConfirm('Delete script?',current.name,'Delete'))return;
  const result=await request('remove',{id:current.id,sha256:current.sha256});
  drafts.delete(current.id);siteEdits.delete(current.id);settingsSelection.delete(current.id);storageSiteSelection.delete(current.id);
  fileSelection.delete(current.id);targetSelection.delete(current.id);
  for(const [key,note] of liveNotes)if(note.id===current.id)liveNotes.delete(key);
  writeScriptRoute(null,undefined,{replace:true});setState(result,null);$('scripts-title').focus();
 });
});
for(const op of ['load','unload','reload'])$(op).addEventListener('click',()=>{
 const item=row(),tabId=chosenTab();if(!item||!tabId)return;
 ++liveRevision;
 void act(async()=>{
  if(op==='unload'&&liveNotes.get(liveKey(item.id,tabId))?.canUnload===false&&
     !await askConfirm('Unload anyway?','This script reports that some page effects may remain. Reload the page for a clean state.','Unload'))return;
  let result;
  try{result=await request(op,{id:item.id,sha256:item.sha256,tabId});}
  catch(error){keepError(item,tabId);rows();throw error;}
  const note=keepResult(item,tabId,result);
  const frames=(result?.result??result)?.frames??[];
  const mapped=frames.filter(frame=>frame.sourceLocation).map(frame=>{
   const {path,line,column,phase}=frame.sourceLocation;
   const prior=op==='reload'&&['unload','cleanup'].includes(phase);
   return {path,line,column,message:prior?'Previous revision: '+phase+' failed':'Runtime '+phase,
    disableJump:prior};
  });
  diagnosticsFor(item.id,mapped);showDiagnostics();
  if(result?.items)setState(result);else rows();
  if(note.level==='error')throw Error(note.detail);
  if(note.level==='warning'){notice(note.detail);return;}

 });
});
$('permissions').addEventListener('click',()=>{
 void chrome.tabs.create({url:'chrome://extensions/?id='+chrome.runtime.id}).catch(error=>notice(error.message,true));
});
const fileMenuOpen=()=>fileMenu.matches(':popover-open');
function closeFileMenu(restoreFocus=false){
 if(!fileMenuOpen())return;
 fileMenu.hidePopover();
 if(restoreFocus)fileMore.focus({preventScroll:true});
}
function placeFileMenu(){
 if(!fileMenuOpen())return;
 const anchor=fileMore.getBoundingClientRect(),gap=5,inset=8;
 if(!anchor.width||anchor.bottom<0||anchor.top>innerHeight){closeFileMenu();return;}
 const box=fileMenu.getBoundingClientRect();
 const x=Math.max(inset,Math.min(anchor.right-box.width,innerWidth-box.width-inset));
 const above=anchor.top-gap-box.height,below=anchor.bottom+gap;
 const y=below+box.height<=innerHeight-inset||above<inset?below:above;
 fileMenu.style.left=x+'px';
 fileMenu.style.top=Math.max(inset,Math.min(y,innerHeight-box.height-inset))+'px';
}
fileMore.addEventListener('click',()=>{
 if(fileMenuOpen()){closeFileMenu(true);return;}
 fileMenu.showPopover();placeFileMenu();
 fileMenu.querySelector('button:not(:disabled)')?.focus({preventScroll:true});
});
fileMenu.addEventListener('toggle',()=>{
 const open=fileMenuOpen();fileMore.setAttribute('aria-expanded',String(open));
 if(!open&&(document.activeElement===document.body||fileMenu.contains(document.activeElement))&&fileMore.getClientRects().length)
  fileMore.focus({preventScroll:true});
});
fileMenu.addEventListener('keydown',event=>{
 if(event.key!=='Escape')return;
 event.preventDefault();event.stopPropagation();closeFileMenu(true);
});
window.addEventListener('resize',placeFileMenu);
document.addEventListener('scroll',placeFileMenu,true);
$('copy-file-path').addEventListener('click',async()=>{
 const pkg=currentDraft()?.package;
 if(!pkg)return;
 try{await navigator.clipboard.writeText(fileOf(pkg).path);notice('Path copied');}
 catch{notice('Could not copy the file path.',true);}
 closeFileMenu(true);
});
window.addEventListener('beforeunload',event=>{if(drafts.size||siteEdits.size){event.preventDefault();event.returnValue='';}});
let listRevision=0;
function refresh(){
 if(!ready)return;
 if(busy){reloadAfterAction=true;return;}
 const revision=++listRevision;
 void request('list').then(result=>{if(!busy&&revision===listRevision)setState(result);},error=>notice(error.message,true));
}
window.addEventListener('focus',refresh);
document.addEventListener('bridge-platform-restored',refresh);
document.addEventListener('bridge-platform-editor-route',()=>{
 const params=new URLSearchParams(location.search);
 const id=followFileLink(state,params);
 if(id)scriptSidebar(false);
 render(id,{focusStorage:params.get('view')==='storage'});
});
chrome.storage.onChanged.addListener((changes,where)=>{if(where==='local'&&Object.keys(changes).some(key=>/script/i.test(key)))refresh();});
const managerChannel=new BroadcastChannel('bridge-manager');
let managerTabId=null;
void chrome.tabs.getCurrent().then(tab=>{managerTabId=tab?.id??null;}).catch(()=>{});
managerChannel.addEventListener('message',event=>{
 const message=event.data;
 if(message?.type!=='open-storage'||managerTabId===null||message.tabId!==managerTabId||typeof message.scriptId!=='string')return;
 if(document.querySelector('[data-workspace-view="scripts"]').hidden)
  document.querySelector('a[data-view="scripts"]')?.click();
 openScriptSettings(message.scriptId,{focusStorage:true,site:message.origin});
});
void request('list').then(result=>{ready=true;const params=new URLSearchParams(location.search),pinned=followFileLink(result,params);
 const storage=params.get('view')==='storage';
 setState(result,pinned);
 if(pinned){
  if(storage)form({focusStorage:true});
  else if(settingsSelection.has(pinned)){$('script-execution-heading').focus({preventScroll:true});void statusLive();}
  else codeEditor.focus();
 }
},error=>{controls();notice(error.message,true);});
controls();

var versionTicket=0;
async function refreshVersions(){
 const item=row(),ticket=++versionTicket,list=$('version-list'),keep=$('version-retain');
 keep.disabled=item?.kind!=='package';list.replaceChildren();
 if(item?.kind!=='package')return;
 try{
  const versions=await request('versions',{id:item.id,sha256:item.sha256});
  if(ticket!==versionTicket||selected!==item.id)return;
  if(!versions.length){const li=document.createElement('li');li.textContent='No retained versions.';list.append(li);}
  for(const version of versions){
   const li=document.createElement('li'),label=document.createElement('span'),restore=document.createElement('button'),remove=document.createElement('button');
   li.className='version-row';
   label.textContent=(version.label||'Checkpoint')+' · '+version.sha256.slice(0,8)+' · '+new Date(version.createdAt).toLocaleString();
   restore.type=remove.type='button';restore.textContent=version.sha256===item.sha256?'Current':'Restore';remove.textContent='Delete';
   restore.disabled=remove.disabled=version.sha256===item.sha256;
   restore.onclick=()=>void act(async()=>{
    if(isEdited(item.id))throw Error('Save or discard your edits first.');
    const result=await request('restore_version',{id:item.id,sha256:item.sha256,version_sha256:version.sha256});
    drafts.delete(item.id);siteEdits.delete(item.id);setState(await request('list'),item.id);if(result.reloadRequired)notice('Reload affected pages to apply this version.');
   });
   remove.onclick=()=>{if(confirm('Delete this retained version?'))void act(async()=>{
    await request('delete_version',{id:item.id,sha256:item.sha256,version_sha256:version.sha256});await refreshVersions();
   });};
   li.append(label,restore,remove);list.append(li);
  }
 }catch(error){if(ticket===versionTicket)list.textContent=error.message;}
}
$('version-retain').addEventListener('click',()=>void act(async()=>{
 const item=row();if(!item)return;
 await request('retain_version',{id:item.id,sha256:item.sha256,label:$('version-label').value});
 $('version-label').value='';await refreshVersions();
}));
