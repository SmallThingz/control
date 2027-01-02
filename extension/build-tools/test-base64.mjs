import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const source=name=>readFileSync(new URL('../'+name+'.js',import.meta.url),'utf8');
const {centralUnbase64,ControlZip}=Function(source('centeral-script-sync')+'\n'+source('backup-zip')+'\nreturn {centralUnbase64,ControlZip};')();
// Real sync chunk/backup decoders must preserve the browser atob contract
// (including whitespace, omitted padding and rejection of malformed input).
for(const size of [0,1,2,3,4,255,256,49152,49153,1048576]){
 const bytes=Uint8Array.from({length:size},(_,i)=>(i*17+(i>>>8))&255);
 const encoded=ControlZip.toBase64(bytes);
 assert.equal(encoded,Buffer.from(bytes).toString('base64'));
 for(const text of [encoded,encoded.replace(/=+$/,''),encoded.replace(/(.{64})/g,'$1\n')]){
  assert.deepEqual(centralUnbase64(text),bytes);
  assert.deepEqual(ControlZip.fromBase64(text),bytes);
 }
}
for(const text of ['A','===','A===','AA=A','AA?=','AA\u00a0','AA-_','A\n=','AA=','AAAA=','🤖']){
 assert.throws(()=>atob(text),{name:'InvalidCharacterError'});
 assert.throws(()=>centralUnbase64(text),{name:'InvalidCharacterError'});
 assert.throws(()=>ControlZip.fromBase64(text),/Invalid or unsupported Control ZIP backup/);
}
assert.throws(()=>ControlZip.fromBase64(null),/Invalid or unsupported Control ZIP backup/);
const fixture={version:1,scripts:Array.from({length:100},(_,i)=>({name:'sample'+i,source:'café 日本語\n'+('line '+i+'\n').repeat(50)}))};
const archive=await ControlZip.encode(fixture);
assert.deepEqual(await ControlZip.decode(ControlZip.fromBase64(ControlZip.toBase64(archive))),fixture);
console.log('CONTROL_BASE64_SYNC_BACKUP_PARITY_PASS');
