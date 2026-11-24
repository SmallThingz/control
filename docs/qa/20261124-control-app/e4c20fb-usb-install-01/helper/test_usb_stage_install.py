"""Offline protocol/guard regressions. No socket, ADB, device or app execution."""
import contextlib
import copy
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("usb_helper_tested", HERE / "usb_stage_install.py")
h = importlib.util.module_from_spec(spec)
spec.loader.exec_module(h)


def packet(kind, data):
    return struct.pack("<BI", kind, len(data)) + data


class Wire:
    def __init__(self, incoming):
        self.incoming, self.sent = bytearray(incoming), bytearray()

    def recv(self, n):
        n = min(n, 3, len(self.incoming))  # Fragment even the protocol headers.
        result = bytes(self.incoming[:n]); del self.incoming[:n]
        return result

    def sendall(self, data):
        self.sent.extend(data)


def absent():
    return dict(global_registry="exact_absent", global_registry_stdout_sha256="a" * 64,
                **{"0_installed": [], "0_including_retained": []})


def sample():
    return dict(device=dict(transport=dict(serial=h.SERIAL, usb=h.USB, transport_id=1),
                            serial=h.SERIAL, shell_uid="2000", user="0", sdk="36",
                            boot_id="12345678-1234-1234-1234-123456789abc"),
                qa=absent(), production=dict(package=h.PRODUCTION, uid=11316,
                apk=dict(path="/data/app/prod/base.apk", bytes=20, sha256="b" * 64),
                processes=[], services=[]), limits=h.LIMITS)


class FakeAdb:
    def __init__(self, state):
        self.state = state
        self.selected = sample()["device"]["transport"]
        self.mutations = []
        self.disconnect_install = False

    def shell(self, argv, *, script=False, sinks=None):
        if argv[0] == "/system/bin/stat":
            return dict(exit_code=0, stdout=b"directory:2000:700\n", stderr=b"")
        names = {"/system/bin/mkdir": "stage-mkdir", "/system/bin/chmod": "stage-chmod",
                 "/system/bin/pm": "install-pm"}
        name = names[argv[0]]
        unknown = json.loads((self.state / (name + ".unknown.json")).read_text())
        assert unknown["outcome"] == "unknown" and unknown["retry_allowed"] is False
        self.mutations.append(argv)
        if argv[0] == "/system/bin/pm":
            assert argv == h.INSTALL
            sinks[0](b"Success\n")
            if self.disconnect_install:
                raise OSError("synthetic lost exit reply")
        return dict(exit_code=0, stdout=b"", stderr=b"")

    def send(self, source):
        assert json.loads((self.state / "stage-send.unknown.json").read_text())["outcome"] == "unknown"
        self.mutations.append(["sync:SEND", h.REMOTE_APK])
        source.read()


class Offline(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="offline-", dir=HERE)
        self.parent = Path(self.temp.name)
        self.state = self.parent / "state"
        self.umask = os.umask(0o077)
        self.network = patch.object(h.socket.socket, "connect", side_effect=AssertionError("offline test attempted network"))
        self.network.start()

    def tearDown(self):
        self.network.stop()
        os.umask(self.umask)
        # Only TemporaryDirectory's own synthetic files; never operator evidence.
        self.temp.cleanup()

    def phase(self, mode, fake=None, before=None, after=None):
        fake = fake or FakeAdb(self.state)
        before = copy.deepcopy(before or sample())
        after = copy.deepcopy(after or before)
        artifact = dict(path=h.REMOTE_APK, bytes=h.APK_BYTES, sha256=h.APK_SHA)
        installed = dict(package=h.QA, uid=11359, apk=dict(artifact, path="/data/app/qa/base.apk"))
        with contextlib.ExitStack() as stack:
            stack.enter_context(patch.object(h, "public_sample", side_effect=[before, after]))
            stack.enter_context(patch.object(h, "identity", return_value=before["device"]))
            stack.enter_context(patch.object(h, "qa_inventory", return_value=before["qa"]))
            stack.enter_context(patch.object(h, "remote_artifact", return_value=artifact))
            stack.enter_context(patch.object(h, "package_identity", return_value=installed))
            fake_source = lambda: contextlib.nullcontext(io.BytesIO(b"synthetic"))
            stack.enter_context(patch.object(h, "host_apk", side_effect=fake_source))
            return h.execute(mode, self.state, lambda: fake), fake

    def ready_stage(self):
        self.assertEqual(self.phase("check")[0]["status"], "readonly_compatible")
        self.assertEqual(self.phase("stage")[0]["status"], "staged")

    def test_fragmented_shell_binary_and_exact_exit(self):
        out, err = [], []
        wire = Wire(packet(1, b"a\xff\n") + packet(2, b"warning\n") + packet(3, b"\x07"))
        self.assertEqual(h.shell_packets(wire, out.append, err.append), 7)
        self.assertEqual(b"".join(out), b"a\xff\n")
        self.assertEqual(b"".join(err), b"warning\n")

    def test_disconnect_is_not_success_and_keeps_partial_bytes(self):
        out = []
        with self.assertRaisesRegex(h.Hold, "shell_exit_unknown"):
            h.shell_packets(Wire(packet(1, b"Success\n")), out.append, lambda _: None)
        self.assertEqual(b"".join(out), b"Success\n")
        with self.assertRaisesRegex(h.Hold, "shell_packet_after_exit"):
            h.shell_packets(Wire(packet(3, b"\0") + packet(1, b"late")), out.append, lambda _: None)

    def test_send_wire_chunks_and_final_ack(self):
        source = b"x" * 70000
        wire = Wire(b"OKAY" + struct.pack("<I", 0))
        adb = object.__new__(h.Adb)
        with patch.object(adb, "service", return_value=contextlib.nullcontext(wire)), \
             patch.object(h, "APK_BYTES", len(source)), patch.object(h, "APK_SHA", hashlib.sha256(source).hexdigest()):
            adb.send(io.BytesIO(source))
        data = bytes(wire.sent)
        kind, length = struct.unpack("<4sI", data[:8])
        self.assertEqual(kind, b"SEND")
        self.assertEqual(data[8:8+length], (h.REMOTE_APK + ",384").encode())
        pos, sizes = 8 + length, []
        while data[pos:pos+4] == b"DATA":
            size = struct.unpack("<I", data[pos+4:pos+8])[0]
            sizes.append(size); pos += 8 + size
        self.assertEqual(sizes, [65536, 4464])
        self.assertEqual(data[pos:pos+4], b"DONE")
        self.assertEqual(pos + 8, len(data))

    def test_global_registry_and_user0_no_protected_user_query(self):
        calls = []
        def command(argv, **_):
            calls.append(argv)
            raw = ("Unable to find package: " + h.QA + "\n").encode() if argv[:2] == ["/system/bin/dumpsys", "package"] else b""
            return dict(exit_code=0, stdout=raw, stderr=b"")
        adb = type("ReadOnly", (), {"shell": staticmethod(command)})()
        h.require_absent(h.qa_inventory(adb))
        self.assertEqual(len(calls), 3)
        self.assertFalse(any("all" in call for call in calls))
        self.assertIn("-u", calls[-1])
        with patch.object(adb, "shell", return_value=dict(exit_code=0, stdout=b"", stderr=b"SecurityException user22")):
            with self.assertRaisesRegex(h.Hold, "public_metadata_command_failed"):
                h.qa_inventory(adb)
        with patch.object(adb, "shell", return_value=dict(exit_code=0, stdout=b"", stderr=b"")):
            with self.assertRaisesRegex(h.Hold, "global_qa_registry_unrecognized"):
                h.qa_inventory(adb)

    def test_retained_or_global_existing_holds_before_mutation(self):
        for global_state, retained in (("present", []), ("exact_absent", [dict(package=h.QA, uid=11359)])):
            inv = absent(); inv["global_registry"] = global_state; inv["0_including_retained"] = retained
            with self.assertRaisesRegex(h.Hold, "qa_installed_or_retained"):
                h.require_absent(inv)
        before = sample(); before["qa"]["global_registry"] = "present"
        result, fake = self.phase("check", before=before)
        self.assertEqual(result["status"], "held")
        self.assertFalse(result["device_mutation_attempted"])
        self.assertEqual(fake.mutations, [])

    def test_stream_filters_foreign_prefix_pending_and_dead_records(self):
        process = ("ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)\n"
                   "  *APP* UID 11358 ProcessRecord{aa 98:app.smallthingz.control.qafixture/u0a1358}\n"
                   "  *APP* UID 11316 ProcessRecord{ab 99:app.smallthingz.control/u0a1316}\n"
                   + "    Pending foreign.gmsexample secret-value\n" * 1000
                   + "  mForceBackgroundCheck=false\n")
        services = ("ACTIVITY MANAGER SERVICES (dumpsys activity services)\n"
                    "  Connection bindings to services:\n"
                    "  * ConnectionRecord{f DEAD foreign.Name}\n"
                    "    binding=ServiceRecord{de u0 foreign/.Service}\n")
        def run(raw, kind):
            def shell(_argv, *, sinks):
                for i in range(0, len(raw), 13): sinks[0](raw[i:i+13].encode())
                return dict(exit_code=0)
            adb = type("Filtered", (), {"shell": staticmethod(shell)})()
            return h.filtered_dump(adb, ["not executed"], kind)
        filtered, meta = run(process, "processes")
        self.assertNotIn("foreign", filtered); self.assertNotIn("qafixture", filtered)
        self.assertFalse(meta["raw_dump_saved"])
        self.assertEqual(h.process_sample(filtered, 11316)[0]["pid"], 99)
        filtered, meta = run(services, "services")
        self.assertEqual(h.service_sample(filtered), [])
        self.assertGreater(meta["discarded_lines"], 0)  # Not a claim of no foreign records.

    def test_active_service_sample_and_stable_comparison_exclude_volatile_dump_sizes(self):
        raw = ("ACTIVITY MANAGER SERVICES\n\n"
               "  * ServiceRecord{abc u0 app.smallthingz.control/.BridgeAvailabilityService}\n"
               "    app=ProcessRecord{ab 99:app.smallthingz.control/u0a1316}\n"
               "    isForeground=true foregroundId=42\n"
               "    startRequested=true delayedStop=false\n")
        rows = h.service_sample(raw)
        self.assertEqual(rows[0]["foreground"], ["true"])
        before, after = sample(), sample()
        before["collection"] = dict(raw_stdout_bytes=100)
        after["collection"] = dict(raw_stdout_bytes=200000)
        self.assertTrue(all(h.unchanged(before, after).values()))

    def test_dump_timeout_errors_and_missing_completion_never_become_empty(self):
        for kind, header, boundary in (
            ("processes", "ACTIVITY MANAGER RUNNING PROCESSES\n", "  mForceBackgroundCheck=false\n"),
            ("services", "ACTIVITY MANAGER SERVICES\n", "  Connection bindings to services:\n"),
        ):
            for suffix in ("*** SERVICE 'activity' DUMP TIMEOUT (10000ms) EXPIRED ***\n",
                           "Permission Denial: shell\n", "java.lang.SecurityException: denied\n",
                           "Error: failed to dump\n", "Error dumping service info\n",
                           "Failure while dumping the service: denied\n"):
                for body in (header + suffix, header + boundary + suffix):
                    with self.subTest(kind=kind, body=body):
                        def command(_argv, *, sinks):
                            # Valid shell exit0 + blank stderr reproduces Boole's finding.
                            for b in body.encode(): sinks[0](bytes([b]))
                            return dict(exit_code=0)
                        adb = type("Diagnostic", (), {"shell": staticmethod(command)})()
                        with self.assertRaisesRegex(h.Hold, "public_dump_stdout_diagnostic"):
                            h.filtered_dump(adb, [], kind)
            for body, succeeds in ((header, False), (header + boundary, True)):
                def command(_argv, *, sinks):
                    sinks[0](body.encode()); return dict(exit_code=0)
                adb = type("Boundary", (), {"shell": staticmethod(command)})()
                if not succeeds:
                    with self.assertRaisesRegex(h.Hold, "public_dump_completion_unknown"):
                        h.filtered_dump(adb, [], kind)
                else:
                    kept, meta = h.filtered_dump(adb, [], kind)
                    self.assertTrue(meta["completion_boundary"])
                    self.assertEqual(h.process_sample(kept, 11316) if kind == "processes" else h.service_sample(kept), [])
        def empty_service(_argv, *, sinks):
            sinks[0](b"ACTIVITY MANAGER SERVICES\n  (nothing)\n"); return dict(exit_code=0)
        kept, meta = h.filtered_dump(type("Empty", (), {"shell": staticmethod(empty_service)})(), [], "services")
        self.assertEqual(meta["completion_boundary"], "(nothing)")
        self.assertEqual(h.service_sample(kept), [])

    def test_readonly_then_stage_unknown_receipts_and_private_modes(self):
        result, fake = self.phase("check")
        self.assertEqual(result["status"], "readonly_compatible")
        self.assertEqual(fake.mutations, [])
        result, fake = self.phase("stage")
        self.assertEqual(result["status"], "staged")
        self.assertEqual([c[0] for c in fake.mutations], ["/system/bin/mkdir", "sync:SEND", "/system/bin/chmod"])
        self.assertEqual(os.stat(self.state).st_mode & 0o777, 0o700)
        self.assertTrue(all((p.stat().st_mode & 0o777) == 0o600 for p in self.state.iterdir()))
        with self.assertRaises(FileExistsError): self.phase("stage")

    def test_install_only_R_and_replay_blocked(self):
        self.ready_stage()
        after = sample(); after["qa"]["0_installed"] = [dict(package=h.QA, uid=11359)]
        result, fake = self.phase("install", after=after)
        self.assertEqual(result["status"], "fresh_install_verified")
        self.assertEqual(fake.mutations, [["/system/bin/pm", "install", "-R", "--user", "0", h.REMOTE_APK]])
        with self.assertRaises(FileExistsError): self.phase("install")

    def test_lost_install_reply_preserves_unknown_and_after_sample_no_retry(self):
        self.ready_stage()
        fake = FakeAdb(self.state); fake.disconnect_install = True
        result, fake = self.phase("install", fake=fake)
        self.assertEqual(result["status"], "held")
        self.assertTrue(result["requires_root_reconciliation"])
        self.assertTrue((self.state / "install-pm.unknown.json").exists())
        self.assertFalse((self.state / "install-pm.result.json").exists())
        self.assertEqual((self.state / "install-pm.stdout").read_bytes(), b"Success\n")
        self.assertTrue((self.state / "install.after.json").exists())
        self.assertEqual(len(fake.mutations), 1)

    def test_production_change_after_stage_is_held(self):
        self.phase("check")
        after = sample(); after["production"]["uid"] = 11317
        result, _ = self.phase("stage", after=after)
        self.assertEqual(result["status"], "held")
        self.assertFalse(result["checks"]["production_public_samples_equal"])
        self.assertTrue(result["requires_root_reconciliation"])

    def test_actual_host_file_hash_and_change_detection(self):
        path = self.parent / "synthetic.apk"; path.write_bytes(b"original")
        with patch.object(h, "HOST_APK", path), patch.object(h, "APK_BYTES", 8), \
             patch.object(h, "APK_SHA", hashlib.sha256(b"original").hexdigest()):
            with h.host_apk() as src: self.assertEqual(src.read(), b"original")
            with self.assertRaisesRegex(h.Hold, "host_apk_changed"):
                with h.host_apk(): path.write_bytes(b"changed!")


if __name__ == "__main__":
    unittest.main(verbosity=2)
