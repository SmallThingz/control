#!/usr/bin/env python3
"""One root-admitted USB normal-resume dispatch; --describe is host-only."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import stat
import time
import types

ENGINE_SHA = "f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6"
PROFILE = dict(
    app_sha256="f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e",
    test_sha256="2fc8d4c993514f9ad04879a3e6c22752b85c75997812d1c027c0d99a726ce3a1",
    source_revision="e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9",
    library_revision="e17bec64e38a2d4f1758f993dc1199a57b321a1a")
PARAMETERS = dict(
    **{"class": "dev.aicore.app.phone.qa.ControlNormalAppResumeTest"},
    controlqa_mode="normal-resume", controlqa_contract="control-normal-app-v1",
    **{"controlqa_" + k: v for k, v in PROFILE.items()}, disableAnalytics="true")
ARGV = ["/system/bin/am", "instrument", "-w", "-r", "--user", "0"]
for key, value in PARAMETERS.items():
    ARGV.extend(["-e", key, value])
ARGV.append("app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPrivateDisplayRunner")
CHECKS = (
    "root_reviewed_same_attempt_evidence", "distinct_from_cm",
    "secondary_activities_supported", "matching_app_test_certificate",
    "private_runner_target_verified", "installed_hashes_verified",
    "app_provenance_unchanged_across_normal_ui_and_close",
    "private_observer_signing_manifest_source_compatibility_reviewed",
    "post_notifications_granted_by_normal_choice", "notifications_enabled",
    "onboarding_complete", "chatgpt_id_editor_loaded_enabled_empty",
    "chatgpt_key_editor_loaded_enabled_empty", "settings_apply_disabled",
    "agent_requests_unchecked", "owned_usb_qa_window_closed",
    "no_qa_activity_or_window_requiring_preservation", "no_unowned_qa_task_or_window",
    "qa_service_inactive", "no_qa_connection_or_request_pending",
    "no_unplanned_external_changes", "no_conflicting_input_or_recording",
    "primary_focus_and_ime_baseline_retained", "production_public_baseline_retained")


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def description():
    return dict(argv=ARGV, engine_sha256=ENGINE_SHA, admission=dict(
        schema="control-usb-normal-resume-dispatch-v1", allowed=False,
        attempt_id=None, not_after_host_wall_ns=None,
        driver_sha256=sha(Path(__file__).read_bytes()), profile=PROFILE,
        closed_task_id=37023, closed_task_receipt_sha256=None, qa_uid=None,
        device=dict(transport=dict(serial="MZONCYTO5DW8Y9S8", usb="3-2", transport_id=None),
                    serial="MZONCYTO5DW8Y9S8", shell_uid="2000", user="0", sdk="36", boot_id=None),
        checks=dict.fromkeys(CHECKS)))


def load_engine(path):
    if not path.is_absolute() or ".." in path.parts or any(p.is_symlink() for p in (path, *path.parents)):
        raise ValueError("absolute_nonsymlink_engine_required")
    with open(path, "rb", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW)) as src:
        before, raw = os.fstat(src.fileno()), src.read()
        after = os.fstat(src.fileno())
    fields = ("st_dev", "st_ino", "st_mode", "st_size", "st_mtime_ns", "st_ctime_ns")
    if (not stat.S_ISREG(before.st_mode) or sha(raw) != ENGINE_SHA
            or any(getattr(before, k) != getattr(after, k) for k in fields)):
        raise ValueError("frozen_engine_mismatch")
    engine = types.ModuleType("frozen_usb_runtime_engine")
    engine.__file__ = str(path)
    exec(compile(raw, str(path), "exec"), engine.__dict__)
    return engine


def admitted(engine, admission_path, close_path, state):
    admission, admission_sha = engine.load_private(admission_path)
    closed, close_sha = engine.load_private(close_path)
    need = engine.need
    need(admission.get("schema") == "control-usb-normal-resume-dispatch-v1"
         and admission.get("allowed") is True, "explicit_root_admission_required")
    need(admission.get("profile") == PROFILE and admission.get("driver_sha256")
         == description()["admission"]["driver_sha256"], "exact_profile_and_driver_required")
    need(admission.get("attempt_id") == state.name and admission.get("closed_task_id") == 37023,
         "same_attempt_owned_task_required")
    need(isinstance(closed, dict) and bool(closed)
         and admission.get("closed_task_receipt_sha256") == close_sha, "root_close_receipt_required")
    need(type(admission.get("qa_uid")) is int and admission["qa_uid"] >= 10000,
         "observed_installed_qa_uid_required")
    checks = admission.get("checks", {})
    need(set(checks) == set(CHECKS) and all(checks[k] is True for k in CHECKS), "fixture_gate_held")
    deadline = admission.get("not_after_host_wall_ns")
    need(type(deadline) is int and time.time_ns() < deadline, "root_admission_expired")
    return admission, admission_sha, closed, close_sha


def run(engine, state, admission_path, close_path):
    engine.no_symlinks(state)
    admission, admission_sha, closed, close_sha = admitted(engine, admission_path, close_path, state)
    state.mkdir(mode=0o700, parents=False, exist_ok=False)  # Exclusive, never reused.
    engine.private_directory(state)
    engine.save(state, "admission.json", admission)
    engine.save(state, "closed-task.json", closed)
    engine.save(state, "plan.json", dict(description(), admission_sha256=admission_sha,
                                        closed_task_receipt_sha256=close_sha))
    dispatched = False
    try:
        adb = engine.Adb()
        observed = engine.identity(adb)
        engine.save(state, "device-before.json", observed)
        engine.need(observed == admission.get("device"), "admitted_device_or_transport_changed")
        target = engine.package_identity(adb, engine.QA)
        engine.save(state, "target-before.json", target)
        engine.need(target["uid"] == admission["qa_uid"] and target["apk"]["sha256"]
                    == PROFILE["app_sha256"], "admitted_qa_installation_changed")
        engine.need(admitted(engine, admission_path, close_path, state)[1] == admission_sha,
                    "root_admission_changed")
        request = engine.request

        def dispatch_request(stream, service):
            nonlocal dispatched
            if service == "shell,v2,raw:" + engine.shlex.join(ARGV):
                # f6 rechecks inventory/selects transport inside shell(). Gate again
                # AFTER those exchanges, immediately before the mutating request.
                engine.need(admitted(engine, admission_path, close_path, state)[1] == admission_sha,
                            "root_admission_changed_before_dispatch")
                dispatched = True
            return request(stream, service)

        with (state / "instrument.stdout").open("xb") as out, (state / "instrument.stderr").open("xb") as err:
            engine.save(state, "instrument.unknown.json", dict(
                outcome="unknown", argv=ARGV, transport=adb.selected,
                admission_sha256=admission_sha, host_wall_ns=time.time_ns(), retry_allowed=False))
            engine.need(time.time_ns() < admission["not_after_host_wall_ns"], "root_admission_expired")
            engine.request = dispatch_request  # Isolated module only; frozen file unchanged.
            try:
                result = adb.shell(ARGV, sinks=(out.write, err.write))
            finally:
                engine.request = request
                for stream in (out, err):
                    stream.flush()
                    os.fsync(stream.fileno())
        hashes = {}
        for suffix in ("stdout", "stderr"):
            with (state / ("instrument." + suffix)).open("rb") as stream:
                hashes[suffix + "_sha256"] = hashlib.file_digest(stream, "sha256").hexdigest()
        engine.save(state, "instrument.terminal.json", dict(
            outcome="known_shell_exit", exit_code=result["exit_code"], output_drained=True,
            **hashes, runtime_acceptance="pending_root_raw_result_and_external_reconciliation",
            production_ready=False, retry_allowed=False))
        return 0 if result["exit_code"] == 0 else 1
    except (Exception, KeyboardInterrupt) as error:
        engine.save(state, "held.json", dict(outcome="unknown" if dispatched else "not_dispatched",
                    error_type=type(error).__name__, error=str(error), retry_allowed=False))
        return 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--describe", action="store_true")
    for name in ("engine", "attempt-dir", "admission", "closed-task-receipt"):
        parser.add_argument("--" + name, type=Path)
    args = parser.parse_args()
    if args.describe:
        print(json.dumps(description(), indent=2)); return 0
    if any(getattr(args, key) is None for key in ("engine", "attempt_dir", "admission", "closed_task_receipt")):
        parser.error("run requires --engine --attempt-dir --admission --closed-task-receipt")
    previous_umask = os.umask(0o077)
    try:
        return run(load_engine(args.engine), args.attempt_dir, args.admission, args.closed_task_receipt)
    except (Exception, KeyboardInterrupt) as error:
        print(json.dumps(dict(outcome="held", error_type=type(error).__name__, error=str(error))))
        return 1
    finally:
        os.umask(previous_umask)


if __name__ == "__main__":
    raise SystemExit(main())
