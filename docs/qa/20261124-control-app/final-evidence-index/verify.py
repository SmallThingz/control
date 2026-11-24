#!/usr/bin/env python3
"""Offline archive checks only: no build, device, network or private-file reads."""
import collections
import gzip
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import sys
import urllib.parse
import xml.etree.ElementTree as ET

BASE = Path(__file__).resolve().parent.parent
ROOT = BASE.parents[2]
SOURCE = "67361ac238073f0810562f89a7963f65b5189846"
errors = []
report = {
    "schema": 1,
    "scope": "Local archive manifests, recoverable originals, Markdown links/anchors, frozen Git inputs and final public receipts. Excludes this index packet's own manifest to avoid a self-referential snapshot.",
    "qualification_accepted": False, "stored_file_checks": 0,
    "original_file_checks": 0, "derived_originals_not_reconstructed": [],
    "manifest_sha256": {}, "local_markdown_links_checked": 0,
    "local_markdown_anchors_checked": 0, "local_only_links": [],
}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def check(ok, label):
    if not ok:
        errors.append(label)


def read_json(path):
    data = path.read_bytes()
    return json.loads(gzip.decompress(data) if path.suffix == ".gz" else data)


def verify(data, expected_hash, size, label):
    check(digest(data) == expected_hash, label + ": SHA-256 mismatch")
    check(size is None or len(data) == size, label + ": size mismatch")


for manifest in sorted(BASE.rglob("manifest.json")):
    if manifest.parent == Path(__file__).resolve().parent:
        continue
    doc = read_json(manifest)
    report["manifest_sha256"][str(manifest.relative_to(BASE))] = digest(manifest.read_bytes())
    if "attempts" in doc:
        for attempt in doc["attempts"]:
            for row in attempt["files"].values():
                if "archive" in row:
                    p = manifest.parent / row["archive"]
                    verify(gzip.decompress(p.read_bytes()), row["sha256"],
                           row["bytes"], str(p.relative_to(BASE)))
                    report["original_file_checks"] += 1
        continue
    for name, row in doc.get("files", doc).items():
        if not isinstance(row, dict):
            continue
        stored = row.get("sha256", row.get("stored_sha256", row.get("archive_sha256")))
        if stored is None:
            continue
        p = manifest.parent / name
        label = str(p.relative_to(BASE))
        if not p.is_file():
            errors.append(label + ": missing manifest member")
            continue
        data = p.read_bytes()
        verify(data, stored, row.get("bytes", row.get("stored_bytes", row.get("archive_bytes"))), label)
        report["stored_file_checks"] += 1
        original = row.get("source_sha256", row.get("uncompressed_sha256"))
        if original is None:
            continue
        if row.get("encoding", "").startswith("derived") or row.get("kind", "").startswith("derived"):
            report["derived_originals_not_reconstructed"].append(label)
            continue
        # Already-compressed source files retain their compressed original hash.
        if original == stored or row.get("source_encoding") == "gzip":
            raw = data
        else:
            raw = gzip.decompress(data) if p.suffix == ".gz" else data
        verify(raw, original, row.get("source_bytes", row.get("uncompressed_bytes")), label + " original")
        report["original_file_checks"] += 1


def prose(path):
    return re.sub(r"(?ms)^\x60{3}.*?^\x60{3}[^\n]*$", "", path.read_text())


def heading_ids(path):
    seen = collections.Counter()
    ids = set()
    for heading in re.findall(r"(?m)^#{1,6}\s+(.+?)\s*#*\s*$", prose(path)):
        slug = re.sub(r"[^\w\- ]", "", heading.lower()).replace(" ", "-")
        n = seen[slug]
        seen[slug] += 1
        ids.add(slug + (f"-{n}" if n else ""))
    return ids


for path in sorted(BASE.rglob("*.md")):
    for target in re.findall(r"\[[^\]]*\]\(([^\s)]+)(?:\s+\"[^\"]*\")?\)", prose(path)):
        url = urllib.parse.urlsplit(target)
        if url.scheme or url.netloc:
            continue
        report["local_markdown_links_checked"] += 1
        linked = (path.parent / urllib.parse.unquote(url.path)).resolve() if url.path else path
        if ".tmp" in linked.parts:
            report["local_only_links"].append({
                "document": str(path.relative_to(BASE)), "target": target,
                "disposition": "untracked local-only archive; see local-retention.json"})
            continue
        check(linked.is_file(), f"{path.relative_to(BASE)}: missing link {target}")
        if url.fragment and linked.is_file() and linked.suffix == ".md":
            report["local_markdown_anchors_checked"] += 1
            check(urllib.parse.unquote(url.fragment) in heading_ids(linked),
                  f"{path.relative_to(BASE)}: missing anchor {target}")


def git_inputs(revision, inventory):
    request = "".join(f"{revision}:{name}\n" for name in inventory).encode()
    result = subprocess.run(["git", "cat-file", "--batch"], cwd=ROOT, input=request,
                            stdout=subprocess.PIPE, check=True)
    stream = io.BytesIO(result.stdout)
    for name, expected in inventory.items():
        header = stream.readline().decode().split()
        if len(header) != 3 or header[1] != "blob":
            raise ValueError(f"Missing source blob: {revision}:{name}")
        data = stream.read(int(header[2]))
        check(stream.read(1) == b"\n", "Invalid git batch boundary")
        verify(data, expected, None, f"{revision}:{name}")
    check(stream.read() == b"", "Unexpected git batch output")
    return len(inventory)


release = BASE / "final-673-release"
inventory = read_json(release / "build/source-hashes.json.gz")
report["final_source_git_blobs_checked"] = git_inputs(SOURCE, inventory)
check(inventory == read_json(BASE / "final-673-qa-build/source-hashes.json.gz"),
      "QA and release inventories differ")
jvm = read_json(BASE / "plugin-candidate-jvm-v3/unit-source.json.gz")["files"]
check(all(inventory.get(k) == v for k, v in jvm.items()), "JVM v3 inputs differ")
report["jvm_v3_inputs_matching_final"] = len(jvm)
observer = read_json(BASE / "physical-floating-v8/source-before.json.gz")
report["v8_observer_git_blobs_checked"] = git_inputs(observer["revision"], observer["files"])
results = read_json(release / "build/results.json")
check([r["name"] for r in results] == ["qa", "release"], "Incomplete build results")
check(all(r["exit_code"] == 0 for r in results), "Nonzero build result")
for result in results:
    p = (BASE / "final-673-qa-build/qa.log.gz" if result["name"] == "qa"
         else release / "build/release.log.gz")
    verify(gzip.decompress(p.read_bytes()), result["log_sha256"], None, result["name"] + " log")
lint = ET.fromstring(gzip.decompress((release / "build/lint-results-release.xml.gz").read_bytes()))
report["release_lint_issues"] = dict(collections.Counter(x.get("severity") for x in lint.findall("issue")))
check(report["release_lint_issues"] == {"Warning": 150}, "Unexpected release lint counts")
provenance = read_json(release / "build/provenance.json")
check(provenance["commit"] == SOURCE and provenance["source_differences"] == [], "Source provenance")
source = read_json(release / "release/source-receipt.json")
check(source["source_commit"] == SOURCE, "Signing source")
verify(gzip.decompress((release / "build/source-hashes.json.gz").read_bytes()),
       source["source_hash_receipt_sha256"], None, "Signing source inventory")
verify((release / "build/provenance.json").read_bytes(),
       source["build_provenance_sha256"], None, "Signing provenance")
for name in ["control-arm64-v8a-release.json", "control-arm64-v8a-current-audit.json"]:
    row = source["files"][name]
    verify((release / "release" / name).read_bytes(), row["sha256"], row["bytes"], name)
    audit = read_json(release / "release" / name)
    check(audit["result"] == "pass" and audit["mode"] == "preview", name + ": audit status")
    apk = audit["apks"][0]
    check(apk["sha256"] == source["files"]["control-arm64-v8a.apk"]["sha256"], name + ": APK")
    check(apk["certificate_sha256"] == source["certificate_sha256"], name + ": signer")
    check(not any(apk[k] for k in ["debuggable", "test_only", "shell_profileable"]),
          name + ": packaging flags")
    check(apk["bootstrap_credential_assets"] == [], name + ": bootstrap assets")
supplement = read_json(release / "rd-supplement.json")
for name, row in supplement["artifacts"].items():
    check(all(row[k] == source["files"][name][k] for k in ["bytes", "sha256"]), name + ": RD rehash")
report["release_apk_sha256"] = source["files"]["control-arm64-v8a.apk"]["sha256"]
report["release_artifacts_rehashed_on_rd"] = len(supplement["artifacts"])
report["errors"] = errors
report["archive_consistency_passed"] = not errors
print(json.dumps(report, indent=2, sort_keys=True))
sys.exit(1 if errors else 0)
