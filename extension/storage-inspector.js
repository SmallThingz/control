'use strict';

(() => {
 const $=id=>document.getElementById(id),panel=$('owner-storage'),list=$('storage-items'),detail=$('storage-detail');
 const heading=$('owner-storage-title'),more=$('storage-more'),filter=$('storage-collection');
 const metadata=$('storage-metadata'),value=$('storage-value');
 const switchers=[...panel.querySelectorAll('[data-storage-area]')];
 const timestamp=new Intl.DateTimeFormat(undefined,{dateStyle:'medium',timeStyle:'short'});
 let current;

 const bytes=n=>!Number.isFinite(n)?'—':n<1024?n+' B':n<1024*1024?(n/1024).toFixed(1)+' KiB':(n/(1024*1024)).toFixed(1)+' MiB';
 const keyFor=item=>JSON.stringify([item.collection??'',item.key]);
 const message=error=>String(error?.message||'Storage is not available.').slice(0,240);
 const code=(kind,id)=>typeof id==='string'&&(kind==='userscript'&&id.length===46&&/^codex-[0-9a-f]{40}$/.test(id)||
  kind==='automation'&&id.length===41&&/^auto-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(id));
 const create=(tag,text,className)=>{
  const node=document.createElement(tag);
  if(text!=null)node.textContent=text;
  if(className)node.className=className;
  return node;
 };
 async function rpc(session,op,args={}){
  const {kind,id}=session;
  const reply=await chrome.runtime.sendMessage({type:'platform-storage',kind,id,op,...args});
  if(!reply||reply.error)throw Error(typeof reply?.error==='string'?reply.error:reply?.error?.message||'Storage is not available.');
  return reply.value;
 }
 function status(text=''){$('storage-status').textContent=text;$('storage-status').hidden=!text;}
 function clearDetail(session){
  session.selected=null;session.detailVersion++;
  detail.hidden=true;detail.remove();
  metadata.textContent='';value.textContent='';
 }
 function areaControls(session){
  for(const control of switchers)control.setAttribute('aria-pressed',String(control.dataset.storageArea===session.area));
  $('storage-filter').hidden=session.area!=='indexedDB';filter.value=session.collection;
 }
 function focusEntry(key){
  const button=[...list.querySelectorAll('button')].find(row=>row.dataset.storageEntry===key);
  button?.focus({preventScroll:true});
 }
 function rows(session){
  const focused=document.activeElement?.dataset.storageEntry;
  list.replaceChildren(...[...session.items].map(([key,item])=>{
   const li=create('li'),button=create('button',null,'storage-entry');button.type='button';
   button.dataset.storageEntry=key;button.setAttribute('aria-expanded',String(session.selected===key));
   const label=[item.collection,item.key].filter(Boolean).join(' / ');
   button.setAttribute('aria-label','Inspect '+label);
   button.append(create('span',label,'storage-entry-key'),create('span',bytes(item.bytes),'storage-entry-size'));
   button.addEventListener('click',()=>void showEntry(session,item));li.append(button);
   if(session.selected===key){button.setAttribute('aria-controls',detail.id);li.append(detail);}
   return li;
  }));
  if(focused)focusEntry(focused);
 }
 async function load(session,{append=false,usage=false}={}){
  if(current!==session||append&&(!session.cursor||session.loading))return;
  const previousSize=session.items.size,fromMore=document.activeElement===more;
  const cursor=append?session.cursor:null,version=++session.listVersion;
  session.loading=true;more.setAttribute('aria-disabled','true');list.setAttribute('aria-busy','true');
  if(!append){clearDetail(session);session.items.clear();session.cursor=null;more.hidden=true;rows(session);}
  status(append?'Loading more entries…':'Loading entries…');
  if(usage){
   const revision=++session.usageVersion;
   void rpc(session,'usage').then(info=>{
    if(session===current&&revision===session.usageVersion&&info)
     $('storage-usage').textContent=info.entries>0
      ?`Total ${bytes(info.bytes)} · ${info.entries} ${info.entries===1?'entry':'entries'} · No Bridge quota`:'';
   }).catch(()=>{if(session===current&&revision===session.usageVersion)$('storage-usage').textContent='';});
  }
  try{
   const {area,collection}=session;
   const result=await rpc(session,'list',{area,limit:25,...(cursor?{cursor}:{}),...(collection?{collection}:{})});
   if(current!==session||version!==session.listVersion)return;
   if(!Array.isArray(result?.items))throw Error('The stored entries could not be read.');
   for(const item of result.items)session.items.set(keyFor(item),item);
   session.cursor=result.nextCursor||null;rows(session);
   status(session.items.size?'':'No entries.');
   if(fromMore&&document.activeElement===more&&!session.cursor)focusEntry([...session.items.keys()][previousSize]);
  }catch(error){if(current===session&&version===session.listVersion)status(message(error));}
  finally{
   if(current===session&&version===session.listVersion){
    session.loading=false;more.hidden=!session.cursor;more.removeAttribute('aria-disabled');list.removeAttribute('aria-busy');
   }
  }
 }
 async function showEntry(session,item){
  if(current!==session)return;
  const recordKey=keyFor(item);
  if(session.selected===recordKey){clearDetail(session);rows(session);return;}
  const revision=++session.detailVersion,area=session.area,key=item.key,collection=item.collection;
  session.selected=recordKey;detail.hidden=false;
  metadata.textContent='Reading value…';value.textContent='';
  rows(session);
  try{
   const reply=await rpc(session,'get',{area,key,...(area==='indexedDB'?{collection}:{})});
   if(current!==session||revision!==session.detailVersion)return;
   if(!reply?.found){metadata.textContent='Entry no longer exists.';return;}
   const stored=reply.item,when=Number.isFinite(stored.updatedAt)&&Math.abs(stored.updatedAt)<=8.64e15?timestamp.format(stored.updatedAt):'';
   metadata.textContent=[stored.encoding==='base64'?'Base64':stored.encoding==='utf8'?'Text':'JSON',when].filter(Boolean).join(' · ');
   const preview=area==='files'?stored.value:JSON.stringify(stored.value,null,2);
   value.textContent=preview.slice(0,65536);
   if(preview.length>65536)metadata.textContent+=' · Preview: first 65,536 characters; stored value is unchanged';
  }catch(error){if(current===session&&revision===session.detailVersion)metadata.textContent=message(error);}
 }

 function show({kind,id,mount,focus=false}={}){
  if(!code(kind,id)||!(mount instanceof HTMLElement)||!mount.isConnected||
     mount.closest('[hidden],[inert]')||panel.contains(mount))return;
  if(current?.id!==id||current.kind!==kind||current.mount!==mount){
   // One inspector moves between Settings panes. Stale responses cannot
   // paint into the current owner's session.
   current={kind,id,mount,area:'kv',collection:'',items:new Map(),cursor:null,selected:null,
    listVersion:0,detailVersion:0,usageVersion:0,loading:false};
   if(panel.parentElement!==mount)mount.append(panel);
   panel.hidden=false;$('storage-usage').textContent='';areaControls(current);void load(current,{usage:true});
  }
  if(focus){heading.focus({preventScroll:true});heading.scrollIntoView({block:'nearest'});}
 }
 function hide(mount){
  if(!current||current.mount!==mount)return;
  clearDetail(current);current=null;panel.hidden=true;list.replaceChildren();list.removeAttribute('aria-busy');
  $('storage-usage').textContent='';filter.value='';more.hidden=true;status();
 }
 globalThis.bridgeStorageInspector=Object.freeze({show,hide});
 for(const switcher of switchers)switcher.addEventListener('click',()=>{
  if(!current||current.area===switcher.dataset.storageArea)return;
  current.area=switcher.dataset.storageArea;current.collection='';areaControls(current);void load(current);
 });
 function applyFilter(){
  if(!current||current.area!=='indexedDB')return;
  current.collection=filter.value.trim();void load(current);
 }
 $('storage-apply-filter').addEventListener('click',applyFilter);
 filter.addEventListener('keydown',event=>{if(event.key==='Enter'){event.preventDefault();applyFilter();}});
 chrome.runtime.onMessage.addListener((msg,sender)=>{
  if(sender?.id!==chrome.runtime.id||msg?.type!=='platform-storage-changed'||
     !current||msg.kind!==current.kind||msg.id!==current.id)return;
  const session=current,selected=session.selected;
  void load(session,{usage:true}).then(()=>{
   if(current===session&&selected&&session.items.has(selected))return showEntry(session,session.items.get(selected));
  });
 });
 $('storage-refresh').addEventListener('click',()=>{if(current)void load(current,{usage:true});});
 more.addEventListener('click',()=>{if(current)void load(current,{append:true});});
})();
