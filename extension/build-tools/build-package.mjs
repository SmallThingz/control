// Build in a fresh directory, never copy an installed browser profile or stale vendor assets.
import {transform} from 'esbuild';
import {readdir,cp, mkdir, mkdtemp, rename, rm, stat, writeFile, readFile} from 'node:fs/promises';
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
 const icons=Bun.spawn(['make','--no-print-directory','-f',join(root,'extension/build-tools/Makefile'),'icons'],
  {cwd:root,env:{...process.env,CONTROL_VENDOR_ROOT:root,CONTROL_VENDOR_OUTPUT:stage},stdout:'inherit',stderr:'inherit'});
 if(await icons.exited!==0)throw Error('Icon generation failed');
 // Source editor is bundled with its imports; the manager keeps its stable module URL.
 await rm(join(stage,'editor.js'));
 const proc=Bun.spawn(['bun',join(root,'extension/build-tools/build-vendor.mjs'),join(stage,'vendor')],{cwd:root,stdout:'inherit',stderr:'inherit'});
 if(await proc.exited!==0)throw Error('Dependency build failed');
 await writeFile(join(stage,'editor.js'),"export {createScriptEditor} from './vendor/editor/index.js';\n");
 if(process.env.CONTROL_KOKORO!=='1'){
  await rm(join(stage,'kokoro'),{recursive:true});
  const html=join(stage,'typescript-offscreen.html');
  await writeFile(html,(await readFile(html,'utf8')).replace('<script defer src="kokoro/offscreen.js"></script>',''));
 }
 // Keep global bindings and function names used by serialized injection code.
 for(const name of await readdir(stage)){
  if(!/\.(css|json|js)$/.test(name))continue;
  const file=join(stage,name),source=await readFile(file,'utf8');
  if(name.endsWith('.json'))await writeFile(file,JSON.stringify(JSON.parse(source)));
  else if(name.endsWith('.css'))await writeFile(file,(await transform(source,{loader:'css',minify:true})).code);
  else if(!/managed|userscript|typescript|control-sandbox|tab-tests/.test(name))
   await writeFile(file,(await transform(source,{loader:'js',target:'chrome118',minifyWhitespace:true})).code);
 }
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
