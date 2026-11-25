from pathlib import Path
import base64,hashlib,json,os,tarfile
B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
A=B/'active-srgb-channel-full100-01'
S=A/'strict-analysis-srgb-channel-c790-01'
X=A/'export-inspection-01'
D=X/'control-perf-export-9a8b9v48'
P=Path('/mnt/downloads/dev/ai/control/.tmp/srgb-channel-full100-analysis-prep-20261125-01')
O=S/'public-archive'
def rec(p):
 p=Path(p);a=p.stat();b=p.read_bytes();z=p.stat()
 assert (a.st_ino,a.st_size,a.st_mtime_ns)==(z.st_ino,z.st_size,z.st_mtime_ns)
 return dict(path=str(p),bytes=len(b),sha256=hashlib.sha256(b).hexdigest())
def save(p,v):
 with p.open('x') as f:json.dump(v,f,indent=2,sort_keys=True);f.write('\n')
root_inputs=json.loads((X/'root-inputs.json').read_bytes())
assert all(rec(r['path'])==r for r in root_inputs)
assert json.loads((S/'inputs-before.json').read_bytes())==json.loads((S/'inputs-after.json').read_bytes())
r=json.loads((S/'result.json').read_bytes())
assert rec(S/'result.json')['sha256']=='cb8702129e1f34aba3efc31f9d85299e3cb3617b121798ea47f4957a64cf70bf'
assert rec(S/'strict-attempt.json')['sha256']=='79a4ddb07f3754746ecd626554804dedd9ef7ed3c7542bd8645e158b1fd2d61a'
assert json.loads((X/'terminal.json').read_bytes())['decoder_invocations']==1
assert json.loads((S/'execution-terminal.json').read_bytes())['inspect_attempt_invocations']==1
mapping={}
for n in ['profile.json','fit.json','admission.json','invocation.json','probe.unknown.json','probe.terminal.json','instrument.unknown.json','launch.unknown.json','launch.terminal.json','terminal.json','root-postchecks.json']:
 mapping['receipts/'+n]=A/n
for n in ['invocation.json','invocation.stdout','invocation.stderr','terminal.json','root-inputs.json','root-authorization.json']:
 mapping['decode/'+n]=X/n
mapping['decode/retrieval.json']=D/'retrieval.json'
for f in sorted(S.iterdir()):
 if f.is_file() and f.name!='strict-attempt.json':mapping['analysis/'+f.name]=f
for n in ['decode-dispatch-01.sh','inspect-dispatch-01.sh','archive-public.py']:mapping['dispatch/'+n]=P/n
for n in ['run.py.pending','source-adaptation.json','pending-binding.json']:mapping['preparation/'+n]=P/n
files=[dict(relative_path=n,**rec(p)) for n,p in mapping.items()]
rd_only=[rec(A/n) for n in ['instrument.stdout','instrument.stderr','before.json','after.json','pre-dispatch.json']]
rd_only+=[rec(S/'strict-attempt.json')]+[rec(D/n) for n in json.loads((D/'retrieval.json').read_bytes())['files']]
manifest=dict(schema='control-usb-full100-public-analysis-transfer-v1',attempt=str(A),files=files,retained_RD_only=rd_only,
 decoder_invocations=1,inspect_attempt_invocations=1,unattributed_callbacks_retained=2,frames_retained=2874,frame_reassignment=False,deduplication=False,
 raw_registry_bytes_equal=False,root_postchecks=14,root_actual_return_message=25489,
 lease_response_literal='Lease is absent, expired or belongs to another claimant',lease_structured_error_code=None,lease_released_true_claimed=False,
 device_actions=False,metric_functions_modified=False,analysis_rerun=False,qualification=r['qualification'])
O.mkdir(mode=0o700,exist_ok=False)
save(O/'transfer-manifest.json',manifest)
archive=O/'public-analysis.tar.gz'
with tarfile.open(archive,'w:gz') as tf:
 for n,p in mapping.items():tf.add(p,arcname=n,recursive=False)
 tf.add(O/'transfer-manifest.json',arcname='transfer-manifest.json',recursive=False)
assert all(rec(row['path'])=={k:v for k,v in row.items() if k!='relative_path'} for row in files)
assert all(rec(row['path'])==row for row in rd_only)
assert all(rec(row['path'])==row for row in root_inputs)
receipt=dict(**rec(archive),members=len(files)+1,manifest_sha256=rec(O/'transfer-manifest.json')['sha256'],original_text_files=len(files),original_text_bytes=sum(row['bytes'] for row in files))
save(O/'archive-receipt.json',receipt)
print(json.dumps(receipt,sort_keys=True))
