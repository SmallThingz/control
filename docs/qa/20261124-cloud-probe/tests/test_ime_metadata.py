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


def snapshot(text, qa_package=metadata.QA_PACKAGE):
    return metadata.reduce_metadata(io.StringIO(text), qa_package)


def compare(before, after):
    return metadata.interval_evidence(snapshot(before), snapshot(after), 10703, 234, 10308)


def state(uid=10349, pid=645, focus="d53ef6a"):
    return (f"mCurClient=ClientState{{abc mUid={uid} mPid={pid} mSelfReportedDisplayId=0}}\n"
            "mInputShown=false\n"
            f"mCurrentFocus=Window{{{focus} u0 external.fixture/SECRET_TITLE}}\n")


class MetadataTest(unittest.TestCase):
    def test_ad9_shaped_primary_drift_is_separate_from_missing_ime_targets_and_cause(self):
        for qa_display in (260, 261):
            with self.subTest(qa_display=qa_display):
                before = metadata.compact_snapshot(snapshot(state()), 10708)
                after = snapshot(state(uid=10605, pid=7232, focus="249743e"))
                result = metadata.interval_evidence(before, after, 10708, qa_display, 10349)
                self.assertTrue(result["endpoint_state_change_observed"])
                self.assertEqual(result["state_comparison"], {
                    "primary_client": "changed", "current_focus": "changed", "input_shown": "unchanged",
                    "focused_window": "unproven",
                    "ime_targets": {key: "unproven" for key in metadata.TARGET_KEYS}})
                self.assertFalse(result["target_change_observed"])
                self.assertFalse(result["target_comparison_complete"])
                self.assertFalse(result["input_shown_changed"])
                self.assertEqual(result["attribution"], "unattributed")
                self.assertFalse(result["allowed_exogenous"])
                self.assertEqual(result["isolation_acceptance"], "not_established")
                # Archived compact endpoints are sufficient for this comparison, not history replay.
                compact_after = metadata.compact_snapshot(after, 10708, qa_display)
                self.assertEqual(metadata.compare_endpoint_state(before, compact_after),
                                 metadata.compare_endpoint_state(before, after))
                encoded = metadata.encode_bounded(metadata.compact_report(after, before, 10708, qa_display, 10349))
                self.assertNotIn("SECRET", encoded)
                self.assertNotIn("external.fixture", encoded)

    def test_pid_only_and_focus_only_changes_have_distinct_diagnostics(self):
        for after, changed, unchanged in ((state(pid=7232), "primary_client", "current_focus"),
                                           (state(focus="249743e"), "current_focus", "primary_client")):
            result = compare(state(), after)
            self.assertTrue(result["endpoint_state_change_observed"])
            self.assertEqual(result["state_comparison"][changed], "changed")
            self.assertEqual(result["state_comparison"][unchanged], "unchanged")
            self.assertEqual(result["attribution"], "unattributed")

    def test_primary_identity_membership_ignores_order_duplicates_and_non_primary_clients(self):
        extra = "mCurClient=ClientState{abc mUid=10308 mPid=12 mSelfReportedDisplayId=0}\n"
        qa = "mCurClient=ClientState{abc mUid=10703 mPid=13 mSelfReportedDisplayId=234}\n"
        before = state() + extra
        result = compare(before, extra + state() + extra + qa)
        self.assertEqual(result["state_comparison"]["primary_client"], "unchanged")
        self.assertFalse(result["endpoint_state_change_observed"])
        self.assertEqual(result["attribution"], "qa_involvement_observed")
        self.assertFalse(result["allowed_exogenous"])

    def test_complete_target_comparison_distinguishes_unchanged_changed_and_null(self):
        targets = "".join(f"{key}=Window{{abcd u0 external.fixture/SECRET}}\n" for key in metadata.TARGET_KEYS)
        before = state() + targets
        result = compare(before, before)
        self.assertTrue(result["target_comparison_complete"])
        self.assertFalse(result["endpoint_state_change_observed"])
        for replacement in ("Window{def0 u0 external.fixture/SECRET}", "null"):
            after = before.replace("mImeInputTarget=Window{abcd u0 external.fixture/SECRET}",
                                   "mImeInputTarget=" + replacement)
            result = compare(before, after)
            self.assertTrue(result["target_comparison_complete"])
            self.assertTrue(result["target_change_observed"])
            self.assertTrue(result["endpoint_state_change_observed"])
            self.assertEqual(result["state_comparison"]["ime_targets"]["mImeInputTarget"], "changed")

    def test_only_non_primary_clients_do_not_establish_primary_endpoint_stability(self):
        raw = "mCurClient=ClientState{abc mUid=10703 mPid=13 mSelfReportedDisplayId=234}\n"
        result = compare(raw, raw)
        self.assertEqual(result["state_comparison"]["primary_client"], "unproven")
        self.assertEqual(result["attribution"], "qa_involvement_observed")

    def test_missing_unknown_and_unlabelled_state_are_unproven_not_unchanged(self):
        unknown = ("mCurClient=null\nmInputShown=false\nmInputShown=true\n"
                   "mCurrentFocus=OEM_SECRET\nmImeInputTarget=OEM_SECRET\n")
        result = compare(unknown, unknown)
        self.assertFalse(result["endpoint_state_change_observed"])
        self.assertFalse(result["target_comparison_complete"])
        for key in ("primary_client", "current_focus", "input_shown"):
            self.assertEqual(result["state_comparison"][key], "unproven")
        self.assertEqual(result["state_comparison"]["ime_targets"]["mImeInputTarget"], "unproven")

    def test_truncated_compact_endpoint_does_not_become_a_complete_comparison(self):
        complete = metadata.compact_snapshot(snapshot(state()))
        truncated = metadata.compact_snapshot(snapshot(state() * 5))
        for before, after in ((complete, truncated), (truncated, complete)):
            result = metadata.compare_endpoint_state(before, after)
            self.assertFalse(result["endpoint_state_change_observed"])
            self.assertFalse(result["target_comparison_complete"])
            self.assertEqual(result["state_comparison"]["primary_client"], "unproven")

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

    def test_both_approved_packages_flow_through_all_window_and_history_roles(self):
        for package in metadata.QA_PACKAGES:
            with self.subTest(package=package):
                windows = "".join(f"{key}=Window{{abcd u0 {package}/SECRET_TITLE}}\n"
                                  for key in metadata.WINDOW_KEYS)
                history = show(1, request=package + "/SECRET_TITLE") + "".join(
                    f"    {key}=abcd {package}/SECRET_TITLE\n" for key in
                    ("focusedWindowName", "imeControlTargetName", "imeTargetNameFromWm", "imeSurfaceParentName"))
                history += start(2, package) + f"""  #3 TYPE_SHOW - STATUS_SUCCESS - SECRET_TAG (10ms):
    startTime=2026-11-24 10:00:00.000 ORIGIN_CLIENT
    requestWindowName=Window{{def0 u0 {package}/SECRET_TITLE}}
"""
                parsed = snapshot(windows + history, package)
                self.assertEqual(parsed["qa_package"], package)
                for key in metadata.WINDOW_KEYS:
                    self.assertTrue(parsed["windows"][key][0]["qa"])
                for key in ("focusedWindowName", "requestWindowName", "imeControlTargetName",
                            "imeTargetNameFromWm", "imeSurfaceParentName"):
                    self.assertTrue(parsed["show_hide"][0][key]["qa"])
                self.assertTrue(parsed["start_input"][0]["target_qa"])
                self.assertTrue(parsed["tracker"][0]["requestWindowName"]["qa"])
                report = metadata.compact_report(parsed, snapshot("", package), 10703, 234, 10308)
                encoded = metadata.encode_bounded(report)
                self.assertEqual(report["snapshot"]["qa_package"], package)
                self.assertEqual(report["interval"]["attribution"], "qa_involvement_observed")
                for secret in ("SECRET", "external.primary", "BinderProxy", "fieldName"):
                    self.assertNotIn(secret, encoded)

    def test_selected_package_is_exact_independent_and_does_not_match_other_fixture(self):
        for package in (*metadata.QA_PACKAGES, metadata.QA_PACKAGE):
            other = next(value for value in metadata.QA_PACKAGES if value != package)
            for candidate in (other, package + ".other", "prefix." + package, package + "_private"):
                with self.subTest(package=package, candidate=candidate):
                    parsed = snapshot(f"mFocusedWindow=Window{{abcd u0 {candidate}/SECRET}}\n" +
                                      show(1, request=candidate + "/SECRET") + start(2, candidate), package)
                    self.assertFalse(parsed["windows"]["mFocusedWindow"][0]["qa"])
                    self.assertFalse(parsed["show_hide"][0]["requestWindowName"]["qa"])
                    self.assertFalse(parsed["start_input"][0]["target_qa"])
        raw = "mCurrentFocus=Window{abcd u0 smallthingz.ui.cloudqa/.Fixture}\n"
        self.assertEqual(snapshot(raw), snapshot(raw, metadata.QA_PACKAGE))

    def test_focused_window_is_separate_and_never_fills_missing_ime_target_coverage(self):
        before = state() + "mFocusedWindow=Window{abcd u0 external.fixture/SECRET}\n"
        after = state() + "mFocusedWindow=Window{def0 u0 smallthingz.ui.cloudqa/.Fixture}\n"
        result = compare(before, after)
        self.assertEqual(result["state_comparison"]["focused_window"], "changed")
        self.assertTrue(result["endpoint_state_change_observed"])
        self.assertFalse(result["target_change_observed"])
        self.assertFalse(result["target_comparison_complete"])
        self.assertTrue(all(value == "unproven" for value in result["state_comparison"]["ime_targets"].values()))
        # The unqualified field alone must not manufacture an IME route or causality.
        self.assertEqual(result["attribution"], "unattributed")
        parsed = snapshot(after)
        self.assertNotIn("mCurFocusedWindow", parsed["windows"])
        coverage = metadata.compact_snapshot(parsed)["state_summary"]["focused_window_coverage"]
        self.assertEqual(coverage, {"window_rows": 1, "null_rows": 0, "unknown_rows": 0, "qa_membership_rows": 1,
                                    "source_section_qualified": False, "display_qualified": False})

    def test_mixed_focused_window_rows_and_truncated_rows_remain_unproven(self):
        window = "mFocusedWindow=Window{abcd u0 external.fixture/SECRET}\n"
        mixed = window + "mFocusedWindow=android.os.BinderProxy@SECRET\nmFocusedWindow=PRIVATE_SERVICE_VALUE\n"
        parsed = snapshot(mixed)
        compact = metadata.compact_snapshot(parsed)
        self.assertEqual(compact["state_summary"]["focused_window_coverage"]["unknown_rows"], 2)
        self.assertEqual(compact["state_summary"]["focused_window_coverage"]["window_rows"], 1)
        result = metadata.compare_endpoint_state(compact, snapshot(mixed.replace("abcd", "def0")))
        self.assertEqual(result["state_comparison"]["focused_window"], "unproven")
        self.assertFalse(result["endpoint_state_change_observed"])
        for secret in ("SECRET", "PRIVATE_SERVICE_VALUE", "external.fixture", "BinderProxy"):
            self.assertNotIn(secret, json.dumps(compact))
        truncated = metadata.compact_snapshot(snapshot(window * 5))
        result = metadata.compare_endpoint_state(truncated, snapshot(window))
        self.assertEqual(result["state_comparison"]["focused_window"], "unproven")

    def test_focused_window_qa_membership_survives_detail_truncation_without_claiming_route(self):
        raw = ("mFocusedWindow=Window{def0 u0 smallthingz.ui.cloudqa/.Fixture}\n" +
               "mFocusedWindow=Window{abcd u0 external.fixture/SECRET}\n" * 5)
        compact = metadata.compact_snapshot(snapshot(raw))
        self.assertFalse(compact["state_summary"]["details_complete"])
        self.assertEqual(compact["state_summary"]["focused_window_coverage"]["qa_membership_rows"], 1)
        self.assertFalse(any(value["qa"] for value in compact["state"]["windows"]["mFocusedWindow"]))
        self.assertFalse(compact["state_summary"]["qa_relations"])
        result = metadata.interval_evidence(compact, snapshot(raw), 10703, 234, 10308)
        self.assertEqual(result["state_comparison"]["focused_window"], "unproven")
        self.assertEqual(result["attribution"], "unattributed")

    def test_package_mismatch_rejected_and_archived_missing_selection_means_library(self):
        legacy = metadata.compact_snapshot(snapshot(state()))
        del legacy["qa_package"]
        self.assertEqual(metadata.compare_endpoint_state(legacy, snapshot(state()))["state_comparison"]["primary_client"],
                         "unchanged")
        control = snapshot(state(), metadata.QA_PACKAGES[1])
        for operation in (lambda: metadata.compare_endpoint_state(legacy, control),
                          lambda: metadata.interval_evidence(legacy, control, 10703, 234, 10308)):
            with self.assertRaisesRegex(ValueError, "Baseline QA package does not match"):
                operation()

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
        self.assertTrue(result["endpoint_state_change_observed"])
        self.assertEqual(result["state_comparison"]["input_shown"], "changed")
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
        self.assertFalse(result["endpoint_state_change_observed"])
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
        before = snapshot(state() + show(1, timestamp=1))
        after = snapshot(state(uid=10605, pid=7232, focus="249743e") + show(1, timestamp=1) +
                         show(2, uid=10703, timestamp=10))
        report = metadata.compact_report(after, before, 10703, 234, 10308, (5, 15))
        report["unexpected_large_detail"] = "x" * 20000
        encoded = metadata.encode_bounded(report)
        self.assertLess(len(encoded.encode()), 16 * 1024)
        data = json.loads(encoded)
        self.assertEqual(data["error"], "compact_output_budget_exceeded")
        self.assertEqual(data["timeline_coverage"], "unproven")
        self.assertTrue(data["interval"]["endpoint_state_change_observed"])
        self.assertFalse(data["interval"]["target_comparison_complete"])
        self.assertEqual(data["interval"]["state_comparison"]["primary_client"], "changed")
        self.assertEqual(data["interval"]["attribution"], "qa_involvement_observed")
        self.assertFalse(data["interval"]["allowed_exogenous"])
        self.assertEqual(data["interval"]["isolation_acceptance"], "not_established")
        delta = data["interval"]["new_history"]["show_hide"]
        self.assertEqual(delta["qa_relations"]["client_uid"]["count"], 1)
        self.assertEqual(delta["probe_interval"]["retained_events"], 1)

    def test_budget_fallback_keeps_selected_package_and_unqualified_focus_coverage(self):
        package = metadata.QA_PACKAGES[1]
        raw = (f"mFocusedWindow=Window{{abcd u0 {package}/SECRET}}\n"
               "mFocusedWindow=PRIVATE_SERVICE_VALUE\n")
        before = snapshot(raw, package)
        report = metadata.compact_report(snapshot(raw.replace("abcd", "def0"), package), before,
                                         10703, 234, 10308)
        report["unexpected_large_detail"] = "x" * 20000
        encoded = metadata.encode_bounded(report)
        data = json.loads(encoded)
        self.assertLess(len(encoded.encode()), 16 * 1024)
        self.assertEqual(data["qa_package"], package)
        self.assertEqual(data["focused_window_coverage"]["unknown_rows"], 1)
        self.assertEqual(data["focused_window_coverage"]["qa_membership_rows"], 1)
        self.assertEqual(data["interval"]["state_comparison"]["focused_window"], "unproven")
        self.assertFalse(data["interval"]["target_comparison_complete"])
        self.assertEqual(data["interval"]["isolation_acceptance"], "not_established")
        self.assertNotIn("SECRET", encoded)
        self.assertNotIn("PRIVATE_SERVICE_VALUE", encoded)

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

    def test_cli_package_selection_and_baseline_scope_match_for_both_fixtures(self):
        with tempfile.TemporaryDirectory(prefix=".metadata-test-", dir=ROOT) as directory:
            before = Path(directory) / "before.json"
            for package in metadata.QA_PACKAGES:
                before.write_text(metadata.encode_bounded(metadata.compact_report(snapshot(show(1), package))))
                base_command = [sys.executable, str(ROOT / "ime_metadata.py"), "--before", str(before),
                                "--qa-uid", "10703", "--qa-display", "234", "--primary-uid", "10308"]
                arguments = ["--qa-package", package] if package != metadata.QA_PACKAGE else []
                result = subprocess.run(base_command + arguments,
                                        input=show(1) + show(2, request=package + "/SECRET"), text=True,
                                        capture_output=True, check=True)
                data = json.loads(result.stdout)
                self.assertEqual(data["snapshot"]["qa_package"], package)
                self.assertEqual(data["interval"]["attribution"], "qa_involvement_observed")
                self.assertFalse(data["allowed_exogenous"])
                self.assertNotIn("SECRET", result.stdout + result.stderr)
                other = next(value for value in metadata.QA_PACKAGES if value != package)
                failed = subprocess.run(base_command + ["--qa-package", other], input=show(1),
                                        text=True, capture_output=True)
                self.assertNotEqual(failed.returncode, 0)
                self.assertEqual(failed.stdout, "")
                self.assertIn("Baseline QA package does not match", failed.stderr)

    def test_invalid_private_package_values_rejected_without_echo_by_cli_or_api(self):
        invalid = ("", "external.private/SECRET_TITLE", "PRIVATE\nEDITOR_TEXT", "--PRIVATE_OPTION",
                   metadata.QA_PACKAGE + ".other", metadata.QA_PACKAGES[1] + ".other",
                   "prefix." + metadata.QA_PACKAGE, " " + metadata.QA_PACKAGES[1], metadata.QA_PACKAGE.upper())
        for value in invalid:
            with self.subTest(value=value):
                for operation in (lambda: snapshot("SECRET_DUMP", value),
                                  lambda: metadata.window("SECRET_WINDOW", value)):
                    with self.assertRaises(ValueError) as caught:
                        operation()
                    self.assertEqual(str(caught.exception),
                                     "QA package must be one of the two approved fixture packages")
                result = subprocess.run([sys.executable, str(ROOT / "ime_metadata.py"),
                                         "--qa-package=" + value], input="SECRET_DUMP", text=True,
                                        capture_output=True)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(result.stdout, "")
                self.assertIn("QA package must be one of the two approved fixture packages", result.stderr)
                for private in (value, "SECRET_DUMP"):
                    if private:
                        self.assertNotIn(private, result.stderr)


if __name__ == "__main__":
    unittest.main()
