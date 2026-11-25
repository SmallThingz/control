from pathlib import Path
import hashlib,json,shutil,gzip,subprocess
root=Path('/mnt/downloads/dev/ai/control')
dest=root/'.tmp/observer06-outline-host-review-20261125-01'
dest.mkdir(mode=0o700,exist_ok=False)
old=root/'.tmp/observer06-srgb-channel-host-review-20261125-01/review-01'
build=root/'.worktree/outline-coherence-qa-rd/.tmp/qa-build-outline-coherence-20261125';pack=build/'packet'
def sha(p):return hashlib.sha256(Path(p).read_bytes()).hexdigest()
def rec(p):return dict(path=str(p),bytes=p.stat().st_size,sha256=sha(p))
def save(p,v):
 with p.open('x') as f:json.dump(v,f,indent=2,sort_keys=True);f.write('\n')
hp=build/'qa-signing-handoff.json';assert sha(hp)=='82e5eac9f3522ade8565d51c7aa68f1ccdef3cb6d29a5727fb4dce9915d9f043'
h=json.loads(hp.read_text());cp=build/'completed-handoff.json';assert sha(cp)=='d3801c752051c4dcae2088437d432542d8d2f9070aeb11196950c503080fc2b4'
complete=json.loads(cp.read_text())
assert h['source_commit']==complete['source_commit']=='c73aef34ddfb4e1be5cac5e36cd4a0a62b79460f'
assert h['library_commit']==complete['library_commit']=='40b5aaf710af213eee30a5b2da619ee18d1e5da7'
assert h['signed_apk']==complete['signed_apk'] and h['signed_apk']['sha256']=='3cb65a6924f157a7dd09143d97bb2d705aaa21df77b7693bb1f62aaee640fd78' and h['signed_apk']['bytes']==34552153
rows={}
def verify(v,label):
 if isinstance(v,dict):
  if {'path','bytes','sha256'}<=set(v):
   p=Path(v['path']);assert p.stat().st_size==v['bytes'] and sha(p)==v['sha256'],label;rows[label]=rec(p)
  else:
   for k,x in v.items():verify(x,label+'/'+k)
verify(h,'sealed-QA')
capture=json.loads(Path(h['capture']['path']).read_text())
mp=pack/'transfer-manifest.json';assert sha(mp)==capture['raw_transfer_manifest_sha256']=='27b4190a84da9e6a00b1d35466d5ed9946eccd7fc88c5ba3cceed815ad136d95'
m=json.loads(mp.read_text());assert m['source_commit']==h['source_commit'] and m['library_commit']==h['library_commit'] and m['run_binding']==capture['run_binding']
for n,row in m['files'].items():
 p=pack/n;assert p.stat().st_size==row['bytes'] and sha(p)==row['sha256'],n;rows['packet/'+n]=rec(p)
assert sha(pack/'snapshot.json')==capture['snapshot_sha256']==h['snapshot']['sha256']
for k in ('mapping','configuration'):assert hashlib.sha256(gzip.decompress((pack/(k+'.txt.gz')).read_bytes())).hexdigest()==capture['run_binding'][k+'_sha256']
sign=json.loads(Path(h['signing']['signing-receipt.json']['path']).read_text())
assert sign['source_revision']==h['source_commit'] and sign['library_revision']==h['library_commit']
assert sign['signed_sha256']==h['signed_apk']['sha256'] and sign['signed_bytes']==34552153
assert sign['unsigned_payload_entries_unchanged'] and sign['zipalign_16k_pass'] and sign['certificate_sha256']=='52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654'
freeze=json.loads((pack/'source-freeze.json').read_text())
assert freeze['source_commit']==h['source_commit'] and freeze['parent_commit']=='7530138778fd37429fe5d9f00834b32426edfd2e' and freeze['library_commit']==h['library_commit']
assert capture['run_binding']['source_before_sha256']==capture['run_binding']['source_after_sha256']==sha(pack/'source-hashes.json')==sha(pack/'source-hashes-end.json')
for src,n in [(hp,'qa-signing-handoff.json'),(cp,'completed-handoff.json'),(mp,'producer-transfer-manifest.json')]:shutil.copyfile(src,dest/n)
save(dest/'sealed-inputs.json',dict(handoff=rec(hp),completed_handoff=rec(cp),verified=rows,scope='Sealed QA byte identities; release/fixture/runtime acceptance not inferred',device_actions=False,build_actions=False))
review=dest/'review-01';review.mkdir(mode=0o700);(review/'typed').mkdir()
pins={'qa_shared_abi.py':'e9570ca724a373df5f9e543cbbe51b2db7e82a90ca5968ecc208fba4d1318203','review.py':'5cac4d25d3a7af2b6d075852f3e9b4d161fe4c2f1a26eac444a0d63ee2ef4411','typed/typed_review.py':'ef8f1622ec1bdd4d8872152dc2c84283e840ef5507f61b6149c78e9065c97fd5','typed/omission_structure.py':'e01acfde2e553e699d1eb3bc69c29e0fc8d31769e2053762ca5dd8321a129d89','reconcile-flags.py':'919744fceb1597e51151909be6f7ebde6239544242751cc543d8b217dbfeb119'}
for n,s in pins.items():assert sha(old/n)==s;shutil.copyfile(old/n,review/n)
source=old/'review-spacing.py';assert sha(source)=='ac533d40940c1c3a58bd865a12b79ed6486e0ac3b246fdd7b1fba62515c6ec93'
changes=[
['.worktree/srgb-channel-qa-rd/.tmp/qa-build-srgb-channel-20261125','.worktree/outline-coherence-qa-rd/.tmp/qa-build-outline-coherence-20261125'],
['d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f',h['signed_apk']['sha256']],
['ad78ba3c8d7947a160066ad6eae57948e0c83c22c539c8bc7dd484d8bab54999',m['files']['mapping.txt.gz']['sha256']],
['f3ca80d8ffca595b1c655cc14bc613955436fe555e5f1ea6c08a070031bf4d15',m['files']['configuration.txt.gz']['sha256']],
['5d9d2bfe7d5ccd2135714a31baf73ddb2902b730a173fdc0ba34cd3d5835abf9',capture['run_binding']['mapping_sha256']],
['b52c49a0a8796c409bfa2a4eaca36ee2852e48decb6343e1c6d8d5de3377e8d5',capture['run_binding']['configuration_sha256']],
['12b15898aad6108318c90057f6b9c9f2a984e45a4ac652cae886c749f47225b9',m['files']['source-hashes.json']['sha256']],
['708086546ba350f9a6a65dafce1e68969c27b03de8fe82e908a1ad71e63fd98e',m['files']['resolved-model/final-shared-jar-proof.json']['sha256']]]
text=source.read_text()
for a,b in changes:assert text.count(a)==1,(a,text.count(a));text=text.replace(a,b)
(review/'review-spacing.py').write_text(text)
save(dest/'source-adaptation.json',dict(original=rec(source),new=rec(review/'review-spacing.py'),literal_replacements=changes,unchanged_modules=pins,algorithms_unchanged=True))
commands=[('link',['/usr/bin/python3','-B',str(review/'qa_shared_abi.py'),'check','--app-apk',h['signed_apk']['path'],'--test-apk',str(root/'.worktree/usb-composite-observer-rd/.tmp/usb-composite-observer-20261124/artifacts/control-usb-observer-signed.apk'),'--android-jar','/home/a/.android/sdk/platforms/android-37.0/android.jar','--output',str(dest/'spacing-link.json')]),('identity',['/usr/bin/python3','-B',str(review/'review-spacing.py')]),('reconcile',['/usr/bin/python3','-B',str(review/'reconcile-flags.py')])]
save(dest/'commands.json',commands)
term=[]
for name,argv in commands:
 base=dest if name=='link' else review
 with (base/(name+'.stdout')).open('xb') as o,(base/(name+'.stderr')).open('xb') as e:c=subprocess.run(argv,stdout=o,stderr=e,cwd=review)
 (base/(name+'.exit')).write_text(str(c.returncode)+'\n');term.append(dict(name=name,exit_code=c.returncode))
 print(name,c.returncode,flush=True)
 if name=='link':assert c.returncode==0
 if name=='identity':assert c.returncode in (0,1) and (review/'identity.json').exists()
 if name=='reconcile':assert c.returncode in (0,1) and (review/'compatibility.json').exists()
save(dest/'review-pipeline-terminal.json',term)
for n in ['identity.json','compatibility.json']:
 p=review/n;d=json.loads(p.read_bytes());print(json.dumps(dict(file=n,receipt=rec(p),status=d.get('status'),passed=d.get('passed'))),flush=True)
