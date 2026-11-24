from pathlib import Path
import datetime, hashlib, importlib.util, json, os, re, subprocess, sys, zipfile

ROOT = Path('/workspace/control')
E = ROOT / '.tmp/control-usb-composite-observer-20261124'
CERT = '52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654'
TRANSFER = json.loads((E / 'raw-transfer-receipt.json').read_text())
RAW_SHA = TRANSFER['raw']['sha256']
RAW_BYTES = TRANSFER['raw']['bytes']
QA_SHA = 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'
APP = '3d8c0c57e83ab33636f6cac4164e55d814f6aa90'
TARGET = 'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
GEOMETRY = {'content_width_px':1000,'content_height_px':1600,'density_dpi':421,'rotation':0,'display_id':0}
LIB = 'e17bec64e38a2d4f1758f993dc1199a57b321a1a'
RAW = E / 'control-usb-observer-unsigned.apk'
SIGNED = E / 'control-usb-observer.apk'
QA = ROOT / '.tmp/control-final-e4/control-uiqa.apk'
SDK = Path('/workspace/android-toolchain/sdk')
BT = SDK / 'build-tools/37.0.0'
SCRATCH = E / 'scratch'
SCRATCH.mkdir(mode=0o700)
env = dict(os.environ, JAVA_HOME='/workspace/android-toolchain/jdk',
           TMPDIR=str(SCRATCH), TMP=str(SCRATCH), TEMP=str(SCRATCH),
           JAVA_TOOL_OPTIONS='-Djava.io.tmpdir=' + str(SCRATCH),
           PYTHONDONTWRITEBYTECODE='1')
env['PATH'] = env['JAVA_HOME'] + '/bin:' + env['PATH']
sys.dont_write_bytecode = True
sys.path.insert(0, str(E / 'audit-tools'))
spec = importlib.util.spec_from_file_location('observer_audit_helpers', E / 'audit-tools/release-audit.py')
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)

def digest(p):
    with p.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()

def save(name, value):
    with (E / name).open('x') as f:
        json.dump(value, f, indent=2, sort_keys=True)
        f.write('\n')

def run(name, argv):
    with (E / (name + '.txt')).open('xb') as log:
        r = subprocess.run(argv, env=env, stdout=log, stderr=subprocess.STDOUT)
    save(name + '-result.json', {'argv': argv, 'exit_code': r.returncode,
         'output_sha256': digest(E / (name + '.txt'))})
    assert r.returncode == 0, name
    return (E / (name + '.txt')).read_text()

def payload(p):
    with zipfile.ZipFile(p) as z:
        names = z.namelist()
        assert len(names) == len(set(names))
        return {n: hashlib.sha256(z.read(n)).hexdigest() for n in names}

assert RAW.stat().st_size == RAW_BYTES and digest(RAW) == RAW_SHA
assert digest(QA) == QA_SHA and not SIGNED.exists()
target_public = run('target-public-signer', [str(BT/'apksigner'), 'verify', '--verbose', '--print-certs', str(QA)])
assert CERT in target_public
save('signing-request.json', {'source_commit': APP, 'target_source_commit': TARGET, 'library_commit': LIB, 'geometry': GEOMETRY,
     'raw_apk_sha256': RAW_SHA, 'target_apk_sha256': QA_SHA,
     'expected_certificate_sha256': CERT, 'runner_selection': 'physical',
     'phone_actions': False, 'key_material_exported': False})
# Reuse the same existing QA signer; no key generation or private-key export.
with (E/'signing.log').open('xb') as log:
    r = subprocess.run([str(BT/'apksigner'), 'sign', '--ks',
        '/home/agent/.android/debug.keystore', '--ks-key-alias', 'androiddebugkey',
        '--ks-pass', 'pass:android', '--out', str(SIGNED), str(RAW)],
        env=env, stdout=log, stderr=subprocess.STDOUT)
save('signing-exit.json', {'exit_code': r.returncode})
assert r.returncode == 0
public = run('signer-verification', [str(BT/'apksigner'), 'verify', '--verbose', '--print-certs', str(SIGNED)])
digests = set(re.findall(r'certificate SHA-256 digest: ([a-f0-9]{64})', public))
assert digests == {CERT} and re.search(r'^Number of signers: 1$', public, re.M)
run('zipalign-verification', [str(BT/'zipalign'), '-c', '-P', '16', '4', str(SIGNED)])
manifest = run('manifest', [str(BT/'aapt'), 'dump', 'xmltree', str(SIGNED), 'AndroidManifest.xml'])
badging = run('badging', [str(BT/'aapt'), 'dump', 'badging', str(SIGNED)])
pkgline = next(l for l in badging.splitlines() if l.startswith('package: '))
pkg = dict(re.findall(r"(\w+)='([^']*)'", pkgline))
assert pkg['name'] == 'app.smallthingz.control.uiqa.cloud.test'
lines = manifest.splitlines()
starts = [i for i, l in enumerate(lines) if re.match(r'\s*E: instrumentation\b', l)]
assert len(starts) == 1
i = starts[0]; indent = len(lines[i]) - len(lines[i].lstrip()); end = i + 1
while end < len(lines) and len(lines[end]) - len(lines[end].lstrip()) > indent:
    end += 1
block = '\n'.join(lines[i:end])
def attribute(name):
    matches = re.findall(r'android:' + re.escape(name) + r'\([^\n=]*\)="([^"]*)"', block)
    assert len(matches) == 1, name
    return matches[0]
assert attribute('name') == 'dev.aicore.app.phone.qa.ControlPhysicalRunner'
assert attribute('targetPackage') == 'app.smallthingz.control.uiqa.cloud'
audit.require_credential_free_apk(SIGNED)
native = audit.native_inventory(SIGNED)
assert not native
before, after = payload(RAW), payload(SIGNED)
signature = re.compile(r'^META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC))$', re.I)
before_payload = {n:h for n,h in before.items() if not signature.match(n)}
after_payload = {n:h for n,h in after.items() if not signature.match(n)}
assert before_payload == after_payload
assert digest(RAW) == RAW_SHA and digest(QA) == QA_SHA
save('payload-pairing.json', {'raw_sha256': RAW_SHA, 'signed_sha256': digest(SIGNED),
     'raw_entries': before, 'signed_entries': after, 'non_signature_entries_unchanged': True,
     'non_signature_entry_count': len(before_payload),
     'added_entries': sorted(after.keys() - before.keys()),
     'removed_entries': sorted(before.keys() - after.keys())})
receipt = {'source_commit': APP, 'target_source_commit': TARGET, 'library_commit': LIB, 'geometry': GEOMETRY,
    'R': '/mnt/downloads/dev/ai/control/.worktree/usb-composite-observer-rd',
    'raw_apk': {'path': str(RAW), 'bytes': RAW.stat().st_size, 'sha256': RAW_SHA},
    'signed_apk': {'path': str(SIGNED), 'bytes': SIGNED.stat().st_size, 'sha256': digest(SIGNED)},
    'certificate_sha256': CERT, 'target_apk': {'path': str(QA), 'sha256': QA_SHA, 'unchanged': True},
    'package': pkg['name'], 'runner': attribute('name'), 'target_package': attribute('targetPackage'),
    'min_sdk': re.search(r"(?:minSdkVersion|sdkVersion):'([^']+)'", badging)[1],
    'target_sdk': re.search(r"targetSdkVersion:'([^']+)'", badging)[1],
    'debuggable': audit.manifest_boolean(manifest, 'debuggable'),
    'test_only_flag': audit.manifest_boolean(manifest, 'testOnly'),
    'shell_profileable': audit.shell_profileable(manifest),
    'instrumentation_handle_profiling': audit.manifest_boolean(block, 'handleProfiling'),
    'instrumentation_functional_test': audit.manifest_boolean(block, 'functionalTest'),
    'native_libraries': native, 'zipalign_16k_pass': True,
    'payload_pairing_sha256': digest(E/'payload-pairing.json'),
    'manifest_sha256': digest(E/'manifest.txt'), 'certificate_verification_sha256': digest(E/'signer-verification.txt'),
    'artifact_audit_pass': True, 'runtime_or_abi_acceptance': False,
    'device_actions': False, 'key_material_exported': False,
    'completed_utc': datetime.datetime.now(datetime.timezone.utc).isoformat()}
assert receipt['min_sdk']=='28' and receipt['target_sdk']=='37'
assert receipt['debuggable'] is False and receipt['test_only_flag'] is False
assert receipt['shell_profileable'] is False
assert receipt['instrumentation_handle_profiling'] is False and receipt['instrumentation_functional_test'] is False
receipt['raw_transfer_receipt_sha256']=digest(E/'raw-transfer-receipt.json')
save('signed-observer-audit.json', receipt)
print(json.dumps(receipt), flush=True)
