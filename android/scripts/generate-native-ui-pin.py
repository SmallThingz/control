#!/usr/bin/env python3
"""Emit a strict schema-2 Kotlin UI pin from an exact local Git commit.

No checkout is modified, no network is used, and the resulting manifest
covers both source trees, including all current and future application roots.
"""
import argparse
import hashlib
import re
import subprocess
import sys

REPOSITORY = "https://github.com/SmallThingz/kotlin-ui.git"
FIXED = {
    "build.gradle",
    "gradle.properties",
    "scripts/foreground-resource-exporter/ExportNativeForegroundResources.kt",
    "applications/reverb/scripts/generate_reverb_brand_plate.py",
}
ROOTS = ("src/", "applications/")


def manifest(repo: str, revision: str) -> list[str]:
    if not re.fullmatch(r"[0-9a-f]{40}", revision):
        raise ValueError("revision must be an exact lowercase 40-character commit")
    git = ["git", "-C", repo]
    actual = subprocess.check_output(git + ["rev-parse", revision + "^{commit}"], text=True).strip()
    if actual != revision:
        raise ValueError("revision is not the exact commit")
    records = subprocess.check_output(git + ["ls-tree", "-rz", "--full-tree", revision]).split(b"\0")
    entries = {}
    for record in records:
        if not record:
            continue
        header, raw_path = record.split(b"\t", 1)
        mode, kind, oid = header.decode("ascii").split()
        path = raw_path.decode("utf-8")
        if path not in FIXED and not path.startswith(ROOTS):
            continue
        if (mode not in ("100644", "100755") or kind != "blob"
                or not re.fullmatch(r"[A-Za-z0-9_.\/+\-]+", path)
                or any(part in ("", ".", "..") for part in path.split("/"))
                or path in entries):
            raise ValueError("invalid or non-regular native-ui input: " + path)
        entries[path] = oid
    if not FIXED <= entries.keys() or any(not any(p.startswith(root) for p in entries) for root in ROOTS):
        raise ValueError("required native-ui input tree is incomplete")

    result = ["# Exact native-ui build inputs; SHA-256 values sorted by relative path.",
              "schema=2", "repository=" + REPOSITORY, "base_commit=" + revision,
              "files.count=" + str(len(entries))]
    # A single Git subprocess and one bounded blob at a time; no target or worktree copies.
    with subprocess.Popen(git + ["cat-file", "--batch"], stdin=subprocess.PIPE, stdout=subprocess.PIPE) as reader:
        assert reader.stdin is not None and reader.stdout is not None
        for path, oid in sorted(entries.items()):
            reader.stdin.write(oid.encode("ascii") + b"\n")
            reader.stdin.flush()
            header = reader.stdout.readline().split()
            if len(header) != 3 or header[:2] != [oid.encode("ascii"), b"blob"]:
                raise ValueError("missing native-ui blob: " + path)
            remaining = int(header[2])
            digest = hashlib.sha256()
            while remaining:
                chunk = reader.stdout.read(min(remaining, 65536))
                if not chunk:
                    raise ValueError("truncated native-ui blob: " + path)
                digest.update(chunk)
                remaining -= len(chunk)
            if reader.stdout.read(1) != b"\n":
                raise ValueError("invalid native-ui blob framing: " + path)
            result.append("file." + path + "=" + digest.hexdigest())
        reader.stdin.close()
        if reader.wait() != 0:
            raise ValueError("native-ui Git blob reader failed")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("repo", help="local Git repository containing the exact published commit")
    parser.add_argument("revision")
    args = parser.parse_args()
    try:
        print("\n".join(manifest(args.repo, args.revision)))
    except (ValueError, UnicodeError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
