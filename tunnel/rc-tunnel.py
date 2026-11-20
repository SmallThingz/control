#!/usr/bin/env python3
"""Install and run the official runtime for Remote Control's MCP listener."""
import argparse
import fcntl
import getpass
import hashlib
import http.client
import os
from pathlib import Path
import platform
import re
import shutil
import socket
import sys
import tempfile
import time
import urllib.request
import zipfile

VERSION = '0.0.12'
DIGESTS = {
    'amd64': '31e9ece3f54f87126813fb206d465fd86b23462cc71734a787927b818f60d931',
    'arm64': 'f02bc770367e328f21614841eb27393d7f023256224a6dde31c8aa4d6dc763f5',
}
STATE = Path.home() / '.local' / 'share' / 'rc-tunnel'
INSTALL = STATE / VERSION
BINARY = INSTALL / 'tunnel-client-runtime'
HEALTH = STATE / 'health-url'


def install(archive):
    arch = {'x86_64': 'amd64', 'aarch64': 'arm64'}.get(platform.machine())
    if arch is None or sys.platform not in ('linux', 'android'):
        raise ValueError('This installer has pins for Linux amd64 and arm64 only.')
    stem = f'tunnel-client-runtime-v{VERSION}-linux-{arch}'
    url = f'https://github.com/openai/tunnel-client/releases/download/v{VERSION}/{stem}.zip'
    if INSTALL.exists():
        raise ValueError(f'An installation already exists at {INSTALL}.')
    with tempfile.TemporaryDirectory(dir=STATE) as work:
        work = Path(work)
        if archive is None:
            archive = work / 'release.zip'
            with urllib.request.urlopen(url, timeout=45) as source, archive.open('wb') as out:
                shutil.copyfileobj(source, out)
        with archive.open('rb') as source:
            digest = hashlib.sha256()
            for chunk in iter(lambda: source.read(1024 * 1024), b''):
                digest.update(chunk)
        if digest.hexdigest() != DIGESTS[arch]:
            raise ValueError('Official release archive SHA-256 mismatch.')
        payload = work / 'payload'
        payload.mkdir()
        with zipfile.ZipFile(archive) as release:
            for name in (BINARY.name, 'LICENSE', 'NOTICE', stem + '-licenses.txt', stem + '.spdx.json'):
                with release.open(name) as source, (payload / name).open('xb') as out:
                    shutil.copyfileobj(source, out)
        (payload / BINARY.name).chmod(0o700)
        payload.rename(INSTALL)
    print(f'Installed OpenAI runtime {VERSION} at {BINARY}')


def secret(name, prompt):
    value = os.environ.get(name)
    if value is None:
        if not sys.stdin.isatty():
            raise ValueError(f'Set {name} through a private environment or use an interactive terminal.')
        value = getpass.getpass(prompt)
    if not value or any(ord(c) < 33 or ord(c) > 126 for c in value):
        raise ValueError(f'Invalid {name}.')
    return value


def loopback_port(raw):
    if not re.fullmatch(r'[0-9]{1,5}', raw) or not 1 <= int(raw) <= 65535:
        raise argparse.ArgumentTypeError('expected a TCP port between 1 and 65535')
    return int(raw)


def wait_for_rc(upstream_port, timeout=180):
    print('Return to Remote Control and start the prepared session within three minutes.', flush=True)
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            with socket.create_connection(('127.0.0.1', upstream_port), timeout=1):
                return
        except ConnectionRefusedError:
            time.sleep(0.25)
    raise ValueError('Remote Control did not open its local MCP listener in time.')


def android_binary(bundle):
    folder = bundle.resolve(strict=True)
    runtime = folder / 'tunnel-client-runtime'
    manifest = folder / 'SHA256SUMS.txt'
    for path in (folder, runtime, manifest):
        info = path.lstat()
        if path.is_symlink() or info.st_uid != os.getuid() or info.st_mode & 0o022:
            raise ValueError('The Android runtime bundle must be owned and writable only by you.')
    if not manifest.is_file() or manifest.stat().st_size != 88:
        raise ValueError('The Android runtime bundle needs its original checksum manifest.')
    checksum = re.fullmatch(r'([0-9a-f]{64})  tunnel-client-runtime\n', manifest.read_text())
    if not runtime.is_file() or not os.access(runtime, os.X_OK) or not checksum or hashlib.sha256(runtime.read_bytes()).hexdigest() != checksum[1]:
        raise ValueError('The Android runtime bundle checksum or executable mode did not verify.')
    return runtime


def run(tunnel_id, wait=False, upstream_port=8766, android_runtime=None):
    if not re.fullmatch(r'tunnel_[a-zA-Z0-9_-]+', tunnel_id):
        raise ValueError('Expected a rc tunnel ID starting with tunnel_.')
    runtime = android_binary(android_runtime) if android_runtime is not None else BINARY
    if not runtime.is_file():
        raise ValueError('Install the official runtime first.')
    lock = os.open(STATE / 'run.lock', os.O_CREAT | os.O_RDWR, 0o600)
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    os.set_inheritable(lock, True)
    token = secret('RC_MCP_TOKEN', 'Remote Control MCP token: ')
    if not re.fullmatch('[0-9a-f]{64}', token):
        raise ValueError('Expected the 64-character Remote Control MCP token.')
    env = {k: os.environ[k] for k in ('HOME', 'PATH', 'SSL_CERT_FILE', 'SSL_CERT_DIR', 'TMPDIR') if k in os.environ}
    if android_runtime is not None:
        env['GODEBUG'] = 'netdns=cgo'
    env['RC_RUNTIME_KEY'] = secret('RC_RUNTIME_KEY', 'Dedicated OpenAI RC runtime key: ')
    env['RC_MCP_AUTH'] = 'Bearer ' + token
    HEALTH.unlink(missing_ok=True)
    if wait:
        wait_for_rc(upstream_port)
    os.execve(runtime, [str(runtime), 'run', '--control-plane.tunnel-id', tunnel_id,
                       '--control-plane.api-key', 'env:RC_RUNTIME_KEY',
                       '--mcp.server-url', f'http://127.0.0.1:{upstream_port}/mcp',
                       '--mcp.extra-headers', 'Authorization: env:RC_MCP_AUTH',
                       '--mcp.discovery-extra-headers', 'Authorization: env:RC_MCP_AUTH',
                       '--health.listen-addr', '127.0.0.1:0', '--health.url-file', str(HEALTH)], env)


def status():
    match = re.fullmatch(r'http://127\.0\.0\.1:(\d+)/?', HEALTH.read_text().strip())
    if not match:
        raise ValueError('Unexpected runtime health address.')
    conn = http.client.HTTPConnection('127.0.0.1', int(match[1]), timeout=3)
    try:
        for path in ('/readyz', '/metrics'):
            conn.request('GET', path)
            response = conn.getresponse()
            body = response.read(4 * 1024 * 1024)
            if response.status != 200:
                raise ValueError(f'{path} returned HTTP {response.status}.')
        metric = re.compile(rb'^commands_poll_last_successful_timestamp_seconds(?:\{[^\n]*\})?\s+(\S+)', re.M)
        if not any(float(value) > 0 for value in metric.findall(body)):
            raise ValueError('Waiting for a successful control-plane poll.')
        print('Remote Control runtime ready. A successful OpenAI control-plane poll was recorded.')
    finally:
        conn.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    commands.add_parser('install').add_argument('--archive', type=Path)
    run_command = commands.add_parser('run')
    run_command.add_argument('tunnel_id')
    run_command.add_argument('--upstream-port', type=loopback_port, default=8766,
                             help='Local TCP port of the RC MCP listener or dedicated forward (default: 8766).')
    run_command.add_argument('--wait-for-rc', action='store_true',
                             help='Prompt first, then wait for the RC session to open its local port.')
    run_command.add_argument('--android-runtime', type=Path,
                             help='Use an Android-native bundle built by build-android-runtime.sh.')
    commands.add_parser('status')
    args = parser.parse_args()
    os.umask(0o077)
    STATE.mkdir(mode=0o700, parents=True, exist_ok=True)
    if STATE.is_symlink() or STATE.stat().st_uid != os.getuid() or STATE.stat().st_mode & 0o077:
        raise ValueError('The rc tunnel state directory must be owner-private.')
    if args.command == 'install':
        install(args.archive)
    elif args.command == 'run':
        run(args.tunnel_id, args.wait_for_rc, args.upstream_port, args.android_runtime)
    else:
        status()


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, zipfile.BadZipFile, http.client.HTTPException) as error:
        sys.exit(str(error))
