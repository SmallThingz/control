// Actual locked optional speech bundle source; parse only, never initialize a model.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {createHash} from 'node:crypto';
import {Script} from 'node:vm';
import {test} from 'node:test';
import {buildKokoroBundle} from './build-kokoro.mjs';

const path=process.env.CONTROL_KOKORO_SOURCE??new URL('../../node_modules/kokoro-js/dist/kokoro.web.js',import.meta.url);
const bytes=readFileSync(path);
const digest=value=>createHash('sha256').update(value).digest('hex');
const source=bytes.toString('utf8');
const expected='15377e38efc039fde8c676caab5b60adaaece1c75525e2b6e1a6b92dca3458c9';
const replaced='je=async e=>(await import(e)).default';

test('the locked Kokoro 1.2.1 source produces the original byte-exact lazy bundle',()=>{
 assert.equal(bytes.length,2135146);
 assert.equal(digest(bytes),'6067712fe4c43cdb36c762f860a5ab8d96ea1d9c8882466438eb9f3d0d20be8f');
 const result=buildKokoroBundle(bytes);
 assert.equal(Buffer.byteLength(result),2136326);
 assert.equal(digest(result),expected);
 assert(result.startsWith('function loadBrowserKokoroLibrary(onDevice){\n'));
 new Script(result,{filename:'kokoro.generated.js'}); // compile syntax only
});

test('missing or duplicate pinned source patterns fail closed',()=>{
 assert(source.includes(replaced));
 assert.throws(()=>buildKokoroBundle(Buffer.from(source.replace(replaced,'changed'))),/source pattern differs/);
 assert.throws(()=>buildKokoroBundle(Buffer.from(source+'\n'+replaced)),/source pattern differs/);
});

test('unexpected runtime module imports fail closed including Unicode whitespace',()=>{
 for(const spacing of ['',' ','\u0085','\u001c']){
  assert.throws(()=>buildKokoroBundle(Buffer.from(source+'\nimport'+spacing+'("external")')),/External modules are disabled/);
 }
});

test('strict UTF-8, universal newline and BOM behavior remain exact',()=>{
 assert.throws(()=>buildKokoroBundle(Uint8Array.of(0xc3,0x28)),TypeError);
 assert.equal(digest(buildKokoroBundle(Buffer.from(source.replace(/\r\n?|\n/g,'\r\n')))),expected);
 const result=buildKokoroBundle(bytes),bom=buildKokoroBundle(Buffer.concat([Buffer.from([0xef,0xbb,0xbf]),bytes]));
 const position=result.indexOf('\n',result.indexOf('\n')+1)+1;
 assert.equal(bom,result.slice(0,position)+'\ufeff'+result.slice(position));
});
