'use strict';
window.addEventListener('message',event=>{
 if(event.source!==parent||event.data?.type!=='userscript-ui-init'||event.ports.length!==1)return;
 const {html,css,js,settings,site,surface,writable}=event.data,port=event.ports[0];
 const pending=new Map();let serial=0;
 port.onmessage=({data})=>{
  const task=pending.get(data.id);if(!task)return;pending.delete(data.id);
  data.error?task.reject(Error(data.error)):task.resolve(data.value);
 };
 const root=document.querySelector('#content');
 root.addEventListener('input',event=>{
  if(event.target?.closest('form'))port.postMessage({type:'draft',value:true});
 });
 root.addEventListener('change',event=>{
  if(event.target?.closest('form'))port.postMessage({type:'draft',value:true});
 });
 const style=document.createElement('style');
 style.textContent=':root{color-scheme:light dark;font:13px system-ui,sans-serif;accent-color:light-dark(#171717,#f4f4f4)}html,body{margin:0;overflow:hidden}#content{display:flow-root}button,input,select{font:inherit}'+css+'\n*,*::before,*::after{box-sizing:border-box}#content{min-width:0;max-width:100%;overflow-wrap:anywhere}input,select,button{max-width:100%}[hidden]{display:none!important}';
 document.head.append(style);root.innerHTML=html;
 const rpc=(type,args)=>new Promise((resolve,reject)=>{
  const id=++serial;pending.set(id,{resolve,reject});port.postMessage({type,id,...args});
 });
 const ui=Object.freeze({site,surface,writable,settings:structuredClone(settings),
  // Navigation requests have fixed semantics in the host. They cannot
  // select arbitrary URLs, scripts, or browser tabs.
  back:()=>rpc('navigate',{action:'back'}),
  refresh:()=>rpc('navigate',{action:'refresh'}),
  fullSettings:()=>rpc('navigate',{action:'fullSettings'}),
  reloadScript(){
   if(surface!=='popup')return Promise.reject(Error('Script reload requires the current-site popup.'));
   return rpc('reload',{});
  },
  send(message,frameId=0,documentId){
   if(surface!=='popup')return Promise.reject(Error('Live controls require the current-site popup.'));
   return rpc('message',{message:JSON.parse(JSON.stringify(message)),frameId,documentId});
  },
  save(value){if(!writable)return Promise.reject(Error('Read-only settings UI.'));
   return rpc('save',{settings:JSON.parse(JSON.stringify(value))});}
 });
 // Code is package-owned, but never receives a Chrome API or another script's settings.
 try{new Function('ui','"use strict";\n'+js)(ui);}catch(error){root.textContent='Settings UI error: '+String(error.message);}
 if(surface==='popup')window.addEventListener('keydown',event=>{
  if(event.key==='Escape'&&!event.defaultPrevented){
   event.preventDefault();void ui.back().catch(()=>{});
  }
 });
 let lastHeight=0;
 const size=()=>{
  const height=Math.ceil(Math.max(root.getBoundingClientRect().height,root.scrollHeight));
  if(height===lastHeight)return;
  lastHeight=height;port.postMessage({type:'resize',height});
 };
 new ResizeObserver(size).observe(root);size();port.postMessage({type:'ready'});
},{once:true});
