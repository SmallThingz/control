'use strict';
importScripts('vendor/transpiler/index.js');

// Syntax and module linking only. Type annotations are not runtime contracts.
const MANAGED_TRANSPILER='sucrase-3.35.0';
const executablePath=path=>/\.(?:js|ts)$/.test(path)&&!path.endsWith('.d.ts');
const validPath=path=>typeof path==='string'&&path.split('/').every(part=>/^[a-zA-Z0-9][a-zA-Z0-9._-]*$/.test(part));
function managedLocalPath(files,importer,specifier){
 if(typeof specifier!=='string'||!/^\.\.?\/(?:[a-zA-Z0-9._-]+\/)*[a-zA-Z0-9._-]+$/.test(specifier))return null;
 const parts=importer.split('/');parts.pop();
 for(const part of specifier.split('/')){
  if(part==='.')continue;
  if(part==='..'){if(!parts.length)return null;parts.pop();}
  else parts.push(part);
 }
 if(!parts.length)return null;
 const base=parts.join('/');
 if(files.has(base)&&/\.(?:js|ts)$/.test(base))return base;
 if(base.endsWith('.js')){
  const stem=base.slice(0,-3);
  return [stem+'.ts',stem+'.d.ts'].find(path=>files.has(path))??null;
 }
 if(/\.(?:js|ts)$/.test(base))return null;
 const matches=[base+'.ts',base+'.js',base+'.d.ts',base+'/index.ts',base+'/index.js'].filter(path=>files.has(path));
 return matches.length===1?matches[0]:null;
}
// The runtime maps generated locations to original coordinates. Source-map names
// are not used; remove the optional fifth VLQ field without altering coordinates.
function managedPositionMappings(mappings){
 return mappings.split(';').map(row=>row.split(',').map(segment=>{
  let fields=0;
  for(let i=0;i<segment.length;i++){
   const digit='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/'.indexOf(segment[i]);
   if(digit<0)throw Error('Malformed source map.');
   if(digit<32&&++fields===4)return segment.slice(0,i+1);
  }
  return segment;
 }).join(',')).join(';');
}
// Inspect only constructs that can disappear during stripping. The tokenizer
// understands comments, strings, regexes, templates and TypeScript types;
// no regex over raw source is used to recognize imports or declarations.
function managedInspectSource(transpiler,source,path,files){
 const {tokens}=transpiler.tokenize(source,false,path.endsWith('.ts'),false);
 const T=transpiler.TokenType,R=transpiler.IdentifierRole,text=i=>tokens[i]?source.slice(tokens[i].start,tokens[i].end):'';
 let modules=false,ambientEnd=-1;
 const fail=(i,message)=>{
  const before=source.slice(0,tokens[i].start).split(/\r\n?|\n|\u2028|\u2029/);
  throw Object.assign(Error(message),{loc:{line:before.length,column:before.at(-1).length}});
 };
 const specifier=i=>{
  const literal=transpiler.parse(text(i),{ecmaVersion:'latest'}).body[0]?.expression;
  if(typeof literal?.value!=='string'||!managedLocalPath(files,path,literal.value))
   fail(i,'Choose a static relative import inside this package.');
  if(['with','assert'].includes(text(i+1))&&tokens[i+2]?.type===T.braceL)fail(i+1,'Import attributes are unavailable in managed modules.');
 };
 for(let i=0;i<tokens.length;i++){
  const t=tokens[i],next=tokens[i+1],word=text(i);
  if(t.type===T._declare&&t.isType&&['namespace','module','global'].includes(text(i+1))){
   // Allow nested namespaces inside an ambient declaration, which has no
   // runtime body. Stop at its matching brace, not the next type declaration.
   let j=i+2;
   while(tokens[j]?.isType&&tokens[j].type!==T.braceL&&tokens[j].type!==T.semi&&tokens[j].type!==T.eof)j++;
   if(tokens[j]?.type===T.braceL){
    let depth=1;
    while(++j<tokens.length&&depth){
     if(tokens[j].type===T.braceL)depth++;
     else if(tokens[j].type===T.braceR)depth--;
    }
    ambientEnd=Math.max(ambientEnd,j-1);
   }
  }
  if(i>ambientEnd&&!path.endsWith('.d.ts')&&t.isType&&t.type===T.name&&['namespace','module'].includes(word)&&
     next&&transpiler.isDeclaration(next)&&t.identifierRole===R.Access&&['{','.'].includes(text(i+2))){
   fail(i,'Runtime TypeScript namespaces are unsupported. Use ECMAScript modules.');
  }
  if(t.type===T._import&&t.isType&&next?.type===T.parenL&&tokens[i+2]?.type===T.string){
   specifier(i+2);continue;
  }
  if(i<=ambientEnd||t.scopeDepth!==0)continue;
  if(t.type!==T._import&&t.type!==T._export)continue;
  if(t.type===T._import&&[T.parenL,T.dot].includes(next?.type))continue;
  modules=true;
  if(t.isType)continue;
  if(next?.type===T.eq)fail(i,'Use ECMAScript imports and exports, not CommonJS syntax.');
  if(t.type===T._import){
   let j=i+1;
   if(tokens[j]?.type===T.string){specifier(j);continue;}
   if(text(j)==='type'&&tokens[j+1]?.identifierRole===R.ImportDeclaration)j++;
   if(tokens[j]?.identifierRole===R.ImportDeclaration&&tokens[j+1]?.type===T.eq)
    fail(i,'Use ECMAScript imports and exports, not CommonJS syntax.');
  }
  // Static import and export clauses end at the source string. For exports
  // with declarations there is no from-clause to inspect.
  let j=i+1;
  if(t.type===T._export){
   if(text(j)==='type')j++;
   if(![T.braceL,T.star].includes(tokens[j]?.type))continue;
  }
  if(t.type===T._import&&text(j)==='type')j++;
  // Skip a named binding list without interpreting identifiers named "from".
  for(;j<tokens.length;j++){
   if(tokens[j].type===T.braceL){
    while(j+1<tokens.length&&tokens[j].type!==T.braceR)j++;
   }else if(text(j)==='from'&&tokens[j+1]?.type===T.string){
    specifier(j+1);break;
   }else if(tokens[j].type===T.semi||tokens[j].type===T.eof||tokens[j].type===T.string||
     ![T.name,T.comma,T.star,T._as].includes(tokens[j].type))break;
  }
 }
 return modules;
}
function managedWalk(node,visit,inFunction=false){
 if(!node||typeof node.type!=='string')return;
 visit(node,inFunction);
 const nested=inFunction||/Function/.test(node.type);
 for(const [key,value] of Object.entries(node)){
  if(key==='loc')continue;
  if(Array.isArray(value)){for(const child of value)managedWalk(child,visit,nested);}
  else managedWalk(value,visit,nested);
 }
}
function managedTsAuthorCompile(transpiler,rows,entryInput){
 const diagnostic=(message,path,loc)=>({code:90001,message:String(message).slice(0,512),...(path?{path}:{}),...(loc?{line:loc.line,column:loc.column+1}:{})});
 const reject=(message,path,loc)=>({ok:false,diagnostics:[diagnostic(message,path,loc)]});
 if('sucrase-'+transpiler.getVersion()!==MANAGED_TRANSPILER)return reject('Unsupported transpiler version.');
 if(!Array.isArray(rows)||!rows.length)return reject('Invalid source files.');
 const files=new Map(),sources=new Map(),errors=[];
 let entry,modules=false,typed=false;
 for(const row of rows){
  if(!row||!validPath(row.path)||typeof row.source!=='string'||files.has(row.path))return reject('Invalid or duplicate source file.');
  files.set(row.path,row.source);
  if(executablePath(row.path))entry=row.path;
  if(row.path.endsWith('.ts'))typed=true;
 }
 entry=entryInput??entry;
 if(!files.has(entry)||!executablePath(entry))return reject('The lifecycle entry must name an executable file.');
 const parse=(code,sourceType)=>transpiler.parse(code,{ecmaVersion:'latest',sourceType,locations:true,allowHashBang:true});
 const strictParse=code=>{try{return parse('"use strict";\n'+code.replace(/^#![^\r\n]*/,''),'script');}catch(error){if(error.loc)error.loc.line=Math.max(1,error.loc.line-1);throw error;}};
 const optionsFor=path=>({filePath:path,disableESTransforms:true,preserveDynamicImport:true,
  sourceMapOptions:{compiledFilename:path.replace(/\.ts$/,'.js')}});
 for(const [path,source] of files){
  if(!/\.(?:js|ts)$/.test(path))continue;
  try{
   const isModule=managedInspectSource(transpiler,source,path,files);
   if(!executablePath(path))continue;
   const transforms=path.endsWith('.ts')?['typescript']:[];
   const stripped=transforms.length?transpiler.transform(source,{...optionsFor(path),transforms}):null;
   const plain=stripped?.code??source;
   const js=parse(plain,isModule?'module':'script');
   if(!isModule)strictParse(plain);
   managedWalk(js,(node,inFunction)=>{
    if(node.type==='MetaProperty'&&node.meta.name==='import')throw Object.assign(Error('import.meta is unavailable in managed modules.'),{loc:node.loc.start});
    if(!inFunction&&(node.type==='AwaitExpression'||node.type==='ForOfStatement'&&node.await))
     throw Object.assign(Error('Top-level await is unavailable. Move async work inside load().'),{loc:node.loc.start});
    if(node.attributes?.length||node.assertions?.length)
     throw Object.assign(Error('Import attributes are unavailable in managed modules.'),{loc:node.loc.start});
   });
   sources.set(path,{js,stripped,transforms});
   modules||=isModule;
  }catch(error){errors.push(diagnostic(error.message,path,error.loc));}
 }
 if(errors.length)return {ok:false,diagnostics:errors.slice(0,32)};
 if(!modules&&!typed)return {ok:true,compiled:null};
 const artifacts=[],exportsByPath=new Map(),requests=[];
 for(const [path,{js,stripped,transforms}] of sources){
  if(!modules&&!path.endsWith('.ts'))continue;
  try{
   const result=modules?transpiler.transform(files.get(path),{...optionsFor(path),transforms:[...transforms,'imports']}):stripped;
   let code=result.code;
   if(code.startsWith('#!'))code=code.replace(/^[^\r\n]*/,line=>' '.repeat(line.length));
   strictParse(code);
   const artifact={path,code,mappings:managedPositionMappings(result.sourceMap.mappings)};
   if(modules){
    const imports=new Map(),names=new Set(),stars=[];
    const binding=node=>{
     if(!node)return;
     if(node.type==='Identifier')names.add(node.name);
     else if(node.type==='ObjectPattern')for(const item of node.properties)binding(item.value??item.argument);
     else if(node.type==='ArrayPattern')for(const item of node.elements)binding(item);
     else if(node.type==='AssignmentPattern')binding(node.left);
     else if(node.type==='RestElement')binding(node.argument);
    };
    for(const node of js.body){
     if(node.source&&['ImportDeclaration','ExportNamedDeclaration','ExportAllDeclaration'].includes(node.type)){
      const specifier=node.source.value,dep=managedLocalPath(files,path,specifier);
      if(!dep||!executablePath(dep))throw Error('Runtime imports must resolve to an executable local file.');
      imports.set(specifier,dep);
      for(const item of node.specifiers??[]){
       if(item.type==='ImportDefaultSpecifier')requests.push({path,dep,name:'default'});
       else if(item.type==='ImportSpecifier')requests.push({path,dep,name:item.imported.name??item.imported.value});
       else if(item.type==='ExportSpecifier')requests.push({path,dep,name:item.local.name??item.local.value});
      }
      if(node.type==='ExportAllDeclaration'){
       if(node.exported)names.add(node.exported.name??node.exported.value);
       else stars.push(dep);
      }
     }
     if(node.type==='ExportDefaultDeclaration')names.add('default');
     if(node.type==='ExportNamedDeclaration'){
      const declaration=node.declaration;
      if(declaration?.type==='VariableDeclaration')for(const item of declaration.declarations)binding(item.id);
      else if(declaration?.id)binding(declaration.id);
      for(const item of node.specifiers??[])names.add(item.exported.name??item.exported.value);
     }
    }
    exportsByPath.set(path,{names,stars});
    artifact.imports=Array.from(imports,([specifier,path])=>({specifier,path}));
   }
   artifacts.push(artifact);
  }catch(error){return reject(error.message,path,error.loc);}
 }
 if(modules){
  // Resolve star re-exports without a semantic type checker. Cycles terminate
  // because each pass only adds finite declared export names.
  let changed;
  do{
   changed=false;
   for(const {names,stars} of exportsByPath.values())for(const dep of stars)
    for(const name of exportsByPath.get(dep)?.names??[])
     if(name!=='default'&&!names.has(name)){names.add(name);changed=true;}
  }while(changed);
  for(const {path,dep,name} of requests)
   if(!exportsByPath.get(dep)?.names.has(name))return reject('The local module does not export '+JSON.stringify(name)+'.',path);
  if(!exportsByPath.get(entry)?.names.has('unload'))return reject('The module entry must export unload().',entry);
 }
 return {ok:true,compiled:{version:modules?3:1,compiler:MANAGED_TRANSPILER,files:artifacts}};
}

self.onmessage=event=>{
 try{
  const request=event.data;
  self.postMessage(managedTsAuthorCompile(ControlTranspiler,request?.files,request?.entry));
 }catch{self.postMessage({ok:false});}
};
