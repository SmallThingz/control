// Pinned Kokoro.js 1.2.1, Transformers.js 3.5.1 and ONNX model revision.
// Public model weights, voices and WASM are the only network resources.
function createBrowserKokoro(signal){
 const MODEL='onnx-community/Kokoro-82M-v1.0-ONNX';
 const WASM=new URL('../vendor/kokoro/ort-wasm-simd-threaded.jsep.wasm.gz',self.location.href).href;
 const voices=TTS_VOICES.filter(v=>v[0]==='kokoro').map(v=>v[1]);
 const listeners=new Set();
 const IDLE_MS=25000;
 let lib,model,device,wasmBytes,backend=null,tail=Promise.resolve(),closed=false,generated=0,epoch=0,idleTimer,queued=0,gpuFault=null,gpuDisabled=false,fallbackReason='',released=0;
 let state={phase:'idle',backend:null,message:'Kokoro runs inside this browser',generated:0};
 function publish(phase,message){
  state={phase,backend,message,generated,fallbackReason,released};
  for(const fn of listeners)try{fn({...state})}catch{}
 }
 function check(ticket){if(closed||signal?.aborted||ticket!==epoch)throw new DOMException('Reader closed or request cancelled','AbortError')}
 function errorText(e){
  if(typeof e==='number'||typeof e==='bigint'||/^\d+$/.test(String(e?.message||e))){
   const diagnostic=lib?.nativeError?.()||'';
   const match=diagnostic.match(/ERROR_MESSAGE:\s*(.+)/s);
   return 'ONNX native exception ('+String(e?.message||e)+')'+(match?.[1]?.trim()?': '+match[1].trim():'; native runtime did not provide an error message');
  }
  return String(e?.message||e||'Unknown runtime error');
 }
 function describe(e){
  const raw=errorText(e),gpu=gpuFault;
  if(raw.startsWith('Kokoro out of memory:'))return raw;
  if(gpu?.name==='GPUOutOfMemoryError'||/out of memory|\boom\b|failed to allocate|allocation failed|bad_alloc/i.test(raw+' '+(gpu?.message||'')))return 'Kokoro out of memory: '+(gpu?.message||raw);
  if(gpu)return 'WebGPU '+gpu.name+': '+gpu.message+(raw?' ('+raw+')':'');
  return raw;
 }
 function capture(d){
  device=d;
  d.addEventListener?.('uncapturederror',event=>{if(device===d){gpuFault={name:event.error?.constructor?.name||event.error?.name||'GPUError',message:event.error?.message||'Unknown GPU error'};event.preventDefault?.()}});
  d.lost?.then(info=>{if(device===d&&info.reason!=='destroyed')gpuFault={name:'DeviceLost',message:info.message||'GPU device lost'}});
 }
 function pushScopes(d){if(!d?.pushErrorScope)return false;d.pushErrorScope('validation');d.pushErrorScope('internal');d.pushErrorScope('out-of-memory');return true}
 async function popScopes(d){
  for(let i=0;i<3;i++){try{const e=await d.popErrorScope();if(e&&(!gpuFault||i===0))gpuFault={name:i===0?'GPUOutOfMemoryError':i===1?'GPUInternalError':'GPUValidationError',message:e.message||'GPU operation failed'}}catch(e){gpuFault??=e}}
 }
 async function guarded(fn,loading=false){
  let scoped=device,hasScope=pushScopes(scoped),result,failure;
  // The initial WebGPU device is created inside ONNX. Open scopes immediately.
  if(loading)onNewDevice=d=>{scoped=d;hasScope=pushScopes(d)};
  try{result=await fn()}catch(e){failure=e}
  finally{onNewDevice=null;if(hasScope)await popScopes(scoped)}
  if(failure!==undefined||gpuFault){const message=describe(failure||gpuFault);gpuFault=null;throw Error(message,{cause:failure})}
  return result;
 }
 let onNewDevice=null;
 function createLibrary(){return loadBrowserKokoroLibrary(d=>{capture(d);onNewDevice?.(d)})}
 async function publicWasm(){
  const integrity="sha256-xGZV6KlK/EUzjUyyuEBHX4jlAS1SRQmRblBQecAL+jk=";
  async function verify(bytes){
   if(bytes.length!==21596019||bytes[0]!==0||bytes[1]!==97||bytes[2]!==115||bytes[3]!==109)return false;
   if(!crypto.subtle)return false;
   return 'sha256-'+btoa(String.fromCharCode(...new Uint8Array(await crypto.subtle.digest('SHA-256',bytes))))===integrity;
  }
  const response=await fetch(WASM,{credentials:'omit',signal});
  if(!response.ok)throw Error('Packaged Kokoro runtime unavailable: HTTP '+response.status);
  // Verify the original binary, not its compressed transport representation.
  const reader=response.body.pipeThrough(new DecompressionStream('gzip')).getReader();
  const bytes=new Uint8Array(21596019);
  let offset=0;
  try{
   for(;;){const {done,value}=await reader.read();if(done)break;
    if(value.length>bytes.length-offset)throw Error('Invalid packaged Kokoro WebAssembly runtime');
    bytes.set(value,offset);offset+=value.length;
   }
  }finally{await reader.cancel().catch(()=>{});reader.releaseLock()}
  if(offset!==bytes.length||!await verify(bytes))throw Error('Invalid packaged Kokoro WebAssembly runtime');
  return bytes;
 }
 async function disposeRuntime(){
  const old=model,d=device||lib?.env?.backends?.onnx?.webgpu?.device;
  model=null;device=null;lib=null;backend=null;gpuFault=null;
  try{await old?.model?.dispose()}catch(e){console.warn('Kokoro session disposal:',e?.message||e)}
  finally{try{d?.destroy()}catch{}if(old||d)released++}
 }
 function enqueue(fn){const next=tail.then(fn);tail=next.catch(()=>{});return next}
 function release(){
  clearTimeout(idleTimer);epoch++;
  return enqueue(async()=>{await disposeRuntime();if(closed)wasmBytes=null;else publish('idle','Kokoro released its model and GPU memory')});
 }
 function scheduleIdle(){
  clearTimeout(idleTimer);
  if(!closed&&!queued)idleTimer=setTimeout(()=>{if(!queued&&!closed)void release()},IDLE_MS);
 }
 async function open(deviceName,ticket){
  check(ticket);backend=deviceName;
  publish('loading','Kokoro: loading '+(deviceName==='webgpu'?'WebGPU':'CPU')+' model…'+(fallbackReason?' ('+fallbackReason+')':''));
  lib??=createLibrary();
  lib.env.backends.onnx.wasm.wasmBinary??=wasmBytes??=await publicWasm();
  check(ticket);
  // Assign before inspecting GPU error scopes so a session returned alongside an
  // asynchronous validation/allocation error can still be disposed.
  await guarded(async()=>{model=await lib.KokoroTTS.from_pretrained(MODEL,{device:deviceName,dtype:deviceName==='webgpu'?'fp32':'q8',progress_callback:event=>{
   if(closed||ticket!==epoch)return;
   if(event.status==='progress'&&Number.isFinite(event.progress))publish('loading','Kokoro: downloading '+(deviceName==='webgpu'?'GPU':'CPU')+' model '+Math.min(100,Math.floor(event.progress))+'%');
   else if(event.status==='done')publish('loading','Kokoro: preparing browser model…');
  }})},deviceName==='webgpu');
  check(ticket);ready();return model;
 }
 function ready(){publish('ready','Kokoro running locally on '+(backend==='webgpu'?'WebGPU':'CPU / WebAssembly')+(fallbackReason?' (GPU fallback: '+fallbackReason+')':''))}
 async function fallback(e,ticket){
  fallbackReason=describe(e);gpuDisabled=true;
  console.warn('Kokoro GPU failed; releasing device before CPU fallback:',fallbackReason);
  await disposeRuntime();check(ticket);return open('wasm',ticket);
 }
 async function ensure(ticket){
  check(ticket);if(model)return model;
  let adapter=null;
  if(!gpuDisabled&&navigator.gpu)try{adapter=await navigator.gpu.requestAdapter({powerPreference:'high-performance'})}catch{}
  if(adapter){try{return await open('webgpu',ticket)}catch(e){if(ticket!==epoch||closed){await disposeRuntime();throw e}return fallback(e,ticket)}}
  return open('wasm',ticket);
 }
 async function synthesize(input,ticket){
  check(ticket);
  if(input?.model!=='kokoro'||typeof input.input!=='string'||!input.input.trim()||input.input.length>1000||!voices.includes(input.voice||'af_heart'))throw Error('Invalid Kokoro speech input');
  try{
   await ensure(ticket);check(ticket);
   let audio;
   const generate=()=>guarded(()=>model.generate(input.input,{voice:input.voice||'af_heart',speed:1}));
   try{audio=await generate()}
   catch(e){check(ticket);if(backend!=='webgpu')throw e;await fallback(e,ticket);check(ticket);audio=await generate()}
   check(ticket);
   const wav=audio.toWav();
   if(!(wav instanceof ArrayBuffer)||wav.byteLength<=44)throw Error('Invalid Kokoro audio');
   generated++;ready();return wav;
  }catch(e){
   if(ticket!==epoch||closed)throw new DOMException('Reader closed or request cancelled','AbortError');
   const message=describe(e)+(fallbackReason?' (GPU fallback: '+fallbackReason+')':'');
   await disposeRuntime();publish('error',message);throw Error(message,{cause:e});
  }
 }
 const close=()=>{closed=true;listeners.clear();void release()};
 signal?.addEventListener('abort',close,{once:true});
 return {models:()=>({data:[{id:'kokoro',name:'Kokoro 82M',voices:[...voices],default:'af_heart'}]}),
  speech(input){clearTimeout(idleTimer);const ticket=epoch;queued++;return enqueue(()=>synthesize(input,ticket)).finally(()=>{queued--;scheduleIdle()})},
  release,
  status:()=>({...state}),
  subscribe(fn){listeners.add(fn);fn({...state});return ()=>listeners.delete(fn)}
 };
}
