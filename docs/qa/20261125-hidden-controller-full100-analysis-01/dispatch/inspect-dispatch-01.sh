python3 -B - <<'PY'
from pathlib import Path
import hashlib,json,subprocess,time
b=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
a=b/'active-hidden-controller-full100-01'
p=Path('/mnt/downloads/dev/ai/control/.tmp/hidden-controller-full100-analysis-prep-20261125-01')
d=a/'export-inspection-01/control-perf-export-tqe6vsz8'
def rec(path):
 s=path.stat();raw=path.read_bytes();t=path.stat();assert (s.st_ino,s.st_size,s.st_mtime_ns)==(t.st_ino,t.st_size,t.st_mtime_ns)
 return dict(path=str(path),bytes=len(raw),sha256=hashlib.sha256(raw).hexdigest())
def save(path,value):
 with path.open('x') as f:json.dump(value,f,indent=2,sort_keys=True);f.write('\n')
root_inputs=json.loads((a/'export-inspection-01/root-inputs.json').read_text())
assert all(rec(Path(row['path']))==row for row in root_inputs)
template=p/'run.py.pending';assert rec(template)['sha256']=='1b9d058beb1c8123bec3512d6230ea055e8c4ab828e13bfc351d9c3918e4a2ea'
guard=json.loads((p/'source-adaptation.json').read_text())['pending_guard']
text=template.read_text();assert text.startswith(guard);text=text[len(guard):]
substitutions={'__ROOT_CLOSED_STDOUT_SHA256__':'1cb02af98b2ccfca2855199cd2675bcb074d724f0ee781e9e40d6da253f79e18','__CANDIDATE_DECODED_RELATIVE_DIRECTORY__':str(d.relative_to(a)),'__CANDIDATE_RETRIEVAL_SHA256__':rec(d/'retrieval.json')['sha256']}
for key,value in substitutions.items():assert text.count(key)==1;text=text.replace(key,value)
s=a/'strict-analysis-hidden-controller-c790-01';s.mkdir(mode=0o700)
with (s/'run.py').open('x') as f:f.write(text)
with (s/'code-manifest.json').open('xb') as f:f.write((p/'code-manifest.json').read_bytes())
save(s/'source-adaptation.json',dict(template=rec(template),guard_removed=guard,substitutions=substitutions,runnable=rec(s/'run.py'),metric_functions_modified=False))
save(s/'root-bindings.json',dict(inputs_before=root_inputs,root_authorization=rec(a/'export-inspection-01/root-authorization.json'),root_yield_report=dict(source='User follow-up',message_id=25311,lease_release='expired INVALID_ARGUMENT, not success',normal_trace='ROOT awaits AllDoc peer handback'),known_terminal=True,root_expanded_check_count=14,raw_registry_bytes_equal=False,device_actions=False))
argv=['/usr/bin/python3','-B',str(s/'run.py')]
save(s/'execution-invocation.json',dict(argv=argv,started_wall_ns=time.time_ns(),expected_invocations=1,device_actions=False))
with (s/'execution.stdout').open('xb') as out,(s/'execution.stderr').open('xb') as err:
 result=subprocess.run(argv,stdout=out,stderr=err)
after=[rec(Path(row['path'])) for row in root_inputs]
save(s/'execution-terminal.json',dict(exit_code=result.returncode,ended_wall_ns=time.time_ns(),stdout=rec(s/'execution.stdout'),stderr=rec(s/'execution.stderr'),root_inputs_unchanged=after==root_inputs,inspect_attempt_invocations=1))
print('INSPECT_EXIT',result.returncode,flush=True)
if result.returncode:
 print((s/'execution.stderr').read_text(),flush=True)
else:
 data=json.loads((s/'result.json').read_text())
 print(json.dumps({k:data[k] for k in ('absolute_frame_budget_limits','absolute_frame_budget_observations','workload_counts','raw_counts','qualification','issues','failures','junit_lines','recorder_counts','frame_identity','all_inputs_unchanged')}),flush=True)
 print(json.dumps(dict(result=rec(s/'result.json'),strict=rec(s/'strict-attempt.json'),retrieval=rec(d/'retrieval.json'),root_inputs_unchanged=after==root_inputs)),flush=True)
assert result.returncode==0 and after==root_inputs
PY
