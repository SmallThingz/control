#!/usr/bin/env python3
"""Sign and audit a built control preview APK with the private local signing key."""
import argparse
import fcntl
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import stat
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parent.parent
CORE_CERT = '451d06e1441fd8288e80d82b28598c36668478744db78f192c9e17ec459977fd'
ALIAS = 'rc-preview'
PASSWORD_ENV = 'RC_SIGNING_PASSWORD'


def run(command, env=None):
    result = subprocess.run(command, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if result.returncode:
        # Tool diagnostics may contain sensitive material. Never echo them or argv.
        raise ValueError(f'{Path(command[0]).name} failed with exit {result.returncode}')
    return result.stdout


def private_path(path, mode, directory=False):
    info = path.lstat()
    expected = stat.S_ISDIR(info.st_mode) if directory else stat.S_ISREG(info.st_mode)
    if not expected or info.st_uid != os.getuid() or stat.S_IMODE(info.st_mode) != mode:
        raise ValueError(f'Expected an owned, non-symlink {mode:o} signing {"directory" if directory else "file"}.')


def write_private(path, data):
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, 'wb') as stream:
        stream.write(data)
        stream.flush()
        os.fsync(stream.fileno())


def certificate(keytool, key, env):
    der = run([keytool, '-exportcert', '-alias', ALIAS, '-keystore', str(key),
               '-storepass:env', PASSWORD_ENV], env)
    digest = hashlib.sha256(der).hexdigest()
    if not der or digest == CORE_CERT:
        raise ValueError('RC requires its own certificate, distinct from Core.')
    return digest


def signing_material(keytool, expected_certificate=None):
    data = Path(os.environ.get('XDG_DATA_HOME') or Path.home() / '.local/share')
    if not data.is_absolute():
        raise ValueError('XDG_DATA_HOME must be absolute.')
    directory = data / 'rc/signing'
    if directory.resolve().is_relative_to(ROOT):
        raise ValueError('The RC signing directory must be outside the repository.')
    created = False
    if expected_certificate is None:
        directory.parent.mkdir(parents=True, exist_ok=True)
        try:
            directory.mkdir(mode=0o700)
            created = True
        except FileExistsError:
            pass
    private_path(directory, 0o700, directory=True)
    key, password_file, fingerprint = (directory / name for name in ('preview.p12', 'password', 'certificate.sha256'))
    complete = {key.name, password_file.name, fingerprint.name}
    present = {path.name for path in directory.iterdir()}
    if not created and (not complete <= present or present - complete - {'.lock'}):
        raise ValueError('Existing RC signing state is incomplete or unexpected; it was not changed.')
    lock_fd = os.open(directory / '.lock', os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    lock = os.fdopen(lock_fd, 'r+b')
    try:
        private_path(directory / '.lock', 0o600)
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if created:
            password = secrets.token_hex(32)
            write_private(password_file, (password + '\n').encode('ascii'))
        else:
            for path in (key, password_file, fingerprint):
                private_path(path, 0o600)
            password = password_file.read_text('ascii').strip()
            if not re.fullmatch(r'[0-9a-f]{64}', password):
                raise ValueError('Existing RC password file has an unexpected format.')
        env = {**os.environ, PASSWORD_ENV: password}
        if created:
            run([keytool, '-genkeypair', '-noprompt', '-storetype', 'PKCS12', '-keystore', str(key),
                 '-alias', ALIAS, '-keyalg', 'RSA', '-keysize', '3072', '-validity', '10000',
                 '-dname', 'CN=RC Preview,OU=Local Preview,O=SmallThingz',
                 '-storepass:env', PASSWORD_ENV, '-keypass:env', PASSWORD_ENV], env)
            key.chmod(0o600)
            private_path(key, 0o600)
            digest = certificate(keytool, key, env)
            write_private(fingerprint, (digest + '\n').encode('ascii'))
        else:
            digest = certificate(keytool, key, env)
            if fingerprint.read_text('ascii').strip() != digest:
                raise ValueError('Existing RC certificate pin does not match its key; nothing was replaced.')
            if expected_certificate is not None and digest != expected_certificate:
                raise ValueError('Existing RC certificate does not match the required update signer.')
        return key, env, digest, lock
    except BaseException:
        lock.close()
        # An interrupted initial key creation stays incomplete and is never regenerated automatically.
        raise


def declared_core_classes(dump):
    descriptors = re.findall(r"^\s*Class descriptor\s+: '(L[^']+;)'", dump, re.M)
    if not descriptors:
        raise ValueError('DEX inspection returned no class declarations.')
    core = sorted(name for name in descriptors if name.startswith('Ldev/aicore/'))
    owned = r'Ldev/aicore/app/(?:phone/[^;]+|R(?:\$[^;]+)?|BuildConfig);'
    if any(not re.fullmatch(owned, name) for name in core):
        raise ValueError('Unexpected declared Core or IPC class outside RC phone and generated R/BuildConfig.')
    return core


def standalone_payload(apk, dexdump, stage):
    core = []
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        libraries = {name for name in names if name.startswith('lib/') and name.endswith('.so')}
        native = 'lib/arm64-v8a/'
        bridge = native + 'libphone_bridge.so'
        launcher = native + 'librc_tunnel_launcher.so'
        runtimes = {native + 'librc_openai_tunnel.so', native + 'librc_cloudflared.so'}
        if bridge not in libraries or libraries - {bridge, launcher} - runtimes:
            raise ValueError('Unexpected native payload in control.')
        if bool(libraries & runtimes) != (launcher in libraries):
            raise ValueError('Tunnel clients and their Android launcher must be packaged together.')
        if 'assets/control-chatgpt-tunnel' in names and native + 'librc_openai_tunnel.so' not in libraries:
            raise ValueError('Private ChatGPT settings require the OpenAI tunnel runtime.')
        for name in names:
            if name.startswith('assets/') and (name.startswith(('assets/models/', 'assets/model/')) or
                    Path(name).suffix.lower() in {'.gguf', '.tflite', '.onnx', '.ort', '.safetensors', '.pte'} or
                    Path(name).name == 'model-probe-identity.json'):
                raise ValueError('Unexpected model asset in standalone RC.')
            if re.fullmatch(r'classes\d*\.dex', name):
                dex = stage / name
                with dex.open('xb') as stream:
                    stream.write(archive.read(name))
                try:
                    core.extend(declared_core_classes(run([str(dexdump), str(dex)]).decode('utf-8')))
                finally:
                    dex.unlink()
    return {'nativeLibraries': sorted(libraries), 'retainedCoreNamespaceDeclarations': core,
            'scope': 'Actual class declarations permit the owned phone namespace and generated R/BuildConfig. This does not establish source/dependency closure of R8-obfuscated classes; the Gradle dependency/source manifest provides that evidence.'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sdk', type=Path, default=Path(os.environ.get('ANDROID_SDK_ROOT') or os.environ.get('ANDROID_HOME') or Path.home() / '.android/sdk'))
    parser.add_argument('--keytool', default=str(Path(os.environ['JAVA_HOME']) / 'bin/keytool') if os.environ.get('JAVA_HOME') else shutil.which('keytool'))
    parser.add_argument('--output-dir', type=Path, default=ROOT / 'dist', help='Keep a candidate separate from dist.')
    parser.add_argument('--expected-certificate', help='Require the existing signer by its SHA-256 fingerprint.')
    args = parser.parse_args()
    if args.expected_certificate is not None and not re.fullmatch(r'[0-9a-f]{64}', args.expected_certificate):
        parser.error('--expected-certificate must be a lowercase SHA-256 fingerprint')
    os.umask(0o077)
    output = args.output_dir.absolute()
    unsigned = ROOT / 'app/build/outputs/apk/release/app-release-unsigned.apk'
    mapping = ROOT / 'app/build/outputs/mapping/release/mapping.txt'
    audit = ROOT / 'scripts/release-audit.py'
    tools = args.sdk / 'build-tools/37.0.0'
    signer = tools / 'apksigner'
    executables = (signer, tools / 'aapt', tools / 'zipalign', tools / 'dexdump')
    if not args.keytool or not shutil.which(args.keytool) or not all(path.is_file() for path in (unsigned, mapping, audit)) or mapping.stat().st_size == 0 or not all(os.access(path, os.X_OK) for path in executables):
        raise ValueError('Build the RC release and its R8 mapping first; the SDK signer and keytool must be available.')
    for directory in (ROOT / 'build', output):
        if directory.is_symlink():
            raise ValueError('Artifact directories must not be symlinks.')
        directory.mkdir(exist_ok=True)
    with zipfile.ZipFile(unsigned) as archive:
        private = bool(set(archive.namelist()) & {'assets/control-mcp', 'assets/control-chatgpt-tunnel'})
    if private:
        private_path(output, 0o700, directory=True)
        if output.resolve().is_relative_to(ROOT) and not output.resolve().is_relative_to(ROOT / 'build'):
            raise ValueError('Write credential-bearing APKs to an owner-only build directory.')
    key, env, digest, lock = signing_material(args.keytool, args.expected_certificate)
    try:
        with tempfile.TemporaryDirectory(prefix='.rc-sign-', dir=output) as temporary:
            stage = Path(temporary)
            apk = stage / 'control-arm64-v8a.apk'
            compressed_mapping = stage / 'control-arm64-v8a-mapping.txt.gz'
            receipt = stage / 'control-arm64-v8a-release.json'
            run([str(signer), 'sign', '--ks', str(key), '--ks-key-alias', ALIAS,
                 '--ks-pass', 'env:' + PASSWORD_ENV, '--key-pass', 'env:' + PASSWORD_ENV,
                 '--out', str(apk), str(unsigned)], env)
            with mapping.open('rb') as source, compressed_mapping.open('xb') as target:
                with gzip.GzipFile(filename='', fileobj=target, mode='wb', mtime=0) as compressed:
                    shutil.copyfileobj(source, compressed)
            payload = standalone_payload(apk, tools / 'dexdump', stage)
            run([sys.executable, str(audit), '--sdk', str(args.sdk), '--package', 'app.smallthingz.control',
                 '--version', '0.1.0', '--expected-certificate', digest,
                 '--expected-abi', apk.name + '=arm64-v8a', '--mapping', str(compressed_mapping),
                 '--relative-paths', '--output', str(receipt), str(apk)])
            report = json.loads(receipt.read_text())
            report['standalone_payload'] = payload
            receipt.write_text(json.dumps(report, indent=2) + '\n')
            checksum = stage / (apk.name + '.sha256')
            artifact = output / apk.name
            checksum_path = artifact.relative_to(ROOT) if artifact.is_relative_to(ROOT) else artifact
            checksum.write_text(f"{report['apks'][0]['sha256']}  {checksum_path}\n", encoding='ascii')
            # Each artifact replacement is atomic. Publish the hash-binding receipt last.
            for path in (compressed_mapping, apk, checksum, receipt):
                path.chmod(0o600 if private else 0o644)
                with path.open('rb') as stream:
                    os.fsync(stream.fileno())
                os.replace(path, output / path.name)
            directory_fd = os.open(output, os.O_RDONLY | os.O_DIRECTORY)
            try:
                os.fsync(directory_fd)
            finally:
                os.close(directory_fd)
            print(json.dumps({'state': 'preview_signed_and_audited', 'apk': str(artifact),
                              'certificateSha256': digest, 'production': False, 'published': False}))
    finally:
        lock.close()
    return 0


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        print(f'control preview signing failed: {error}', file=sys.stderr)
        raise SystemExit(1)
