'use strict';

// The only sender is this extension's own background worker. Do not allow
// website-origin senders even if externally_connectable changes in future.
chrome.runtime.onMessage.addListener((message,sender,reply)=>{
 if(message?.type!=='codex-managed-ts-author-v1'||sender?.id!==chrome.runtime.id||
    sender.url!==chrome.runtime.getURL('worker.js'))return;
 const worker=new Worker('typescript-author.js');
 let finished=false;
 // A stuck compiler must not leave this edit or the next queued edit waiting forever.
 // This bounds execution time, not the size or number of package files.
 const timer=setTimeout(()=>failed('TypeScript compilation did not finish within five minutes. No revision was saved; retry the edit.'),5*60*1000);
 const stop=response=>{
  if(finished)return;
  finished=true;
  clearTimeout(timer);
  worker.terminate();
  reply(response);
 };
 worker.onmessage=event=>stop(event.data);
 const failed=message=>stop({ok:false,diagnostics:[{code:90001,message}]});
 worker.onerror=()=>failed('The TypeScript worker stopped before compilation completed. No revision was saved.');
 worker.onmessageerror=()=>failed('The browser could not transfer the compiler result. No revision was saved.');
 try{worker.postMessage({files:message.files,entry:message.entry});}
 catch{failed('The browser could not transfer this package to the compiler. No revision was saved.');}
 return true;
});
