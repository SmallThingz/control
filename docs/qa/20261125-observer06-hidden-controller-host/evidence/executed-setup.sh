python3 -B - <<'PY'
from pathlib import Path
import hashlib,json,shutil,gzip,ast
root=Path('/mnt/downloads/dev/ai/control')
dest=root/'.tmp/observer06-hidden-controller-host-review-20261125-01'
dest.mkdir(mode=0o700)
old=root/'.tmp/observer06-spacing-host-review-20261125/review-02'
build=root/'.worktree/hidden-controller-qa-rd/.tmp/qa-build-hidden-controller-20261125'
def sha(p): return hashlib.sha256(Path(p).read_bytes()).hexdigest()
def save(n,v): (dest/n).write_text(json.dumps(v,indent=2,sort_keys=True)+'\n')
hp=build/'completed-handoff.json'
assert sha(hp)=='444fa7017d5d465b47cf098dc3498bd309cb911e3ddda6fe5192d157dd373f49'
h=json.loads(hp.read_text())
assert h['source_commit']=='b4d1fae436b01b18ee74a29929b34837977dbbaa'
assert h['library_commit']=='d3aced695a49d193f32edfb9abb21236c5147bfc'
assert h['source_unchanged'] is True and h['parent_3c16_and_old_canonical_inputs_preserved'] is True
assert h['signed_apk']['sha256']=='1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8'
assert h['signed_apk']['bytes']==34552153
rows={k:h[k] for k in ('signed_apk','mapping','mapping_gzip','configuration','configuration_gzip','observed_jar_proof','source_before','source_after','source_pin','source_freeze','qa_build_result')}
rows.update({'signing/'+k:v for k,v in h['signing'].items()})
for k,r in rows.items():
 p=Path(r['path']);assert p.stat().st_size==r['bytes'] and sha(p)==r['sha256'],k
s=json.loads(Path(rows['signing/signing-receipt.json']['path']).read_text())
assert s['source_revision']==h['source_commit'] and s['signed_sha256']==h['signed_apk']['sha256']
assert s['unsigned_payload_entries_unchanged'] and s['zipalign_16k_pass']
assert s['certificate_sha256']==h['certificate_sha256']=='52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654'
for key in ('mapping','configuration'):
 assert hashlib.sha256(gzip.decompress(Path(h[key+'_gzip']['path']).read_bytes())).hexdigest()==h[key]['sha256']
shutil.copyfile(hp,dest/'completed-handoff.json')
save('sealed-inputs.json',dict(handoff=dict(path=str(hp),sha256=sha(hp)),verified=rows,device_actions=False,build_actions=False))
review=dest/'review-01';review.mkdir(mode=0o700);(review/'typed').mkdir()
pins={'qa_shared_abi.py':'e9570ca724a373df5f9e543cbbe51b2db7e82a90ca5968ecc208fba4d1318203','review.py':'5cac4d25d3a7af2b6d075852f3e9b4d161fe4c2f1a26eac444a0d63ee2ef4411','typed/typed_review.py':'ef8f1622ec1bdd4d8872152dc2c84283e840ef5507f61b6149c78e9065c97fd5','typed/omission_structure.py':'e01acfde2e553e699d1eb3bc69c29e0fc8d31769e2053762ca5dd8321a129d89','reconcile-flags.py':'919744fceb1597e51151909be6f7ebde6239544242751cc543d8b217dbfeb119'}
for n,digest in pins.items():
 assert sha(old/n)==digest
 shutil.copyfile(old/n,review/n)
source=old/'review-spacing.py';assert sha(source)=='4e73ba283b61614d3420a407654be2bb810ea73cff8e5c826efe2f9900be3253'
changes=[
['.worktree/segmented-spacing-qa-rd/.tmp/qa-build-segmented-spacing-20261125','.worktree/hidden-controller-qa-rd/.tmp/qa-build-hidden-controller-20261125'],
['3c16ae6ce82fdf32f9edabd7109ec595a19b82168e43e563530c1dae3ca2baaa',h['signed_apk']['sha256']],
['34568537','34552153'],
['400da28e88ca635eb66ceb7dd400b77ba931ebc42f8244e27e797e8195b39288',h['mapping_gzip']['sha256']],
['1ed07b7c2346edbb0701f6b11f3a7978955591fefb2c12a33375707e76593ab5',h['configuration_gzip']['sha256']],
['0a087099b9c58c6109a6721193a2e6603d72dd43d6ae9c795c5b1997f5190f0d',h['mapping']['sha256']],
['febccc5bc0abee2aee00a99dc0c7cf7e527d41c85fc3e71f9bdce83127ca1c49',h['configuration']['sha256']],
['2e82e40e62a1317cbb720e8a92ca3ef4216ac39e5e057bcbe725f548cf0a3508',h['source_before']['sha256']],
['33d1e33b554f21f5ff44c13a1933bffcb0cb4c55cb7f010be819ec8e3a6050fd',h['observed_jar_proof']['sha256']],
]
text=source.read_text()
for a,b in changes: assert text.count(a)==1,(a,text.count(a));text=text.replace(a,b)
(review/'review-spacing.py').write_text(text)
save('source-adaptation.json',dict(original=dict(path=str(source),sha256=sha(source)),new=dict(path=str(review/'review-spacing.py'),sha256=sha(review/'review-spacing.py')),literal_replacements=changes,unchanged_modules=pins,reconcile_unchanged=True,algorithms_unchanged=True,legacy_labels='Inherited spacing-link.json and spacing_dex_flags identify the new app field in this separate namespace; prior spacing files untouched.'))
print(json.dumps(dict(namespace=str(dest),handoff_sha256=sha(hp),source_adaptation_sha256=sha(dest/'source-adaptation.json'),review_sha256=sha(review/'review-spacing.py'))))
PY
