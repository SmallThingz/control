#!/usr/bin/env python3
"""Package the exact new private proof; old receipts and failed outcomes stay immutable."""
from pathlib import Path
import gzip, hashlib, json, os, shutil, tarfile, zipfile
from verify_capture_v2 import HERE, ROOT, RAW, AUDIT, SOURCE, LIBRARY, OBSERVER, TARGET, pin, read, write, sha
from prepare_export import OLD, HISTORY, APP_MODEL, TEST_MODEL

DEST=ROOT/'docs/qa/20261124-control-app/private-e4-2fc8d4c9-proof'

def main():
    assert not DEST.exists()
    accepted=read(HERE/'final-private/accepted.json');base=read(HERE/'final-private/review.json')
    assert accepted['offline_artifact_identity_accepted'] is True and accepted['remaining']==[] and accepted['final_campaign_acceptance'] is False
    assert accepted['observer']['sha256']==OBSERVER and accepted['apps']['candidate']['sha256']==TARGET
    for spec in [*accepted['inputs'].values(),*base['artifacts'].values()]:pin(spec['path'],spec['sha256'])
    for stage,code in [('base',2),('typed',2),('combined',0),('acceptance',0)]:assert read(HERE/(stage+'-stage-exit.json'))['exit_code']==code
    assert base['errors']==[] and base['offline_checks_passed'] is True
    links={label:read(HERE/'final-private'/(label+'-link.json')) for label in ['baseline','candidate']}
    for label,link in links.items():
        assert link['passed'] and link['test_sha256']==OBSERVER and link['app_sha256']==accepted['apps'][label]['sha256']
        assert all(link[k]==[] for k in ['missing_types','missing_methods','missing_fields'])
    old=read(RAW/'protected-old-inputs-before.json');after=read(RAW/'protected-old-inputs-after.json')
    changed=[p for p,v in old.items() if p in after and (v['bytes'],v['sha256'])!=(after[p]['bytes'],after[p]['sha256'])]
    removed=sorted(set(old)-set(after));added=sorted(set(after)-set(old))
    reconciliation=read(RAW/'preservation-reconciliation.json')
    assert len(old)==536 and changed==removed==[] and added==reconciliation['additions']
    # Independently compare the copied models with the retained successful QA capture.
    retained=ROOT/'.tmp/control-final-e4/build-evidence'
    retained_manifest=read(retained/'transfer-manifest.json')
    compiled=retained/'app-test-models-classes.tar.gz'
    pin(compiled,retained_manifest['files']['app-test-models-classes.tar.gz']['sha256'])
    model_matches=[]
    with tarfile.open(compiled) as t:
        for row in read(RAW/'model-origin.json'):
            name=row['file'];label=row['model'];actual=RAW/'models'/label/name
            if label=='app':
                p=retained/'resolved-model'/name
                pin(p,retained_manifest['files']['resolved-model/'+name]['sha256']);b=p.read_bytes()
                reference=dict(path=str(p),sha256=sha(p))
            else:
                member=TEST_MODEL+'/'+name;b=t.extractfile(member).read();reference=dict(archive=pin(compiled),member=member,sha256=hashlib.sha256(b).hexdigest())
            assert actual.read_bytes()==b and sha(actual)==row['retained_original']['sha256']==row['observed']['sha256']
            model_matches.append(dict(model=label,name=name,new_capture=pin(actual),retained=reference))
    with gzip.open(HERE/'typed/final-private/typed-review.json.gz','rt') as f:typed=json.load(f)
    controls=read(HERE/'typed/final-private/controls/validation.json')
    assert sorted(typed['compiled_reader'].values())==sorted(controls['compiled_reader'].values())
    for path,digest in {**controls['bindings'],**controls['compiled_reader']}.items():pin(path,digest)
    protected=dict(read(OLD/'procedure-lock.json')['files'])
    protected.update({
        str(ROOT/'.tmp/control-final-e4/original-symbol-review-v8.json'):'9237d51f4e7c1baceca9a4d18556bac18bd717d91066f48d6efee269db938b81',
        str(ROOT/'.tmp/control-final-e4/original-symbol-review-v8-binder.json'):'9c83102aed341c347d9b85b62700c02859ae87d5a23794a79c4f2895dba46541',
        str(ROOT/'.tmp/control-final-107/original-symbol-review-v8.json'):'538866bbd200afbc0bfba09830bd90d9cfbbdc105fe2b72225746b75268d3bd5',
        str(ROOT/'.tmp/control-final-107/original-symbol-review-v8-binder.json'):'16e35cf6cc3b64823ec1b76261588ca7ed0aaafbc18c972b1e79d2d34920e7e9',
        str(OLD/'prepare.py'):'03418de25b3181f5b4b434fcfda9044d0e2d13f42b40364cefa8e22f7545b0a3'})
    protected_refs=[pin(p,d) for p,d in protected.items()]
    def zip_entries(p):
        with zipfile.ZipFile(p) as z:
            names=z.namelist();assert len(names)==len(set(names))
            return {n:hashlib.sha256(z.read(n)).hexdigest() for n in names}
    old_observer=ROOT/'.tmp/control-common-physical-floating-v8/control-physical-floating-test.apk'
    pin(old_observer,'bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb')
    old_zip=zip_entries(old_observer);new_zip=zip_entries(AUDIT/'control-private-observer.apk')
    zip_delta=dict(changed=sorted(n for n in set(old_zip)&set(new_zip) if old_zip[n]!=new_zip[n]),added=sorted(set(new_zip)-set(old_zip)),removed=sorted(set(old_zip)-set(new_zip)),dex_entries={n:dict(old_sha256=old_zip.get(n),new_sha256=h,unchanged=old_zip.get(n)==h) for n,h in new_zip.items() if n.endswith('.dex')})
    evidence=dict(status='ADDITIONAL_PROVENANCE_CHECKS_PASS',protected_rd_originals=len(old),protected_rd_originals_changed=changed,protected_rd_originals_removed=removed,independent_unrelated_additions=added,model_origins_independently_matched=model_matches,retained_typed_controls_verified_without_rerun=True,compiled_reader_identity_matches_retained_controls=True,protected_local_inputs=protected_refs,observer_zip_comparison=zip_delta,source=pin(__file__))
    write(HERE/'additional-provenance-verification.json',evidence)
    # Create new canonical files only, never replacing existing accepted evidence.
    canonical=AUDIT/'original-symbol-review-private.json'
    candidate_link=AUDIT/'candidate-private-link.json'
    for source,dest in [(HERE/'final-private/accepted.json',canonical),(HERE/'final-private/candidate-link.json',candidate_link)]:
        with dest.open('xb') as f:f.write(source.read_bytes())
        assert source.read_bytes()==dest.read_bytes()
    DEST.mkdir()
    files={}
    def retain(source,relative,compress=False):
        source=Path(source);dest=DEST/relative;dest.parent.mkdir(parents=True,exist_ok=True)
        original=source.read_bytes();stored=gzip.compress(original,mtime=0) if compress else original
        with dest.open('xb') as f:f.write(stored)
        files[relative]=dict(original=pin(source),stored=pin(dest),encoding='gzip' if compress else 'identity')
    for n in ['verify_capture.py','verify_capture_v2.py','prepare_export.py','run_stage.py','finalize_private.py','review.py','assemble_acceptance.py','candidate_inputs.py','bindings.json','capture-attempt1.json','capture-verification.json','model-path-adapter.json','export-receipt.json','additional-provenance-verification.json','capture.stdout.log','capture.stderr.log','capture-v2.stdout.log','capture-v2.stderr.log','export.stdout.log','export.stderr.log']:
        retain(HERE/n,'proof/'+n,n.endswith('.json') and (HERE/n).stat().st_size>150000) if not (n.endswith('.json') and (HERE/n).stat().st_size>150000) else retain(HERE/n,'proof/'+n+'.gz',True)
    for stage in ['base','typed','combined','acceptance']:
        for tail in ['-stage-exit.json','.stdout.log','.stderr.log']:retain(HERE/(stage+tail),'proof/'+stage+tail)
    for directory in ['final-private','typed/final-private','generated','transfer']:
        for p in sorted((HERE/directory).rglob('*')):
            if p.is_file():retain(p,'proof/'+str(p.relative_to(HERE)))
    for n in ['typed/typed_review.py','typed/TypedRetrace.java','typed/omission_structure.py','typed/writer-control/validation.json']:
        retain(HERE/n,'proof/'+n)
    for p in sorted(RAW.rglob('*')):
        if not p.is_file() or p.suffix=='.class' or p.name=='compiled-models.tar.gz' or str(p.relative_to(RAW)).startswith('mapping/uiQa/'):continue
        rel=str(p.relative_to(RAW));compress=p.stat().st_size>50000 and p.suffix in ['.json','.txt']
        retain(p,'producer/'+rel+('.gz' if compress else ''),compress)
    for n,spec in read(HERE/'capture-verification.json')['public_audit_evidence'].items():retain(spec['path'],'audit/'+n)
    result=dict(status='accepted_offline_private_observer_identity',source_commit=SOURCE,library_commit=LIBRARY,observer=accepted['observer'],candidate=accepted['apps']['candidate'],incidental_baseline=accepted['apps']['baseline'],canonical_accepted=pin(canonical),candidate_link=pin(candidate_link),identity=accepted['identity'],counts=accepted['counts'],hidden_sdk_methods_unverified={k:len(v['sdk_hidden_methods_unverified']) for k,v in links.items()},raw_packet=pin(HERE/'private-observer-proof-packet.tar.gz'),capture_verification=pin(HERE/'capture-verification.json'),additional_provenance_verification=pin(HERE/'additional-provenance-verification.json'),stage_exits={s:read(HERE/(s+'-stage-exit.json'))['exit_code'] for s in ['base','typed','combined','acceptance']},retained_controls_rerun=False,old_proofs_unchanged=True,private_runner='dev.aicore.app.phone.qa.ControlPrivateDisplayRunner',runtime_selection='dev.aicore.app.phone.qa.ControlNormalAppResumeTest',runtime_test_executed=False,device_actions=False,full_campaign_binder_invoked=False,production_readiness=False,limits=accepted['limits']+['Five hidden SDK methods unverified.','No runtime normal-resume, primary isolation, keyboard or performance qualification.'],preserved_failures=dict(producer_wrapper_exit=1,producer_metadata_exit=1,local_capture_attempt1_exit=1,local_capture_attempt2_exit=0,base_exit2='Original baseline compiled configuration missing',typed_exit2='22 omitted entries per app; separately covered by combined proof'),artifact_manifest='manifest.json')
    write(DEST/'result.json',result)
    readme=f'''# Exact e4 private observer proof

Accepted **offline symbol/declaration identity** for private observer
`{OBSERVER}` (**832,289 bytes**) against unchanged QA app `{TARGET}`,
source `{SOURCE}` / library `{LIBRARY}`. No device test was executed.

Canonical accepted receipt: `{canonical}`
SHA-256 `{sha(canonical)}`.
Candidate linkage receipt: `{candidate_link}`
SHA-256 `{sha(candidate_link)}`.

Both link checks report zero missing types/methods/fields and no class collision.
The unchanged audited two-app reader also emits an incidental eae baseline
pairing; baseline runtime testing is not a prerequisite added to normal-resume.
Each pairing has **67 references (52 methods / 15 fields)**: **45 explicit typed
inverses + 22 combined omissions (7 methods / 15 fields)**, zero other gaps or
inverse collisions. Eight original shared JAR identities match retained e4
dependencies. Fresh export has **75 kept types / 42 compiled classes**; every
classfile matches bf76's recorded classfile hash, including all 13 metrics classes.
The private manifest/runner is independently bound; the physical APK is not reused.

The packet `{result['raw_packet']['sha256']}` is **2,540,264 bytes / 64 members**.
All member hashes, **1,646 app + 924 library** source entries and equal before/after
inventories verify. All eight copied models independently match retained successful
e4 QA model bytes; no model-generation task is invented. The raw models and
packet remain unchanged; a separate path-only adapter maps captured runtime JAR
hashes to existing local originals. No APK/JAR duplicate tree or cache deletion.

Original producer failures remain separate: Gradle **0**, wrapper **1** because
an independent USB preflight file enlarged the protected path set; all original
536 protected files remained equal. The metadata exporter **1** expected
`minSdkVersion` where aapt printed `sdkVersion`; a separate metadata reconciliation
used retained public results without repeating signing. Our first capture verifier
also exits **1** at a full-stat comparison including access time. Its script/log
remain preserved; the corrected verifier checks content, inode, mode, size,
mtime/ctime and verifies existing raw bytes without rewriting them, exit **0**.

Base **2** retains missing original baseline compiled configuration; typed **2**
retains the omitted-entry gaps. Combined and final assembly exit **0**. Unknown
Retrace fallback is never positive identity evidence. Existing API/writer/unit
controls were reused with matching hashes and compiled-reader identity, not rerun.
Only the small mapping-reader Java source was compiled. No app/observer rebuild,
physical campaign binder, install or device action was performed by this proof.

The exact intended whole class is `dev.aicore.app.phone.qa.ControlNormalAppResumeTest`,
mode `normal-resume`, contract `control-normal-app-v1`, private trusted display
320x720 at density 160. Its runtime preconditions and outcome remain root-owned.
Five hidden SDK methods, access/invocation kind, reflection and runtime behavior
remain outside this proof. No normal-resume, isolation, IME, performance or
production-readiness claim follows from artifact identity.

`result.json` indexes outcomes; `manifest.json` binds retained metadata to its
original bytes. APKs, JARs, compiled classfiles and large raw archives stay local.
Original private-v5/v6, bf76/f233 and 090/439 evidence is not overwritten.
'''
    (DEST/'README.md').write_text(readme)
    write(DEST/'manifest.json',dict(schema=1,files=files,result=pin(DEST/'result.json'),readme=pin(DEST/'README.md'),local_only_packet=pin(HERE/'private-observer-proof-packet.tar.gz'),manifest_excludes_itself=True))
    for p,d in protected.items():pin(p,d)
    print(json.dumps(dict(status=result['status'],canonical=pin(canonical),candidate_link=pin(candidate_link),result=pin(DEST/'result.json'),durable_directory=str(DEST),files=len(files),free_bytes=os.statvfs(HERE).f_bavail*os.statvfs(HERE).f_frsize),indent=2))

if __name__=='__main__':main()
