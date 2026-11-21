#!/usr/bin/env python3
"""Prepare the published Kotlin UI source pinned by Control."""
from argparse import ArgumentParser
import json
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[1]
SOURCE = json.loads((ROOT / 'third_party/native-ui/source.json').read_text(encoding='utf-8'))
URL = SOURCE['repository']
REVISION = SOURCE['base_commit']


def git(path, *args):
    return subprocess.check_output(['git', '-C', str(path), *args], text=True).strip()


def verify_checkout(path):
    if (path.is_symlink() or git(path, 'rev-parse', '--show-toplevel') != str(path.resolve())
            or git(path, 'remote', 'get-url', 'origin') != URL
            or git(path, 'rev-parse', 'HEAD') != REVISION
            or git(path, 'status', '--porcelain', '--untracked-files=all')):
        raise SystemExit(f'Expected a clean checkout of {URL} at {REVISION} in {path}.')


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
            git(checkout, 'fetch', '--quiet', '--no-tags', '--depth=1', 'origin', REVISION)
            if git(checkout, 'rev-parse', 'FETCH_HEAD') != REVISION:
                raise SystemExit(f'GitHub did not supply the pinned Kotlin UI revision {REVISION}.')
            git(checkout, 'checkout', '--quiet', '--detach', REVISION)
            verify_checkout(checkout)
            try:
                checkout.rename(cache)
            except OSError:
                if not cache.is_dir():
                    raise
    verify_checkout(cache)
    print(f'Native UI ready at {REVISION}.')


if __name__ == '__main__':
    main()
