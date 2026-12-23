'use strict';
// Fixed browser APIs only. All calls retain the normal document and lifetime guards.
const PDF_CHUNK_BYTES=65536;
const pdfSinks=new Map();
function controlInteger(value,min,max){return Number.isInteger(value)&&value>=min&&value<=max;}
async function browserControl(name,t,args,run){
 const check=()=>{checkScreenshot(run);activity.check();};
 const step=async operation=>{check();await guard(args.target_token,run);check();const value=await operation();check();await guard(args.target_token,run);check();return value;};
 if(name==='debugger_status')return {tab_id:t.tabId,attached_by_bridge:attached.has(t.tabId),focus_emulated:focusEmulated.has(t.tabId),cleanup_pending:quarantinedTabs.has(t.tabId)};
 if(name==='window_bounds'){
  if(!['read','resize'].includes(args.action))throw Error('Window action must be read or resize');
  const tab=await step(()=>chrome.tabs.get(t.tabId)),windowId=tab.windowId;
  if(!Number.isInteger(windowId))throw Error('Target window unavailable');
  if(args.action==='resize'){
   if(!controlInteger(args.width,320,7680)||!controlInteger(args.height,240,4320))throw Error('Window dimensions out of range');
   await step(async()=>{const current=await chrome.tabs.get(t.tabId);check();if(current.windowId!==windowId)throw Error('Target moved to another window');return chrome.windows.update(windowId,{state:'normal',width:args.width,height:args.height});});
  }else if(args.width!==undefined||args.height!==undefined)throw Error('Read does not accept dimensions');
  const bounds=await step(()=>chrome.windows.get(windowId));
  const current=await step(()=>chrome.tabs.get(t.tabId));if(current.windowId!==windowId)throw Error('Target moved to another window');
  return {window_id:windowId,width:bounds.width,height:bounds.height,left:bounds.left,top:bounds.top,state:bounds.state,focused:bounds.focused};
 }
 if(name==='viewport'){
  if(!['set','reset'].includes(args.action))throw Error('Viewport action must be set or reset');
  if(args.action==='set'&&(!controlInteger(args.width,240,3840)||!controlInteger(args.height,240,3840)||!Number.isFinite(args.device_scale_factor)||args.device_scale_factor<0.5||args.device_scale_factor>3||typeof args.mobile!=='boolean'))throw Error('Bounded viewport dimensions, scale and mobile flag required');
  if(args.action==='reset'&&['width','height','device_scale_factor','mobile'].some(k=>args[k]!==undefined))throw Error('Reset does not accept emulation options');
  await step(()=>attach(t,run));
  await step(async()=>{
   if(args.action==='reset')await chrome.debugger.sendCommand({tabId:t.tabId},'Emulation.clearDeviceMetricsOverride');
   else await chrome.debugger.sendCommand({tabId:t.tabId},'Emulation.setDeviceMetricsOverride',{width:args.width,height:args.height,deviceScaleFactor:args.device_scale_factor,mobile:args.mobile});
   // Metrics already changed even if the following pause/document check rejects.
   pointerPositions.delete(t.tabId);
  });
  return {applied:true,action:args.action,...(args.action==='set'?{width:args.width,height:args.height,device_scale_factor:args.device_scale_factor,mobile:args.mobile}:{})};
 }
 if(name==='print_pdf'){
  const sink=pdfSinks.get(run?.requestId);if(!sink)throw Error('PDF requires the updated native streaming protocol');
  await step(()=>attach(t,run));
  let stream,total=0,sequence=0;
  try{
   await step(()=>activity.hidden(t,true,run));
   // Retain a late handle so finally can close it after a deadline/navigation failure.
   check();await guard(args.target_token,run);check();
   const result=await chrome.debugger.sendCommand({tabId:t.tabId},'Page.printToPDF',{transferMode:'ReturnAsStream',printBackground:args.print_background!==false,landscape:args.landscape===true,preferCSSPageSize:true});
   stream=result?.stream;check();await guard(args.target_token,run);check();
   if(typeof stream!=='string'||!stream)throw Error('Browser did not return a PDF stream');
   for(;;){
    const chunk=await step(()=>chrome.debugger.sendCommand({tabId:t.tabId},'IO.read',{handle:stream,size:PDF_CHUNK_BYTES}));
    if(typeof chunk.data!=='string'||chunk.data.length>90000||chunk.base64Encoded!==true)throw Error('Invalid PDF stream encoding');
    const length=atob(chunk.data).length;if(length>PDF_CHUNK_BYTES)throw Error('Invalid PDF chunk size');
    if(!length&&chunk.eof!==true)throw Error('PDF stream made no progress');
    total+=length;check();sink({sequence:sequence++,data:chunk.data});
    if(chunk.eof===true)return {pdf_stream_complete:true,bytes:total,chunks:sequence};
   }

  }finally{
   if(stream)try{await chrome.debugger.sendCommand({tabId:t.tabId},'IO.close',{handle:stream});}catch{}
   if(!run?.cancelled)await activity.hidden(t,false,run);
  }
 }
 throw Error('Unknown browser control');
}
