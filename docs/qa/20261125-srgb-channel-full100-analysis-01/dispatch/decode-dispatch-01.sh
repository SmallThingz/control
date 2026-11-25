python3 -B - <<'PY'
from pathlib import Path
import hashlib,json,subprocess,time
b=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
a=b/'active-srgb-channel-full100-01';c=b/'lifecycle-diagnostic-86fb2372-v1/analyzer'
p=Path('/mnt/downloads/dev/ai/control/.tmp/srgb-channel-full100-analysis-prep-20261125-01')
def rec(path):
 s=path.stat();raw=path.read_bytes();t=path.stat();assert (s.st_ino,s.st_size,s.st_mtime_ns)==(t.st_ino,t.st_size,t.st_mtime_ns)
 return dict(path=str(path),bytes=len(raw),sha256=hashlib.sha256(raw).hexdigest())
def save(path,value):
 with path.open('x') as f:json.dump(value,f,indent=2,sort_keys=True);f.write('\n')
pins=json.loads((p/'code-manifest.json').read_text())
for n,pin in pins.items():
 r=rec(c/n);assert all(r[k]==pin[k] for k in ('bytes','sha256'))
source=rec(a/'instrument.stdout');assert source['bytes']==4252709 and source['sha256']=='013d7090e4adad168a83c5a36cd12ae55530b70a4b7832157900cdf87d0bd71b'
assert rec(a/'instrument.stderr')['bytes']==0
terminal=json.loads((a/'terminal.json').read_text());assert terminal['exit_code']==0 and terminal['errors']==[] and terminal['launch_consumed'] is True and terminal['outcome']=='known_shell_exit'
assert terminal['stdout_sha256']==source['sha256']
assert rec(a/'terminal.json')['sha256']=='87876278ec9d5c22a8601c9a1bd553d0aaa93bc242b7c5732849e1642cf13d0f'
assert rec(a/'root-postchecks.json')['sha256']=='aecc963c7fd2cc3ef1dd144ce17a39d0f3c88e8ff144c1ac7e1f4c394f5ed605'
post=json.loads((a/'root-postchecks.json').read_text())
assert post['terminal_sha256']==rec(a/'terminal.json')['sha256']
assert post['count']==len(post['checks'])==14 and all(v is True for v in post['checks'].values()) and post['owned_instrumentation_and_task_absent'] is True
for side in ('before','after'):assert rec(a/(side+'.json'))['sha256']==post[side+'_sha256']
ad=json.loads((a/'admission.json').read_text())
assert ad['driver_sha256']=='610399b5b9a6b2eb04acb1d0e084ea1d9e8b77f2276702c7b8ab8bca76de1774'
assert ad['compatibility_receipt_sha256']=='66c42de0e6f0f675402f76abd4ede47bc6b7af08dd20768dfa04501baaaea153'
assert ad['fit_sha256']==rec(a/'fit.json')['sha256']
assert ad['profile_sha256']==rec(a/'profile.json')['sha256']=='1b36629e9c5e30fec02b3633be6f69dc117305f57edb4c2ace6b9d3677c098d4'
params=json.loads((a/'invocation.json').read_text())['parameters']
binding=json.loads((p/'pending-binding.json').read_text())
assert all(params[k]==v for k,v in binding['expected_target_build'].items())
assert params['class']=='dev.aicore.app.phone.qa.ControlPhysicalPerfTest' and params['controlqa_mode']=='perf-active'
names=['instrument.stdout','instrument.stderr','terminal.json','root-postchecks.json','before.json','after.json','invocation.json','fit.json','admission.json','profile.json']
inputs=[rec(a/n) for n in names]
d=a/'export-inspection-01';d.mkdir(mode=0o700)
save(d/'root-inputs.json',inputs)
save(d/'root-authorization.json',dict(source='User report authorizing closed host analysis',reported_terminal_chunk=7691,reported_exit_code=0,reported_drained=True,postchecks=rec(a/'root-postchecks.json'),reported_cleanup='Exact Reverb37175/activity49513882/windowa5de599 restored; no USB UI/job/profiler/restoration debt',lease_release='Lease is absent, expired or belongs to another claimant',yield_report='ROOT actual return message25489; separate from lease response; no released:true or structured error-code claim',no_raw_registry_preservation_claim=True,device_actions=False))
argv=['/usr/bin/python3','-B',str(c/'retrieve.py'),str(a/'instrument.stdout'),str(d)]
save(d/'invocation.json',dict(argv=argv,source_before=source,decoder=rec(c/'retrieve.py'),expected_invocations=1,device_actions=False,started_wall_ns=time.time_ns(),root_check_count=14,root_postchecks=rec(a/'root-postchecks.json')))
with (d/'invocation.stdout').open('xb') as out,(d/'invocation.stderr').open('xb') as err:
 result=subprocess.run(argv,stdout=out,stderr=err)
after=[rec(a/n) for n in names]
save(d/'terminal.json',dict(exit_code=result.returncode,source_after=rec(a/'instrument.stdout'),inputs_unchanged=after==inputs,decoder_invocations=1,ended_wall_ns=time.time_ns(),stdout=rec(d/'invocation.stdout'),stderr=rec(d/'invocation.stderr')))
print('DECODE_EXIT',result.returncode,flush=True)
print((d/'invocation.stdout').read_text(),flush=True)
print((d/'invocation.stderr').read_text(),flush=True)
assert result.returncode==0 and after==inputs
PY
