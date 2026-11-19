#!/usr/bin/env python3
"""Fetch RC's published UI dependency at its reviewed commit."""
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / 'build/dependencies/native-ui'
URL = 'https://github.com/SmallThingz/kotlin-ui.git'
REVISION = '019b36169b6b24c021a246ea66c61aa0d16e5690'


def git(path, *args):
    return subprocess.check_output(['git', '-C', str(path), *args], text=True).strip()


def verify(path):
    if (path.is_symlink() or git(path, 'rev-parse', '--show-toplevel') != str(path.resolve())
            or git(path, 'remote', 'get-url', 'origin') != URL
            or git(path, 'rev-parse', 'HEAD') != REVISION
            or git(path, 'status', '--porcelain', '--untracked-files=all')):
        raise SystemExit(f'Expected a clean checkout of {URL} at {REVISION} in {path}.')


def main():
    CACHE.parent.mkdir(parents=True, exist_ok=True)
    if not CACHE.exists():
        with TemporaryDirectory(prefix='.native-ui-', dir=CACHE.parent) as staging:
            checkout = Path(staging) / 'checkout'
            checkout.mkdir()
            git(checkout, 'init', '--quiet')
            git(checkout, 'remote', 'add', 'origin', URL)
            git(checkout, 'fetch', '--quiet', '--depth=1', 'origin', REVISION)
            git(checkout, 'checkout', '--quiet', '--detach', 'FETCH_HEAD')
            verify(checkout)
            if not CACHE.exists():
                checkout.rename(CACHE)
    verify(CACHE)
    print(f'Native UI ready at {REVISION}.')


if __name__ == '__main__':
    main()
