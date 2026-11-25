python3 -B - <<'PY'
from pathlib import Path
import hashlib,json,subprocess,time
b=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
a=b/'active-outline-full100-01';c=b/'lifecycle-diagnostic-86fb2372-v1/analyzer'
p=Path('/mnt/downloads/dev/ai/control/.tmp/outline-full100-analysis-prep-20261125-01')
def rec(path):
 s=path.stat();raw=path.read_bytes();t=path.stat();assert (s.st_ino,s.st_size,s.st_mtime_ns)==(t.st_ino,t.st_size,t.st_mtime_ns)
 return dict(path=str(path),bytes=len(raw),sha256=hashlib.sha256(raw).hexdigest())
def save(path,value):
 with path.open('x') as f:json.dump(value,f,indent=2,sort_keys=True);f.write('\n')
pins=json.loads((p/'code-manifest.json').read_text())
for n,pin in pins.items():
 r=rec(c/n);assert all(r[k]==pin[k] for k in ('bytes','sha256'))
source=rec(a/'instrument.stdout');assert source['bytes']==4252193 and source['sha256']=='50d81cdf1dacc2f536565a58864cd2d3f2bab001e215ffaf28e9457cdb711d67'
assert rec(a/'instrument.stderr')['bytes']==0
terminal=json.loads((a/'terminal.json').read_text());assert terminal['exit_code']==0 and terminal['errors']==[] and terminal['launch_consumed'] is True and terminal['outcome']=='known_shell_exit'
assert terminal['stdout_sha256']==source['sha256']
assert rec(a/'terminal.json')['sha256']=='a4114dfda80b64fe1ea0624d7811679c977d953a6c60ee3bd99ec788d222ae41'
assert rec(a/'root-postchecks.json')['sha256']=='b71b41f06a068c3759bd5ab6c1071474542fdffa9f00faab0c24b9bc73f2e73d'
post=json.loads((a/'root-postchecks.json').read_text())
assert post['terminal_sha256']==rec(a/'terminal.json')['sha256']
assert post['count']==len(post['checks'])==14 and all(v is True for v in post['checks'].values()) and post['after_observer_requires_no_qa_task_window_or_instrumentation'] is True
for side in ('before','after'):assert rec(a/(side+'.json'))['sha256']==post[side+'_sha256']
ad=json.loads((a/'admission.json').read_text())
assert ad['driver_sha256']=='bc09a164f05c3e7a901f786df08c5022256552c6189a013bea2bded24b95f38d'
assert ad['compatibility_receipt_sha256']=='cbf3bec717727176ee5784e7e31cdaf353e052bc09578cef486bc512598d5354'
assert ad['fit_sha256']==rec(a/'fit.json')['sha256']
assert ad['profile_sha256']==rec(a/'profile.json')['sha256']=='916caa80de7d0a00d00015e06258d6ac5218952b1f34f09dca6fc6b0ae38a62e'
params=json.loads((a/'invocation.json').read_text())['parameters']
binding=json.loads((p/'pending-binding.json').read_text())
assert all(params[k]==v for k,v in binding['expected_target_build'].items())
assert params['class']=='dev.aicore.app.phone.qa.ControlPhysicalPerfTest' and params['controlqa_mode']=='perf-active'
names=['instrument.stdout','instrument.stderr','terminal.json','root-postchecks.json','before.json','after.json','invocation.json','fit.json','admission.json','profile.json']
inputs=[rec(a/n) for n in names]
d=a/'export-inspection-01';d.mkdir(mode=0o700)
save(d/'root-inputs.json',inputs)
save(d/'root-authorization.json',dict(source='User authorizes exact one decode and strict inspect of terminal c73 full100',root_session_id=281474976710658,reported_terminal_chunk=8128,reported_exit_code=0,reported_drained=True,postchecks=rec(a/'root-postchecks.json'),reported_cleanup='14 scoped checks true; Reverb37175/activity49513882/windowf6274d6 restored; root postchecks explicitly report no owned QA task/window/instrumentation and no USB job/UI/profiler/restoration debt',lease_response=None,lease_structured_error_code=None,lease_release_success_claimed=False,actual_return_reported=True,actual_return_message_id=None,return_note='ROOT reports actual return just sent; exact message ID not supplied in authorization',no_raw_registry_preservation_claim=True,device_actions=False))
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
