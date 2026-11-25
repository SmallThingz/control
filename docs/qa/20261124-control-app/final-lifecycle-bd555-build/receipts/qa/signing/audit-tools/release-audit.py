#!/usr/bin/env python3
"""Inspect already-built APKs; this does not build, install, or prove device behavior."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import sys
import zipfile

from release_payload import require_credential_free_apk, inspect_current_control_payload


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def certificate_digest(value):
    normalized = re.sub(r"[:\s]", "", value).lower()
    if not re.fullmatch(r"[0-9a-f]{64}", normalized):
        raise ValueError("Expected certificate must be a SHA-256 digest")
    return normalized


def elf_load_segments(data):
    if len(data) < 64 or data[:4] != b"\x7fELF" or data[5] not in (1, 2):
        raise ValueError("Invalid native ELF header")
    endian = "<" if data[5] == 1 else ">"
    if data[4] == 2:
        offset = struct.unpack_from(endian + "Q", data, 32)[0]
        size, count = struct.unpack_from(endian + "HH", data, 54)
        expected_size = 56
        fields = (8, 16, 48, "Q")
    elif data[4] == 1:
        offset = struct.unpack_from(endian + "I", data, 28)[0]
        size, count = struct.unpack_from(endian + "HH", data, 42)
        expected_size = 32
        fields = (4, 8, 28, "I")
    else:
        raise ValueError("Unsupported native ELF class")
    if size < expected_size or count == 0 or offset + size * count > len(data):
        raise ValueError("Invalid native ELF program headers")
    segments = []
    for index in range(count):
        start = offset + index * size
        if struct.unpack_from(endian + "I", data, start)[0] != 1:
            continue
        file_offset, address, alignment = (
            struct.unpack_from(endian + fields[3], data, start + field)[0]
            for field in fields[:3]
        )
        if alignment < 16384 or alignment & (alignment - 1) or file_offset % 16384 != address % 16384:
            raise ValueError("Native PT_LOAD segment is not 16 KiB aligned")
        segments.append({"offset": file_offset, "address": address, "alignment": alignment})
    if not segments:
        raise ValueError("Native ELF has no loadable segments")
    return segments


def native_inventory(apk):
    libraries = []
    with zipfile.ZipFile(apk) as archive, apk.open("rb") as source:
        names = [item.filename for item in archive.infolist()]
        if len(names) != len(set(names)):
            raise ValueError("APK contains duplicate ZIP entries")
        for item in archive.infolist():
            if not re.fullmatch(r"lib/[^/]+/[^/]+\.so", item.filename):
                continue
            if item.file_size > 256 * 1024 * 1024:
                raise ValueError("Native library exceeds audit memory bound")
            source.seek(item.header_offset)
            header = source.read(30)
            if len(header) != 30 or header[:4] != b"PK\x03\x04":
                raise ValueError("Invalid native ZIP local header")
            name_size, extra_size = struct.unpack_from("<HH", header, 26)
            data_offset = item.header_offset + 30 + name_size + extra_size
            if item.compress_type == zipfile.ZIP_STORED and data_offset % 16384:
                raise ValueError("Stored native library is not 16 KiB ZIP aligned")
            data = archive.read(item)
            segments = elf_load_segments(data)
            abi = item.filename.split("/")[1]
            machine = struct.unpack_from(("<" if data[5] == 1 else ">") + "H", data, 18)[0]
            expected = {"arm64-v8a": (2, 183), "x86_64": (2, 62), "armeabi-v7a": (1, 40), "x86": (1, 3)}
            if expected.get(abi) != (data[4], machine):
                raise ValueError("Native ELF architecture does not match its APK ABI directory")
            libraries.append({
                "path": item.filename,
                "bytes": item.file_size,
                "compressed_bytes": item.compress_size,
                "zip_method": item.compress_type,
                "zip_data_offset": data_offset,
                "abi": abi, "elf_machine": machine, "load_segments": segments,
            })
    return libraries


def tool(command):
    result = subprocess.run(command, text=True, capture_output=True)
    if result.returncode:
        raise ValueError(f"{Path(command[0]).name} failed with exit {result.returncode}")
    return result.stdout


def manifest_boolean(manifest, name):
    lines = [line for line in manifest.splitlines() if re.search(rf"\bandroid:{re.escape(name)}(?:\(|=)", line)]
    if not lines:
        return False
    if len(lines) != 1:
        raise ValueError(f"Duplicate android:{name} manifest flag")
    value = lines[0].split("=", 1)[-1].strip()
    match = re.fullmatch(r"\(type 0x(1[0-9a-f])\)0x([0-9a-f]+)", value, re.I)
    if match is None:
        raise ValueError(f"Unrecognized android:{name} manifest flag")
    return int(match[2], 16) != 0


def shell_profileable(manifest):
    lines = manifest.splitlines()
    starts = []
    parents = []
    for index, line in enumerate(lines):
        element = re.match(r"(\s*)E: ([^\s(]+)", line)
        if element is None:
            continue
        indent = len(element[1])
        while parents and parents[-1][0] >= indent:
            parents.pop()
        if element[2] == "profileable":
            if [name for _, name in parents] != ["manifest", "application"]:
                raise ValueError("profileable must be a direct application child")
            starts.append(index)
        parents.append((indent, element[2]))
    if not starts:
        return False
    if len(starts) != 1:
        raise ValueError("Duplicate profileable manifest element")
    start = starts[0]
    indent = len(lines[start]) - len(lines[start].lstrip())
    end = start + 1
    while end < len(lines) and len(lines[end]) - len(lines[end].lstrip()) > indent:
        end += 1
    block = "\n".join(lines[start + 1:end])
    if re.search(r"^\s*E:", block, re.M):
        raise ValueError("profileable cannot contain child elements")
    enabled = not re.search(r"\bandroid:enabled(?:\(|=)", block) or manifest_boolean(block, "enabled")
    return enabled and manifest_boolean(block, "shell")


def audit(apk, sdk, expected, production, package, version):
    require_credential_free_apk(apk)
    tools = sdk / "build-tools" / "37.0.0"
    signatures = tool([str(tools / "apksigner"), "verify", "--verbose", "--print-certs", str(apk)])
    digests = set(re.findall(r"certificate SHA-256 digest: ([0-9a-fA-F]{64})", signatures))
    if not re.search(r"^Number of signers: 1$", signatures, re.M) or len(digests) != 1:
        raise ValueError("APK must have exactly one verified signing certificate")
    digest = next(iter(digests)).lower()
    if expected is not None and digest != expected:
        raise ValueError("APK signing certificate does not match the expected digest")
    subjects = re.findall(r"certificate DN: (.+)", signatures)
    if production and any(re.search(r"(?:^|,)\s*CN\s*=\s*Android\s*Debug\s*(?:,|$)", subject, re.I) for subject in subjects):
        raise ValueError("Production APK uses an Android debug certificate")
    badging = tool([str(tools / "aapt"), "dump", "badging", str(apk)])
    line = next((line for line in badging.splitlines() if line.startswith("package: ")), "")
    values = dict(re.findall(r"(\w+)='([^']*)'", line))
    if not values.get("name") or values.get("versionName") != version:
        raise ValueError("APK package metadata or version is invalid")
    if package is not None and values["name"] != package:
        raise ValueError("APK package does not match the expected application")
    if "application-debuggable" in badging:
        raise ValueError("APK is debuggable")
    manifest = tool([str(tools / "aapt"), "dump", "xmltree", str(apk), "AndroidManifest.xml"])
    if manifest_boolean(manifest, "debuggable"):
        raise ValueError("APK is debuggable")
    if manifest_boolean(manifest, "testOnly"):
        raise ValueError("APK is test-only")
    tool([str(tools / "zipalign"), "-c", "-P", "16", "4", str(apk)])
    return {
        "path": str(apk), "bytes": apk.stat().st_size, "sha256": sha256(apk),
        "package": values["name"], "version_name": values["versionName"],
        "version_code": int(values["versionCode"]), "certificate_sha256": digest,
        "certificate_subjects": subjects, "debuggable": False, "test_only": False,
        "shell_profileable": shell_profileable(manifest),
        "bootstrap_credential_assets": [],
        "native_libraries": native_inventory(apk),
    }


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", nargs="+", type=Path)
    parser.add_argument("--sdk", type=Path, default=Path(os.environ.get("ANDROID_HOME", str(Path.home() / ".android/sdk"))))
    parser.add_argument("--expected-certificate", type=certificate_digest)
    parser.add_argument("--production", action="store_true")
    parser.add_argument("--require-profileable", action="store_true")
    parser.add_argument("--package")
    parser.add_argument("--version", default="0.1.0")
    parser.add_argument("--minimum-version-code", type=int)
    parser.add_argument("--current-control", action="store_true",
                        help="Require current embedded Python/topics, both pinned tunnels and public notices")
    parser.add_argument("--mapping", type=Path)
    parser.add_argument("--expected-abi", action="append", default=[], metavar="APK=ABI[,ABI]", help="Bind every APK filename to its exact native ABI set")
    parser.add_argument("--relative-paths", action="store_true", help="Record artifact basenames beside the output report")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args(argv)
    if args.production and args.expected_certificate is None:
        parser.error("--production requires --expected-certificate")
    try:
        rows = [audit(p.resolve(), args.sdk, args.expected_certificate, args.production, args.package, args.version) for p in args.apk]
        if args.minimum_version_code is not None:
            if args.minimum_version_code < 1 or any(row["version_code"] < args.minimum_version_code for row in rows):
                raise ValueError("APK version code is below the required update floor")
        if args.current_control:
            for path, row in zip(args.apk, rows):
                with zipfile.ZipFile(path) as archive:
                    row["control_payload"] = inspect_current_control_payload(archive)
        if args.require_profileable and any(not row["shell_profileable"] for row in rows):
            raise ValueError("APK is not shell-profileable")
        if args.expected_abi:
            expected_abis = {}
            for value in args.expected_abi:
                name, separator, abis = value.partition("=")
                if not separator or not name or not abis or name in expected_abis:
                    raise ValueError("Invalid or duplicate expected ABI mapping")
                expected_abis[name] = set(abis.split(","))
            if len({p.name for p in args.apk}) != len(args.apk) or expected_abis.keys() != {p.name for p in args.apk}:
                raise ValueError("Expected ABI mappings must name every APK exactly once")
            for row in rows:
                if {lib["abi"] for lib in row["native_libraries"]} != expected_abis[Path(row["path"]).name]:
                    raise ValueError("APK native ABIs do not match its expected filename binding")
        if len({row["certificate_sha256"] for row in rows}) != 1:
            raise ValueError("APK signing certificates differ")
        report = {
            "result": "pass", "mode": "production" if args.production else "preview",
            "scope": "Signature, manifest, absence of bootstrap credential assets, and 16 KiB packaging checks.",
            "apks": rows,
        }
        if args.mapping is not None:
            if args.mapping.stat().st_size == 0:
                raise ValueError("R8 mapping is empty")
            report["r8_mapping"] = {"path": str(args.mapping.resolve()), "bytes": args.mapping.stat().st_size, "sha256": sha256(args.mapping)}
        if args.relative_paths:
            if args.output is None:
                raise ValueError("--relative-paths requires --output")
            directory = args.output.resolve().parent
            paths = [*args.apk, *([args.mapping] if args.mapping is not None else [])]
            if any(path.resolve().parent != directory for path in paths):
                raise ValueError("Relative artifacts must be beside the output report")
            for row in rows:
                row["path"] = Path(row["path"]).name
            if "r8_mapping" in report:
                report["r8_mapping"]["path"] = args.mapping.name
        encoded = json.dumps(report, indent=2) + "\n"
        if args.output:
            args.output.write_text(encoded)
        else:
            print(encoded, end="")
        return 0
    except (OSError, ValueError, KeyError, struct.error, zipfile.BadZipFile, subprocess.TimeoutExpired) as error:
        print(f"Release audit failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
