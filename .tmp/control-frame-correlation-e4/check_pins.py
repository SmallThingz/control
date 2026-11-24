"""Focused host-only checks for the pending e4 binding; no wrapper/device runs."""
import contextlib
import hashlib
import importlib.util
import io
import json
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("e4_driver", HERE / "diagnostic_driver.py")
driver = importlib.util.module_from_spec(spec)
spec.loader.exec_module(driver)


class PinChecks(unittest.TestCase):
    def test_actual_signed_identity_and_capture_bindings(self):
        pins = json.loads((HERE / "pins.json").read_text())
        for key in ("apk", "signing_receipt", "app_audit"):
            item = pins[key]
            data = Path(item["path"]).read_bytes()
            self.assertEqual((len(data), hashlib.sha256(data).hexdigest()),
                             (item["bytes"], item["sha256"]))
        signing = json.loads(Path(pins["signing_receipt"]["path"]).read_text())
        self.assertEqual(driver.CANDIDATE, (signing["signed_sha256"], signing["source_revision"],
                                            signing["library_revision"]))
        for name, expected in (("capture.py", driver.CAPTURE_SHA),
                               ("frame-correlation.pbtxt", driver.CONFIG_SHA)):
            self.assertEqual(hashlib.sha256((HERE / name).read_bytes()).hexdigest(), expected)
        self.assertIsNone(pins["root_wrapper"]["sha256"])

    def test_pending_wrapper_blocks_before_file_open(self):
        with patch.object(driver, "open", side_effect=AssertionError("must not read wrapper"), create=True):
            with self.assertRaisesRegex(ValueError, "root_wrapper_pin_pending"):
                driver.wrapper_module(HERE / "not-supplied-wrapper.py")

    def test_all_cli_modes_hold_without_loading_wrapper(self):
        args = []
        for name in ("root-wrapper", "adapter", "qa-recovery", "observer"):
            args += ["--" + name, str(HERE / "not-supplied")]
        for name in ("interface", "plan", "admission", "qualification"):
            args += ["--" + name, str(HERE / "not-supplied"), "--" + name + "-sha256", "0" * 64]
        private_os = SimpleNamespace(**dict(vars(driver.os), geteuid=lambda: 0))
        with patch.object(driver, "os", private_os), patch.object(
                driver, "open", side_effect=AssertionError("must not read wrapper"), create=True):
            for mode in ("check", "preflight", "run"):
                with self.subTest(mode=mode), contextlib.redirect_stdout(io.StringIO()) as output:
                    self.assertEqual(driver.main([mode] + args), 1)
                    result = json.loads(output.getvalue())
                    self.assertEqual((result["status"], result["error_type"]), ("held", "ValueError"))
                    self.assertFalse(result["physical_performance_acceptance"])

    def test_actual_pending_qualification_blocks_before_interface_read(self):
        path = HERE / "qualification.pending.json"
        data = path.read_bytes()
        reads = []
        def verified(actual, digest):
            self.assertEqual(actual, path)
            self.assertEqual(digest, hashlib.sha256(data).hexdigest())
            reads.append(actual)
            return data
        args = SimpleNamespace(qualification=path, qualification_sha256=hashlib.sha256(data).hexdigest())
        rw = SimpleNamespace(strict_json=json.loads, verified_bytes=verified)
        with self.assertRaisesRegex(ValueError, "qualification_pending"):
            driver.diagnostic_inputs(rw, args)
        self.assertEqual(reads, [path])
        qualification = json.loads(data)
        self.assertEqual(qualification["app_sha256"], driver.CANDIDATE[0])
        self.assertTrue(all(item["passed"] is None for item in qualification["checks"].values()))

    def test_historical_candidate_and_namespace_are_rejected(self):
        # Synthetic in-memory inputs reach only the candidate/namespace checks.
        interface = dict(planned_attempt_id="diagnostic-frame-synthetic", role="candidate", mode="perf-active",
                         parameters=dict(zip(driver.IDENTITY_KEYS, driver.CANDIDATE)),
                         raw_transcript_path=".tmp/control-frame-correlation-minimal/raw/diagnostic-frame-synthetic.txt")
        documents = {"qualification": {"schema": "control-frame-diagnostic-qualification-v1", "status": "ready"},
                     "interface": interface,
                     "plan": {"diagnostic_only": True, "campaign_acceptance": False, "invocations": [{}]}}
        args = SimpleNamespace(**{k: k for k in documents}, **{k + "_sha256": "synthetic" for k in documents})
        rw = SimpleNamespace(strict_json=json.loads,
                             verified_bytes=lambda path, digest: json.dumps(documents[path]).encode())
        with self.assertRaisesRegex(ValueError, "diagnostic_transcript_path"):
            driver.diagnostic_inputs(rw, args)
        interface["parameters"]["controlqa_app_sha256"] = "090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a"
        with self.assertRaisesRegex(ValueError, "e4_e17_f233_required"):
            driver.diagnostic_inputs(rw, args)


if __name__ == "__main__":
    unittest.main(verbosity=2)
