async function (spec,index) {
  const parse=r=>{if(r?.structuredContent)return r.structuredContent;
    const t=r?.content?.find(x=>x.type==='text')?.text;
    try{return JSON.parse(t)}catch{return {raw:t??r}}};
  const offset=index*spec.chunk,length=Math.min(spec.chunk,spec.bytes-offset);
  if(length<=0)throw Error('invalid_chunk_index');
  const py='import base64; p='+JSON.stringify(spec.remote)+
    '; f=open(p,"rb"); f.seek('+offset+'); b=f.read('+length+
    '); assert len(b)=='+length+'; print(base64.b64encode(b).decode())';
  const quote=s=>"'"+s.replace(/'/g,"'\\''")+"'";
  let r=parse(await tools.mcp__codex_apps__dc_exec({cmd:'python3 -c '+quote(py),
    workdir:spec.workdir,yield_time_ms:1000,max_output_tokens:1000000}));
  let output=r.output||'';
  const initial_session=r.session_id??null;
  while(r.session_id && r.exit_code==null){
    r=parse(await tools.mcp__codex_apps__dc_interact({session_id:r.session_id,
      chars:'',yield_time_ms:1000,max_output_tokens:1000000}));
    output+=r.output||'';
  }
  if(r.exit_code!==0)throw Error('chunk_no_terminal_success:'+index);
  const data=output.trim();
  if(!/^[A-Za-z0-9+/]*={0,2}$/.test(data)||data.length!==4*Math.ceil(length/3))
    throw Error('chunk_size_or_encoding:'+index);
  const path=spec.local+'.part-'+String(index).padStart(3,'0')+'.b64';
  return {index,offset,bytes:length,base64_bytes:data.length,path,initial_session,data};
}
