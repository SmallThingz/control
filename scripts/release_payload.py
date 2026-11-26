"""Read APK payload metadata without extracting credentials or executing the APK."""

import hashlib
import io
import json
import zipfile

CREDENTIAL_ASSETS = frozenset({"assets/control-mcp", "assets/control-chatgpt-tunnel"})
ABI_DIR = "lib/arm64-v8a/"
CONTROL_LIBRARIES = frozenset(ABI_DIR + name for name in (
    "libphone_bridge.so", "librc_files.so", "librc_run.so", "librc_tunnel_launcher.so",
    "librc_openai_tunnel.so", "librc_cloudflared.so",
))
# jniLibs from target 3.13.16-0-arm64-v8a.zip, plus the Chaquopy 17.2.0 JNI library.
PYTHON_LIBRARIES = frozenset(ABI_DIR + name for name in (
    "libpython3.so", "libpython3.13.so", "libsqlite3_chaquopy.so", "libsqlite3_python.so",
    "libcrypto_chaquopy.so", "libcrypto_python.so", "libssl_chaquopy.so", "libssl_python.so",
    "libchaquopy_java.so",
))
PYTHON_ASSETS = "assets/chaquopy/"
PYTHON_APP = PYTHON_ASSETS + "app.imy"
PYTHON_STDLIB = PYTHON_ASSETS + "stdlib-arm64-v8a.imy"
PYTHON_REQUIRED_ASSETS = frozenset({
    PYTHON_APP, PYTHON_STDLIB, PYTHON_ASSETS + "stdlib-common.imy",
    PYTHON_ASSETS + "bootstrap.imy", PYTHON_ASSETS + "build.json",
})
PYTHON_APP_FILES = frozenset({"topics.py", "control_topics_adapter.py", "control_topics_archive.py"})
SQLITE_EXTENSION = "_sqlite3.cpython-313-aarch64-linux-android.so"
SQLITE_SHA256 = "962445ae677bb3ed18360dee871dbf23fcc094772acb1e7daeb4c0ad58704f65"
# Digest of the Control-patched engine. See topics/PROVENANCE.md for the upstream pin.
TOPICS_SHA256 = "bc52b8bca1a3dcfba3dfbabfcc60f1f97cd03303746dd3202c1002c740f2fb68"
TUNNEL_BINARIES = {
    ABI_DIR + "librc_openai_tunnel.so": "5f1d01a0ee50afd17608bef2a844f4bd6ff3eecf727c38994523a7c21e1cc9d1",
    ABI_DIR + "librc_cloudflared.so": "be226f356c308a3e66511650185cdc4008e92a81227d7c787a31cec062f29a02",
}
TUNNEL_NOTICES = frozenset({
    "assets/openai-tunnel-LICENSE.txt", "assets/openai-tunnel-NOTICE.txt",
    "assets/cloudflared-LICENSE.txt", "assets/cloudflared-THIRD-PARTY-NOTICES.txt",
})
PYTHON_NOTICES = {
    "assets/licenses/chaquopy.txt": "345a9fdfeed355d37b18569ef277ba56eb0ab7c0b17a08a90163ce8d33d2b862",
    "assets/licenses/cpython.txt": "78b12c3a81360b357002334f0e70ea0e92eebf7a9b358805c03c48484945f3bb",
    "assets/licenses/openssl-python.txt": "7d5450cb2d142651b8afa315b5f238efc805dad827d91ba367d8516bc9d49e7a",
}


def require_credential_free_apk(apk):
    with zipfile.ZipFile(apk) as archive:
        if CREDENTIAL_ASSETS.intersection(archive.namelist()):
            raise ValueError("APK contains a bundled credential asset and cannot be distributed")


def _read_limited(archive, name, limit):
    item = archive.getinfo(name)
    if not 0 < item.file_size <= limit:
        raise ValueError(f"Unexpected size for required APK entry {name}")
    return archive.read(item)


def _require_arm64_elf(archive, name):
    with archive.open(name) as source:
        header = source.read(64)
    if (len(header) < 64 or header[:6] != b"\x7fELF\x02\x01" or
            int.from_bytes(header[18:20], "little") != 183):
        raise ValueError(f"Expected an AArch64 ELF in {name}")


def inspect_control_native_payload(archive):
    names = archive.namelist()
    libraries = [name for name in names if name.startswith("lib/") and name.endswith(".so")]
    library_set = set(libraries)
    if len(library_set) != len(libraries):
        raise ValueError("APK contains duplicate native library entries")
    if library_set == CONTROL_LIBRARIES and not any(name.startswith(PYTHON_ASSETS) for name in names):
        return library_set, None
    expected = CONTROL_LIBRARIES | PYTHON_LIBRARIES
    if library_set != expected:
        raise ValueError("Unexpected native libraries or missing required ARM64 Control/Python libraries")
    if not PYTHON_REQUIRED_ASSETS <= set(names):
        raise ValueError("APK is missing required embedded Python assets")
    for name in PYTHON_REQUIRED_ASSETS | set(PYTHON_NOTICES):
        if names.count(name) != 1:
            raise ValueError(f"APK requires one {name} entry")
    metadata = json.loads(_read_limited(archive, PYTHON_ASSETS + "build.json", 128 * 1024))
    if not isinstance(metadata, dict) or metadata.get("python_version") not in ("3.13", "3.13.16"):
        raise ValueError("Expected the pinned Python 3.13 runtime")
    for name, digest in PYTHON_NOTICES.items():
        if hashlib.sha256(_read_limited(archive, name, 64 * 1024)).hexdigest() != digest:
            raise ValueError(f"Public Python runtime notice changed: {name}")
    for name in PYTHON_LIBRARIES:
        _require_arm64_elf(archive, name)
    with zipfile.ZipFile(io.BytesIO(_read_limited(archive, PYTHON_APP, 1024 * 1024))) as python_app:
        sources = [item.filename for item in python_app.infolist() if not item.is_dir()]
        if len(sources) != len(PYTHON_APP_FILES) or set(sources) != PYTHON_APP_FILES:
            raise ValueError("Unexpected embedded Python app sources")
        content = _read_limited(python_app, "topics.py", 256 * 1024)
        if hashlib.sha256(content).hexdigest() != TOPICS_SHA256:
            raise ValueError("Bundled topics source does not match the pinned Control engine")
    with zipfile.ZipFile(io.BytesIO(_read_limited(archive, PYTHON_STDLIB, 32 * 1024 * 1024))) as stdlib:
        if stdlib.namelist().count(SQLITE_EXTENSION) != 1:
            raise ValueError("Embedded Python requires exactly one ARM64 SQLite extension")
        _require_arm64_elf(stdlib, SQLITE_EXTENSION)
        sqlite = _read_limited(stdlib, SQLITE_EXTENSION, 512 * 1024)
        if hashlib.sha256(sqlite).hexdigest() != SQLITE_SHA256:
            raise ValueError("Bundled SQLite extension does not match the pinned ARM64 runtime")
    return library_set, {
        "version": "3.13.16",
        "topicsSha256": TOPICS_SHA256,
        "sqliteExtension": SQLITE_EXTENSION,
        "publicNotices": sorted(PYTHON_NOTICES),
    }


def inspect_current_control_payload(archive):
    """Qualify the current product without accepting the historical six-library shape."""
    names = archive.namelist()
    if len(names) != len(set(names)):
        raise ValueError("APK contains duplicate entries")
    if CREDENTIAL_ASSETS.intersection(names):
        raise ValueError("APK contains a bundled credential asset and cannot be distributed")
    _, python = inspect_control_native_payload(archive)
    if python is None:
        raise ValueError("Current Control requires the embedded Python/topics runtime")
    for name, digest in TUNNEL_BINARIES.items():
        if hashlib.sha256(_read_limited(archive, name, 64 * 1024 * 1024)).hexdigest() != digest:
            raise ValueError(f"Bundled tunnel binary does not match its packaging pin: {name}")
    notices = {
        name: hashlib.sha256(_read_limited(archive, name, 2 * 1024 * 1024)).hexdigest()
        for name in sorted(TUNNEL_NOTICES)
    }
    return {"embedded_python": python, "tunnel_binaries": dict(TUNNEL_BINARIES),
            "tunnel_notices": notices}
