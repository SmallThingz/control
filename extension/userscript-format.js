'use strict';

const userScriptFields = new Set(['name', 'namespace', 'version', 'description', 'match', 'run-at', 'inject-into', 'sandbox', 'grant', 'noframes']);
const scriptSHA = async bytes => Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)),
  byte => byte.toString(16).padStart(2,'0')).join('');

const USER_SCRIPT_TIMING=Object.freeze({'document-start':'document_start','document-end':'document_end','document-idle':'document_idle'});

// A distinct catalog scope, never an accepted wildcard website.
const ALL_WEBSITES='all-websites';
const ALL_WEB_MATCHES=Object.freeze(['http://*/*','https://*/*']);
function globalWebOrigin(origin){
 try{checkManagedOrigin(origin);return true;}catch{return false;}
}
function checkManagedOrigin(origin){
 let url;
 try{url=new URL(origin);}catch{throw Error('Choose one exact HTTP or HTTPS website.');}
 if(typeof origin!=='string'||!['http:','https:'].includes(url.protocol)||url.origin!==origin||
    !url.hostname||/[*%]/.test(url.hostname)||url.username||url.password)
  throw Error('Choose one exact HTTP or HTTPS website.');
 return origin;
}
// Host globs permit one star at each edge, never URL paths or arbitrary regex.
function checkManagedSite(site){
 if(typeof site==='string'&&site.includes('*')){
  if(!/^https?:\/\/(?:\*\.?)?[a-z0-9-]+(?:\.[a-z0-9-]+)*(?:\.?\*)?$/.test(site))throw Error('Use a hostname with at most one wildcard at either edge.');
  return site;
 }
 return checkManagedOrigin(site);
}
// Self-contained: this check also runs before user code in the page world.
function managedSiteMatches(site,origin){
 try{
  const actual=new URL(origin);
  if(actual.origin!==origin||!['http:','https:'].includes(actual.protocol)||actual.hostname.includes('*'))return false;
  if(site===origin)return true;
  if(!site.includes('*')||actual.port||!site.startsWith(actual.protocol+'//'))return false;
  const pattern=site.slice(actual.protocol.length+2),host=actual.hostname;
  const leading=pattern.startsWith('*'),trailing=pattern.endsWith('*');
  let body=pattern.slice(leading?1:0,trailing?-1:undefined);
  const boundary=leading&&body.startsWith('.');
  if(boundary)body=body.slice(1);
  if(trailing&&body.endsWith('.')&&host.endsWith('.'))return false;
  if(boundary)return trailing?(host.startsWith(body)||host.includes('.'+body)):(host===body||host.endsWith('.'+body));
  if(leading&&trailing)return host.includes(body);
  return leading?host.endsWith(body):trailing&&host.startsWith(body);
 }catch{return false;}
}
function managedSitesOverlap(a,b){
 if(a===b||a===ALL_WEBSITES||b===ALL_WEBSITES)return true;
 if(managedSiteMatches(a,b)||managedSiteMatches(b,a))return true;
 if(!a.includes('*')||!b.includes('*')||a.split(':')[0]!==b.split(':')[0])return false;
 const prefix=s=>s.split('://')[1].split('*')[0],suffix=s=>s.split('*').at(-1);
 return (prefix(a).startsWith(prefix(b))||prefix(b).startsWith(prefix(a)))&&
  (suffix(a).endsWith(suffix(b))||suffix(b).endsWith(suffix(a)));
}
const managedScriptScopes=new WeakMap();
const nativeSitePattern=site=>!site.includes('*')||/^https?:\/\/\*\.[a-z0-9-]+(?:\.[a-z0-9-]+)+$/.test(site);
function managedRegistrationPatterns(sites){
 if(sites.every(nativeSitePattern))return {matches:sites.map(site=>site+'/*')};
 const matches=new Set(),includeGlobs=new Set();
 for(const site of sites){
  matches.add(nativeSitePattern(site)?site+'/*':site.split('://')[0]+'://*/*');
  includeGlobs.add(site+'/*');
  if(site.includes('://*.'))includeGlobs.add(site.replace('://*.','://')+'/*');
 }
 return {matches:[...matches],includeGlobs:[...includeGlobs]};
}

function checkManagedOrigins(origins,primary){
 if(!Array.isArray(origins)||!origins.length||(primary!==undefined&&origins[0]!==primary))
  throw Error('Choose at least one exact website, starting with the primary website.');
 const checked=[],seen=new Set();
 for(const origin of origins){
  checkManagedSite(origin);
  if(seen.has(origin)||checked.some(site=>managedSitesOverlap(site,origin)))throw Error('Allowed websites must not overlap.');
  checked.push(origin);seen.add(origin);
 }
 return checked;
}

function readUserScriptHeader(source){
 if(typeof source!=='string'||source.length<1)throw Error('Userscript source must be nonempty text');
 const endMarker=source.search(/^\/\/ ==\/UserScript==\r?$/m);
 const leading=(endMarker<0?source:source.slice(0,endMarker+'// ==/UserScript=='.length)).split(/\r?\n/),fields=new Map(),indices=new Map();
 const matches=[],matchIndices=[];
 if(leading.shift()!=='// ==UserScript==')throw Error('Userscript metadata block required');
 let end=-1;
 for(let i=0;i<leading.length;i++){
  const line=leading[i];
  if(line==='// ==/UserScript=='){end=i+1;break;}
  if(/^\/\/\s*$/.test(line))continue;
  const entry=/^\/\/\s*@([a-z-]+)(?:\s+(.*?))?\s*$/.exec(line);
  if(!entry||!userScriptFields.has(entry[1])||entry[1]!=='match'&&fields.has(entry[1]))
   throw Error('Unsupported or duplicate userscript metadata');
  const [,,value='']=entry;
  if(entry[1]==='match'){matches.push(value);matchIndices.push(i+1);}
  if(!fields.has(entry[1])){fields.set(entry[1],value);indices.set(entry[1],i+1);}
 }
 if(end<0)throw Error('Unterminated userscript metadata');
 return {fields,indices,matches,matchIndices,end};
}

function exactUserScriptMatch(origin) {
 if(!nativeSitePattern(origin))throw Error('Host edge wildcards require a managed package.');
 if(origin.includes('://*.'))return origin+'/*';
 const url=new URL(origin);
 // Chrome grants all ports when the match's port is omitted. Explicit
 // default ports keep edited raw scripts exact without rewriting their body.
 return (url.port?origin:origin+(url.protocol==='https:'?':443':':80'))+'/*';
}

function rawUserScriptOrigins(matches) {
 const origins=matches.map(match=>{
  let origin;
  try{origin=checkManagedSite(new URL(match).origin);}catch{
   throw Error('Choose exact HTTP or HTTPS @match websites.');
  }
  if(!nativeSitePattern(origin))throw Error('Host edge wildcards require a managed package.');
  if(match!==origin+'/*'&&match!==exactUserScriptMatch(origin))
   throw Error('Choose exact HTTP or HTTPS @match websites.');
  return origin;
 });
 return checkManagedOrigins(origins);
}

async function prepareUserScript(source, origin, expectedSHA) {
 if(typeof source!=='string'||source.length<1||
    !/^[a-f0-9]{64}$/.test(expectedSHA))throw Error('UTF-8 userscript, exact HTTP or HTTPS origin and SHA-256 required');
 const {fields,matches}=readUserScriptHeader(source);
 const origins=rawUserScriptOrigins(matches);
 if(origin!==undefined&&(origins.length!==1||matches[0]!==origin+'/*'))
  throw Error('Userscript must request only the authorized HTTP or HTTPS site.');
 const encoder=new TextEncoder(),bytes=encoder.encode(source);
 if(await scriptSHA(bytes)!==expectedSHA)throw Error('Userscript SHA-256 verification failed');
 const name=fields.get('name'),namespace=fields.get('namespace');
 const validIdentity=s=>typeof s==='string'&&s.length>0&&!/[\u0000-\u001f\u007f]/.test(s);
 if(!validIdentity(name)||!validIdentity(namespace)||!validIdentity(fields.get('version')))
  throw Error('Userscript name, namespace and version are required');
 if(fields.get('grant')!=='none'||
    (fields.has('inject-into')&&fields.get('inject-into')!=='page')||
    (fields.has('sandbox')&&fields.get('sandbox')!=='raw')||
    (fields.has('noframes')&&fields.get('noframes')!==''))
  throw Error('Userscript must request page-world grant none');
 const when=fields.get('run-at');
 if(!Object.hasOwn(USER_SCRIPT_TIMING,when))throw Error('Explicit document-start, document-end or document-idle is required');
 const runAt=USER_SCRIPT_TIMING[when];
 const id='codex-'+(await scriptSHA(encoder.encode(JSON.stringify([origins[0],namespace,name])))).slice(0,40);
 return {name,namespace,sha256:expectedSHA,bytes:bytes.byteLength,
  ...(origins.length>1?{origins}:{}),
  script:{id,matches:origins.length>1?origins.map(exactUserScriptMatch):matches,
   allFrames:!fields.has('noframes'),runAt,world:'MAIN',js:[{code:source}]}};
}

async function prepareManagedSource(source,expectedSHA){
 if(typeof source!=='string'||source.length<1)throw Error('Userscript source must be nonempty text');
 const bytes=new TextEncoder().encode(source);
 return prepareUserScript(source,undefined,expectedSHA??await scriptSHA(bytes));
}

function editUserScriptMatches(source,origins){
 const sites=checkManagedOrigins(origins),meta=readUserScriptHeader(source);
 const previous=rawUserScriptOrigins(meta.matches);
 if(sites.length===previous.length&&sites.every((site,index)=>site===previous[index]))return source;
 const eol=source.startsWith('// ==UserScript==\r\n')?'\r\n':'\n',lines=source.split(/\r?\n/);
 const [first,...rest]=meta.matchIndices;
 for(let i=rest.length-1;i>=0;i--)lines.splice(rest[i],1);
 lines.splice(first,1,...sites.map(site=>'// @match        '+exactUserScriptMatch(site)));
 return lines.join(eol);
}

function editUserScriptTiming(source,when,allFrames){
 if(!Object.hasOwn(USER_SCRIPT_TIMING,when)||typeof allFrames!=='boolean')throw Error('Unsupported userscript timing');
 const meta=readUserScriptHeader(source);
 const eol=source.startsWith('// ==UserScript==\r\n')?'\r\n':'\n', lines=source.split(/\r?\n/);
 if(meta.indices.has('run-at'))lines[meta.indices.get('run-at')]='// @run-at       '+when;
 const removed=allFrames&&meta.indices.has('noframes');
 if(removed)lines.splice(meta.indices.get('noframes'),1);
 let before=meta.end-Number(removed);
 if(!meta.indices.has('run-at'))lines.splice(before++,0,'// @run-at       '+when);
 if(!allFrames&&!meta.indices.has('noframes'))lines.splice(before,0,'// @noframes');
 return lines.join(eol);
}
