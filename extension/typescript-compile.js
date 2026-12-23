'use strict';

// Artifact decoding and authoring dispatch live here, not the compiler.
// A site load or extension startup never starts the offscreen compiler.
const MANAGED_TS_VERSION='sucrase-3.35.0';
const MANAGED_TS_OFFSCREEN='typescript-offscreen.html';
const MANAGED_TS_MESSAGE='codex-managed-ts-author-v1';
const MANAGED_TS_VLQ='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
const managedTsAlphabet=Int8Array.from({length:128},(_,c)=>MANAGED_TS_VLQ.indexOf(String.fromCharCode(c)));
const managedPackageHasTypescript=pkg=>pkg.files.some(f=>f.path.endsWith('.ts'));
const managedPackageMayUseCompiler=pkg=>managedPackageHasTypescript(pkg)||
 pkg.files.some(f=>f.path.endsWith('.js')&&/\b(?:import|export)\b/.test(f.source));

function decodeManagedTsMappings(mappings,generatedText,originalText){
 const invalid=()=>{throw Error('Invalid TypeScript source map.');};
 if(typeof mappings!=='string')invalid();
 // TypeScript maps count UTF-16 code units, not UTF-8 bytes.
 const generated=generatedText.split(/\r\n?|\n|\u2028|\u2029/);
 const original=originalText.split(/\r\n?|\n|\u2028|\u2029/);
 const out=[[]];
 let at=0,line=0,generatedCol=0,originalLine=0,originalCol=0;
 const read=()=>{
  let result=0,shift=0,digit;
  do{
   if(at===mappings.length||shift>25)invalid();
   const c=mappings.charCodeAt(at++);
   if(c>=128||(digit=managedTsAlphabet[c])<0)invalid();
   result+=(digit&31)*2**shift;
   shift+=5;
  }while(digit&32);
  return (result&1?-1:1)*Math.floor(result/2);
 };
 while(at<mappings.length){
  if(mappings[at]===';'){
   ++at;if(++line>=generated.length)invalid();
   out.push([]);generatedCol=0;continue;
  }
  const offset=read();
  generatedCol+=offset;
  if(offset<0||generatedCol>generated[line].length)invalid();
  if(at===mappings.length||mappings[at]===','||mappings[at]===';'){
   // A generated-only segment terminates the preceding source assignment.
   out[line].push([generatedCol,-1,-1]);
  }else{
   if(read()!==0)invalid(); // only this file can be an original source
   originalLine+=read();originalCol+=read();
   if(originalLine<0||originalLine>=original.length||originalCol<0||originalCol>original[originalLine].length)invalid();
   out[line].push([generatedCol,originalLine,originalCol]);
  }
  if(mappings[at]===','){
   ++at;if(at===mappings.length||mappings[at]===';')invalid();
  }else if(at<mappings.length&&mappings[at]!==';')invalid();
 }
 return out;
}

let managedTsAuthorQueue=Promise.resolve();
function compileManagedTypescript(pkg){
 const request=managedTsAuthorQueue.then(async()=>{
  if(!managedPackageMayUseCompiler(pkg))return null;
  if(!chrome.offscreen?.createDocument||!chrome.runtime.getContexts)
   throw Error('Module and TypeScript authoring require the Bridge’s Offscreen Documents support.');
  const releaseOffscreen=await acquireControlOffscreen();
  try{
   const response=await chrome.runtime.sendMessage({type:MANAGED_TS_MESSAGE,files:pkg.files,entry:pkg.entry});
   if(response?.ok===true&&response.compiled?.compiler===MANAGED_TS_VERSION)return response.compiled;
   if(response?.ok===true&&response.compiled===null)return null;
   const errors=response?.diagnostics;
   if(Array.isArray(errors)&&errors.length){
    const [first]=errors;
    const prefix=first.path?(first.path+(first.line?':'+first.line+':'+first.column:'')+': '):'';
    const error=Error(prefix+first.message);
    error.diagnostics=errors;
    throw error;
   }
   throw Error('Userscript compilation did not complete. No revision was saved.');
  }finally{
   // Dedicated to TS authoring; never retain the compiler between edits.
   await releaseOffscreen();
  }
 });
 managedTsAuthorQueue=request.catch(()=>{});
 return request;
}
