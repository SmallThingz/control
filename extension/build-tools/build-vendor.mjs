// All runtime dependencies are local, locked, tree-shaken and bundled.
import {build} from 'esbuild';
import {mkdir,readFile,writeFile} from 'node:fs/promises';
import {join,resolve} from 'node:path';
import {fileURLToPath} from 'node:url';
const root=fileURLToPath(new URL('../../',import.meta.url));
const modules=join(root,'node_modules');
if(!process.argv[2])throw Error('Specify the generated vendor directory.');
const output=resolve(process.argv[2]);
const editor=join(output,'editor'),transpiler=join(output,'transpiler');
for(const dir of [editor,transpiler])await mkdir(dir,{recursive:true});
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
// Copy/generate ordinary static assets using the native platform build.
const assets=Bun.spawn(['make','--no-print-directory','-f',join(root,'extension/build-tools/Makefile'),'vendor-assets'],
 {cwd:root,env:{...process.env,CONTROL_VENDOR_ROOT:root,CONTROL_VENDOR_OUTPUT:output},stdout:'inherit',stderr:'inherit'});
if(await assets.exited!==0)throw Error('Native Control vendor assets failed');
console.log('Generated Control dependencies:',output);
