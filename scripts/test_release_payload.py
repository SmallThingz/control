"""Synthetic package shape tests for the preview signer payload checks."""

from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import release_payload as payload


ROOT = Path(__file__).resolve().parents[1]
HEADER = bytearray(64)
HEADER[:6] = b"\x7fELF\x02\x01"
HEADER[18:20] = (183).to_bytes(2, "little")
ARM64_ELF = bytes(HEADER)


def archive_bytes(entries):
    stream = BytesIO()
    with ZipFile(stream, "w") as output:
        for name, contents in entries.items():
            output.writestr(name, contents)
    return stream.getvalue()


def sources():
    return {name: (ROOT / "app/src/main/python" / name).read_bytes()
            for name in payload.PYTHON_APP_FILES}


def python_entries():
    entries = {name: ARM64_ELF for name in payload.CONTROL_LIBRARIES | payload.PYTHON_LIBRARIES}
    entries.update({name: b"synthetic build asset" for name in payload.PYTHON_REQUIRED_ASSETS})
    entries[payload.PYTHON_ASSETS + "build.json"] = json.dumps({"python_version": "3.13"})
    entries[payload.PYTHON_APP] = archive_bytes(sources())
    entries[payload.PYTHON_STDLIB] = archive_bytes({payload.SQLITE_EXTENSION: ARM64_ELF})
    entries.update({name: (ROOT / "app/src/main" / name).read_bytes() for name in payload.PYTHON_NOTICES})
    return entries


class EmbeddedPythonPayloadTest(unittest.TestCase):
    def inspect(self, entries):
        with ZipFile(BytesIO(archive_bytes(entries))) as archive:
            # Model a synthetic ARM64 SQLite binary while testing the exact digest check.
            with patch.object(payload, "SQLITE_SHA256", sha256(ARM64_ELF).hexdigest()):
                return payload.inspect_control_native_payload(archive)

    def test_pinned_python_payload_accepts_the_control_topics_and_notices(self):
        libs, info = self.inspect(python_entries())
        self.assertEqual(libs, payload.CONTROL_LIBRARIES | payload.PYTHON_LIBRARIES)
        self.assertEqual(info["topicsSha256"], payload.TOPICS_SHA256)
        self.assertEqual(info["publicNotices"], sorted(payload.PYTHON_NOTICES))

    def test_prior_exact_control_payload_remains_acceptable(self):
        libs, info = self.inspect({name: ARM64_ELF for name in payload.CONTROL_LIBRARIES})
        self.assertEqual(libs, payload.CONTROL_LIBRARIES)
        self.assertIsNone(info)

    def test_current_qualification_rejects_historical_payload(self):
        entries = {name: ARM64_ELF for name in payload.CONTROL_LIBRARIES}
        with ZipFile(BytesIO(archive_bytes(entries))) as archive:
            with self.assertRaisesRegex(ValueError, "requires the embedded Python"):
                payload.inspect_current_control_payload(archive)

    def current(self, entries):
        with ZipFile(BytesIO(archive_bytes(entries))) as archive:
            with patch.object(payload, "SQLITE_SHA256", sha256(ARM64_ELF).hexdigest()), \
                    patch.object(payload, "TUNNEL_BINARIES", {
                        name: sha256(ARM64_ELF).hexdigest() for name in payload.TUNNEL_BINARIES}):
                return payload.inspect_current_control_payload(archive)

    def test_current_qualification_requires_both_pinned_connectors_and_notices(self):
        entries = python_entries()
        entries.update({name: b"public upstream notice" for name in payload.TUNNEL_NOTICES})
        self.assertIsNotNone(self.current(entries)["embedded_python"])
        for name in payload.TUNNEL_BINARIES:
            with self.subTest(binary=name):
                with self.assertRaisesRegex(ValueError, "packaging pin"):
                    self.current(entries | {name: ARM64_ELF + b"changed"})
        for name in payload.TUNNEL_NOTICES:
            with self.subTest(notice=name):
                with self.assertRaises((KeyError, ValueError)):
                    self.current({key: value for key, value in entries.items() if key != name})
                with self.assertRaisesRegex(ValueError, "Unexpected size"):
                    self.current(entries | {name: b""})

    def test_current_qualification_rejects_private_bootstrap_assets(self):
        entries = python_entries()
        for name in payload.CREDENTIAL_ASSETS:
            with self.subTest(asset=name):
                with self.assertRaisesRegex(ValueError, "bundled credential"):
                    self.current(entries | {name: b"synthetic forbidden record"})

    def test_unknown_arm64_library_is_rejected(self):
        entries = python_entries()
        entries["lib/arm64-v8a/libunexpected.so"] = ARM64_ELF
        with self.assertRaisesRegex(ValueError, "Unexpected native"):
            self.inspect(entries)

    def test_x86_or_mislabeled_elf_is_rejected(self):
        entries = python_entries()
        name = "lib/arm64-v8a/libpython3.13.so"
        entries["lib/x86_64/libpython3.13.so"] = entries.pop(name)
        with self.assertRaisesRegex(ValueError, "Unexpected native"):
            self.inspect(entries)
        entries = python_entries()
        changed = bytearray(ARM64_ELF)
        changed[18:20] = (62).to_bytes(2, "little")
        entries[name] = bytes(changed)
        with self.assertRaisesRegex(ValueError, "AArch64 ELF"):
            self.inspect(entries)

    def test_required_runtime_notice_cannot_be_omitted_or_changed(self):
        name = next(iter(payload.PYTHON_NOTICES))
        entries = python_entries()
        del entries[name]
        with self.assertRaisesRegex(ValueError, "APK requires one"):
            self.inspect(entries)
        entries = python_entries()
        entries[name] = b"unrelated notice"
        with self.assertRaisesRegex(ValueError, "notice changed"):
            self.inspect(entries)

    def test_topics_source_and_sqlite_are_pinned(self):
        entries = python_entries()
        changed = sources()
        changed["topics.py"] += b"\n# synthetic modification"
        entries[payload.PYTHON_APP] = archive_bytes(changed)
        with self.assertRaisesRegex(ValueError, "pinned Control engine"):
            self.inspect(entries)
        entries = python_entries()
        entries[payload.PYTHON_STDLIB] = archive_bytes({payload.SQLITE_EXTENSION: ARM64_ELF + b"modified"})
        with self.assertRaisesRegex(ValueError, "pinned ARM64 runtime"):
            self.inspect(entries)
