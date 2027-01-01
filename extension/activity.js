'use strict';

function sameBridgeDocument(a,b) {
  return !!a&&!!b&&a.kind===b.kind&&a.documentId===b.documentId&&a.frameId===b.frameId&&a.loaderId===b.loaderId;
}

// Runs only in a debugger-created isolated world. No page-to-extension messages.
function renderBridgeActivity(data) {
  const key='__codexBridgeActivityV1';
  const orderKey='__codexBridgeActivityOrderV1';
  if(Number.isSafeInteger(data.paintEpoch)&&Number.isSafeInteger(data.paintSerial)){
    const prior=globalThis[orderKey];
    if(prior&&(data.paintEpoch<prior.epoch||(data.paintEpoch===prior.epoch&&data.paintSerial<=prior.serial)))return false;
    globalThis[orderKey]={epoch:data.paintEpoch,serial:data.paintSerial};
  }
  let ui=globalThis[key];
  if(data.remove){if(ui){clearTimeout(ui.timer);ui.host.remove();delete globalThis[key];}return;}
  if(!ui||!ui.host.isConnected){
    if(ui)clearTimeout(ui.timer);
    const host=document.createElement('div');
    host.setAttribute('data-codex-bridge-ui','');
    host.setAttribute('role','region');host.setAttribute('aria-label','Codex browser control');
    host.style.cssText='all:initial!important;position:fixed!important;inset:0!important;width:100vw!important;height:100vh!important;z-index:2147483647!important;pointer-events:none!important;contain:strict!important;';
    const root=host.attachShadow({mode:'closed'});
    root.innerHTML='<style>@media print{.edge,.pill,.cursor{display:none!important}}:host{pointer-events:none}*{box-sizing:border-box;pointer-events:none!important}.edge{position:absolute;inset:0;border:2px solid #9b8aff80;border-radius:4px}.pill{position:absolute;right:16px;bottom:16px;max-width:calc(100vw - 32px);display:flex;gap:10px;align-items:center;padding:11px 15px;border:1px solid #b7aaff55;border-radius:12px;background:#201d2bf5;color:#f9f7ff;box-shadow:0 4px 20px #0004;font:500 13px/1.4 system-ui,sans-serif;overflow:hidden}.dot{flex:none;width:8px;height:8px;border-radius:50%;background:#b5a4ff}.copy{min-width:0}.label{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.hint{font-size:11px;color:#c8c3d5;margin-top:2px}.pause{pointer-events:auto!important;flex:none;font:600 12px system-ui;background:#f5f0ff;color:#30224d;border:0;border-radius:6px;padding:7px 10px;cursor:pointer}.pause:focus-visible{outline:3px solid #c9b9ff;outline-offset:3px}.pause:disabled{opacity:.7;cursor:default}.cursor{position:absolute;left:0;top:0;display:none;filter:drop-shadow(0 2px 3px #0007);will-change:transform}.cursor svg{display:block;width:24px;height:30px}.tag{position:absolute;left:20px;top:22px;padding:3px 7px;border-radius:5px;background:#6d50d8;color:white;font:600 10px/1.3 system-ui}.ring{position:absolute;left:-18px;top:-18px;width:36px;height:36px;border:2px solid #a78bfa;border-radius:50%;opacity:0}.pressed .ring{opacity:1;background:#a78bfa33}.click .ring{animation:tap .4s ease-out}@keyframes tap{0%{opacity:1;transform:scale(.45)}100%{opacity:0;transform:scale(1.6)}}@media(prefers-reduced-motion:reduce){.click .ring{animation:none;opacity:1}}@media(max-width:340px){.hint{display:none}.pill{right:8px;bottom:8px;max-width:calc(100vw - 16px)}}</style><div class="edge"></div><div class="pill"><span class="dot"></span><div class="copy"><div class="label"></div><div class="hint"></div></div><button class="pause" type="button">Pause</button></div><div class="cursor" aria-hidden="true"><span class="ring"></span><svg viewBox="0 0 24 30"><path d="M2 2L21 17L12 18L8 27Z" fill="#9f87ff" stroke="white" stroke-width="2" stroke-linejoin="round"/></svg><span class="tag">Codex</span></div>';
    document.documentElement.append(host);
    const pause=root.querySelector('.pause');
    pause.addEventListener('click',event=>{if(event.isTrusted&&typeof globalThis.__codexBridgePause==='function')globalThis.__codexBridgePause('pause');});
    ui=globalThis[key]={host,root,pause,label:root.querySelector('.label'),hint:root.querySelector('.hint'),cursor:root.querySelector('.cursor')};
  }
  if(data.paused!==undefined){ui.pause.disabled=data.paused;ui.pause.textContent=data.paused?'Paused':'Pause';}
  if(data.resetCursor)ui.cursor.style.display='none';
  if(data.hidden!==undefined)ui.host.style.setProperty('visibility',data.hidden?'hidden':'visible','important');
  if(data.label)ui.label.textContent=data.label;
  if(data.hint!==undefined)ui.hint.textContent=data.hint;
  if(data.point&&Number.isFinite(data.point.x)&&Number.isFinite(data.point.y)){
    const {x,y}=data.point;
    // Show the real input location, never invent a path or move the system cursor.
    ui.cursor.style.display=x>=0&&y>=0&&x<innerWidth&&y<innerHeight?'block':'none';
    ui.cursor.style.transform='translate('+x+'px,'+y+'px)';
    ui.cursor.classList.toggle('pressed',!!data.point.buttons||data.point.type==='mousePressed');
    if(data.point.type==='mousePressed'){
      ui.cursor.classList.remove('click');void ui.cursor.offsetWidth;ui.cursor.classList.add('click');
    }
  }
  clearTimeout(ui.timer);
  ui.timer=setTimeout(()=>{ui.host.remove();if(globalThis[key]===ui)delete globalThis[key];},data.ttl||20000);
  return true;
}

function createBridgeActivity(api) {
  const labels={install_userscript:'Installing approved userscript',manage_userscript:'Managing approved userscript',upload_files:'Attaching files',private_fill:'Filling private field',private_capture:'Saving private field',private_import:'Importing private value',private_export:'Exporting private value',autofill:'Opening saved logins',list_tabs:'Reading tabs',snapshot:'Reading page',evaluate_script:'Running page action',click:'Clicking',click_at:'Clicking',move:'Moving pointer',move_at:'Moving pointer',fill:'Entering text',select_option:'Selecting option',drag:'Dragging',press_key:'Using keyboard',scroll:'Scrolling',screenshot:'Taking screenshot',navigate:'Navigating',reload:'Reloading',open_tab:'Opening tab',close_tab:'Closing tab',focus_tab:'Showing tab',open_script_manager:'Opening script manager',release_tab:'Releasing tab'};
  let paused=false,epoch=0,current=null,connected=false,history=[],storageError=false,paintEpoch=0,paintSerial=0;
  // The worker's existing boot generation owns all popup state. Revision
  // only orders its own real publications; no additional persisted state.
  const worlds=new Map(),viewers=new Map();
  let viewRevision=0,viewInitialized=false;
  const ready=chrome.storage.local.get(['control_paused','activity_epoch']).then(async v=>{
    paused=v.control_paused===true;
    paintEpoch=(Number.isSafeInteger(v.activity_epoch)&&v.activity_epoch>=0?v.activity_epoch:0)+1;
    await chrome.storage.local.set({activity_epoch:paintEpoch});
  }).catch(()=>{paused=true;storageError=true;}).then(async()=>{
    await recovery.ready;
    viewInitialized=true;publish();
  });
  function state(){return {recovery:recovery.state(),paused,connected,current:current?{label:current.label,origin:current.origin,tabId:current.tabId,started:current.started,overlay:current.overlay}:null,history:[...history],storageError};}
  function viewState(){return {...state(),viewOwner:api.owner,viewRevision};}
  function sendViewer(viewer,snapshot){
    if(!viewers.has(viewer)||viewers.get(viewer)===snapshot.viewRevision)return;
    try{viewer.postMessage(snapshot);viewers.set(viewer,snapshot.viewRevision);}catch{viewers.delete(viewer);}
  }
  function publish(){
    // Connecting before persisted pause and recovery finish must not expose
    // a provisional state or rewrite toolbar chrome on popup admission.
    if(!viewInitialized)return;
    viewRevision++;
    const status=paused?'Paused':current?current.label:connected?'Ready':'Disconnected';
    for(const [method,args] of [['setBadgeText',{text:paused?'Ⅱ':current?'RUN':connected?'':'OFF'}],['setBadgeBackgroundColor',{color:paused?'#555555':current?'#292929':'#555555'}],['setTitle',{title:'Control · '+status}]]){
      try{Promise.resolve(chrome.action[method](args)).catch(()=>{});}catch{}
    }
    if(viewers.size){
      const snapshot=viewState();
      for(const viewer of viewers.keys())sendViewer(viewer,snapshot);
    }
  }
  function assertEpoch(expected=epoch){
    if(paused||expected!==epoch)throw Error('Browser control paused or queued work cancelled by user; request fresh work after Resume');
  }
  function check(){assertEpoch(current?.epoch??epoch);}
  async function paint(t,data,run){
    // Fixed snapshots retain badge/popup/history feedback without page-overlay CDP.
    // Run-less pause/disconnect feedback must respect that same current read.
    if(!t||(run?.readOnlySnapshot===true||run?.scriptOnly===true)||(!run&&current?.panelOnly===true&&current.tabId===t.tabId)||!api.isAttached(t.tabId)||run?.cancelled)return false;
    try{
      data={...data,paintEpoch,paintSerial:++paintSerial};
      let world=worlds.get(t.tabId);
      if(!world||!sameBridgeDocument(world.identity,t.identity)){
        const tree=await chrome.debugger.sendCommand({tabId:t.tabId},'Page.getFrameTree');
        if(run?.cancelled)return false;
        const result=await chrome.debugger.sendCommand({tabId:t.tabId},'Page.createIsolatedWorld',{frameId:tree.frameTree.frame.id,worldName:'codex-bridge-activity',grantUniveralAccess:false});
        if(run?.cancelled)return false;
        if(!Number.isInteger(result.executionContextId))return false;
        world={identity:t.identity,contextId:result.executionContextId};
        await chrome.debugger.sendCommand({tabId:t.tabId},'Runtime.addBinding',{name:'__codexBridgePause',executionContextId:world.contextId});
        if(run?.cancelled)return false;
        worlds.set(t.tabId,world);
      }
      if(run?.cancelled)return false;
      const result=await chrome.debugger.sendCommand({tabId:t.tabId},'Runtime.evaluate',{
        contextId:world.contextId,expression:'('+renderBridgeActivity.toString()+')('+JSON.stringify(data)+')',
        returnByValue:true,timeout:1000
      });
      if(run?.cancelled)return false;
      return !result.exceptionDetails&&(data.hidden===true?result.result?.value===true:result.result?.value!==false);
    }catch{if(!run?.cancelled)worlds.delete(t.tabId);return false;}
  }
  async function show(t,point,run){
    if(!current||current.tabId!==t.tabId||(run&&current.runId!==run.id))return;
    const ok=await paint(t,{label:paused?'Codex · Paused':'Codex · '+current.label,hint:paused?'Resume from the extension toolbar':'You can pause at any time',paused,...(point?{point}:{}),ttl:20000},run);
    if(current&&(!run||current.runId===run.id)&&current.overlay!==ok){current.overlay=ok;publish();}
  }
  async function begin(name,t,run){
    await ready;check();
    if(run?.cancelled)return;
    current={label:labels[name]||'Browser action',origin:t?(t.kind==='local-file'?'Local file':new URL(t.url).origin):'',tabId:t?.tabId??null,started:Date.now(),epoch,target:t,overlay:false,runId:run?.id,panelOnly:run?.readOnlySnapshot===true||run?.scriptOnly===true};
    publish();if(t){await paint(t,{resetCursor:true},run);if(!run?.cancelled)await show(t,undefined,run);}
  }
  async function end(failed,run){
    if(run&&current?.runId!==run.id)return;
    const ended=current;if(!ended)return;
    const cancelled=ended.epoch!==epoch||paused;
    if(ended.target&&!run?.cancelled)await paint(ended.target,{label:'Codex · '+(cancelled?'Paused':failed?'Action failed':'Action finished'),hint:cancelled?'Resume from the extension toolbar':'',paused,ttl:1600},run);
    if(run?.cancelled||current!==ended)return;
    history.unshift({label:ended.label,origin:ended.origin,time:Date.now(),outcome:cancelled?'Interrupted':failed?'Failed':'Finished'});
    history.length=Math.min(history.length,20);current=null;publish();
  }
  function cancelRun(run){
    if(current?.runId!==run.id)return;
    history.unshift({label:current.label,origin:current.origin,time:Date.now(),outcome:'Interrupted'});
    history.length=Math.min(history.length,20);current=null;publish();
  }
  let controlQueue=Promise.resolve();
  function setPaused(value){
    const task=async()=>{
      await ready;
      if(value){paused=true;epoch++;publish();if(current?.target)void show(current.target);}
      try{await chrome.storage.local.set({control_paused:value});storageError=false;}
      catch{paused=true;epoch++;storageError=true;publish();throw Error('Could not save pause preference; control remains paused');}
      paused=value;publish();return state();
    };
    const result=controlQueue.then(task,task);controlQueue=result.catch(()=>{});return result;
  }
  function authorized(sender){return sender?.id===chrome.runtime.id&&sender.url===chrome.runtime.getURL('popup.html');}
  chrome.runtime.onMessage.addListener((msg,sender,reply)=>{
    if(!authorized(sender)||!['activity-state','activity-pause','activity-clear','activity-reconnect'].includes(msg?.type))return;
    const handle=async()=>{
      await ready;
      if(msg?.type==='activity-state')return state();
      if(msg?.type==='activity-pause'&&typeof msg.paused==='boolean')return setPaused(msg.paused);
      if(msg?.type==='activity-clear'){history=[];publish();return state();}
      if(msg?.type==='activity-reconnect'){await api.connect();return state();}
      throw Error('Unknown activity control');
    };
    handle().then(()=>reply({value:viewState()}),()=>reply({error:'Could not save or complete control. Check connection and try again.'}));return true;
  });
  chrome.runtime.onConnect.addListener(viewer=>{
    if(viewer.name!=='activity-view'||!authorized(viewer.sender))return;
    viewers.set(viewer,-1);
    viewer.onDisconnect.addListener(()=>viewers.delete(viewer));
    void ready.then(()=>{if(viewers.has(viewer))sendViewer(viewer,viewState());});
  });
  chrome.commands.onCommand.addListener(name=>{if(name==='toggle-control')void ready.then(()=>setPaused(!paused)).catch(()=>{});});
  return {
    event(source,method,p){
      if(method!=='Runtime.bindingCalled'||source.sessionId||p?.name!=='__codexBridgePause'||p.payload!=='pause')return;
      const world=worlds.get(source.tabId);if(!world||world.contextId!==p.executionContextId)return;
      void setPaused(true).catch(()=>{});
    },
    ready,state,check,assertEpoch,get epoch(){return epoch;},begin,end,show,cancelRun,
    async hidden(t,value,run){return await paint(t,{hidden:value},run);},
    async remove(t){await paint(t,{remove:true});worlds.delete(t.tabId);},
    forget(tabId){worlds.delete(tabId);},
    connection(value){connected=value;if(!value){epoch++;if(current?.target)void paint(current.target,{remove:true});}publish();},
    setPaused
  };
}
