#!/usr/bin/env python3
"""Reproduce the packaged Rust notices from Cargo's locked Android dependency graph."""
import hashlib
import json
from pathlib import Path
import subprocess

crate = Path(__file__).resolve().parent
metadata = json.loads(subprocess.check_output([
    "cargo", "metadata", "--locked", "--offline", "--format-version", "1",
    "--filter-platform", "aarch64-linux-android",
], cwd=crate))
packages = sorted((p for p in metadata["packages"] if p["source"]),
                  key=lambda p: (p["name"], p["version"]))
texts = {}


def add_text(path):
    text = path.read_text(encoding="utf-8").strip().replace("\r\n", "\n")
    digest = hashlib.sha256(text.encode()).hexdigest()[:16]
    if digest in texts and texts[digest] != text:
        raise ValueError("Duplicate document identifier")
    texts[digest] = text
    return f"{path.name} [{digest}]"


lines = ["Phone bridge third-party notices", "", "Adapted Streamable HTTP server code from codex-free (MIT).", add_text(crate / "LICENSE.codex-free"), "",
         "Android Rust runtime and build dependencies, as resolved by Cargo.lock."]
for package in packages:
    folder = Path(package["manifest_path"]).parent
    if package["name"] == "jni-sys-macros":
        # Published macro package omits the shared license files from its upstream repository.
        sibling = next(p for p in packages if p["name"] == "jni-sys" and p["version"] == package["version"] and p["repository"] == package["repository"])
        folder = Path(sibling["manifest_path"]).parent
    files = {p for p in folder.iterdir() if p.is_file() and p.name.upper().startswith(("LICENSE", "LICENCE", "COPYING", "NOTICE", "UNLICENSE", "PATENTS"))}
    if package.get("license_file"):
        files.add(folder / package["license_file"])
    if not files:
        raise ValueError(f"Missing license documents for {package['name']}")
    lines.extend(["", f"{package['name']} {package['version']} ({package['license'] or 'see license file'})",
                  package["repository"] or f"https://crates.io/crates/{package['name']}",
                  ", ".join(add_text(p) for p in sorted(files))])
for digest, text in sorted(texts.items()):
    lines.extend(["", f"--- [{digest}] ---", text])
out = crate.parents[1] / "app/src/main/assets/licenses/phone-bridge/NOTICE.txt"
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text("\n".join(lines) + "\n", encoding="utf-8")
print(f"Packaged {len(packages)} locked dependencies and {len(texts)} distinct license documents")
