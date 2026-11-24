"""Host-only generator/consumer integration with synthetic geometry, no device."""
import hashlib
import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest

import prepare_e4_diagnostic as prep
import root_wrapper as rw
import run_interface as adapter


class DiagnosticPreparationTest(unittest.TestCase):
    def setUp(self):
        parent = prep.HERE.parents[4] / ".tmp" / "e4-diagnostic-generator-tests"
        parent.mkdir(parents=True, exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(dir=parent)
        self.addCleanup(self.temp.cleanup)
        self.base = Path(self.temp.name)

    def invoke(self, geometry="1220x1952@0", mutate=None, extra=()):
        fixture = dict(content_width_px=1220, content_height_px=1952 if geometry.endswith("@0") else 1830,
                       density_dpi=464, rotation=int(geometry[-1]), display_id=0,
                       launch_rect=[0, 250, 1220, 2202 if geometry.endswith("@0") else 2080],
                       helper_sha256=prep.HELPER_SHA, evidence_scope="synthetic_host_test")
        if mutate:
            mutate(fixture)
        path = self.base / "fixture.json"
        path.write_text(json.dumps(fixture))
        fixture_sha = hashlib.sha256(path.read_bytes()).hexdigest()
        output = self.base / ("inputs-" + geometry[-1])
        command = [sys.executable, "-B", str(prep.HERE / "prepare_e4_diagnostic.py"),
                   "--fixture", str(path), "--fixture-sha256", fixture_sha,
                   "--geometry", geometry, "--device-helper-path", "/data/local/tmp/synthetic/helper.jar",
                   "--output-dir", str(output), *extra]
        old = os.umask(0o022)
        try:
            result = subprocess.run(command, capture_output=True, text=True, check=False)
        finally:
            os.umask(old)
        return result, output

    def test_three_geometries_cli_outputs_match_real_consumers_and_stay_pending(self):
        for geometry in ("1220x1952@0", "1220x1830@1", "1220x1830@3"):
            with self.subTest(geometry=geometry):
                result, output = self.invoke(geometry)
                self.assertEqual(result.returncode, 0, result.stderr)
                files = {p.name: json.loads(p.read_bytes()) for p in output.iterdir()}
                self.assertEqual(set(files), {"plan.json", "interface.json", "preparation.json",
                                             "qualification.pending.json", "admission.pending.json"})
                interface, plan = files["interface.json"], files["plan.json"]
                digest = hashlib.sha256((output / "interface.json").read_bytes()).hexdigest()
                rw.match_plan(plan, interface, SimpleNamespace(adapter_sha256=prep.ADAPTER_SHA,
                                                               interface_sha256=digest))
                rebuilt = adapter.make_interface(interface, interface["parameters"],
                                                 interface["floating_launch"], interface["fixture"],
                                                 interface["floating_reference"]["nonce"], adapter.WINDOW_V8)
                self.assertEqual(interface, rebuilt)
                self.assertEqual(interface["parameters"]["controlqa_geometry"], geometry)
                self.assertEqual(tuple(interface["parameters"][k] for k in (
                    "controlqa_app_sha256", "controlqa_source_revision", "controlqa_library_revision")), (
                    "f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e",
                    "e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9", "e17bec64e38a2d4f1758f993dc1199a57b321a1a"))
                self.assertEqual(interface["parameters"]["class"], "dev.aicore.app.phone.qa.ControlPhysicalPerfTest")
                self.assertEqual(interface["mode"], "perf-active")
                self.assertEqual(len(plan["invocations"]), 1)
                self.assertTrue(plan["diagnostic_only"])
                self.assertFalse(plan["campaign_acceptance"])
                self.assertFalse(plan["invocations"][0]["executed"])
                self.assertEqual(interface["raw_transcript_path"],
                                 ".tmp/control-frame-correlation-e4-f233/raw/diagnostic-frame-e4-f233-01.txt")
                qualification = files["qualification.pending.json"]
                self.assertEqual(qualification["status"], "pending")
                self.assertIsNone(qualification["qa_uid"])
                self.assertIsNone(qualification["boot_id"])
                for check in qualification["checks"].values():
                    self.assertEqual(check, dict(passed=None, evidence=dict(path=None, sha256=None)))
                admission = files["admission.pending.json"]
                self.assertIsNone(admission["authorized"])
                for key in ("boot_id", "foreground_component", "not_before_wall_ms", "expires_wall_ms"):
                    self.assertIsNone(admission[key])
                plan_sha = hashlib.sha256((output / "plan.json").read_bytes()).hexdigest()
                for bound in (qualification, admission, files["preparation.json"]):
                    self.assertEqual(bound["plan_sha256"], plan_sha)
                    self.assertEqual(bound["interface_sha256"], digest)
                self.assertEqual(stat.S_IMODE(output.stat().st_mode), 0o700)
                for path in output.iterdir():
                    self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o600)

    def test_unqualified_or_mismatched_fixture_has_no_output(self):
        for changes in ({"rotation": None}, {"rotation": 1}, {"launch_rect": None},
                        {"density_dpi": 465}, {"helper_sha256": "0" * 64}):
            with self.subTest(changes=changes):
                result, output = self.invoke(mutate=lambda fixture: fixture.update(changes))
                self.assertNotEqual(result.returncode, 0)
                self.assertFalse(output.exists())

    def test_fixture_digest_mismatch_has_no_output(self):
        result, output = self.invoke(extra=("--fixture-sha256", "0" * 64))
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("file_hash_mismatch", result.stderr)
        self.assertFalse(output.exists())

    def test_rotation_two_is_rejected_without_fallback(self):
        result, output = self.invoke("1220x1830@2")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(output.exists())

    def test_campaign_attempt_name_rejected_without_output(self):
        result, output = self.invoke(extra=("--attempt-id", "replacement-01-active-0-candidate"))
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("separate_e4_diagnostic_id_required", result.stderr)
        self.assertFalse(output.exists())

    def test_existing_output_preserved(self):
        result, output = self.invoke()
        self.assertEqual(result.returncode, 0, result.stderr)
        before = {p.name: p.read_bytes() for p in output.iterdir()}
        result, _ = self.invoke()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("output_already_exists", result.stderr)
        self.assertEqual(before, {p.name: p.read_bytes() for p in output.iterdir()})


if __name__ == "__main__":
    unittest.main()
