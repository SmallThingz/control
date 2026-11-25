import ast
import copy
import difflib
import hashlib
import json
from pathlib import Path

ROOT = Path('/workspace/control')
OUT = Path(__file__).parent / 'packet'
RD = '/mnt/downloads/dev/ai/control/.tmp/normal-input-app-updates-20261125-v1'
BASE = ROOT / '.tmp/control-usb-final-app-background-update'
RAW = (BASE / 'app_update.py').read_bytes()
assert hashlib.sha256(RAW).hexdigest() == '1f5ae0ebb5c2539677936c6dcd3db63b67e8c60cfd14d528e90b68d4a9605fde'
ORIGINAL = RAW.decode()
OLD_PROFILE = json.loads((BASE / 'profile.actual.json').read_bytes())
APK = '903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f'
BASELINE = 'eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79'
OBS = '06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c'
OBS_SOURCE = '3d8c0c57e83ab33636f6cac4164e55d814f6aa90'
BASE_SOURCE = '058abc651e8f94963518fcfb81737105f26b9cac'
BASE_LIBRARY = '2ad480784da8e6a7724d1081d09b28a095fd9783'

def digest(b): return hashlib.sha256(b).hexdigest()
def write(path, raw):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(raw); path.chmod(0o600)
def jwrite(path, value): write(path, (json.dumps(value, indent=2, sort_keys=True)+'\n').encode())
def desc(path, destination=None):
    b=path.read_bytes()
    return dict(path=str(destination or path), sha256=digest(b))

metadata = {
    'identity.json': (ROOT/'.tmp/control-perf-baseline/v1/identity.json', '1fec7ffc07889791001747bb792bb9fbc9292c9851598c00026af0df34ada5d5'),
    'app-audit.json': (ROOT/'.tmp/control-perf-baseline/v1/app-audit.json', '21e05fc23ad33adadb6a96418890ac4d357b346fe1a4c3be5c3a40f2a757978f'),
    'signer-verification.txt': (ROOT/'.tmp/control-perf-baseline/v1/control-uiqa.apk.verification.txt', '9ee9a1f5f8bd612e7ef194e18ff80cc39a21d22b72d8185c86e65c2e6d8b5fe4'),
    'provenance.json': (ROOT/'docs/qa/20261124-control-app/performance/baseline-artifacts/verification.json', 'b0897bbfa8dab02c1d3311011438f7b8366b76f7a6db817f5291db0a01f1fc9d'),
}
for name,(path,expected) in metadata.items():
    b=path.read_bytes(); assert digest(b)==expected
    write(OUT/'baseline-metadata'/name,b)

historical = '''    # Validate the retained baseline format, without inventing a modern signing receipt.
    need(set(p["receipts"]) == {"identity", "app_audit", "signer", "provenance"}, "receipt_fields")
    receipts = {k: document(v) for k, v in p["receipts"].items() if k != "signer"}
    identity = receipts["identity"]
    need(identity.get("control-uiqa.apk") == c["apk_sha256"]
         and identity.get("control_revision") == SOURCE
         and identity.get("library_revision") == LIBRARY, "baseline_source_identity")
    signer_desc = p["receipts"]["signer"]
    need(isinstance(signer_desc, dict) and set(signer_desc) == {"path", "sha256"}, "receipt_descriptor")
    signer = verified(Path(signer_desc["path"]), signer_desc["sha256"]).decode("utf-8")
    lines = signer.splitlines()
    need(lines and lines[0] == "Verifies" and lines.count("Number of signers: 1") == 1
         and re.findall(r"^Number of signers: (.*)$", signer, re.M) == ["1"]
         and re.findall(r"^Verified using v3 scheme \\(APK Signature Scheme v3\\): (.*)$", signer, re.M) == ["true"]
         and re.findall(r"^V3\\.0 Signer: certificate SHA-256 digest: (.*)$", signer, re.M) == [CERT],
         "baseline_signature_verification")
    provenance = receipts["provenance"]
    rows = [row for row in provenance.get("signed_artifacts", []) if row.get("sha256") == c["apk_sha256"]]
    need(len(rows) == 1 and rows[0].get("bytes") == c["apk_bytes"]
         and rows[0].get("certificate_sha256") == CERT and type(rows[0].get("apksigner_exit_code")) is int
         and rows[0]["apksigner_exit_code"] == 0, "baseline_retained_signing_result")
    checks = provenance.get("source_checks", {})
    need(checks.get("baseline_058", {}).get("source_unchanged_record") is True
         and checks["baseline_058"].get("commit_mismatches") == []
         and checks.get("v1", {}).get("build_revision") == SOURCE, "baseline_retained_source_result")
'''

deltas = {}
for direction in ('to-baseline','restore-903'):
    p=copy.deepcopy(OLD_PROFILE)
    p.update(schema='control-usb-normal-input-'+direction+'-replacement-v1', observer_sha256=OBS, observer_source_commit=OBS_SOURCE)
    if direction=='to-baseline':
        p.update(source_commit=BASE_SOURCE,library_commit=BASE_LIBRARY,predecessor_sha256=APK)
        p['candidate']=dict(apk_sha256=BASELINE,apk_bytes=34339701,host_apk='/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/control-baseline-eae.apk')
        p['receipts']={key:dict(path=RD+'/baseline-metadata/'+name,sha256=metadata[name][1]) for key,name in [('identity','identity.json'),('app_audit','app-audit.json'),('signer','signer-verification.txt'),('provenance','provenance.json')]}
        oldbytes=34568537
    else:
        p['predecessor_sha256']=BASELINE; oldbytes=34339701
    jwrite(OUT/direction/'profile.actual.json',p)
    pdigest=digest((OUT/direction/'profile.actual.json').read_bytes())
    s=ORIGINAL
    tree=ast.parse(s)
    doc=ast.get_source_segment(s,tree.body[0])
    s=s.replace(doc,repr('Root-operated installation-only '+direction+' app replacement. Preserve observer06 unchanged. Preparation only; root alone may execute later with fresh per-phase admission. Never launch, stop, clear, grant, retry, or replace the observer.'),1)
    constants=dict(PROFILE_SHA256=pdigest,SOURCE=p['source_commit'],LIBRARY=p['library_commit'],OLD=p['predecessor_sha256'],OBSERVER=OBS,OBSERVER_SOURCE=OBS_SOURCE,SCHEMA=p['schema'])
    for node in reversed(ast.parse(s).body):
        if isinstance(node,ast.Assign) and len(node.targets)==1 and isinstance(node.targets[0],ast.Name) and node.targets[0].id in constants:
            lines=s.splitlines(keepends=True); lines[node.lineno-1:node.end_lineno]=[node.targets[0].id+' = '+repr(constants[node.targets[0].id])+'\n'];s=''.join(lines)
    s=s.replace('OLD_BYTES, UID = 34564441, 11519',f'OLD_BYTES, UID = {oldbytes}, 11519')
    s=s.replace('OBSERVER_BYTES, OBSERVER_UID = 832289, 11522','OBSERVER_BYTES, OBSERVER_UID = 836385, 11522')
    s=s.replace('control-usb-final-app-background-', 'control-usb-normal-input-'+direction+'-')
    s=s.replace('observer_9b_uid11522_required','observer_06_uid11522_required')
    if direction=='to-baseline':
        s=s.replace('c["apk_sha256"] not in (OLD, OBSERVER, BASELINE)','c["apk_sha256"] not in (OLD, OBSERVER)')
        start=s.index('    need(set(p["receipts"]) == {"signing", "app_audit"}')
        end=s.index('    audit = receipts["app_audit"]',start)
        s=s[:start]+historical+s[end:]
    # Namespace replacement also produces a direction-specific admission schema.
    ast.parse(s)
    write(OUT/direction/'app_update.py',s.encode())
    patch=''.join(difflib.unified_diff(ORIGINAL.splitlines(True),s.splitlines(True),fromfile='retained-1f5ae0-app-only.py',tofile=direction+'/app_update.py'))
    write(OUT/direction/'source.patch',patch.encode())
    old_funcs={n.name:ast.dump(n,include_attributes=False) for n in ast.walk(ast.parse(ORIGINAL)) if isinstance(n,(ast.FunctionDef,ast.AsyncFunctionDef))}
    newtree=ast.parse(s)
    # Undo declared constant/string literals, and the one explicit historical validator change,
    # to compare every other function, including all nested service/identity guards.
    oldtree=ast.parse(ORIGINAL)
    old_strings={ 'control-usb-normal-input-'+direction+'-':'control-usb-final-app-background-', 'observer_06_uid11522_required':'observer_9b_uid11522_required' }
    class Normalize(ast.NodeTransformer):
        def visit_Constant(self,node):
            if isinstance(node.value,str):
                for a,b in old_strings.items():node.value=node.value.replace(a,b)
            return node
    newtree=Normalize().visit(newtree)
    new_funcs={n.name:ast.dump(n,include_attributes=False) for n in ast.walk(newtree) if isinstance(n,(ast.FunctionDef,ast.AsyncFunctionDef))}
    equal=[name for name,value in old_funcs.items() if new_funcs[name]==value]
    changed=[name for name in old_funcs if name not in equal]
    assert changed==(['prepare'] if direction=='to-baseline' else []),changed
    deltas[direction]=dict(wrapper=desc(OUT/direction/'app_update.py'),profile=desc(OUT/direction/'profile.actual.json'),patch=desc(OUT/direction/'source.patch'),normalized_unchanged_functions=equal,changed_functions=changed,admission_schema='control-usb-normal-input-'+direction+'-admission-v1')
jwrite(OUT/'source-delta.json',dict(predecessor=desc(BASE/'app_update.py'),actual_installed_predecessor=desc(ROOT/'.tmp/control-usb-final-app-update/app_update.py'),directions=deltas,notes=['1f5 was reviewed/tested app-only preparation, historically unselected; actual 747 install uses the same guarded callbacks.','No protected phase/transport/lifecycle function logic changed. Baseline prepare admits its exact profile and validates actual historical identity/audit/signer/provenance.','Restore prepare is unchanged. No proof role relabeling, no admission generated, no device, no new signing/build/proof replay.']))
print(json.dumps(deltas,indent=2))
