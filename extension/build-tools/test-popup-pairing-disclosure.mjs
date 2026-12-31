// Actual popup script, deterministic delayed background metadata, minimal
// DOM/event fixture. Native summary default action is modeled separately;
// this is not a Chromium layout or accessibility integration test.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';
import {test} from 'node:test';
import {setImmediate} from 'node:timers/promises';

const source=readFileSync(new URL('../popup.js',import.meta.url),'utf8');
const html=readFileSync(new URL('../popup.html',import.meta.url),'utf8');

function fixture(){
 const handlers=new WeakMap();
 function element(){
  const item={hidden:false,disabled:false,value:'',dataset:{},attributes:{},textContent:'',
   setAttribute(key,value){this.attributes[key]=value;},
   addEventListener(type,fn){const events=handlers.get(this)??new Map();events.set(type,[...(events.get(type)??[]),fn]);handlers.set(this,events);},
   replaceChildren(){},focus(){}};
  return item;
 }
 const ids=new Map([...html.matchAll(/\bid="([^"]+)"/g)].map(([,id])=>[id,element()]));
 const get=id=>{const el=ids.get(id);assert(el,`unknown popup element ${id}`);return el;};
 const details=get('pair-settings'),summary=element(),header=element(),document=element();
 assert.match(html,/<details\b[^>]*\bid="pair-settings"[^>]*\bopen>/);
 assert.match(html,/<details\b[^>]*\bid="pair-settings"[^>]*>\s*<summary>/);
 details.open=true;
 details.querySelector=selector=>{assert.equal(selector,'summary');return summary;};
 get('custom-popup').hidden=true;
 document.getElementById=get;
 document.querySelector=selector=>{assert.equal(selector,'.popup-header');return header;};
 function fire(target,type,detail=1){
  const event={type,target,detail,defaultPrevented:false,preventDefault(){this.defaultPrevented=true;}};
  for(const handler of handlers.get(target)?.get(type)??[])handler(event);
  return event;
 }
 function activate(detail=1){
  // Native mouse and keyboard activation both dispatch click, followed by
  // the summary default action unless canceled.
  const event=fire(summary,'click',detail);
  assert.equal(event.defaultPrevented,false);
  details.open=!details.open;
 }
 const unresolved=new Promise(()=>{});
 let resolve,reject;
 const metadata=new Promise((ok,fail)=>{resolve=ok;reject=fail;});
 const messages=[],storageWrites=[];
 const hook={addListener(){}};
 const chrome={
  storage:{local:{get:key=>{assert.equal(key,'control_popup_tab');return unresolved;},set:async v=>storageWrites.push(v)},onChanged:hook},
  runtime:{getManifest:()=>({version:'fixture'}),connect:()=>({onMessage:hook,onDisconnect:hook}),sendMessage(msg){
   messages.push(msg);
   if(msg.type==='bridge-pairing-info')return metadata;
   if(msg.type==='activity-state'||(msg.type==='userscript-manager'&&msg.op==='popup-list'))return unresolved;
   throw new Error('Unexpected popup operation: '+msg.type);
  }}
 };
 runInNewContext(source,{document,chrome,localStorage:{getItem(){throw new Error('unexpected storage fallback');}},console},{filename:'popup.js'});
 assert.equal(get('cli-port').disabled,true);
 assert.equal(get('cli-key').disabled,true);
 assert.equal(get('pair-submit').disabled,true);
 assert.equal(get('pair-control').attributes['aria-busy'],'true');
 assert.equal(messages.filter(x=>x.type==='bridge-pairing-info').length,1);
 assert.deepEqual(Object.keys(messages.find(x=>x.type==='bridge-pairing-info')),['type']);
 return {get,details,activate,fire,document,resolve,reject,messages,storageWrites};
}
async function verify(f,{paired,open,failed=false}){
 if(failed)f.reject(Error('synthetic metadata unavailable'));
 else f.resolve({value:{port:4123,paired}});
 await setImmediate();
 assert.equal(f.details.open,open);
 assert.equal(f.get('pair-control').attributes['aria-busy'],'false');
 for(const id of ['cli-port','cli-key','pair-submit'])assert.equal(f.get(id).disabled,false);
 assert.equal(f.get('cli-key').required,!paired);
 assert.equal(f.get('cli-key').placeholder,paired?'Unchanged':'');
 assert.equal(f.get('pair-submit').textContent,paired?'Save and reconnect':'Pair');
 assert.equal(f.get('pair-endpoint').textContent,paired?'127.0.0.1:4123':'');
 if(!failed)assert.equal(f.get('cli-port').value,'4123');
 else assert.equal(f.get('connection-error').textContent,'Could not read saved pairing settings.');
 assert.equal(f.get('cli-key').value,'');
 assert.equal(f.messages.filter(x=>x.type==='bridge-pair'||x.type==='bridge-reload').length,0);
 assert.equal(f.storageWrites.length,0);
}
test('paired without explicit disclosure keeps existing collapsed default',async()=>{
 const f=fixture();await verify(f,{paired:true,open:false});
});
test('unpaired without explicit disclosure keeps existing expanded default',async()=>{
 const f=fixture();await verify(f,{paired:false,open:true});
});
test('paired explicit close then reopen survives delayed metadata',async()=>{
 const f=fixture();f.activate();f.activate();await verify(f,{paired:true,open:true});
});
test('unpaired explicit close survives delayed metadata',async()=>{
 const f=fixture();f.activate();await verify(f,{paired:false,open:false});
});
test('keyboard summary activation survives delayed metadata',async()=>{
 const f=fixture();f.activate(0);await verify(f,{paired:false,open:false});
});
test('unrelated popup interaction does not change untouched disclosure default',async()=>{
 const f=fixture();f.fire(f.document,'pointerdown');await verify(f,{paired:true,open:false});
});
test('failed metadata preserves explicit collapsed disclosure and existing error',async()=>{
 const f=fixture();f.activate();await verify(f,{paired:false,open:false,failed:true});
});
