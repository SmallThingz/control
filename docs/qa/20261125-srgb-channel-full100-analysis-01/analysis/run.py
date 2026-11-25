from pathlib import Path
import collections, datetime, hashlib, json, os, sys
E=Path(__file__).resolve().parent
A=E.parent
B=A.parent
C=B/'lifecycle-diagnostic-86fb2372-v1/analyzer'
D=A/'export-inspection-01/control-perf-export-9a8b9v48'
OLD=B/'active-hidden-controller-full100-01/strict-analysis-hidden-controller-c790-01/strict-attempt.json'
sys.dont_write_bytecode=True
sys.path.insert(0,str(C))
def rec(p):
 p=Path(p); a=p.stat(); raw=p.read_bytes(); b=p.stat()
 assert (a.st_ino,a.st_size,a.st_mtime_ns)==(b.st_ino,b.st_size,b.st_mtime_ns)
 return dict(path=str(p),bytes=len(raw),sha256=hashlib.sha256(raw).hexdigest())
def save(name,value):
 with (E/name).open('x') as f:
  json.dump(value,f,indent=2,sort_keys=True,allow_nan=False); f.write('\n'); f.flush(); os.fsync(f.fileno())
pins=json.loads((E/'code-manifest.json').read_text())
for name,pin in pins.items():
 actual=rec(C/name); assert all(actual[k]==pin[k] for k in ('bytes','sha256'))
assert rec(A/'instrument.stdout')['sha256']=='013d7090e4adad168a83c5a36cd12ae55530b70a4b7832157900cdf87d0bd71b'
assert rec(D/'retrieval.json')['sha256']=='fb40e315aef8122db4c9ad7122be1b8018f1d2a24fee6c4a288264968c786d98'
assert rec(OLD)['sha256']=='447ca1eea4841fee824a26ac59372e058e0d25e02b2577692978d69ab29e5d65'
receipt=json.loads((D/'retrieval.json').read_text())
exports={name:rec(D/name) for name in receipt['files']}
assert len(exports)==5
for name,actual in exports.items():
 assert all(actual[k]==receipt['files'][name][k] for k in ('bytes','sha256'))
inputs=[A/'instrument.stdout',A/'instrument.stderr',A/'terminal.json',D/'retrieval.json',OLD]
inputs += [D/name for name in receipt['files']]+[C/name for name in pins]+[E/'run.py',E/'code-manifest.json']
before=[rec(p) for p in inputs]
attempt=dict(id='active-srgb-channel-full100-01',mode='perf-active',failures=[],
 transcript=dict(path=str((A/'instrument.stdout').relative_to(B)),sha256=rec(A/'instrument.stdout')['sha256']),
 retrieval=dict(path=str((D/'retrieval.json').relative_to(B)),sha256=rec(D/'retrieval.json')['sha256']))
build=dict(controlqa_app_sha256='d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f',
 controlqa_test_sha256='06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c',
 controlqa_source_revision='7530138778fd37429fe5d9f00834b32426edfd2e',
 controlqa_library_revision='7e4b0c382d255d4251e60c81306c35a2eeb1977d')
profile=dict(path=str((C/'usb-v4-lifecycle-observer-profile.json').relative_to(B)),
 sha256='a4fdcda144d9fb2689fc374631ef62baa96829a1df9c200cfc3da6b080cb64a9')
save('inputs-before.json',before)
save('invocation.json',dict(function='analyze_recordings.inspect_attempt',attempt=attempt,expected_target_build=build,
 evidence_root=str(B),data_kind='android_capture',intended_geometry='1000x1600@0',observer_profile=profile,
 expected_invocation_count=1,device_actions=False,campaign_fields_added=False,
 started=datetime.datetime.now(datetime.timezone.utc).isoformat(),script=rec(E/'run.py')))
import analyze_recordings as ar
strict,blocks=ar.inspect_attempt(attempt,build,B,'android_capture','1000x1600@0',observer_profile=profile)
save('strict-attempt.json',strict)
rows=[json.loads(line) for line in (D/'records.jsonl').read_text().splitlines()]
frames=[r for r in rows if r.get('type')=='frame']
ids=collections.Counter((r['window_id'],r['metrics'].get('vsync_id')) for r in frames if type(r['metrics'].get('vsync_id')) is int and r['metrics']['vsync_id']>=0)
frame_identity=dict(callbacks=len(frames),unknown_ids=sum(type(r['metrics'].get('vsync_id')) is not int or r['metrics']['vsync_id']<0 for r in frames),
 duplicate_callbacks_beyond_first=sum(v-1 for v in ids.values()),repeated_nonnegative_ids=sum(v>1 for v in ids.values()),
 unattributed_callbacks=sum(r.get('run_id') is None for r in frames),dropped_sum=sum(r['dropped_since_last_callback'] for r in frames),deduplication='none')
old=json.loads(OLD.read_text())
comparison={}
for name in ar.ACTIVE:
 if name not in strict['blocks']: continue
 new= strict['blocks'][name]; prev=old['blocks'][name]
 fields=('frames','non_first_draw_frames','overrun_p95_ms','overrun_p99_ms','missed_fraction','cpu_ms','seconds','sampled_peak_pss_kib','last20_median_pss_kib')
 comparison[name]={'old_hidden_controller_06':{k:prev.get(k) for k in fields},'new_srgb_channel_06':{k:new.get(k) for k in fields},
  'p95_delta_ms':new['overrun_p95_ms']-prev['overrun_p95_ms'],
  'old_cpu_ms_per_cycle':prev['fixed_work']['cpu_ms_per_completed_cycle'],
  'new_cpu_ms_per_cycle':new['fixed_work']['cpu_ms_per_completed_cycle'],
  'fixed_work':new['fixed_work']}
hz=strict.get('recorded_config',{}).get('reported_hz')
limits={'p95_limit_ms':0,'p99_limit_ms':1000/hz if hz else None,'origin':'unchanged analyze_recordings.compare_block frame_overrun rule; descriptive single attempt only'}
absolute={}
for name in ar.ACTIVE:
 block=strict['blocks'].get(name)
 if block and block.get('overrun_p95_ms') is not None:
  absolute[name]=dict(p95_ms=block['overrun_p95_ms'],p99_ms=block['overrun_p99_ms'],
   p95_within=block['overrun_p95_ms']<=0,p99_within=block['overrun_p99_ms']<=limits['p99_limit_ms'],
   observed_budget='within' if block['overrun_p95_ms']<=0 and block['overrun_p99_ms']<=limits['p99_limit_ms'] else 'exceeds')
after=[rec(p) for p in inputs];save('inputs-after.json',after);assert before==after
junit=[line.strip() for line in (A/'instrument.stdout').read_text().splitlines() if line.startswith('Time: ') or line.startswith('OK (')]
result=dict(schema='control-usb-srgb-channel-full100-diagnostic-analysis-v1',purpose='single_attempt_diagnostic_not_campaign',
 source_transcript=rec(A/'instrument.stdout'),terminal=rec(A/'terminal.json'),retrieval=rec(D/'retrieval.json'),exports=exports,
 strict_report=rec(E/'strict-attempt.json'),old_strict_report=rec(OLD),observer_profile=profile,
 invocation=rec(E/'invocation.json'),inputs_before=rec(E/'inputs-before.json'),inputs_after=rec(E/'inputs-after.json'),
 code_manifest=rec(E/'code-manifest.json'),script=rec(E/'run.py'),all_inputs_unchanged=True,
 issues=strict['issues'],failures=strict['failures'],strict_structural_clean=not strict['issues'] and not strict['failures'],
 qualification=strict['qualification'],junit_lines=junit,junit_and_final_cleanup=strict.get('junit_and_final_cleanup'),
 retrieval_complete=strict.get('retrieval_complete'),recorder_counts=strict.get('recorder_counts'),
 recorder_losses_all_zero=all(strict.get('recorder_counts',{}).get(k)==0 for k in ar.LOSSES),
 raw_counts=dict(collections.Counter(r['type'] for r in rows)),frame_identity=frame_identity,
 workload_counts=strict.get('workload_counts'),blocks=strict['blocks'],recorded_config=strict.get('recorded_config'),
 absolute_frame_budget_limits=limits,absolute_frame_budget_observations=absolute,old_new_descriptive_comparison=comparison,
 comparison_limits='Unpaired different-app single diagnostics with the same observer; includes observer and scheduling cost. No isolated sRGB-channel effect or paired baseline/campaign attribution.',
 decode_invocations_in_attempt=1,inspect_attempt_invocations=1,device_actions=False,trace=False,
 campaign_slots=0,paired_performance_acceptance=False,physical_performance_acceptance=False,production_acceptance=False)
save('result.json',result)
print(json.dumps(dict(result=rec(E/'result.json'),strict=rec(E/'strict-attempt.json'),issues=strict['issues'],failures=strict['failures'],
 counts=result['recorder_counts'],identity=frame_identity,absolute=absolute,comparison=comparison,junit=junit,all_inputs_unchanged=True),sort_keys=True))
