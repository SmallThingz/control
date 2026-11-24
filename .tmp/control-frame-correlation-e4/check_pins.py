"""Host-only e4 pin/qualification checks; verified wrapper, no device execution."""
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
    def root_host_os(self):
        real_os = driver.os
        def rooted_info(info):
            fields = ("st_dev", "st_ino", "st_mode", "st_uid", "st_gid", "st_size", "st_mtime_ns", "st_ctime_ns")
            return SimpleNamespace(**dict({k: getattr(info, k) for k in fields}, st_uid=0))
        return SimpleNamespace(**dict(vars(real_os), geteuid=lambda: 0,
                                      fstat=lambda fd: rooted_info(real_os.fstat(fd))))

    def test_actual_signed_identity_and_capture_bindings(self):
        pins = json.loads((HERE / "pins.json").read_text())
        for key in ("apk", "signing_receipt", "app_audit", "root_wrapper"):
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
        self.assertEqual(pins["root_wrapper"]["sha256"], driver.ROOT_SHA)

    def test_unset_wrapper_still_blocks_before_file_open(self):
        with patch.object(driver, "ROOT_SHA", None), patch.object(
                driver, "open", side_effect=AssertionError("must not read wrapper"), create=True):
            with self.assertRaisesRegex(ValueError, "root_wrapper_pin_pending"):
                driver.wrapper_module(HERE / "not-supplied-wrapper.py")

    def test_historical_wrapper_is_rejected(self):
        pins = json.loads((HERE / "pins.json").read_text())
        old = Path(pins["root_wrapper"]["path"]).parent / "history/root_wrapper-107-090.py"
        with patch.object(driver, "os", self.root_host_os()):
            with self.assertRaisesRegex(ValueError, "wrapper_hash_mismatch"):
                driver.wrapper_module(old)

    def test_all_cli_modes_hold_on_actual_pending_qualification(self):
        pins = json.loads((HERE / "pins.json").read_text())
        qualification = HERE / "qualification.pending.json"
        args = ["--root-wrapper", pins["root_wrapper"]["path"], "--qualification", str(qualification),
                "--qualification-sha256", hashlib.sha256(qualification.read_bytes()).hexdigest()]
        for name in ("adapter", "qa-recovery", "observer"):
            args += ["--" + name, str(HERE / "not-supplied")]
        for name in ("interface", "plan", "admission"):
            args += ["--" + name, str(HERE / "not-supplied"), "--" + name + "-sha256", "0" * 64]
        private_os = self.root_host_os()
        original_loader = driver.wrapper_module
        reads = []
        def loader(path):
            wrapper = original_loader(path)  # Real hash-verified Planck source.
            self.assertEqual(wrapper.APP_IDENTITIES["candidate"], driver.CANDIDATE)
            wrapper.os = private_os
            original_verified = wrapper.verified_bytes
            def verified(path, digest):
                reads.append(path)
                return original_verified(path, digest)
            wrapper.verified_bytes = verified
            return wrapper
        with patch.object(driver, "os", private_os), patch.object(driver, "wrapper_module", loader):
            for mode in ("check", "preflight", "run"):
                with self.subTest(mode=mode), contextlib.redirect_stdout(io.StringIO()) as output:
                    self.assertEqual(driver.main([mode] + args), 1)
                    result = json.loads(output.getvalue())
                    self.assertEqual((result["status"], result["error_type"]), ("held", "ValueError"))
                    self.assertFalse(result["physical_performance_acceptance"])
        self.assertEqual(reads, [qualification] * 3)  # No interface/helper/observer load.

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
