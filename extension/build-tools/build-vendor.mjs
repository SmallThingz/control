// All runtime dependencies are local, locked, tree-shaken and bundled.
import {build} from 'esbuild';
import {createHash} from 'node:crypto';
import {gzipSync} from 'node:zlib';
import {copyFile,mkdir,readFile,writeFile} from 'node:fs/promises';
import {join,resolve} from 'node:path';
import {fileURLToPath} from 'node:url';
const root=fileURLToPath(new URL('../../',import.meta.url));
const modules=join(root,'node_modules');
if(!process.argv[2])throw Error('Specify the generated vendor directory.');
const output=resolve(process.argv[2]);
const editor=join(output,'editor'),transpiler=join(output,'transpiler'),bezier=join(output,'bezier-easing');
for(const dir of [editor,transpiler,bezier])await mkdir(dir,{recursive:true});
const options={absWorkingDir:root,bundle:true,minify:true,treeShaking:true,platform:'browser',target:'chrome118',metafile:true};
// Sucrase 3.35.0 leaves its column cursor stuck on zero-length template
// tokens that share a start offset. Advance every token at that offset so
// the original-coordinate map remains valid. Keep the strict map validator.
const sucraseSourceMapFix={name:'sucrase-shared-token-offsets',setup(build){
 build.onLoad({filter:/sucrase[\\/]dist[\\/]esm[\\/]computeSourceMap\.js$/},async args=>{
  const source=await readFile(args.path,'utf8');
  const before='    if (i === currentMapping) {\n      sourceColumns[tokenIndex] = currentMapping - lineStart;\n      tokenIndex++;\n      currentMapping = tokens[tokenIndex].start;\n    }';
  const after=before.replace('if (i === currentMapping)','while (i === currentMapping)').replace('tokens[tokenIndex].start','tokens[tokenIndex]?.start');
  if(source.split(before).length!==2)throw Error('Pinned Sucrase source-map implementation changed; review its shared-token-offset fix.');
  return {contents:source.replace(before,after),loader:'js',resolveDir:resolve(args.path,'..')};
 });
}};
const bundles=[
 await build({...options,entryPoints:[join(root,'extension/editor.js')],outfile:join(editor,'index.js'),format:'esm'}),
 await build({...options,entryPoints:[join(root,'extension/build-tools/transpiler-entry.js')],outfile:join(transpiler,'index.js'),format:'iife',globalName:'ControlTranspiler',plugins:[sucraseSourceMapFix]})
];
// Keep license notices for every dependency included in the two generated bundles.
for(const [bundle,dest] of [[bundles[0],editor],[bundles[1],transpiler]]){
 const packages=new Set();
 for(const path of Object.keys(bundle.metafile.inputs)){
  const tail=path.split('node_modules/').at(-1);
  if(tail===path)continue;
  const parts=tail.split('/');
  packages.add(parts.slice(0,parts[0].startsWith('@')?2:1).join('/'));
 }
 const notices=[];
 for(const pkg of [...packages].sort()){
  const dir=join(modules,pkg);
  let license;
  for(const name of ['LICENSE','LICENSE.md','LICENSE.txt','LICENSE-MIT']){
   license=await readFile(join(dir,name),'utf8').catch(()=>null);if(license)break;
  }
  if(!license)throw Error('Missing license notice for '+pkg);
  notices.push(pkg+'\n'+license);
 }
 await writeFile(join(dest,'LICENSES.txt'),notices.join('\n\n'));
}
await copyFile(join(modules,'bezier-easing/dist/bezier-easing.min.js'),join(bezier,'bezier-easing.min.js'));
await copyFile(join(modules,'bezier-easing/LICENSE'),join(bezier,'LICENSE'));
if(process.env.CONTROL_KOKORO==='1'){
const kokoro=join(output,'kokoro');
await mkdir(kokoro,{recursive:true});
const kokoroBuild=Bun.spawn(['python3',join(root,'extension/build-tools/build-kokoro.py'),join(modules,'kokoro-js/dist/kokoro.web.js'),join(kokoro,'kokoro.js')],{cwd:root,stdout:'inherit',stderr:'inherit'});
if(await kokoroBuild.exited!==0)throw Error('Pinned Kokoro bundle generation failed.');
const wasm=await readFile(join(modules,'@huggingface/transformers/dist/ort-wasm-simd-threaded.jsep.wasm'));
if(createHash('sha256').update(wasm).digest('hex')!=='c46655e8a94afc45338d4cb2b840475f88e5012d524509916e505079c00bfa39')throw Error('Unexpected pinned Kokoro WASM runtime.');
await writeFile(join(kokoro,'ort-wasm-simd-threaded.jsep.wasm.gz'),gzipSync(wasm,{level:9}));
const kokoroLicenses=[];
for(const pkg of ['kokoro-js','@huggingface/transformers','onnxruntime-web','onnxruntime-common','phonemizer','@huggingface/jinja']){
 let text;
 for(const filename of ['LICENSE','LICENSE.md','LICENSE.txt']){
  text=await readFile(join(modules,pkg,filename),'utf8').catch(()=>null);if(text)break;
 }
 if(text)kokoroLicenses.push(pkg+'\n'+text);
}
await writeFile(join(kokoro,'LICENSES.txt'),kokoroLicenses.join('\n\n'));
}
console.log('Generated Control dependencies:',output);
