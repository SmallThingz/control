"""Rotation policy controls; no keys, signing, builds or device access."""

import contextlib
import importlib.util
import io
from pathlib import Path
import subprocess
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location(
    "release_audit", Path(__file__).with_name("release-audit.py"))
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)

OLD = "a" * 64
NEW = "b" * 64
OTHER = "c" * 64
APK = Path("/public/actual.apk")
SIGNER = Path("/sdk/build-tools/37.0.0/apksigner")


def profile(scheme, minimum, maximum, digest):
    prefix = f"{scheme} Signer: (minSdkVersion={minimum}, maxSdkVersion={maximum}) "
    return (prefix + "certificate DN: CN=Release\n"
            + prefix + f"certificate SHA-256 digest: {digest}\n"
            + prefix + "key algorithm: RSA\n")


VERIFY = """Verifies
Verified using v1 scheme (JAR signing): false
Verified using v2 scheme (APK Signature Scheme v2): false
Verified using v3 scheme (APK Signature Scheme v3): true
Verified using v3.1 scheme (APK Signature Scheme v3.1): true
Verified using v3.2 scheme (APK Signature Scheme v3.2): false
Verified using v4 scheme (APK Signature Scheme v4): false
Verified for SourceStamp: false
Number of signers: 1
""" + profile("V3.1", 33, 2147483647, NEW) + profile("V3.0", 24, 32, OLD)


def lineage_signer(number, digest):
    return f"""Signer #{number} in lineage certificate DN: CN=Release
Signer #{number} in lineage certificate SHA-256 digest: {digest}
Has installed data capability: true
Has shared UID capability    : true
Has permission capability    : true
Has rollback capability      : false
Has auth capability          : true
"""


LINEAGE = lineage_signer(1, OLD) + lineage_signer(2, NEW)
SINGLE = f"""Verifies
Number of signers: 1
Signer #1 certificate DN: CN=Release
Signer #1 certificate SHA-256 digest: {NEW}
"""


class RotationPolicyTests(unittest.TestCase):
    def parse(self, verify=VERIFY, lineage=LINEAGE):
        return audit.rotation_identity(verify, lineage, NEW, OLD)

    def test_accepts_actual_tool_format_and_records_order_capabilities_and_bounds(self):
        result = self.parse()
        self.assertEqual([item["certificate_sha256"] for item in result["lineage"]], [OLD, NEW])
        self.assertTrue(result["lineage"][0]["capabilities"]["installed data"])
        self.assertFalse(result["lineage"][0]["capabilities"]["rollback"])
        self.assertEqual(result["profiles"], [
            {"scheme": "V3.0", "min_sdk": 24, "max_sdk": 32, "certificate_sha256": OLD},
            {"scheme": "V3.1", "min_sdk": 33, "max_sdk": 2147483647, "certificate_sha256": NEW},
        ])

    def test_legacy_profile_may_begin_at_manifest_minimum_28(self):
        self.parse(VERIFY.replace("minSdkVersion=24", "minSdkVersion=28"))

    def test_rejects_forged_lineage_order_missing_or_extra_signer(self):
        for lineage in (
            lineage_signer(1, NEW) + lineage_signer(2, OLD),
            lineage_signer(2, OLD) + lineage_signer(1, NEW),
            lineage_signer(1, OLD),
            LINEAGE + lineage_signer(3, OTHER),
            LINEAGE.replace(OLD, OTHER),
            LINEAGE.replace(NEW, OTHER),
        ):
            with self.subTest(lineage=lineage), self.assertRaises(ValueError):
                self.parse(lineage=lineage)

    def test_rejects_missing_false_or_ambiguous_installed_data_capability(self):
        for lineage in (
            LINEAGE.replace("Has installed data capability: true\n", "", 1),
            LINEAGE.replace("Has installed data capability: true", "Has installed data capability: false", 1),
            LINEAGE.replace("Has installed data capability: true", "Has installed data capability: true\nHas installed data capability: false", 1),
            "Has installed data capability: true\n" + LINEAGE,
            LINEAGE.replace("Has installed data capability: true", "Has installed data capability: TRUE", 1),
        ):
            with self.subTest(lineage=lineage), self.assertRaises(ValueError):
                self.parse(lineage=lineage)

    def test_rejects_extra_profiles_signers_and_certificate_records(self):
        for extra in (
            profile("V3.1", 36, 2147483647, OTHER),
            profile("V3.0", 24, 32, OLD),
            f"Signer #2 certificate SHA-256 digest: {OTHER}\n",
            f"certificate SHA-256 digest: {OTHER}\n",
            "Number of signers: 1\n",
            "Number of signers: 2\n",
        ):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                self.parse(VERIFY + extra)

    def test_rejects_unknown_or_duplicate_lineage_certificate_fields(self):
        for extra in (
            f"Signer #2 in lineage certificate SHA-256 digest: {NEW}\n",
            f"Signer #2 in lineage unexpected certificate: {OTHER}\n",
            f"Signer #1 in lineage certificate SHA-256 digest: {OLD}\n",
        ):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                self.parse(lineage=LINEAGE + extra)

    def test_rejects_wrong_profile_certificate_even_when_digest_set_is_expected(self):
        swapped = VERIFY.replace(NEW, OTHER).replace(OLD, NEW).replace(OTHER, OLD)
        for verify in (swapped, VERIFY.replace(OLD, OTHER), VERIFY.replace(NEW, OLD)):
            with self.subTest(verify=verify), self.assertRaises(ValueError):
                self.parse(verify)

    def test_rejects_sdk_gaps_overlap_or_nonmax_current_profile(self):
        for before, after in (
            ("minSdkVersion=33", "minSdkVersion=32"),
            ("minSdkVersion=33", "minSdkVersion=34"),
            ("maxSdkVersion=2147483647", "maxSdkVersion=36"),
            ("maxSdkVersion=32", "maxSdkVersion=33"),
            ("maxSdkVersion=32", "maxSdkVersion=31"),
            ("minSdkVersion=24", "minSdkVersion=29"),
            ("minSdkVersion=24", "minSdkVersion=0"),
        ):
            with self.subTest(after=after), self.assertRaises(ValueError):
                self.parse(VERIFY.replace(before, after))

    def test_rejects_unverified_schemes_and_multiple_signers(self):
        for verify in (
            VERIFY.replace("Verifies\n", ""),
            VERIFY.replace("Number of signers: 1", "Number of signers: 2"),
            VERIFY.replace("Scheme v3): true", "Scheme v3): false"),
            VERIFY.replace("Scheme v3.1): true", "Scheme v3.1): false"),
            VERIFY.replace("Scheme v3.2): false", "Scheme v3.2): true"),
            VERIFY + "Verified using v3 scheme (APK Signature Scheme v3): true\n",
        ):
            with self.subTest(verify=verify), self.assertRaises(ValueError):
                self.parse(verify)


class VerifiedSigningTests(unittest.TestCase):
    def test_default_rejects_rotated_apk_without_reading_lineage(self):
        with patch.object(audit, "tool", return_value=VERIFY) as tool:
            with self.assertRaisesRegex(ValueError, "exactly one verified signing certificate"):
                audit.signing_identity(SIGNER, APK, NEW)
            self.assertEqual(tool.call_count, 1)

    def test_default_single_certificate_behavior_is_preserved(self):
        with patch.object(audit, "tool", return_value=SINGLE):
            self.assertEqual(audit.signing_identity(SIGNER, APK, NEW), (NEW, ["CN=Release"], None))
            self.assertEqual(audit.signing_identity(SIGNER, APK, None)[0], NEW)
            with self.assertRaisesRegex(ValueError, "does not match"):
                audit.signing_identity(SIGNER, APK, OLD)

    def test_explicit_rotation_runs_verify_then_embedded_lineage_on_same_apk(self):
        responses = [subprocess.CompletedProcess([], 0, VERIFY, ""),
                     subprocess.CompletedProcess([], 0, LINEAGE, "")]
        with patch.object(audit.subprocess, "run", side_effect=responses) as run:
            digest, _, rotation = audit.signing_identity(SIGNER, APK, NEW, OLD)
        self.assertEqual(digest, NEW)
        self.assertIsNotNone(rotation)
        self.assertEqual([call.args[0] for call in run.call_args_list], [
            [str(SIGNER), "verify", "--verbose", "--print-certs", str(APK)],
            [str(SIGNER), "lineage", "--in", str(APK), "--print-certs"],
        ])

    def test_nonzero_verification_or_lineage_exit_cannot_be_replaced_by_valid_looking_text(self):
        for fail_at in (0, 1):
            responses = [subprocess.CompletedProcess([], 1 if fail_at == 0 else 0, VERIFY, ""),
                         subprocess.CompletedProcess([], 1 if fail_at == 1 else 0, LINEAGE, "")]
            with self.subTest(fail_at=fail_at), patch.object(audit.subprocess, "run", side_effect=responses) as run:
                with self.assertRaisesRegex(ValueError, "failed with exit 1"):
                    audit.signing_identity(SIGNER, APK, NEW, OLD)
                self.assertEqual(run.call_count, fail_at + 1)

    def test_previous_certificate_requires_explicit_distinct_current_certificate(self):
        for arguments in (["--expected-previous-certificate", OLD],
                          ["--expected-previous-certificate", OLD, "--expected-certificate", OLD]):
            with self.subTest(arguments=arguments), patch.object(audit, "audit") as inspect:
                with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as error:
                    audit.main([str(APK), *arguments])
                self.assertEqual(error.exception.code, 2)
                inspect.assert_not_called()

    def test_cli_normalizes_and_forwards_explicit_previous_certificate(self):
        with patch.object(audit, "audit", return_value={"certificate_sha256": NEW}) as inspect:
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(audit.main([str(APK), "--expected-certificate", NEW.upper(),
                                            "--expected-previous-certificate", ":".join(["aa"] * 32)]), 0)
            self.assertEqual(inspect.call_args.args[2], NEW)
            self.assertEqual(inspect.call_args.args[-1], OLD)

    def test_production_still_rejects_debug_subject_in_rotation(self):
        with patch.object(audit, "require_credential_free_apk"), \
                patch.object(audit, "signing_identity", return_value=(NEW, ["CN=Android Debug"], {})):
            with self.assertRaisesRegex(ValueError, "debug certificate"):
                audit.audit(APK, Path("/sdk"), NEW, True, None, "0.1.0", OLD)


if __name__ == "__main__":
    unittest.main()
