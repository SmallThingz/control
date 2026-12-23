# Generate a pinned browser/worker bundle, with no runtime code downloads.
import json,re,sys
from pathlib import Path
revision='1939ad2a8e416c0acfeecc08a694d14ef25f2231'
vendor=(Path(sys.argv[1])).read_text()
def replace_once(s,a,b):
 assert s.count(a)==1,(a[:70],s.count(a))
 return s.replace(a,b,1)
# Use the already embedded, version-matched ONNX runtime factory. No
# dynamically imported code, remote executable modules or worker scripts.
vendor=replace_once(vendor,'Ke=async(e,A,t)=>{if(!e&&!A&&Ue&&Ne&&Le(Ne))return[void 0,Ue];{let r="ort-wasm-simd-threaded.jsep.mjs",n=e??Ye(r,A),a=t&&n&&!Le(n,A),s=a?await Re(n):n??He(r,A);return[a?s:void 0,await je(s)]}}','Ke=async()=>[void 0,Ue]')
vendor=replace_once(vendor,'je=async e=>(await import(e)).default','je=async()=>{throw Error("External modules are disabled")}')
vendor=vendor.replace('import.meta.url',json.dumps('https://cdn.jsdelivr.net/npm/@huggingface/transformers@3.5.1/dist/transformers.web.js')).replace('Object(import.meta).url','null').replace('import.meta.dirname','""')
assert not re.search(r'\bimport\s*\(',vendor)
vendor=replace_once(vendor,'/resolve/main/voices/','/resolve/'+revision+'/voices/')
vendor=replace_once(vendor,'progress_callback:r,dtype:A,device:t}),a=Hg.from_pretrained(e,{progress_callback:r})','progress_callback:r,dtype:A,device:t,revision:'+json.dumps(revision)+'}),a=Hg.from_pretrained(e,{progress_callback:r,revision:'+json.dumps(revision)+'})')
vendor=replace_once(vendor,'export{Ef as KokoroTTS,kf as TextSplitterStream,Mf as env};','Wg.allowLocalModels=false;Wg.backends.onnx.wasm.numThreads=1;Wg.backends.onnx.wasm.proxy=false;return {KokoroTTS:Ef,env:Wg};')
# The complete library is lazy: site startup only declares this function.
vendor='function loadBrowserKokoroLibrary(){\nconst fetch=(url,init)=>globalThis.fetch(url,{...init,credentials:"omit",referrerPolicy:"no-referrer"});\n'+vendor+'\n}\n'
s=vendor
def rep(a,b):
 global s
 assert s.count(a)==1,(a[:70],s.count(a))
 s=s.replace(a,b,1)
rep('function loadBrowserKokoroLibrary(){','function loadBrowserKokoroLibrary(onDevice){')
rep('this.device=await A.requestDevice(r),this.adapterInfo=', 'this.device=await A.requestDevice(r),onDevice?.(this.device),this.adapterInfo=')
# Release native tensor wrappers after copying the output; don't hold GPU-owned tensors.
rep('a={input_ids:e,style:new Vg("float32",n,[1,256]),speed:new Vg("float32",[t],[1])},{waveform:s}=await this.model(a);return new Rg(s.data,24e3)', 'a={input_ids:e,style:new Vg("float32",n,[1,256]),speed:new Vg("float32",[t],[1])};let s;try{s=await this.model(a);return new Rg(new Float32Array(s.waveform.data),24e3)}finally{for(const e of [...Object.values(a),...Object.values(s??{})])try{e?.dispose?.()}catch{}}')
# Tokenizer failure must not orphan a successfully initialized model. Load tokenizer first.
rep('const n=jg.from_pretrained(e,{progress_callback:r,dtype:A,device:t,revision:"1939ad2a8e416c0acfeecc08a694d14ef25f2231"}),a=Hg.from_pretrained(e,{progress_callback:r,revision:"1939ad2a8e416c0acfeecc08a694d14ef25f2231"}),s=await Promise.all([n,a]);return new Ef(...s)', 'const a=await Hg.from_pretrained(e,{progress_callback:r,revision:"1939ad2a8e416c0acfeecc08a694d14ef25f2231"}),n=await jg.from_pretrained(e,{progress_callback:r,dtype:A,device:t,revision:"1939ad2a8e416c0acfeecc08a694d14ef25f2231"});return new Ef(n,a)')
# Expose the native runtime diagnostic only through its documented error API; no pointer dereference.
rep('return {KokoroTTS:Ef,env:Wg};','return {KokoroTTS:Ef,env:Wg,nativeError:()=>{try{aA("ONNX native diagnostic")}catch(e){return e?.message||""}}};')

Path(sys.argv[2]).write_text(s)
