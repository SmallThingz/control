python3 -B - <<'PY'
from pathlib import Path
import hashlib,json,subprocess,time
b=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
a=b/'active-hidden-controller-full100-01';c=b/'lifecycle-diagnostic-86fb2372-v1/analyzer'
p=Path('/mnt/downloads/dev/ai/control/.tmp/hidden-controller-full100-analysis-prep-20261125-01')
def rec(path):
 s=path.stat();raw=path.read_bytes();t=path.stat();assert (s.st_ino,s.st_size,s.st_mtime_ns)==(t.st_ino,t.st_size,t.st_mtime_ns)
 return dict(path=str(path),bytes=len(raw),sha256=hashlib.sha256(raw).hexdigest())
def save(path,value):
 with path.open('x') as f:json.dump(value,f,indent=2,sort_keys=True);f.write('\n')
pins=json.loads((p/'code-manifest.json').read_text())
for n,pin in pins.items():
 r=rec(c/n);assert all(r[k]==pin[k] for k in ('bytes','sha256'))
source=rec(a/'instrument.stdout');assert source['bytes']==4255169 and source['sha256']=='1cb02af98b2ccfca2855199cd2675bcb074d724f0ee781e9e40d6da253f79e18'
assert rec(a/'instrument.stderr')['bytes']==0
terminal=json.loads((a/'terminal.json').read_text());assert terminal['exit_code']==0 and terminal['errors']==[] and terminal['launch_consumed'] is True and terminal['outcome']=='known_shell_exit'
assert terminal['stdout_sha256']==source['sha256']
assert rec(a/'root-postchecks-expanded.json')['sha256']=='cc71df2595d0113edeafd3f79ccddaf9b7a8c85697661e8e7fd896f75a897a34'
post=json.loads((a/'root-postchecks-expanded.json').read_text())
assert post['check_count']==len(post['checks'])==14 and all(v is True for v in post['checks'].values()) and post['passed'] is True
for side in ('before','after'):assert rec(a/(side+'.json'))['sha256']==post[side+'_sha256']
ad=json.loads((a/'admission.json').read_text())
assert ad['driver_sha256']=='8c0007a86f9d1ffc828ad5978c703fdfe15cd963964a1e52b699c23c40012289'
assert ad['compatibility_receipt_sha256']=='2853567dd4ecf5f32df4cbbf78894384f0026dc8464e6c52ded2f582401dd5b8'
assert ad['fit_sha256']==rec(a/'fit.json')['sha256']
assert ad['profile_sha256']==rec(a/'profile.json')['sha256']=='e41f018158a608b1c09c8ef3be9b2248432670650f20f027ef9c80a6d2bb221d'
params=json.loads((a/'invocation.json').read_text())['parameters']
binding=json.loads((p/'pending-binding.json').read_text())
assert all(params[k]==v for k,v in binding['expected_target_build'].items())
assert params['class']=='dev.aicore.app.phone.qa.ControlPhysicalPerfTest' and params['controlqa_mode']=='perf-active'
names=['instrument.stdout','instrument.stderr','terminal.json','root-postchecks-expanded.json','before.json','after.json','invocation.json','fit.json','admission.json','profile.json']
inputs=[rec(a/n) for n in names]
d=a/'export-inspection-01';d.mkdir(mode=0o700)
save(d/'root-inputs.json',inputs)
save(d/'root-authorization.json',dict(source='User report authorizing closed host analysis',root_session_id=281474976710657,reported_terminal_chunk=7054,reported_exit_code=0,reported_drained=True,postchecks=rec(a/'root-postchecks-expanded.json'),reported_cleanup='Exact Reverb37175/activity49513882/window94c2496 restored; no USB UI/job/profiler/restoration debt',lease_release='ROOT reports lease080d4 release INVALID_ARGUMENT because expired; not a successful release',yield_report='ROOT reports fresh phone-yield message sent; exact topic message ID not supplied',no_raw_registry_preservation_claim=True,device_actions=False))
argv=['/usr/bin/python3','-B',str(c/'retrieve.py'),str(a/'instrument.stdout'),str(d)]
save(d/'invocation.json',dict(argv=argv,source_before=source,decoder=rec(c/'retrieve.py'),expected_invocations=1,device_actions=False,started_wall_ns=time.time_ns(),root_check_count=14,root_postchecks=rec(a/'root-postchecks-expanded.json')))
with (d/'invocation.stdout').open('xb') as out,(d/'invocation.stderr').open('xb') as err:
 result=subprocess.run(argv,stdout=out,stderr=err)
after=[rec(a/n) for n in names]
save(d/'terminal.json',dict(exit_code=result.returncode,source_after=rec(a/'instrument.stdout'),inputs_unchanged=after==inputs,decoder_invocations=1,ended_wall_ns=time.time_ns(),stdout=rec(d/'invocation.stdout'),stderr=rec(d/'invocation.stderr')))
print('DECODE_EXIT',result.returncode,flush=True)
print((d/'invocation.stdout').read_text(),flush=True)
print((d/'invocation.stderr').read_text(),flush=True)
assert result.returncode==0 and after==inputs
PY
