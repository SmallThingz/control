"""Retain compact proof metadata only; no proof rerun or large input copies."""
from pathlib import Path
import gzip,hashlib,json,os
from verify_capture import HERE,ROOT,RAW,AUDIT,pin,read,write
DEST=ROOT/'docs/qa/20261124-control-app/common-v8-usb-dd3080-proof'
def main():
    result=read(AUDIT/'proof-result.json');assert result['status']=='ACCEPTED_OFFLINE_TWO_APP_OBSERVER_IDENTITY'
    assert read(HERE/'seal-stage-exit.json')['exit_code']==0
    DEST.mkdir();files={}
    def retain(p,relative):
        p=Path(p);raw=p.read_bytes();compress=len(raw)>50000 and p.suffix in ('.json','.txt','.jsonl')
        if compress:relative+='.gz'
        stored=gzip.compress(raw,mtime=0) if compress else raw
        dest=DEST/relative;dest.parent.mkdir(parents=True,exist_ok=True)
        with dest.open('xb') as f:f.write(stored)
        files[relative]=dict(original=pin(p),stored=pin(dest),encoding='gzip' if compress else 'identity')
    for p in sorted(HERE.iterdir()):
        if p.is_file() and p.suffix in ('.py','.json','.log'):retain(p,'proof/'+p.name)
    for directory in ('final-usb','typed/final-usb','generated','transfer','source-review'):
        for p in sorted((HERE/directory).rglob('*')):
            if p.is_file():retain(p,'proof/'+str(p.relative_to(HERE)))
    for name in ('typed/typed_review.py','typed/TypedRetrace.java','typed/omission_structure.py','typed/writer-control/validation.json'):
        retain(HERE/name,'proof/'+name)
    for p in sorted(RAW.rglob('*')):
        if not p.is_file() or p.name=='compiled-models.tar.gz' or str(p.relative_to(RAW)).startswith('mapping/uiQa/'):continue
        retain(p,'producer/'+str(p.relative_to(RAW)))
    for name,spec in read(HERE/'capture-verification.json')['public_audit_evidence'].items():retain(spec['path'],'audit/'+name)
    for name,spec in result['canonical'].items():
        pin(spec['path'],spec['sha256']);retain(spec['path'],'canonical/'+name)
    retain(AUDIT/'proof-result.json','result.json')
    readme='''# USB dd3080 observer: accepted two-app offline identity

Accepted exact observer **a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6**
(832,289 bytes) against both signed QA candidate **f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e**
and baseline **eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79**.
This is offline symbol/declaration identity, not a runtime or performance pass.

The observer source is **dd3080a48a7a317eb1b7935ba13021ab46a8fe1a**,
whose actual Git parent is target-app source **e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9**.
Library **e17bec64e38a2d4f1758f993dc1199a57b321a1a** is unchanged.
The accepted receipt's `source_commit` denotes the target app; its observer
snapshot and capture bind dd3080 separately. The two changed source files are
the physical runner and floating-contract fixture. USB v4 admits exactly
1000x1600 content pixels, 421 dpi, rotation 0, display 0. Root checkout source
need not be dd3080: the exact five relevant Git blobs are retained under
`proof/source-review/`, with hashes matching the captured source inventory.

## Immediate canonical handoff

Original local directory: `/workspace/control/.tmp/control-usb-observer-e4-20261124/`.
The same receipt bytes are retained under `canonical/` here.

- [Accepted receipt](canonical/original-symbol-review-usb.json): SHA-256
  `3746256d50f577dc9795a09156e069e4bdf29d43517a3b11998604ea6b786ce8`.
- [Binder adapter](canonical/original-symbol-review-usb-binder.json): SHA-256
  `8e1d58376cb82602433e3c6314dbe5bd964d9f1366e0d55f1513ca08a2c95f5c`.
- [Candidate APK/DEX link](canonical/candidate-usb-link.json): SHA-256
  `327fac17d037b4f0da68750acab35ec4400648910e32102653eb4d9e408f4614`.
- [Baseline APK/DEX link](canonical/baseline-usb-link.json): SHA-256
  `99c07e96ebd2e91955d345ba0ebcc92303f00cc61cd68e040c09bc5368ecd9f8`.
- [Compact result](result.json): SHA-256
  `392c59020a56335b3ea676a912855bbd7d88a5543188910345fef6c019dac810`.

## Actual validation

Both APK/DEX linkage checks have zero missing types, methods or fields.
Fresh reference inventory is **56 types / eight original shared JARs /
67 members (52 methods, 15 fields)**, identical to the retained bf76 inventory.
Each app has **45 explicit typed inverses + 22 combined omissions**
(seven methods, 15 fields), with zero other gaps or inverse collisions.
Fresh export retains **75 keep types / 42 compiled classes**. Exactly three
classfiles differ from bf76: the runner, its FloatingReference inner class,
and the floating-contract fixture. All **13 metrics classfile hashes** are
unchanged; all **19 captured metrics/contract/performance classes** verify.
Classfile equality does not establish equal final DEX timing or device behavior.

Transfer, capture, export, combined proof, acceptance, binder and sealing exit
**0**. Base exit **2** preserves the unavailable original baseline compiled R8
configuration. Typed exit **2** preserves omitted entries, covered only by the
separate combined proof. The actual binder predicate accepts the new receipt
and rejects all four changed-identity controls; the full campaign binder was
not invoked. Existing unit/API/writer controls were retained with verified
source/compiler/compiled-reader bindings, not rerun. Only the small audited
Java mapping reader was recompiled locally.

The exact 2,559,898-byte archive SHA
`c85e4fda439ca343431b5185f6c7509391bd05f7aca1b7e1bb7d750721b6d81e`
contains **65 safe regular-file members / 4,077,489 expanded bytes**. All
manifest/member/snapshot hashes verify. All **1,646 observer-source and 924
library Git blobs**, equal source-before/after inventories, **716 original
protected paths**, and copied model provenance verify independently. All eight
model XMLs match the retained successful e4 QA packet. App mappings/configuration
match retained e4 bytes. New observer mapping is paired to the actual DEX R8
marker `b7b4b96132187e63eed630740138dbbea7ab71d1f8497e550ae007d7977db6c5`.
Signing/audit bind the 52e certificate and unchanged non-signature payloads.

Raw packets retain producer filenames. A separate recorded adapter changes
only runtime JAR path attributes to hash-matched local originals. No models
were regenerated, and no app APK, runtime JAR or raw archive is duplicated into
this documentation. The original archives, adapted models and classfiles remain
in the owned `.worktree/plugin-discovery-docs-v1/.tmp/usb-dd3080-proof/` namespace.
Only the five newly generated base64 transport chunks were removed after exact
archive/member verification. Canonical inputs, caches and prior proofs remain.

## Limits and runtime boundary

Five hidden SDK methods remain unverified for each pairing. Access/invocation
kind, reflection, workload completion, producer coverage/loss, clock qualification,
frame attribution and performance are outside this proof. The assembler's
historical “no RD operation” wording concerns local proof computation; its
preceding transport did perform scoped read-only RD archive reads. No RD
mutation, app/library/observer build or device action was performed by this lane.

Candidate IME and any subsequent whole-class perf-active diagnostic are root-owned.
Performance selection must bind `ControlPhysicalPerfTest`, `perf-active`,
`control-physical-perf-v2`, and `controlqa_geometry=1000x1600@0`, including that
geometry in expected armed status alongside the exact v4 floating reference.
ACTIVE retains all 100 navigation, 100 edit and 100 theme cycles; it excludes
the fixed idle phase. The standalone UID2000 helper is a separately reviewed
launcher artifact, not a shared-JAR dependency in this ABI proof.

No old private, bf76/f233, 090 or 439 acceptance receipt was changed. Producer
build/capture/signing receipts remain distinct from this proof. `manifest.json`
binds each retained metadata file to its original path/hash and declares gzip
encoding where used. No proof was rerun for archival packaging.
'''
    (DEST/'README.md').write_text(readme)
    write(DEST/'manifest.json',dict(schema=1,files=files,result=pin(DEST/'result.json'),readme=pin(DEST/'README.md'),local_only_raw_packet=result['raw_packet'],manifest_excludes_itself=True))
    for relative,row in files.items():
        raw=(DEST/relative).read_bytes();assert hashlib.sha256(raw).hexdigest()==row['stored']['sha256']
        original=gzip.decompress(raw) if row['encoding']=='gzip' else raw
        assert hashlib.sha256(original).hexdigest()==row['original']['sha256']
    print(json.dumps(dict(directory=str(DEST),files=len(files)+2,bytes=sum(p.stat().st_size for p in DEST.rglob('*') if p.is_file()),manifest=pin(DEST/'manifest.json'),readme=pin(DEST/'README.md'),free_bytes=os.statvfs(HERE).f_bavail*os.statvfs(HERE).f_frsize)))
if __name__=='__main__':main()
