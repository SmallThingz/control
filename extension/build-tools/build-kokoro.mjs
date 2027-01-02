// Generate a pinned browser/worker bundle, with no runtime code downloads.
// Keep the existing exact literal transformation contract fail-closed.
function replaceOnce(source,from,to){
 const index=source.indexOf(from);
 if(index<0||source.indexOf(from,index+from.length)>=0)throw Error("Pinned Kokoro source pattern differs: "+from.slice(0,70));
 return source.slice(0,index)+to+source.slice(index+from.length);
}

export function buildKokoroBundle(input){
 // Decode strict UTF-8, retaining an input BOM and normalizing universal newlines
 // exactly as the original text-file transformation did.
 let vendor=new TextDecoder("utf-8",{fatal:true,ignoreBOM:true}).decode(input).replace(/\r\n?/g,"\n");
 vendor=replaceOnce(vendor,"Ke=async(e,A,t)=>{if(!e&&!A&&Ue&&Ne&&Le(Ne))return[void 0,Ue];{let r=\"ort-wasm-simd-threaded.jsep.mjs\",n=e??Ye(r,A),a=t&&n&&!Le(n,A),s=a?await Re(n):n??He(r,A);return[a?s:void 0,await je(s)]}}","Ke=async()=>[void 0,Ue]");
 vendor=replaceOnce(vendor,"je=async e=>(await import(e)).default","je=async()=>{throw Error(\"External modules are disabled\")}");
 vendor=vendor.replaceAll("import.meta.url",()=>"\"https://cdn.jsdelivr.net/npm/@huggingface/transformers@3.5.1/dist/transformers.web.js\"");
 vendor=vendor.replaceAll("Object(import.meta).url",()=>"null");
 vendor=vendor.replaceAll("import.meta.dirname",()=>"\"\"");
 // Python Unicode word boundaries/whitespace, not JavaScript ASCII \b.
 if(/(?<![\p{L}\p{N}_])import[\p{White_Space}\u001c-\u001f]*\(/u.test(vendor))throw Error("External modules are disabled");
 vendor=replaceOnce(vendor,"/resolve/main/voices/","/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231/voices/");
 vendor=replaceOnce(vendor,"progress_callback:r,dtype:A,device:t}),a=Hg.from_pretrained(e,{progress_callback:r})","progress_callback:r,dtype:A,device:t,revision:\"1939ad2a8e416c0acfeecc08a694d14ef25f2231\"}),a=Hg.from_pretrained(e,{progress_callback:r,revision:\"1939ad2a8e416c0acfeecc08a694d14ef25f2231\"})");
 vendor=replaceOnce(vendor,"export{Ef as KokoroTTS,kf as TextSplitterStream,Mf as env};","Wg.allowLocalModels=false;Wg.backends.onnx.wasm.numThreads=1;Wg.backends.onnx.wasm.proxy=false;return {KokoroTTS:Ef,env:Wg};");
 vendor="function loadBrowserKokoroLibrary(){\nconst fetch=(url,init)=>globalThis.fetch(url,{...init,credentials:\"omit\",referrerPolicy:\"no-referrer\"});\n"+vendor+"\n}\n";
 vendor=replaceOnce(vendor,"function loadBrowserKokoroLibrary(){","function loadBrowserKokoroLibrary(onDevice){");
 vendor=replaceOnce(vendor,"this.device=await A.requestDevice(r),this.adapterInfo=","this.device=await A.requestDevice(r),onDevice?.(this.device),this.adapterInfo=");
 vendor=replaceOnce(vendor,"a={input_ids:e,style:new Vg(\"float32\",n,[1,256]),speed:new Vg(\"float32\",[t],[1])},{waveform:s}=await this.model(a);return new Rg(s.data,24e3)","a={input_ids:e,style:new Vg(\"float32\",n,[1,256]),speed:new Vg(\"float32\",[t],[1])};let s;try{s=await this.model(a);return new Rg(new Float32Array(s.waveform.data),24e3)}finally{for(const e of [...Object.values(a),...Object.values(s??{})])try{e?.dispose?.()}catch{}}");
 vendor=replaceOnce(vendor,"const n=jg.from_pretrained(e,{progress_callback:r,dtype:A,device:t,revision:\"1939ad2a8e416c0acfeecc08a694d14ef25f2231\"}),a=Hg.from_pretrained(e,{progress_callback:r,revision:\"1939ad2a8e416c0acfeecc08a694d14ef25f2231\"}),s=await Promise.all([n,a]);return new Ef(...s)","const a=await Hg.from_pretrained(e,{progress_callback:r,revision:\"1939ad2a8e416c0acfeecc08a694d14ef25f2231\"}),n=await jg.from_pretrained(e,{progress_callback:r,dtype:A,device:t,revision:\"1939ad2a8e416c0acfeecc08a694d14ef25f2231\"});return new Ef(n,a)");
 vendor=replaceOnce(vendor,"return {KokoroTTS:Ef,env:Wg};","return {KokoroTTS:Ef,env:Wg,nativeError:()=>{try{aA(\"ONNX native diagnostic\")}catch(e){return e?.message||\"\"}}};");
 return vendor;
}
