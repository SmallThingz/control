#!/usr/bin/env python3
"""Prepare the Kotlin UI source pinned by RC and Reverb."""
from hashlib import sha256
from argparse import ArgumentParser
import json
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[1]
PINS = ROOT / 'third_party/native-ui'
SOURCE = json.loads((PINS / 'source.json').read_text(encoding='utf-8'))
URL = SOURCE['repository']
REVISION = SOURCE['base_commit']
BOOTSTRAP = SOURCE['bootstrap']
PUBLIC_COMMIT = BOOTSTRAP['public_commit']


def git(path, *args):
    return subprocess.check_output(['git', '-C', str(path), *args], text=True).strip()


def prepare_revision(path):
    if (path.is_symlink() or git(path, 'rev-parse', '--show-toplevel') != str(path.resolve())
            or git(path, 'remote', 'get-url', 'origin') != URL
            or git(path, 'status', '--porcelain', '--untracked-files=all')):
        raise SystemExit(f'Expected a clean checkout of {URL} in {path}.')
    current = git(path, 'rev-parse', 'HEAD')
    if current == REVISION:
        return
    if current != PUBLIC_COMMIT and current not in BOOTSTRAP.get('upgrade_from', []):
        raise SystemExit(f'Expected the recorded base or a pinned upgrade revision in {path}.')

    bundle = PINS / BOOTSTRAP['bundle']
    if sha256(bundle.read_bytes()).hexdigest() != BOOTSTRAP['bundle_sha256']:
        raise SystemExit(f'Kotlin UI bundle checksum mismatch: {bundle}.')
    git(path, 'bundle', 'verify', '--quiet', str(bundle))
    git(path, 'fetch', '--quiet', '--no-tags', str(bundle), 'HEAD')
    if git(path, 'rev-parse', 'FETCH_HEAD') != REVISION:
        raise SystemExit(f'Kotlin UI bundle must supply {REVISION}.')
    git(path, 'checkout', '--quiet', '--detach', REVISION)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('cache', type=Path)
    cache = parser.parse_args().cache
    cache.parent.mkdir(parents=True, exist_ok=True)
    if not cache.exists():
        with TemporaryDirectory(prefix='.native-ui-', dir=cache.parent) as staging:
            checkout = Path(staging) / 'checkout'
            checkout.mkdir()
            git(checkout, 'init', '--quiet')
            git(checkout, 'remote', 'add', 'origin', URL)
            git(checkout, 'fetch', '--quiet', '--depth=1', 'origin', PUBLIC_COMMIT)
            git(checkout, 'checkout', '--quiet', '--detach', 'FETCH_HEAD')
            prepare_revision(checkout)
            try:
                checkout.rename(cache)
            except OSError:
                if not cache.is_dir():
                    raise
    prepare_revision(cache)
    print(f'Native UI ready at {REVISION}.')


if __name__ == '__main__':
    main()
