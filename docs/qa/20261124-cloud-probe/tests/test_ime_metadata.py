import importlib.util
import io
import json
from pathlib import Path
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


if __name__ == "__main__":
    unittest.main()
