#!/usr/bin/env python3
"""Root-only, one-shot diagnostic through the unchanged verified wrapper/adapter.

Import and --help do nothing on a device. `check` validates staged files only.
Only explicit `preflight`/`run` use wrapper observations; only `run` can trace.
No global patches, app edits, PID operations, retries or workload timeout.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import types

ROOT_SHA = None  # Await actual Planck wrapper SHA; no historical-wrapper fallback.
ADAPTER_SHA = "f07dfda6c5a4a8818d23d78dd5f72c4a27df266fef8dfcfcdd7451e4aecdadad"
CAPTURE_SHA = "0b4054dd9b13296303cf3a80c24cce76761800fe7e2e5ecd0dc511395f33a388"
CONFIG_SHA = "6bf199cb16b1ea72d63f59ebe20c8336d7cd49b03e0b4c5a498163f25817c94b"
CANDIDATE = ("f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e",
             "e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9",
             "e17bec64e38a2d4f1758f993dc1199a57b321a1a")
IDENTITY_KEYS = ("controlqa_app_sha256", "controlqa_source_revision", "controlqa_library_revision")
HERE = Path(__file__).resolve().parent


def require(ok, message):
    if not ok:
        raise ValueError(message)


def wrapper_module(path):
    """Bootstrap only: verify immutable wrapper bytes BEFORE executing them."""
    require(isinstance(ROOT_SHA, str) and re.fullmatch(r"[0-9a-f]{64}", ROOT_SHA),
            "root_wrapper_pin_pending")
    require(path.is_absolute() and ".." not in path.parts, "absolute_wrapper_path_required")
    require(not any(p.is_symlink() for p in (path, *path.parents)), "wrapper_symlink")
    with open(path, "rb", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW)) as stream:
        before = os.fstat(stream.fileno())
        require(stat.S_ISREG(before.st_mode) and before.st_uid == 0
                and not before.st_mode & 0o022 and before.st_size <= 8 * 1024 * 1024,
                "untrusted_wrapper")
        data = stream.read()
        after = os.fstat(stream.fileno())
    fields = ("st_dev", "st_ino", "st_mode", "st_uid", "st_gid", "st_size", "st_mtime_ns", "st_ctime_ns")
    require(all(getattr(before, k) == getattr(after, k) for k in fields), "wrapper_changed_during_read")
    require(hashlib.sha256(data).hexdigest() == ROOT_SHA, "wrapper_hash_mismatch")
    module = types.ModuleType("diagnostic_verified_root_wrapper")
    module.__file__ = str(path)
    exec(compile(data, str(path), "exec"), module.__dict__)
    return module


def diagnostic_inputs(rw, args):
    """File-only extra admission: actual qualified evidence, no default truths."""
    qualification = rw.strict_json(rw.verified_bytes(args.qualification, args.qualification_sha256))
    require(qualification.get("schema") == "control-frame-diagnostic-qualification-v1"
            and qualification.get("status") == "ready", "qualification_pending_or_unrecognized")
    interface = rw.strict_json(rw.verified_bytes(args.interface, args.interface_sha256))
    plan = rw.strict_json(rw.verified_bytes(args.plan, args.plan_sha256))
    require(plan.get("diagnostic_only") is True and plan.get("campaign_acceptance") is False,
            "diagnostic_only_plan_required")
    require(isinstance(plan.get("invocations"), list) and len(plan["invocations"]) == 1,
            "exactly_one_diagnostic_invocation_required")
    attempt = interface["planned_attempt_id"]
    require(isinstance(attempt, str) and re.fullmatch(r"diagnostic-frame-[A-Za-z0-9_-]+", attempt),
            "campaign_slot_forbidden")
    require(interface["role"] == "candidate" and interface["mode"] == "perf-active",
            "candidate_active_diagnostic_required")
    require(tuple(interface["parameters"][k] for k in IDENTITY_KEYS) == CANDIDATE,
            "e4_e17_f233_required")
    require(interface["raw_transcript_path"] == ".tmp/control-frame-correlation-e4/raw/" + attempt + ".txt",
            "diagnostic_transcript_path_required")
    require(qualification.get("scope") == "owned_qa_window", "owned_window_scope_required")
    expected = dict(plan_sha256=args.plan_sha256, interface_sha256=args.interface_sha256,
                    fixture_sha256=interface["floating_reference"]["reference_sha256"],
                    geometry=interface["parameters"]["controlqa_geometry"],
                    app_sha256=CANDIDATE[0], source_revision=CANDIDATE[1], library_revision=CANDIDATE[2],
                    observer_sha256=rw.OBSERVER_SHA)
    for key, value in expected.items():
        require(qualification.get(key) == value, "qualification_binding_" + key)
    require(type(qualification.get("qa_uid")) is int and qualification["qa_uid"] > 0,
            "observed_qa_uid_required")
    require(isinstance(qualification.get("boot_id"), str) and qualification["boot_id"],
            "observed_boot_id_required")
    require(set(qualification.get("checks", {})) == {"onboarding", "geometry", "ime"},
            "qualification_checks_required")
    for key, check in qualification["checks"].items():
        require(isinstance(check, dict) and check.get("passed") is True,
                "qualification_pending_" + key)
        evidence = check["evidence"]
        raw = rw.verified_bytes(Path(evidence["path"]), evidence["sha256"])
        require(bool(raw), "empty_evidence_" + key)
    return interface, qualification


class DiagnosticAdapter:
    """Instance-local facade. Never mutates the verified adapter or its receipt."""
    def __init__(self, adapter, make_trace, verify_guard):
        self.adapter = adapter
        self.make_trace = make_trace
        self.verify_guard = verify_guard
        self.trace = None
        self.capture_receipt = None
        self.close_error = None
        self.called = False

    def run_slot(self, interface, output_parent, guard, *, dispatch_freshness):
        require(not self.called, "diagnostic_facade_is_one_shot")
        self.called = True

        def guarded(current):
            fresh = guard(current)  # Original guard MUST succeed first.
            self.verify_guard(current, fresh)
            self.trace = self.make_trace(current, fresh)
            self.trace.start()  # Failure raises before bound helper probe/Popen.
            return fresh  # Preserve the exact original evidence object.

        try:
            return self.adapter.run_slot(interface, output_parent, guard=guarded,
                                         dispatch_freshness=dispatch_freshness)
        finally:
            if self.trace is not None:
                try:
                    self.capture_receipt = self.trace.close()
                except (Exception, KeyboardInterrupt) as error:
                    # Preserve adapter return/exception; report capture failure separately.
                    self.close_error = type(error).__name__


def output_paths(rw, args, interface):
    require(args.output_parent and args.evidence_dir and args.trace_dir, "run_output_paths_required")
    parent = rw.owned_directory(args.output_parent)
    paths = [parent / interface["planned_attempt_id"], args.evidence_dir, args.trace_dir]
    for path in paths:
        rw.no_symlinks(path)
        rw.owned_directory(path.parent)
        require(not path.exists(), "diagnostic_output_already_exists")
    for i, a in enumerate(paths):
        for b in paths[i + 1:]:
            require(a != b and a not in b.parents and b not in a.parents, "diagnostic_outputs_overlap")


def run(args):
    require(os.geteuid() == 0, "root_required")
    rw = wrapper_module(args.root_wrapper)
    interface, qualification = diagnostic_inputs(rw, args)
    capture_path = HERE / "capture.py"
    capture_raw = rw.verified_bytes(capture_path, CAPTURE_SHA)
    config_text = rw.verified_bytes(HERE / "frame-correlation.pbtxt", CONFIG_SHA).decode()
    args.adapter_sha256 = ADAPTER_SHA
    # Original loader verifies all bindings/helper/observer before device access.
    adapter, q, bound, admission = rw.load(args)
    require(bound == interface, "diagnostic_interface_changed")
    require(qualification["boot_id"] == admission["boot_id"], "qualification_boot_mismatch")
    if args.mode == "check":
        return {"status": "inputs_verified", "device_executed": False,
                "physical_performance_acceptance": False}, 0
    capture = rw.module_bytes("diagnostic_verified_capture", capture_raw, capture_path)
    return operate_verified(args, rw, capture, adapter, q, interface, admission, qualification, config_text)


def operate_verified(args, rw, capture, adapter, q, interface, admission, qualification, config_text):
    """Orchestrate already verified dependencies; CLI reaches here only via run()."""
    def verify_guard(current, fresh):
        require(current == interface, "diagnostic_interface_changed")
        require(fresh["snapshot"]["boot_id"] == qualification["boot_id"]
                and fresh["snapshot"]["qa"]["uid"] == qualification["qa_uid"]
                and fresh["snapshot"]["qa"]["apk_sha256"] == CANDIDATE[0],
                "qualification_installation_changed")

    def make_trace(current, fresh):
        facts = dict(onboarding_complete=qualification["checks"]["onboarding"]["passed"],
                     owned_qa_window_scope=qualification["scope"] == "owned_qa_window",
                     focus_input_conflict_guard_passed=(not fresh["errors"]
                         and fresh["physical"]["ime_shown"] is False
                         and fresh["physical"]["foreground_component"] == admission["foreground_component"]))
        return capture.OwnedTrace(args.trace_dir, current, facts, config_text=config_text)

    facade = DiagnosticAdapter(adapter, make_trace, verify_guard)
    previous_umask = None
    try:
        if args.mode == "run":
            output_paths(rw, args, interface)
            previous_umask = os.umask(0o077)
        # The verified wrapper continues to own its before/guard/after checks.
        result = rw.operate(args, facade, q, interface, admission)
        summary = {k: result[k] for k in ("status", "evidence_complete", "launch_dispatch_consumed",
                                         "requires_root_reconciliation")}
        summary["errors"] = [{"stage": e["stage"], "type": e["type"]} for e in result["errors"]]
        trace = facade.capture_receipt
        capture_failed = facade.close_error is not None or bool(trace and trace["errors"])
        if args.mode == "run" and (trace is None or not trace.get("trace_detach_acknowledged")):
            capture_failed = True
        summary.update(diagnostic_only=True, physical_performance_acceptance=False,
                       trace_started=bool(trace and trace.get("trace_detach_acknowledged")),
                       capture_failed=capture_failed, trace_validation_required=True)
        if capture_failed:
            summary["status"] = "held"
        if facade.close_error or (trace and trace.get("session_end_state") == "unknown"):
            summary["requires_root_reconciliation"] = True
        if args.mode == "run":
            # A separate receipt; never rewrite the wrapper/adapter's observations.
            receipt = dict(summary, capture_close_error=facade.close_error,
                           capture_receipt=trace, root_wrapper_sha256=ROOT_SHA,
                           adapter_sha256=ADAPTER_SHA, capture_sha256=CAPTURE_SHA,
                           config_sha256=CONFIG_SHA, qualification_sha256=args.qualification_sha256,
                           driver_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest())
            with (args.evidence_dir / "diagnostic-receipt.json").open("x") as stream:
                json.dump(receipt, stream, indent=2); stream.write("\n")
        return summary, 0 if not result["errors"] and result["evidence_complete"] and not capture_failed else 1
    finally:
        if previous_umask is not None:
            os.umask(previous_umask)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("check", "preflight", "run"))
    parser.add_argument("--root-wrapper", type=Path, required=True)
    for name in ("interface", "plan", "admission", "qualification"):
        parser.add_argument("--" + name, type=Path, required=True)
        parser.add_argument("--" + name + "-sha256", required=True)
    for name in ("adapter", "qa-recovery", "observer"):
        parser.add_argument("--" + name, type=Path, required=True)
    for name in ("output-parent", "evidence-dir", "trace-dir"):
        parser.add_argument("--" + name, type=Path)
    args = parser.parse_args(argv)
    try:
        summary, code = run(args)
    except (Exception, KeyboardInterrupt) as error:
        summary, code = dict(status="held", error_type=type(error).__name__,
                             diagnostic_only=True, physical_performance_acceptance=False), 1
    print(json.dumps(summary, separators=(",", ":")))
    return code


if __name__ == "__main__":
    raise SystemExit(main())
