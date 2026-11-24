import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("ime_metadata", ROOT / "ime_metadata.py")
metadata = importlib.util.module_from_spec(spec)
spec.loader.exec_module(metadata)


def show(seq, uid=10308, display=0, request="external.primary/SecretTitle", timestamp=100):
    return f"""  SoftInputShowHide[0] #{seq}:
    time=2026-11-24 10:00:00.000 (timestamp={timestamp})
    reason=SHOW_SOFT_INPUT inFullscreenMode=false
    requestClient=ClientState{{abc mUid={uid} mPid=123 mSelfReportedDisplayId={display}}}
    focusedWindowName=Window{{abcd u0 external.primary/SecretTitle}}
    requestWindowName=Window{{def0 u0 {request}}}
    editorInfo: inputType=1 privateImeOptions=SECRET_PRIVATE_OPTIONS fieldId (viewId)=1
"""


def start(seq, package="external.primary", display=0):
    return f"""  StartInput #{seq}:
    time=2026-11-24 10:00:00.000 (timestamp=100) reason=WINDOW_FOCUS_GAIN restarting=false
    imeToken=android.os.Binder@abcd [SECRET_IME_PACKAGE] imeUserId=0 imeDisplayId=0
    targetWin=android.os.BinderProxy@abcd [{package}] targetUserId=0 targetDisplayId={display} clientBindSeq=9
    inputType=0x1 fieldName=SECRET_FIELD actionLabel=SECRET_ACTION
"""


def snapshot(text):
    return metadata.reduce_metadata(io.StringIO(text))


def compare(before, after):
    return metadata.interval_evidence(snapshot(before), snapshot(after), 10703, 234, 10308)


class MetadataTest(unittest.TestCase):
    def test_bare_aosp_name_shares_wrapped_identity_without_exposing_title(self):
        bare = metadata.window("aBc123 external.primary/SECRET_TITLE")
        wrapped = metadata.window("Window{abc123 u0 external.primary/SECRET_TITLE}")
        self.assertEqual(metadata.window_ids([bare]), metadata.window_ids([wrapped]))
        self.assertIsNone(bare["user"])
        self.assertEqual(bare["id"], "abc123")
        self.assertNotIn("SECRET", json.dumps(bare))
        self.assertNotIn("external.primary", json.dumps(bare))

    def test_bare_qa_name_is_exact_and_arbitrary_text_not_an_identity(self):
        self.assertTrue(metadata.window("abcd smallthingz.ui.cloudqa/.Fixture")["qa"])
        self.assertFalse(metadata.window("abcd smallthingz.ui.cloudqa.other/.Fixture")["qa"])
        self.assertEqual(metadata.window("not-a-hash SECRET_TITLE")["kind"], "unknown")
        self.assertEqual(metadata.window("prefix abcd SECRET_TITLE")["kind"], "unknown")

    def test_never_emits_titles_editor_data_external_packages_or_tracker_tags(self):
        raw = """mCurClient=ClientState{abc mUid=10308 mPid=123 mSelfReportedDisplayId=0}
mInputShown=true
mCurrentFocus=Window{abcd u0 external.primary/SecretTitle}
""" + show(1) + start(2) + """  #3 TYPE_SHOW - STATUS_SUCCESS - SECRET_TRACKER_TAG (10ms):
    startTime=2026-11-24 10:00:00.000 ORIGIN_CLIENT
    reason=SHOW_SOFT_INPUT PHASE_CLIENT_ANIMATION_FINISHED_SHOW
    requestWindowName=Window{abcd u0 external.primary/SecretTitle}
"""
        parsed = snapshot(raw)
        output = json.dumps(parsed)
        for secret in ("SECRET", "SecretTitle", "external.primary", "BinderProxy", "fieldName", "privateImeOptions"):
            self.assertNotIn(secret, output)
        self.assertEqual(parsed["clients"], [{"uid": 10308, "pid": 123, "display": 0}])
        self.assertEqual(parsed["input_shown"], [True])
        self.assertEqual(parsed["show_hide"][0]["uptime_ms"], 100)
        self.assertEqual(parsed["tracker"][0]["origin"], "ORIGIN_CLIENT")

    def test_same_client_visibility_flip_does_not_establish_cause(self):
        state = "mCurClient=ClientState{abc mUid=10308 mPid=123 mSelfReportedDisplayId=0}\n"
        result = compare(state + "mInputShown=false\n", state + "mInputShown=true\n")
        self.assertTrue(result["input_shown_changed"])
        self.assertEqual(result["attribution"], "unattributed")
        self.assertEqual(result["isolation_acceptance"], "not_established")

    def test_external_request_is_not_human_causality_or_isolation_acceptance(self):
        result = compare(show(1), show(1) + show(2))
        self.assertEqual(result["attribution"], "external_primary_request_observed")
        self.assertEqual(result["history_coverage"]["show_hide"], "overlap")
        self.assertEqual(result["isolation_acceptance"], "not_established")
        self.assertFalse(result["allowed_exogenous"])

    def test_external_show_cannot_override_current_qa_target(self):
        baseline = "mImeInputTarget=Window{abcd u0 external.primary/SecretTitle}\n"
        after = "mImeInputTarget=Window{def0 u0 smallthingz.ui.cloudqa/.Fixture}\n"
        result = compare(baseline + show(1), after + show(1) + show(2))
        self.assertTrue(result["external_primary_request_observed"])
        self.assertTrue(result["target_change_observed"])
        self.assertEqual(result["attribution"], "qa_involvement_observed")
        self.assertFalse(result["allowed_exogenous"])

    def test_ordinary_own_display_focus_is_not_an_ime_route(self):
        focus = "mCurrentFocus=Window{def0 u0 smallthingz.ui.cloudqa/.Fixture}\n"
        result = compare(show(1), focus + show(1) + show(2))
        self.assertEqual(result["attribution"], "external_primary_request_observed")
        self.assertFalse(result["allowed_exogenous"])

    def test_external_show_with_unidentified_target_change_stays_unattributed(self):
        baseline = "mImeInputTarget=Window{abcd u0 external.primary/SecretTitle}\n"
        after = "mImeInputTarget=Window{9999 u0 external.primary/OtherTitle}\n"
        result = compare(baseline + show(1), after + show(1) + show(2))
        self.assertEqual(result["attribution"], "target_change_unattributed")
        self.assertFalse(result["allowed_exogenous"])

    def test_history_detour_not_excused_by_restored_endpoints(self):
        baseline = "mImeInputTarget=Window{abcd u0 external.primary/SecretTitle}\n"
        detour = show(2).replace("focusedWindowName=Window{abcd", "focusedWindowName=Window{9999")
        result = compare(baseline + show(1), baseline + show(1) + detour)
        self.assertTrue(result["target_change_observed"])
        self.assertEqual(result["attribution"], "target_change_unattributed")
        self.assertFalse(result["allowed_exogenous"])

    def test_qa_request_overrides_unchanged_primary_client(self):
        result = compare(show(1), show(1) + show(2, request="smallthingz.ui.cloudqa/.Fixture"))
        self.assertEqual(result["attribution"], "qa_involvement_observed")

    def test_qa_uid_or_display_counts_even_without_window_name(self):
        for uid, display in ((10703, 0), (10308, 234)):
            with self.subTest(uid=uid, display=display):
                result = compare(show(1), show(1) + show(2, uid=uid, display=display))
                self.assertEqual(result["attribution"], "qa_involvement_observed")

    def test_start_input_detects_transient_qa_route_even_if_final_client_is_primary(self):
        result = compare(start(1), start(1) + start(2, "smallthingz.ui.cloudqa", 234))
        self.assertEqual(result["attribution"], "qa_involvement_observed")

    def test_old_qa_records_are_not_assigned_to_new_probe(self):
        old = show(1, uid=10703, display=234)
        result = compare(old, old + show(2))
        self.assertEqual(result["attribution"], "external_primary_request_observed")
        self.assertEqual(len(result["new_history"]["show_hide"]), 1)

    def test_missing_or_wrapped_baseline_never_claims_coverage(self):
        for before, after in (("", show(2)), (show(1), show(20)), (show(20), show(1))):
            result = compare(before, after)
            self.assertEqual(result["history_coverage"]["show_hide"], "unproven")
            self.assertEqual(result["isolation_acceptance"], "not_established")

    def test_unknown_format_is_not_parsed_as_known_evidence(self):
        parsed = snapshot("OEMEditor=SECRET\nSoftInputShowHide custom SECRET\n")
        self.assertFalse(parsed["show_hide"])
        self.assertNotIn("SECRET", json.dumps(parsed))

    def test_exact_qa_package_only(self):
        result = compare(show(1), show(1) + show(2, request="smallthingz.ui.cloudqa.other/.Fixture"))
        self.assertEqual(result["attribution"], "external_primary_request_observed")

    def test_unrelated_section_cannot_overwrite_history(self):
        parsed = snapshot(show(1) + "OTHER_SECTION\n  reason=SECRET\n")
        self.assertEqual(parsed["show_hide"][0]["reason"], "SHOW_SOFT_INPUT")
        self.assertNotIn("SECRET", json.dumps(parsed))

    def test_bounded_summary_scans_early_qa_events_not_just_tail(self):
        before = snapshot(show(1, timestamp=10))
        after = snapshot(show(1, timestamp=10) + show(2, uid=10703, display=234, timestamp=20)
                         + "".join(show(i, timestamp=100+i) for i in range(3, 3000)))
        baseline = metadata.compact_snapshot(before, 10703, 234)
        report = metadata.compact_report(after, baseline, 10703, 234, 10308, (15, 25))
        encoded = metadata.encode_bounded(report)
        self.assertLess(len(encoded.encode()), 16 * 1024)
        data = json.loads(encoded)
        delta = data["interval"]["new_history"]["show_hide"]
        self.assertEqual(delta["count"], 2998)
        self.assertEqual(delta["qa_relations"]["client_uid"]["count"], 1)
        self.assertEqual(delta["qa_relations"]["client_uid"]["uptime_ms"], [20, 20])
        self.assertEqual(delta["probe_interval"]["retained_events"], 1)
        self.assertEqual(data["interval"]["attribution"], "qa_involvement_observed")

    def test_compact_baseline_anchor_detects_rollover_and_same_sequence_reset(self):
        before = metadata.compact_snapshot(snapshot(show(1, timestamp=100)), 10703, 234)
        for after in (show(1, timestamp=5), show(200, timestamp=500)):
            result = metadata.interval_evidence(before, snapshot(after), 10703, 234, 10308)
            self.assertEqual(result["history_coverage"]["show_hide"], "unproven")
        result = metadata.interval_evidence(before, snapshot(show(1, timestamp=100) + show(2)), 10703, 234, 10308)
        self.assertEqual(result["history_coverage"]["show_hide"], "overlap")

    def test_probe_interval_preserves_clock_and_missing_focus_limits(self):
        parsed = snapshot(show(1, timestamp=80) + start(2) + """  #3 TYPE_SHOW - STATUS_SUCCESS - SECRET (10ms):
    startTime=2026-11-24 10:00:00.000 ORIGIN_CLIENT
    requestWindowName=abcd smallthingz.ui.cloudqa/.Fixture
""")
        report = metadata.compact_snapshot(parsed, 10703, 234, (150, 200))
        history = report["history"]
        self.assertEqual(history["show_hide"]["probe_interval"]["retained_events"], 0)
        self.assertTrue(history["show_hide"]["probe_interval"]["oldest_retained_at_or_before_start"])
        self.assertFalse(history["show_hide"]["probe_interval"]["capture_after_interval_verified"])
        self.assertEqual(history["tracker"]["probe_interval"]["clock_coverage"], "unproven")
        self.assertIsNone(history["tracker"]["probe_interval"]["retained_events"])
        self.assertEqual(history["tracker"]["qa_relations"]["requestWindowName"]["wall_time"],
                         ["2026-11-24 10:00:00.000", "2026-11-24 10:00:00.000"])
        self.assertFalse(report["state_summary"]["primary_focus_present"])

    def test_state_overflow_is_explicit_and_does_not_erase_qa_relation(self):
        text = "mCurClient=ClientState{abc mUid=10703 mPid=1 mSelfReportedDisplayId=234}\n"
        text += "mCurClient=ClientState{abc mUid=10308 mPid=1 mSelfReportedDisplayId=0}\n" * 5000
        report = metadata.compact_report(snapshot(text), qa_uid=10703, qa_display=234)
        data = json.loads(metadata.encode_bounded(report))
        summary = data["snapshot"]["state_summary"]
        self.assertFalse(summary["details_complete"])
        self.assertEqual(summary["qa_relations"], {"client_uid": 1, "client_display": 1})
        self.assertEqual(summary["client_count"], 5001)

    def test_large_report_has_complete_json_under_limit_without_secondary_payload(self):
        parsed = snapshot("".join(show(i, uid=10703, display=234,
                                      request="smallthingz.ui.cloudqa/.Fixture", timestamp=i)
                                  + start(i, "smallthingz.ui.cloudqa", 234) for i in range(10000)))
        report = metadata.compact_report(parsed, qa_uid=10703, qa_display=234, probe=(100, 9000))
        encoded = metadata.encode_bounded(report)
        self.assertLess(len(encoded.encode()), 16 * 1024)
        self.assertEqual(encoded.count("\n"), 1)
        data = json.loads(encoded)
        self.assertEqual(data["snapshot"]["history"]["show_hide"]["count"], 10000)
        self.assertEqual(data["snapshot"]["history"]["show_hide"]["qa_relations"]["client_uid"]["count"], 10000)
        self.assertFalse(data["allowed_exogenous"])

    def test_budget_fallback_reports_failure_and_keeps_new_qa_counts_and_timeline(self):
        before = snapshot(show(1, timestamp=1))
        after = snapshot(show(1, timestamp=1) + show(2, uid=10703, timestamp=10))
        report = metadata.compact_report(after, before, 10703, 234, 10308, (5, 15))
        report["unexpected_large_detail"] = "x" * 20000
        encoded = metadata.encode_bounded(report)
        self.assertLess(len(encoded.encode()), 16 * 1024)
        data = json.loads(encoded)
        self.assertEqual(data["error"], "compact_output_budget_exceeded")
        self.assertEqual(data["timeline_coverage"], "unproven")
        delta = data["interval"]["new_history"]["show_hide"]
        self.assertEqual(delta["qa_relations"]["client_uid"]["count"], 1)
        self.assertEqual(delta["probe_interval"]["retained_events"], 1)

    def test_unknown_time_and_unrecognized_window_are_not_hidden_by_compaction(self):
        parsed = snapshot(show(1, uid=10703).replace("(timestamp=100)", "(OEM clock)")
                          .replace("Window{def0 u0 external.primary/SecretTitle}", "OEM_NAME_SECRET"))
        report = metadata.compact_snapshot(parsed, 10703, 234, (1, 200))
        history = report["history"]["show_hide"]
        self.assertEqual(history["unknown_uptime"], 1)
        self.assertEqual(history["unknown_windows"], 1)
        self.assertEqual(history["probe_interval"]["clock_coverage"], "unproven")
        self.assertIsNone(history["probe_interval"]["retained_events"])
        self.assertEqual(history["probe_interval"]["unplaced_qa_relations"]["client_uid"]["count"], 1)
        self.assertNotIn("SECRET", json.dumps(report))

    def test_cli_compact_baseline_round_trip_and_truncated_baseline_rejected(self):
        with tempfile.TemporaryDirectory(prefix=".metadata-test-", dir=ROOT) as directory:
            before = Path(directory) / "before.json"
            before.write_text(metadata.encode_bounded(metadata.compact_report(snapshot(show(1)),
                              qa_uid=10703, qa_display=234)))
            command = [sys.executable, str(ROOT / "ime_metadata.py"), "--before", str(before),
                       "--qa-uid", "10703", "--qa-display", "234", "--primary-uid", "10308",
                       "--probe-start-ms", "100", "--probe-end-ms", "200"]
            env = dict(os.environ, PYTHONDONTWRITEBYTECODE="1")
            result = subprocess.run(command, input=show(1) + show(2, uid=10703), text=True,
                                    capture_output=True, env=env, check=True)
            self.assertLess(len(result.stdout.encode()), 16 * 1024)
            data = json.loads(result.stdout)
            self.assertEqual(data["snapshot"]["schema"], 2)
            self.assertEqual(data["interval"]["attribution"], "qa_involvement_observed")
            before.write_text('"tail_of_tracker": []}')
            failed = subprocess.run(command, input=show(2), text=True, capture_output=True, env=env)
            self.assertNotEqual(failed.returncode, 0)
            self.assertEqual(failed.stdout, "")


if __name__ == "__main__":
    unittest.main()
