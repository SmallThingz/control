from pathlib import Path
from collections import Counter,defaultdict
import json,hashlib,gzip,re,shutil,subprocess
O=Path(__file__).parent;D=json.loads((O/'rows.json').read_text());A=json.loads((O/'02-rows.json').read_text());S=json.loads((O/'summary.json').read_text());W=json.loads((O/'wire-summary.json').read_text())
def save(n,x):
 with (O/n).open('x') as f:f.write(json.dumps(x,indent=2)+'\n')
def desc(p):return {'path':str(p),'bytes':p.stat().st_size,'sha256':hashlib.sha256(p.read_bytes()).hexdigest()}
mp=Path('/mnt/downloads/dev/ai/control/.worktree/srgb-channel-qa-rd/.tmp/qa-build-srgb-channel-20261125/packet/mapping.txt.gz')
mb=mp.read_bytes();raw=gzip.decompress(mb)
assert hashlib.sha256(mb).hexdigest()=='ad78ba3c8d7947a160066ad6eae57948e0c83c22c539c8bc7dd484d8bab54999'
assert hashlib.sha256(raw).hexdigest()=='5d9d2bfe7d5ccd2135714a31baf73ddb2902b730a173fdc0ba34cd3d5835abf9'
F={x['id']:x for x in D['stack_profile_frame']};C={x['id']:x for x in D['stack_profile_callsite']};M={x['id']:x for x in D['stack_profile_mapping']};T={x['utid']:x for x in D['thread']}
wanted={f['name'].rpartition('.')[0] for f in F.values() if '.' in f['name']}
classes={};members=defaultdict(list);keep=False;block=None
for number,line in enumerate(raw.decode().splitlines(),1):
 if line and not line[0].isspace() and line.endswith(':') and ' -> ' in line:
  original,obfuscated=line[:-1].split(' -> ');keep=obfuscated in wanted;block=obfuscated
  if keep:classes[obfuscated]={'original_class':original,'line':number,'raw':line}
 elif keep and '(' in line and ' -> ' in line and not line.lstrip().startswith('#'):
  left,right=line.strip().rsplit(' -> ',1);m=re.search(r'([^\s:]+)\(',left)
  if m:members[block+'.'+right].append({'original_class':classes[block]['original_class'],'method':m.group(1),'raw':line,'line':number})
mangled=sorted({f['name'] for f in F.values() if f['name'].startswith('_Z')})
demangled={};tool=shutil.which('c++filt');tool_result=None
if tool:
 q=subprocess.run([tool],input='\n'.join(mangled)+'\n',capture_output=True,text=True)
 (O/'demangle.stdout').write_text(q.stdout);(O/'demangle.stderr').write_text(q.stderr)
 tool_result={'tool':desc(Path(tool)),'exit_code':q.returncode,'stdout':desc(O/'demangle.stdout'),'stderr':desc(O/'demangle.stderr')}
 if q.returncode==0:
  out=q.stdout.splitlines();assert len(out)==len(mangled);demangled=dict(zip(mangled,out))
resolved={}
for i,f in F.items():
 resolved[i]={**f,'mapping_row':M.get(f['mapping']),'demangled':demangled.get(f['name']),'java_name_candidates':members.get(f['name'],[])}
save('symbolization.json',{'mapping_gzip':desc(mp),'mapping_uncompressed_sha256':hashlib.sha256(raw).hexdigest(),'mapping_uncompressed_bytes':len(raw),'source_commit':S['target_source'],'method':'Exact class/member mapping candidates only. No line numbers in samples: preserve all inline/overload candidates, do not assert a unique source location. Native names originate in trace; demangling is spelling only, no external ELF validation.','demangler':tool_result,'selected_class_rows':classes,'frames':list(resolved.values())})
samples=[]
for s in D['perf_sample']:
 assert T[s['utid']]['upid']==127
 ids=[];c=s['callsite_id'];seen=set()
 while c is not None:
  assert c not in seen and c in C;seen.add(c);cs=C[c];ids.append(cs['frame_id']);assert cs['frame_id'] in F;c=cs['parent_id']
 windows=[];phases=[]
 for w in S['input_windows']:
  lo,hi=w['analytical_window_ns']
  if lo<=s['ts']<hi:windows.append(w['name'])
  event=w['selected_navigation_handler'];frame=w['first_following_doframe']
  if event['ts']<=s['ts']<event['ts']+event['dur']:phases.append(w['name']+':handler_time')
  if event['ts']+event['dur']<=s['ts']<frame['ts']:phases.append(w['name']+':post_handler_gap_time')
  if frame['ts']<=s['ts']<frame['ts']+frame['dur']:phases.append(w['name']+':first_doframe_time')
 states=[r for r in A['states'] if r['utid']==s['utid'] and r['dur']>=0 and r['ts']<=s['ts']<r['ts']+r['dur']]
 samples.append({**s,'thread':T[s['utid']],'frame_ids_leaf_to_root':ids,'analytical_windows':windows,'temporal_phases':phases,'state_rows_at_sample':states})
save('samples-resolved.json',samples)
assert len(samples)==70 and len(W['target_records'])==70
assert all(r['skip_reason'] is None for r in W['target_records'])
wire=[]
with (O/'perf-wire-records.jsonl').open() as f:
 for line in f:
  r=json.loads(line)
  if r['pid']==12032:wire.append(r)
assert len(wire)==70 and all(not r['skip_reason'] for r in wire)
assert all(S['processes'][0].get('upid') is not None for _ in [0])
def group(ss):
 leaf=Counter();inclusive=Counter();maps=Counter();unknown_leaf=0;unknown_any=0
 for s in ss:
  fs=[resolved[i] for i in s['frame_ids_leaf_to_root']]
  leaf[fs[0]['demangled'] or fs[0]['name'] or '<unnamed>']+=1
  maps[M[fs[0]['mapping']]['name']]+=1
  for n in set(f['demangled'] or f['name'] or '<unnamed>' for f in fs):inclusive[n]+=1
  unknown_leaf+=not bool(fs[0]['name']);unknown_any+=any(not f['name'] for f in fs)
 return {'samples':len(ss),'sample_ids':[s['id'] for s in ss],'unwind_errors':dict(Counter(s['unwind_error'] or '<none>' for s in ss)),'unnamed_leaf_samples':unknown_leaf,'unnamed_any_frame_samples':unknown_any,'leaf_name_counts':dict(leaf),'leaf_mapping_counts':dict(maps),'inclusive_name_counts_overlapping':dict(inclusive)}
groups={str(u):{'thread':T[u],**group([s for s in samples if s['utid']==u])} for u in sorted({s['utid'] for s in samples})}
intervals=[]
for w in S['input_windows']:
 ss=[s for s in samples if w['name'] in s['analytical_windows']]
 intervals.append({'name':w['name'],'bounds':w['analytical_window_ns'],'samples':len(ss),'by_thread':dict(Counter(s['thread']['name'] for s in ss)),'sample_ids':[s['id'] for s in ss],'handler_main_sample_ids':[s['id'] for s in ss if s['utid']==370 and w['name']+':handler_time' in s['temporal_phases']],'posthandler_main_sample_ids':[s['id'] for s in ss if s['utid']==370 and w['name']+':post_handler_gap_time' in s['temporal_phases']]})
out={'schema':'control-native753-sparse-stack-analysis-v1','acceptance':False,'trace':S['trace'],'source':S['target_source'],'app':json.loads((O/'identity-selection.json').read_text())['app'],'trace_span_ns':D['trace_bounds'][0]['end_ts']-D['trace_bounds'][0]['start_ts'],'sample_span_ns':[min(s['ts'] for s in samples),max(s['ts'] for s in samples)],'samples':len(samples),'all_samples_exact_target':True,'groups':groups,'intervals':intervals,'samples_outside_windows':[s['id'] for s in samples if not s['analytical_windows']],'wire_skip_reasons':W['reasons'],'raw_kernel_lost_field17_count':sum(x['count'] for x in W['field_occurrences'] if x['field']==17),'raw_producer_event_field19_count':sum(x['count'] for x in W['field_occurrences'] if x['field']==19),'all_mappings':len(M),'mappings_with_nonempty_build_id':sum(bool(m['build_id']) for m in M.values()),'external_elf_build_id_verified':False,'nonzero_errors_loss':[x for x in D['stats'] if x['value'] and x['severity'] in ['error','data_loss']],'limits':['70 sparse samples at configured100Hz are not full CPU percentages or sufficient for per-method duration estimates.','Inclusive stack counts overlap; native CPU stacks are not GPU execution timings.','Counter values are cumulative per-CPU clock readings; not used as per-sample weights or target CPU time.','One invalid_map remains, and unnamed frames/build-ID gaps prevent full attribution.','Trace-reported build IDs/names retained; matching external ELF symbol binaries not provided/validated.','Trace clock6 and /proc/uptime bracket alignment is conditional on same root-reported boot; machine null.','17main samples include handler, posted callback, drawing and observer atrace work. No automatic attribution to product-only work.','Native sampler active: no causal comparison with ordinary-only prior trace.','Trace process end_ts null is not exit evidence; before/after PID UID birth exact, sample lifetime inside capture.','All43,522 NOT_IN_SCOPE raw skips outside target preserved; not labeled target data loss. no_flush/DISCARD warnings are still present.']}
save('native-summary.json',out)
print(json.dumps({'summary':desc(O/'native-summary.json'),'groups':[{k:v for k,v in g.items() if k in ['thread','samples','unwind_errors','unnamed_leaf_samples','leaf_mapping_counts']} for g in groups.values()],'intervals':intervals,'outside':out['samples_outside_windows'],'build_ids':out['mappings_with_nonempty_build_id']}))
for s in samples:
 if s['utid']!=370:continue
 names=[]
 for i in s['frame_ids_leaf_to_root'][:40]:
  f=resolved[i]
  if f['java_name_candidates']:
   names.append({'raw':f['name'],'candidates':list(dict.fromkeys(c['original_class']+'.'+c['method'] for c in f['java_name_candidates']))})
 print('MAIN_RESOLVED',s['id'],s['temporal_phases'],json.dumps(names[:12]))
