'use strict';
// One compressed, checksummed payload. No filesystem extraction or paths supplied by imports.
const ControlZip = (() => {
 const NAME = new TextEncoder().encode('control-backup.json');
 const LIMIT = 128 * 1024 * 1024;
 const invalid = () => Error('Invalid or unsupported Control ZIP backup.');
 const table = Uint32Array.from({length:256}, (_, i) => {
  for(let j=0;j<8;j++)i=(i>>>1)^((i&1)?0xedb88320:0);
  return i>>>0;
 });
 function crc(bytes){
  let n=0xffffffff;
  for(const b of bytes)n=(n>>>8)^table[(n^b)&255];
  return (n^0xffffffff)>>>0;
 }
 async function collect(stream, max){
  const reader=stream.getReader(), chunks=[];
  let size=0;
  try{
   while(true){
    const {done,value}=await reader.read();if(done)break;
    size+=value.byteLength;
    if(size>max)throw Error('Backup exceeds the size limit.');
    chunks.push(value);
   }
  }finally{await reader.cancel().catch(()=>{});reader.releaseLock();}
  const result=new Uint8Array(size);let at=0;
  for(const chunk of chunks){result.set(chunk,at);at+=chunk.byteLength;}
  return result;
 }
 async function encode(data){
  if(!data||typeof data!=='object'||Array.isArray(data))throw invalid();
  const raw=new TextEncoder().encode(JSON.stringify(data));
  if(raw.length>LIMIT)throw Error('Backup exceeds the size limit.');
  const compressed=await collect(new Blob([raw]).stream().pipeThrough(new CompressionStream('deflate-raw')),LIMIT);
  const end=30+NAME.length+compressed.length, directory=46+NAME.length;
  const bytes=new Uint8Array(end+directory+22), d=new DataView(bytes.buffer);
  const u16=(i,v)=>d.setUint16(i,v,true),u32=(i,v)=>d.setUint32(i,v,true),checksum=crc(raw);
  u32(0,0x04034b50);u16(4,20);u16(8,8);u32(14,checksum);u32(18,compressed.length);u32(22,raw.length);u16(26,NAME.length);
  bytes.set(NAME,30);bytes.set(compressed,30+NAME.length);
  u32(end,0x02014b50);u16(end+4,20);u16(end+6,20);u16(end+10,8);u32(end+16,checksum);u32(end+20,compressed.length);u32(end+24,raw.length);u16(end+28,NAME.length);
  bytes.set(NAME,end+46);
  const e=end+directory;u32(e,0x06054b50);u16(e+8,1);u16(e+10,1);u32(e+12,directory);u32(e+16,end);
  return bytes;
 }
 async function decode(input){
  const bytes=input instanceof Uint8Array?input:new Uint8Array(input);
  if(bytes.length<98+2*NAME.length||bytes.length>LIMIT+1024)throw invalid();
  const d=new DataView(bytes.buffer,bytes.byteOffset,bytes.byteLength);
  const u16=i=>d.getUint16(i,true),u32=i=>d.getUint32(i,true);
  const e=bytes.length-22,c=u32(e+16),dir=46+NAME.length;
  if(u32(e)!==0x06054b50||u16(e+4)||u16(e+6)||u16(e+8)!==1||u16(e+10)!==1||
   u16(e+20)||u32(e+12)!==dir||c+dir!==e||c<30+NAME.length)throw invalid();
  if(u32(0)!==0x04034b50||u32(c)!==0x02014b50||u16(6)||u16(c+8)||u16(8)!==8||u16(c+10)!==8||
   u16(26)!==NAME.length||u16(28)||u16(c+28)!==NAME.length||u16(c+30)||u16(c+32)||u16(c+34)||u32(c+42))throw invalid();
  const size=u32(22),packed=u32(18),checksum=u32(14);
  if(size>LIMIT||packed!==c-30-NAME.length||packed!==u32(c+20)||size!==u32(c+24)||checksum!==u32(c+16)||
    !NAME.every((v,i)=>bytes[30+i]===v&&bytes[c+46+i]===v))throw invalid();
  let raw;
  try{raw=await collect(new Blob([bytes.subarray(30+NAME.length,c)]).stream().pipeThrough(new DecompressionStream('deflate-raw')),size);}
  catch{throw invalid();}
  if(raw.length!==size||crc(raw)!==checksum)throw invalid();
  try{
   const value=JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(raw));
   if(!value||typeof value!=='object'||Array.isArray(value))throw invalid();
   return value;
  }catch{throw invalid();}
 }
 function toBase64(bytes){
  let s='';for(let i=0;i<bytes.length;i+=32768)s+=String.fromCharCode(...bytes.subarray(i,i+32768));
  return btoa(s);
 }
 function fromBase64(text){
  if(typeof text!=='string'||text.length>Math.ceil((LIMIT+1024)/3)*4)throw invalid();
  try{
   const decoded=atob(text),bytes=new Uint8Array(decoded.length);
   for(let i=0;i<bytes.length;i++)bytes[i]=decoded.charCodeAt(i);
   return bytes;
  }catch{throw invalid();}
 }
 return {encode,decode,toBase64,fromBase64};
})();
