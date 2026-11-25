from pathlib import Path
import contextlib,hashlib,importlib.util,json,socket
from unittest.mock import patch
h=Path('/workspace/control/.tmp/control-usb-composite-observer-update');root=h.parent.parent
spec=importlib.util.spec_from_file_location('composite_bound_prepare',h/'observer_update.py');p=importlib.util.module_from_spec(spec);spec.loader.exec_module(p)
profile=h/'profile.actual.json';binding=json.loads(profile.read_text())
mods=dict(engine=root/'.tmp/control-usb-e4/usb_stage_install.py',updater=root/'.tmp/control-usb-physical/observer-update.py',lifecycle=root/'.tmp/control-usb-physical/run_ime.py',reader=root/'.tmp/control-usb-e4/launch-floating-usb-v1.py')
signed=root/'.tmp/control-usb-composite-observer-20261124';proof=root/'.worktree/physical-ime-attempt2-evidence/.tmp/composite-3d8c-f1-two-app-proof/canonical'
paths={v['path']:mods[k] for k,v in binding['modules'].items()}
paths.update({v['path']:(signed if k in ('observer_audit','manifest','signer') else proof)/Path(v['path']).name for k,v in binding['receipts'].items()})
paths={rd:local.resolve(strict=True) for rd,local in paths.items()}
original_verified,original_module=p.verified,p.module
verified_inputs=[]
def verified(path,expected):
 local=paths.get(str(path),path);raw=original_verified(local,expected)
 verified_inputs.append(dict(bound_path=str(path),read_path=str(local),sha256=expected,bytes=len(raw)))
 return raw
def module(path,expected):
 m=original_module(path,expected)
 if expected==p.MODULES['updater']:
  original=m.verified_bytes;m.verified_bytes=lambda path,pin:original(paths.get(str(path),path),pin)
 return m
with patch.object(socket,'socket',side_effect=AssertionError('device/network forbidden')),patch.object(socket,'create_connection',side_effect=AssertionError('device/network forbidden')),patch.object(p,'verified',side_effect=verified),patch.object(p,'module',side_effect=module):
 result=p.prepare(profile)
assert result==binding
apk=(signed/'control-usb-observer.apk').resolve(strict=True)
with apk.open('rb') as f:apksha=hashlib.file_digest(f,'sha256').hexdigest()
assert apksha==p.NEW and apk.stat().st_size==p.NEW_BYTES
r=dict(schema='control-composite-observer-actual-binding-readback-v1',status='BOUND_PREPARE_PASS_NO_DEVICE',source_sha256=hashlib.sha256((h/'observer_update.py').read_bytes()).hexdigest(),profile_sha256=hashlib.sha256(profile.read_bytes()).hexdigest(),candidate_sha256=apksha,candidate_bytes=apk.stat().st_size,observer_source_commit=p.SOURCE,observer_library_commit=p.LIBRARY,producer_build_target_source=p.BUILD_TARGET_SOURCE,producer_build_target_sha256=p.BUILD_TARGET_SHA,installed_target_sha256=p.TARGET,installed_target_source=p.TARGET_SOURCE,installed_target_library=p.TARGET_LIBRARY,verified_inputs=verified_inputs,network_forbidden=True,phase_engine_executed=False,state_or_admission_created=False,source_paths_remapped_only_to_hash_identical_cloud_or_RAM_inputs=True,limits='Host binding verification only; no independent RD reread, device check, staging, install, runtime or performance acceptance.')
f=h/'bound-prepare.json';f.write_text(json.dumps(r,indent=2)+'\n');print(json.dumps(dict(path=str(f),sha256=hashlib.sha256(f.read_bytes()).hexdigest(),bytes=f.stat().st_size)))
