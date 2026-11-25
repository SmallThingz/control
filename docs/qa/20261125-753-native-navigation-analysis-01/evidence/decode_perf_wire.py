import pathlib,json,hashlib,collections
R=pathlib.Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/native-cpu-753-normal-trace-v5-01')
O=R/'planck-native-analysis-01';T=R/'export/trace.pftrace';raw=T.read_bytes()
assert len(raw)==6320232 and hashlib.sha256(raw).hexdigest()=='2cf7ae6c604327f35c687b0a098b16a02d8c3d41e1c35e5b38a29403362c5d68'
def varint(b,i):
 v=0
 for shift in range(0,70,7):
  assert i<len(b),'truncated varint'
  c=b[i];i+=1;v|=(c&127)<<shift
  if c<128:return v,i
 raise ValueError('overlong varint')
def fields(b):
 i=0
 while i<len(b):
  start=i;key,i=varint(b,i);n,w=key>>3,key&7;assert n>0
  if w==0:v,i=varint(b,i)
  elif w==1:assert i+8<=len(b);v=b[i:i+8];i+=8
  elif w==2:
   size,i=varint(b,i);assert i+size<=len(b)
   v=b[i:i+size];i+=size
  elif w==5:assert i+4<=len(b);v=b[i:i+4];i+=4
  else:raise ValueError(('unsupported wire type',w))
  yield n,w,v,start,i
 assert i==len(b)
def values(fs,n):return [v for k,w,v,a,z in fs if k==n]
def one(fs,n):
 vs=values(fs,n);assert len(vs)<=1,('duplicate singular',n);return vs[0] if vs else None
reasons={0:'UNKNOWN',1:'READ_STAGE',2:'UNWIND_STAGE',3:'UNWIND_ENQUEUE',4:'NOT_IN_SCOPE'}
packets=0;records=[];groups=collections.Counter();fieldkeys=collections.Counter();compressed=0
with (O/'perf-wire-records.jsonl').open('x') as out:
 for n,w,p,start,end in fields(raw):
  assert n==1 and w==2,('unexpected root field',n,w)
  packets+=1;pf=list(fields(p))
  assert not values(pf,50),'compressed packet needs explicit decoder; do not silently omit'
  for perf in values(pf,66):
   sf=list(fields(perf));d={}
   for k,wt,v,a,z in sf:
    fieldkeys[(k,wt)]+=1
    d.setdefault(str(k),[]).append(v if isinstance(v,int) else {'hex':v.hex(),'bytes':len(v)})
   reason=one(sf,18);pid=one(sf,2);tid=one(sf,3)
   rec={'packet_ordinal':packets-1,'packet_trace_offset':start,'packet_trace_end':end,'timestamp':one(pf,8),'timestamp_clock_id':one(pf,58),'sequence_id':one(pf,10),'trusted_uid':one(pf,3),'trusted_pid':one(pf,79),'pid':pid,'tid':tid,'cpu':one(sf,1),'skip_reason':reason,'skip_reason_name':reasons.get(reason,'UNRECOGNIZED_OR_ABSENT'),'fields':d}
   records.append(rec);groups[(pid,tid,reason)]+=1
   out.write(json.dumps(rec,separators=(',',':'))+'\n')
summary={'trace_sha256':hashlib.sha256(raw).hexdigest(),'top_level_packets':packets,'compressed_packets':compressed,'perf_records':len(records),'reasons':dict(collections.Counter(r['skip_reason_name'] for r in records)),'target_pid':12032,'target_records':[r for r in records if r['pid']==12032],'groups':[{'pid':k[0],'tid':k[1],'reason':k[2],'reason_name':reasons.get(k[2],'UNRECOGNIZED_OR_ABSENT'),'count':v} for k,v in sorted(groups.items(),key=lambda x:repr(x[0]))],'field_occurrences':[{'field':k[0],'wire_type':k[1],'count':v} for k,v in sorted(fieldkeys.items())],'no_measured_inputs':False,'performance_acceptance':False,'source_urls':['https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/trace/trace.proto','https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/trace/trace_packet.proto','https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/trace/profiling/profile_packet.proto']}
assert hashlib.sha256(T.read_bytes()).hexdigest()==summary['trace_sha256']
data=json.loads((O/'rows.json').read_text())
stat=next(x['value'] for x in data['stats'] if x['name']=='perf_samples_skipped')
assert sum(r['skip_reason'] is not None for r in records)==stat
summary['v49_skipped_count_matches_raw']=True
(O/'wire-summary.json').write_text(json.dumps(summary,indent=2)+'\n')
print(json.dumps({**{k:v for k,v in summary.items() if k not in ['groups','target_records']},'target_record_count':len(summary['target_records']),'group_count':len(groups),'target_trace_process':[p for p in data['process'] if p['pid']==12032],'stderr':(O/'stderr').read_text()}))
