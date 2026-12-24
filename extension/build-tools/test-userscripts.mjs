import './test-browser-policy.mjs';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {indexedDB,IDBKeyRange} from 'fake-indexeddb';

const source = path => readFileSync(new URL('../'+path,import.meta.url),'utf8');
const lifecycle = new EventTarget();
const origin='https://example.org';
const {createPlatformStorage,webViewUserscript,managedPageRuntime} = Function(
 'globalThis','addEventListener',source('shared/userscripts.js')+source('platform-storage.js')+
 '\nreturn {createPlatformStorage,webViewUserscript,managedPageRuntime}'
)({location:{origin}},lifecycle.addEventListener.bind(lifecycle));
const id='codex-'+'a'.repeat(40);
const db=createPlatformStorage({indexedDB,keyRange:IDBKeyRange,authorizeOwner:(_,owner)=>owner===id});
const owner=db.scope('userscript',id);
await owner.kv.put('item',{text:'🌅'});
await owner.indexedDB.put('b','item',null);
await owner.indexedDB.put('a','item',false);
await owner.files.put('dir/item','AA==','base64');
assert.equal((await owner.usage()).entries,4);
const page=await owner.indexedDB.list({limit:1});
assert.equal(page.items[0].collection,'a');
assert.equal((await owner.indexedDB.list({cursor:page.nextCursor})).items[0].collection,'b');
assert.equal((await owner.files.get('dir/item')).item.value,'AA==');
await assert.rejects(db.scope('userscript',id.replaceAll('a','b')).usage());
await db.close();
assert.deepEqual((await owner.kv.get('item')).item.value,{text:'🌅'});

const definition={origin,id,assets:{},sha256:'f'.repeat(64),runAt:'document_end'};
const loaded=Promise.withResolvers();
let cleaned=false;
const channel={postMessage(text){
 const {id,args}=JSON.parse(text);
 assert.equal(args.op,'get');
 channel.onmessage({data:JSON.stringify({id,value:{found:true,item:{value:'false'}}})});
}};
webViewUserscript(definition,(api,preflight)=>{
 if(preflight)return;
 return {load(){api.defer(()=>{cleaned=true});loaded.resolve(api.storage)},unload(){},canUnload(){return true}};
},channel);
const web=await loaded.promise;
assert.equal((await web.request({area:'kv',op:'get',key:'item'})).item.value,false);
for(const request of [
 {area:'files',op:'get',key:'../x'}, {area:'kv',op:'list',limit:0},
 {area:'indexedDB',op:'list',collection:'a',cursor:page.nextCursor.replace('"a"','"b"')},
 {area:'kv',op:'put',key:'x',value:1,encoding:'utf8'}, {op:'usage',area:'kv'},
 {area:'kv',op:'get',key:'x',extra:true}
]){
 for(const storage of [owner,web])await assert.rejects(storage.request(request),{code:'invalid_request'});
}
assert.equal((await managedPageRuntime({...definition,op:'unload'})).ok,true);
assert.equal(cleaned,true);
await db.close();
