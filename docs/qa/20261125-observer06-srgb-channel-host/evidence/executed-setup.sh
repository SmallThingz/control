python3 -B - <<'PY'
from pathlib import Path
import hashlib,json,shutil,gzip
root=Path('/mnt/downloads/dev/ai/control')
dest=root/'.tmp/observer06-srgb-channel-host-review-20261125-01'
dest.mkdir(mode=0o700)
old=root/'.tmp/observer06-hidden-controller-host-review-20261125-01/review-01'
build=root/'.worktree/srgb-channel-qa-rd/.tmp/qa-build-srgb-channel-20261125';pack=build/'packet'
def sha(p): return hashlib.sha256(Path(p).read_bytes()).hexdigest()
def rec(p): return dict(path=str(p),bytes=p.stat().st_size,sha256=sha(p))
def save(n,v):
 with (dest/n).open('x') as f:json.dump(v,f,indent=2,sort_keys=True);f.write('\n')
hp=build/'qa-signing-handoff.json'
assert sha(hp)=='48df0069bfb83bf985bb44a246e33bfa08fd8b06e5d497d47e97e828b05b213a'
h=json.loads(hp.read_text())
assert h['source_commit']=='7530138778fd37429fe5d9f00834b32426edfd2e'
assert h['library_commit']=='7e4b0c382d255d4251e60c81306c35a2eeb1977d'
assert h['signed_apk']['sha256']=='d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f' and h['signed_apk']['bytes']==34552153
rows={k:h[k] for k in ('signed_apk','signing','audit','signer','qa_result','jvm_summary')}
for k,r in rows.items():
 p=Path(r['path']);assert p.stat().st_size==r['bytes'] and sha(p)==r['sha256'],k
capture=h['capture'];mp=pack/'transfer-manifest.json';assert sha(mp)==capture['raw_transfer_manifest_sha256']=='0fc877917e375d5fffa9afa11671452dfa2be45458cdccbdc93529c1fe0d4b1e'
m=json.loads(mp.read_text());assert m['source_commit']==h['source_commit'] and m['library_commit']==h['library_commit'] and m['run_binding']==capture['run_binding']
for name,row in m['files'].items():
 p=pack/name;assert p.stat().st_size==row['bytes'] and sha(p)==row['sha256'],name
 rows['packet/'+name]=dict(path=str(p),**row)
rows['packet/transfer-manifest.json']=rec(mp)
assert sha(pack/'snapshot.json')==capture['snapshot_sha256']=='4077f5cf6fd3d59600cb3c9b590262c02162057832ba7af15e82b9014ff00a20'
for key in ('mapping','configuration'):
 assert hashlib.sha256(gzip.decompress((pack/(key+'.txt.gz')).read_bytes())).hexdigest()==capture['run_binding'][key+'_sha256']
sign=json.loads(Path(h['signing']['path']).read_text())
assert sign['source_revision']==h['source_commit'] and sign['library_revision']==h['library_commit']
assert sign['signed_sha256']==h['signed_apk']['sha256'] and sign['signed_bytes']==34552153
assert sign['unsigned_payload_entries_unchanged'] and sign['zipalign_16k_pass']
assert sign['certificate_sha256']=='52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654'
freeze=json.loads((pack/'source-freeze.json').read_text())
assert freeze['source_commit']==h['source_commit'] and freeze['parent_commit']=='b4d1fae436b01b18ee74a29929b34837977dbbaa' and freeze['library_commit']==h['library_commit']
assert capture['run_binding']['source_before_sha256']==capture['run_binding']['source_after_sha256']==sha(pack/'source-hashes.json')==sha(pack/'source-hashes-end.json')
shutil.copyfile(hp,dest/'qa-signing-handoff.json');shutil.copyfile(mp,dest/'producer-transfer-manifest.json')
save('sealed-inputs.json',dict(handoff=rec(hp),verified=rows,scope='Sealed QA handoff only; release and numeric fixture remain separate producer work',device_actions=False,build_actions=False))
save('coordination.json',dict(request_message_id=25332,producer_sealed_qa_message_id=25365,consumer_ack_message_id=25373,topic='resource/android-build'))
review=dest/'review-01';review.mkdir(mode=0o700);(review/'typed').mkdir()
pins={'qa_shared_abi.py':'e9570ca724a373df5f9e543cbbe51b2db7e82a90ca5968ecc208fba4d1318203','review.py':'5cac4d25d3a7af2b6d075852f3e9b4d161fe4c2f1a26eac444a0d63ee2ef4411','typed/typed_review.py':'ef8f1622ec1bdd4d8872152dc2c84283e840ef5507f61b6149c78e9065c97fd5','typed/omission_structure.py':'e01acfde2e553e699d1eb3bc69c29e0fc8d31769e2053762ca5dd8321a129d89','reconcile-flags.py':'919744fceb1597e51151909be6f7ebde6239544242751cc543d8b217dbfeb119'}
for n,digest in pins.items():
 assert sha(old/n)==digest;shutil.copyfile(old/n,review/n)
source=old/'review-spacing.py';assert sha(source)=='18a0cf432d3c077f7f05fa71bb5f6f5f6f8da08b44ac2f7f27482467e156a838'
changes=[
['.worktree/hidden-controller-qa-rd/.tmp/qa-build-hidden-controller-20261125','.worktree/srgb-channel-qa-rd/.tmp/qa-build-srgb-channel-20261125'],
['1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8',h['signed_apk']['sha256']],
['7b6b4d68b7c070a6186b4f5c1805cb5a5693a574319e4b653d5ec8a14568a3a0',m['files']['mapping.txt.gz']['sha256']],
['0807df8c0767d708c468124bb71a50410186255385a785e8b84f43ba54894d29',m['files']['configuration.txt.gz']['sha256']],
['9b78dfa61b927678bff8fc71c3814e6814960dd58f1faf2b6ab552c1ded1c45a',capture['run_binding']['mapping_sha256']],
['1c2edaea96d4926b5a6498a50702a646ebb9cce43aa4f45a085efd467d54285a',capture['run_binding']['configuration_sha256']],
['816af4e2c85571cbb6b4a92636949d4bafa197c2f1fd1863aea860599fb3a0a5',m['files']['source-hashes.json']['sha256']],
['7e4598b505d66dae0a5dc7daae4b0fb4871080fda3342e90be1388ce710d713f',m['files']['resolved-model/final-shared-jar-proof.json']['sha256']]]
text=source.read_text()
for a,b in changes:assert text.count(a)==1,(a,text.count(a));text=text.replace(a,b)
(review/'review-spacing.py').write_text(text)
save('source-adaptation.json',dict(original=rec(source),new=rec(review/'review-spacing.py'),literal_replacements=changes,unchanged_modules=pins,reconcile_unchanged=True,algorithms_unchanged=True,legacy_labels='Inherited spacing-link.json and spacing_dex_flags identify the candidate app field in this separate namespace; previous evidence untouched.'))
print(json.dumps(dict(namespace=str(dest),handoff_sha256=sha(hp),source_adaptation_sha256=sha(dest/'source-adaptation.json'),review_sha256=sha(review/'review-spacing.py'),sealed_packet_files_verified=len(m['files']))))
PY
