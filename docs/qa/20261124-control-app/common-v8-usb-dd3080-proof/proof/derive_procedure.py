"""Explicit identity/path-only adaptation of the retained audited private export driver."""
from pathlib import Path
import hashlib,json
HERE=Path(__file__).resolve().parent
OLD=HERE.parent/'private-e4-2fc8d4c9-proof'
def sha(b):return hashlib.sha256(b).hexdigest()
def main():
    original=(OLD/'prepare_export.py').read_bytes()
    assert sha(original)=='d17771db04b69c830ff9e9c0614fbb130d9532e1cdc4f1a144f139d135f62c8d'
    replacements=[
        ('from verify_capture_v2 import HERE, ROOT, RAW, SOURCE, LIBRARY, OBSERVER, TARGET, pin, sha, read, write','from verify_capture import HERE, ROOT, RAW, SOURCE, TARGET_SOURCE, LIBRARY, OBSERVER, TARGET, pin, sha, read, write'),
        ('e5e3b1de630df6f5d23f803a00f2661a4434e3711c31f5bf2ee88ec8459ca770','d7f47765fa8868b93a1150067188d062ccba2c7fbc097c279c226bdee3c9bd42'),
        ('private-observer-proof-packet.tar.gz','usb-observer-proof-packet.tar.gz'),
        ('source_snapshot=dict(revision=SOURCE,library_revision=LIBRARY','source_snapshot=dict(revision=SOURCE,target_source_revision=TARGET_SOURCE,library_revision=LIBRARY'),
        ('Private observer 2fc8d4c9 built e4/e17 against unchanged f233 and incidental eae offline pairing','USB observer a78a1dfa built dd3080/e17 against unchanged target e4/f233 and baseline eae pairings'),
        ('Actual private e4 observer','Actual USB dd3080 observer'),
        ('final-private','final-usb'),
        ('private_', 'usb_'),
        ('new private observer','new USB observer'),
        ('Fresh private observer','Fresh USB observer'),
        ('four private provenance','four USB provenance')]
    source=original.decode();changes=[]
    for before,after in replacements:
        count=source.count(before);assert count>0,before
        changes.append(dict(before=before,after=after,occurrences=count));source=source.replace(before,after)
    with (HERE/'prepare_export.py').open('x') as f:f.write(source)
    report=dict(original=dict(path=str(OLD/'prepare_export.py'),sha256=sha(original)),derived=dict(path=str(HERE/'prepare_export.py'),sha256=sha(source.encode())),changes=changes,scope='Identity, provenance labels and isolated output paths only. Existing proof predicates and retained target/baseline evidence remain unchanged.',script_sha256=sha(Path(__file__).read_bytes()),no_proof_claim=True)
    with (HERE/'procedure-derivation.json').open('x') as f:json.dump(report,f,indent=2);f.write('\n')
    print(json.dumps(report))
if __name__=='__main__':main()
