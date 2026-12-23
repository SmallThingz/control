// Build in a fresh directory, never copy an installed browser profile or stale vendor assets.
import {cp, mkdir, mkdtemp, rename, rm, stat, writeFile, readFile} from 'node:fs/promises';
import {join, resolve} from 'node:path';
import {fileURLToPath} from 'node:url';
const root=fileURLToPath(new URL('../../',import.meta.url));
const source=join(root,'extension');
const target=resolve(process.argv[2]??join(root,'dist/extension'));
const parent=resolve(target,'..');
if(!['dist','.tmp'].some(dir=>target.startsWith(join(root,dir)+'/')))throw Error('Build output must be inside dist/ or .tmp/.');
await mkdir(parent,{recursive:true});
const stage=await mkdtemp(join(parent,'.control-'));
try{
 await cp(source,stage,{recursive:true,filter:path=>{
  const rel=path.slice(source.length+1);
  return !rel.startsWith('build-tools') && !rel.split('/').some(part=>part.startsWith('.')||part.includes('.before-')) &&
   !rel.startsWith('vendor/') &&
   !/^(?:migration-|private-).*\.json$/.test(rel);
 }});
 for(const size of [16,32,48,128]){
  const icon=Bun.spawn(['rsvg-convert','-w',String(size),'-h',String(size),'-o',join(stage,'icon'+size+'.png'),join(source,'icon.svg')]);
  if(await icon.exited!==0)throw Error('Icon generation failed');
 }
 // Source editor is bundled with its imports; the manager keeps its stable module URL.
 await rm(join(stage,'editor.js'));
 const proc=Bun.spawn(['bun',join(root,'extension/build-tools/build-vendor.mjs'),join(stage,'vendor')],{cwd:root,stdout:'inherit',stderr:'inherit'});
 if(await proc.exited!==0)throw Error('Dependency build failed');
 await writeFile(join(stage,'editor.js'),"export {createScriptEditor} from './vendor/editor/index.js';\n");
 // Only replace the known generated package directory, never the live browser installation.
 if(await stat(target).catch(()=>null)){
  const current=JSON.parse(await readFile(join(target,'manifest.json'),'utf8'));
  const next=JSON.parse(await readFile(join(stage,'manifest.json'),'utf8'));
  if(current.key!==next.key||current.name!==next.name)throw Error('Refusing to replace an unrelated directory.');
  await rm(target,{recursive:true});
 }
 await rename(stage,target);
 console.log('Compiled Control extension:',target);
}finally{await rm(stage,{recursive:true,force:true});}
