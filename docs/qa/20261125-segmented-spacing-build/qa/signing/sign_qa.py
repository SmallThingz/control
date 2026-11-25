from pathlib import Path
import argparse, datetime, hashlib, json, os, re, subprocess, zipfile

ROOT = Path('/workspace/control')
STAGE = Path('/dev/shm/control-segmented-spacing-signing-pascal-v1/.tmp')
CERT = '52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654'
SOURCE = '01be3f8e1f87b9a7668b64a2ab84df34ff406583'
LIBRARY = 'd3aced695a49d193f32edfb9abb21236c5147bfc'

def digest(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()

def save(name, value):
    with (STAGE / name).open('x') as f:
        json.dump(value, f, indent=2); f.write('\n')

def payload(path):
    with zipfile.ZipFile(path) as z:
        names = z.namelist()
        assert len(names) == len(set(names)), 'Duplicate APK entries'
        return {n: hashlib.sha256(z.read(n)).hexdigest() for n in names}

p = argparse.ArgumentParser()
p.add_argument('--unsigned-sha256', required=True)
p.add_argument('--unsigned-bytes', required=True, type=int)
a = p.parse_args()
assert re.fullmatch('[0-9a-f]{64}', a.unsigned_sha256)
raw, signed = STAGE / 'control-uiqa-unsigned.apk', STAGE / 'control-uiqa.apk'
assert not raw.is_symlink() and raw.stat().st_size == a.unsigned_bytes
assert digest(raw) == a.unsigned_sha256 and not signed.exists()
scratch=STAGE/'scratch';scratch.mkdir(mode=0o700)
env = dict(os.environ, JAVA_HOME='/workspace/android-toolchain/jdk',TMPDIR=str(scratch),TMP=str(scratch),TEMP=str(scratch),JAVA_TOOL_OPTIONS='-Djava.io.tmpdir='+str(scratch),PYTHONDONTWRITEBYTECODE='1')
env['PATH'] = env['JAVA_HOME'] + '/bin:' + env['PATH']
sdk = Path('/workspace/android-toolchain/sdk')
bt = sdk / 'build-tools/37.0.0'
save('signing-request.json', {'source_revision': SOURCE, 'library_revision': LIBRARY,
     'unsigned_sha256': a.unsigned_sha256, 'unsigned_bytes': a.unsigned_bytes,
     'expected_certificate': CERT, 'installed': False})
with (STAGE / 'signing.log').open('xb') as log:
    result = subprocess.run([str(bt/'apksigner'), 'sign', '--ks',
        '/home/agent/.android/debug.keystore', '--ks-key-alias', 'androiddebugkey',
        '--ks-pass', 'pass:android', '--out', str(signed), str(raw)],
        env=env, stdout=log, stderr=subprocess.STDOUT)
save('signing-exit.json', {'exit_code': result.returncode})
assert result.returncode == 0
with (STAGE / 'signer-verification.txt').open('xb') as log:
    result = subprocess.run([str(bt/'apksigner'), 'verify', '--verbose', '--print-certs',
        str(signed)], env=env, stdout=log, stderr=subprocess.STDOUT)
assert result.returncode == 0 and CERT in (STAGE/'signer-verification.txt').read_text()
with (STAGE / 'zipalign-verification.txt').open('xb') as log:
    result = subprocess.run([str(bt/'zipalign'), '-c', '-P', '16', '4', str(signed)],
        env=env, stdout=log, stderr=subprocess.STDOUT)
assert result.returncode == 0
before, after = payload(raw), payload(signed)
assert all(after.get(n) == h for n, h in before.items())
extra = set(after) - set(before)
assert extra in (set(), {'META-INF/ANDROIDD.RSA', 'META-INF/ANDROIDD.SF', 'META-INF/MANIFEST.MF'})
assert digest(raw) == a.unsigned_sha256
receipt = {'source_revision': SOURCE, 'library_revision': LIBRARY,
    'unsigned_sha256': a.unsigned_sha256, 'signed_sha256': digest(signed),
    'signed_bytes': signed.stat().st_size, 'certificate_sha256': CERT,
    'unsigned_payload_entries_unchanged': True, 'added_v1_signature_entries': sorted(extra),
    'zipalign_16k_pass': True, 'verification_utc': datetime.datetime.now(datetime.timezone.utc).isoformat(),
    'installed': False, 'production_ready': False}
save('signing-receipt.json', receipt)
assert not (STAGE/'app-audit.json').exists()
with (STAGE/'app-audit.log').open('xb') as log:
    result = subprocess.run(['python3', str(STAGE/'audit-tools/release-audit.py'), str(signed),
        '--sdk', str(sdk), '--expected-certificate', CERT, '--require-profileable',
        '--package', 'app.smallthingz.control.uiqa.cloud', '--version', '0.1.0-uiqa.cloud',
        '--minimum-version-code', '36', '--current-control', '--expected-abi',
        'control-uiqa.apk=arm64-v8a', '--output', str(STAGE/'app-audit.json')],
        env=env, stdout=log, stderr=subprocess.STDOUT)
save('app-audit-exit.json', {'exit_code': result.returncode})
assert result.returncode == 0
print(json.dumps(receipt))
