#!/usr/bin/env python3
"""Root-only physical campaign operator. Preflight reads only; run retains evidence.

No install, input, cleanup, retry, rotation, configuration or performance verdict.
Only the verified bound adapter may dispatch the prebound instrumentation/helper.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import time
import types

QA_SHA = "8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2"
ADAPTER_SHA = "f07dfda6c5a4a8818d23d78dd5f72c4a27df266fef8dfcfcdd7451e4aecdadad"
OBSERVER_SHA = "bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb"
PACKAGE = "app.smallthingz.control.uiqa.cloud"
APP_IDENTITIES = {
    "candidate": ("43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628",
                  "67361ac238073f0810562f89a7963f65b5189846",
                  "b264272fba049b51ff157d997f3599c96a60fcba"),
    "baseline": ("eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79",
                 "058abc651e8f94963518fcfb81737105f26b9cac",
                 "2ad480784da8e6a7724d1081d09b28a095fd9783"),
}
# Admission freshness only; not a workload timeout or a performance threshold.
MAX_ADMISSION_MS = 60_000


class Hold(Exception):
    pass


def require(ok, code):
    if not ok:
        raise Hold(code)


def strict_json(raw):
    def pairs(items):
        result = {}
        for key, value in items:
            require(key not in result, "duplicate_json_key")
            result[key] = value
        return result
    def constant(_):
        raise Hold("nonfinite_json_number")
    return json.loads(raw, object_pairs_hook=pairs, parse_constant=constant)


def no_symlinks(path):
    path = Path(path)
    require(path.is_absolute() and ".." not in path.parts, "absolute_path_required")
    for part in (path, *path.parents):
        require(not part.is_symlink(), "symlink_path")
    return path


def verified_bytes(path, expected):
    """Execute these bytes, never reopen a verified Python path for import."""
    require(isinstance(expected, str) and re.fullmatch(r"[0-9a-f]{64}", expected), "invalid_digest")
    path = no_symlinks(path)
    with open(path, "rb", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW)) as stream:
        before = os.fstat(stream.fileno())
        require(stat.S_ISREG(before.st_mode) and before.st_uid == 0
                and not before.st_mode & 0o022 and before.st_size <= 8 * 1024 * 1024,
                "untrusted_file")
        data = stream.read()
        after = os.fstat(stream.fileno())
        fields = ("st_dev", "st_ino", "st_mode", "st_uid", "st_gid", "st_size", "st_mtime_ns", "st_ctime_ns")
        require(all(getattr(before, k) == getattr(after, k) for k in fields), "file_changed_during_read")
    require(hashlib.sha256(data).hexdigest() == expected, "file_hash_mismatch")
    return data


def module_bytes(name, data, path):
    module = types.ModuleType(name)
    module.__file__ = str(path)
    exec(compile(data, str(path), "exec"), module.__dict__)
    return module


def match_plan(plan, interface, args):
    """Join this staged invocation to root's exact reviewed prospective plan.

    Root owns start authorization and actual global submission chronology. This
    check is byte/slot binding, not a campaign ledger or a replay lock.
    """
    require(plan.get("schema") == "control-perf-planned-invocations-v1", "plan_schema")
    require(plan["root_wrapper_adapter"]["sha256"] == args.adapter_sha256, "plan_adapter_mismatch")
    slots = plan["invocations"]
    require(isinstance(slots, list) and slots, "plan_slots_missing")
    ids, sequences = set(), set()
    for slot in slots:
        require(isinstance(slot["planned_attempt_id"], str)
                and type(slot["planned_sequence"]) is int and slot["planned_sequence"] >= 0,
                "plan_slot_identity")
        require(slot["planned_attempt_id"] not in ids and slot["planned_sequence"] not in sequences,
                "plan_duplicate_slot")
        ids.add(slot["planned_attempt_id"])
        sequences.add(slot["planned_sequence"])
    matches = [s for s in slots if s["planned_attempt_id"] == interface["planned_attempt_id"]]
    require(len(matches) == 1, "plan_slot_missing")
    slot = matches[0]
    require(slot.get("requires_root_wrapper") is True and slot.get("executed") is False,
            "plan_slot_not_prospective")
    require(slot["root_wrapper_run"]["sha256"] == args.interface_sha256, "plan_interface_mismatch")
    for key in ("planned_attempt_id", "planned_sequence", "mode", "pair_index", "role", "raw_transcript_path"):
        require(type(slot[key]) is type(interface[key]) and slot[key] == interface[key], "plan_slot_mismatch_" + key)


def load(args):
    require(os.geteuid() == 0, "root_required")
    # Verify every input before executing either trusted module.
    raw = verified_bytes(args.interface, args.interface_sha256)
    adapter_raw = verified_bytes(args.adapter, args.adapter_sha256)
    require(args.adapter_sha256 == ADAPTER_SHA, "dispatch_freshness_adapter_required")
    qa_raw = verified_bytes(args.qa_recovery, QA_SHA)
    admission_raw = verified_bytes(args.admission, args.admission_sha256)
    plan_raw = verified_bytes(args.plan, args.plan_sha256)
    verified_bytes(args.observer, OBSERVER_SHA)
    interface, admission = strict_json(raw), strict_json(admission_raw)
    match_plan(strict_json(plan_raw), interface, args)
    adapter = module_bytes("bound_physical_adapter", adapter_raw, args.adapter)
    q = module_bytes("bound_qa_recovery", qa_raw, args.qa_recovery)
    require(interface.get("schema") == "control-perf-floating-run-v1"
            and interface.get("requires_root_wrapper") is True, "interface_schema")
    require(interface == adapter.make_interface(interface, interface["parameters"],
            interface["floating_launch"], interface["fixture"],
            interface["floating_reference"]["nonce"], interface["floating_reference"]["version"]),
            "interface_changed")
    require(interface["parameters"]["controlqa_test_sha256"] == OBSERVER_SHA
            and interface["floating_reference"]["version"] == "external-floating-fresh-v3",
            "common_v8_required")
    require(interface["role"] in APP_IDENTITIES and
            tuple(interface["parameters"][k] for k in ("controlqa_app_sha256", "controlqa_source_revision",
                                                       "controlqa_library_revision"))
            == APP_IDENTITIES[interface["role"]], "final_or_baseline_identity_required")
    require(re.fullmatch(r"[A-Za-z0-9_-]+", interface["planned_attempt_id"]), "invalid_attempt_id")
    verified_bytes(interface["floating_launch"]["device_helper_path"],
                   interface["floating_launch"]["helper"]["sha256"])
    fields = {"schema", "authorized", "plan_sha256", "interface_sha256", "adapter_sha256", "qa_recovery_sha256",
              "observer_sha256", "fixture_sha256", "boot_id", "foreground_component", "rotation",
              "not_before_wall_ms", "expires_wall_ms"}
    require(isinstance(admission, dict) and set(admission) == fields, "admission_schema")
    require(admission["schema"] == "control-perf-root-admission-v1"
            and admission["authorized"] is True, "admission_not_authorized")
    for field, expected in (("plan_sha256", args.plan_sha256), ("interface_sha256", args.interface_sha256),
                            ("adapter_sha256", args.adapter_sha256), ("qa_recovery_sha256", QA_SHA),
                            ("observer_sha256", OBSERVER_SHA),
                            ("fixture_sha256", interface["floating_reference"]["reference_sha256"])):
        require(admission[field] == expected, "admission_binding_" + field)
    require(type(admission["rotation"]) is int
            and admission["rotation"] == interface["floating_reference"]["rotation"], "admission_rotation")
    require(isinstance(admission["boot_id"], str)
            and re.fullmatch(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", admission["boot_id"]), "admission_boot_id")
    require(isinstance(admission["foreground_component"], str)
            and re.fullmatch(r"[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+", admission["foreground_component"]),
            "admission_foreground")
    require(all(type(admission[k]) is int for k in ("not_before_wall_ms", "expires_wall_ms"))
            and 0 <= admission["not_before_wall_ms"] < admission["expires_wall_ms"]
            <= admission["not_before_wall_ms"] + MAX_ADMISSION_MS, "admission_time")
    return adapter, q, interface, admission


def task_ids(raw, uid):
    require(raw.startswith("ACTIVITY MANAGER ACTIVITIES"), "tasks_unrecognized")
    blocks = re.split(r"(?=^[ \t]*\* Task\{)", raw, flags=re.M)[1:]
    require(blocks, "tasks_unrecognized")
    result = set()
    for block in blocks:
        if re.search(r"(?<![\w.])" + re.escape(PACKAGE) + r"(?=[/\s}])", block) or \
                re.search(r"\b(?:effectiveUid=" + str(uid) + r"\b|A=" + str(uid) + r":)", block):
            match = re.search(r"^\s*\* Task\{[^\n]*#(\d+)", block)
            require(match is not None, "qa_task_unresolved")
            result.add(int(match[1]))
    return sorted(result)


def physical_state(audio, ime, displays):
    start, end = "RecordActivityMonitor dump time:", "Events log: recording activity received"
    require(audio.count(start) == 1 and audio.count(end) == 1
            and audio.index(start) < audio.index(end), "recording_unrecognized")
    current = audio.split(start, 1)[1].split(end, 1)[0]
    require("\n" in current, "recording_unrecognized")
    recording = bool(current.split("\n", 1)[1].strip())
    shown = re.findall(r"\bmInputShown=(true|false)\b", ime)
    require(len(shown) == 1, "ime_unrecognized")
    ids = set(re.findall(r"\bmDisplayId=(\d+)\b", displays))
    require(ids == {"0"}, "display_unrecognized")
    focus_lines = [line.strip() for line in displays.splitlines() if "mCurrentFocus=" in line]
    require(len(focus_lines) == 1, "focus_unrecognized")
    focus = re.fullmatch(r"mCurrentFocus=Window\{[^{}\n]*\bu0 ([A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+)\}", focus_lines[0])
    require(focus is not None, "focus_unrecognized")
    rotations = re.findall(r"\bmDisplayRotation=ROTATION_(0|90|180|270)\b", displays)
    require(len(rotations) == 1, "rotation_unrecognized")
    return dict(recording=recording, ime_shown=shown[0] == "true", display_id=0,
                foreground_component=focus[1], rotation=int(rotations[0]) // 90)


def failure(stage, error):
    # Details are retained only in root-owned evidence, never stdout.
    return dict(stage=stage, type=type(error).__name__, detail=str(error))


def observe(q, interface):
    observation = dict(started_wall_ms=time.time_ns() // 1000000,
                       started_monotonic_ns=time.monotonic_ns(), errors=[])
    def collect(key, action):
        try:
            observation[key] = action()
        except Exception as error:
            observation["errors"].append(failure(key, error))
    collect("snapshot", lambda: q.snapshot(interface["parameters"]["controlqa_app_sha256"]))
    def observer():
        paths = q.command("/system/bin/pm", "path", "--user", "0", PACKAGE + ".test").splitlines()
        require(len(paths) == 1 and paths[0].startswith("package:/data/app/")
                and paths[0].endswith("/base.apk"), "installed_observer_path")
        identity = q.digest_file(paths[0][8:])
        require(identity["sha256"] == OBSERVER_SHA, "installed_observer_hash")
        return {"sha256": identity["sha256"], "bytes": identity["bytes"]}
    collect("installed_observer", observer)
    collect("qa_tasks", lambda: task_ids(q.command("/system/bin/dumpsys", "activity", "activities"),
                                         observation["snapshot"]["qa"]["uid"]))
    # Dynamic admission comes after the slower identity and file hashing work.
    collect("physical", lambda: physical_state(q.command("/system/bin/dumpsys", "audio"),
            q.command("/system/bin/dumpsys", "input_method"),
            q.command("/system/bin/dumpsys", "window", "displays")))
    observation["finished_wall_ms"] = time.time_ns() // 1000000
    observation["finished_monotonic_ns"] = time.monotonic_ns()
    return observation


def admit(observation, admission):
    require(not observation["errors"], "observation_failed")
    now = time.time_ns() // 1000000
    require(admission["not_before_wall_ms"] <= observation["started_wall_ms"]
            <= observation["finished_wall_ms"] <= now <= admission["expires_wall_ms"], "admission_expired")
    require(0 <= time.monotonic_ns() - observation["started_monotonic_ns"]
            <= MAX_ADMISSION_MS * 1000000, "observation_stale")
    snap, physical = observation["snapshot"], observation["physical"]
    require(snap["boot_id"] == admission["boot_id"], "boot_changed")
    require(snap["qa_service"]["present"] is False, "qa_service_active")
    require(not any(row["uid"] == snap["qa"]["uid"] or row["port"] in (18765, 18766)
                    for row in snap["listeners"]), "qa_listener_present")
    require(observation["qa_tasks"] == [], "qa_tasks_present")
    require(physical["recording"] is False, "recording_active")
    require(physical["ime_shown"] is False, "ime_shown")
    require(physical["foreground_component"] == admission["foreground_component"], "foreground_changed")
    require(physical["rotation"] == admission["rotation"] and physical["display_id"] == 0, "rotation_changed")


def preservation(q, before, after, interface):
    require(not before["errors"] and not after["errors"], "preservation_observation_missing")
    a, b = before["snapshot"], after["snapshot"]
    result = q.compare(a, b, interface["parameters"]["controlqa_app_sha256"], active=False)
    require(isinstance(result.get("checks"), dict) and result["checks"], "comparison_unrecognized")
    result["checks"].update(
        recovery_checks_passed=result.get("checks_passed") is True,
        production_samples_equal=a["production"] == b["production"],
        all_listener_samples_equal=a["listeners"] == b["listeners"],
        qa_tasks_absent=before["qa_tasks"] == after["qa_tasks"] == [],
        physical_state_restored=before["physical"] == after["physical"],
    )
    result["checks_passed"] = all(v is True for v in result["checks"].values())
    return result


def owned_directory(path):
    path = no_symlinks(path)
    info = path.stat()
    require(stat.S_ISDIR(info.st_mode) and info.st_uid == 0 and not info.st_mode & 0o022,
            "untrusted_output_directory")
    return path


def operate(args, adapter, q, interface, admission):
    if args.mode == "preflight":
        before = observe(q, interface)
        admit(before, admission)
        require(preservation(q, before, before, interface)["checks_passed"], "snapshot_preservation_failed")
        return dict(status="preflight_ready", errors=[], evidence_complete=True,
                    launch_dispatch_consumed=False, requires_root_reconciliation=False)
    parent = owned_directory(args.output_parent)
    evidence = no_symlinks(args.evidence_dir)
    owned_directory(evidence.parent)
    attempt = parent / interface["planned_attempt_id"]
    require(evidence != attempt and attempt not in evidence.parents and evidence not in attempt.parents,
            "evidence_must_be_separate")
    evidence.mkdir(mode=0o700, exist_ok=False)
    result = dict(status="held", errors=[], evidence_complete=True, launch_dispatch_consumed=False,
                  requires_root_reconciliation=False, adapter_receipt=None,
                  bindings=dict(interface_sha256=args.interface_sha256, adapter_sha256=args.adapter_sha256,
                                admission_sha256=args.admission_sha256, qa_recovery_sha256=QA_SHA,
                                observer_sha256=OBSERVER_SHA, plan_sha256=args.plan_sha256))
    def save(name, value):
        try:
            with open(evidence / name, "x", encoding="utf-8",
                      opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW, 0o600)) as stream:
                json.dump(value, stream, indent=2); stream.write("\n")
        except Exception as error:
            result["evidence_complete"] = False
            result["errors"].append(failure("retain_" + name, error))
            raise
    entered, before = False, None
    try:
        before = observe(q, interface)
        save("before.json", before)
        save("admission.json", admission)
        save("run-interface.json", interface)
        admit(before, admission)  # Holds never consume an adapter slot directory.
        initial = preservation(q, before, before, interface)
        save("before-checks.json", initial)
        require(initial["checks_passed"], "snapshot_preservation_failed")
        def guard(current):
            require(current == interface, "guard_interface_changed")
            fresh = observe(q, current)
            save("guard.json", fresh)
            admit(fresh, admission)
            checks = preservation(q, before, fresh, current)
            save("guard-preservation.json", checks)
            require(checks["checks_passed"], "snapshot_preservation_failed")
            admit(fresh, admission)  # Include evidence-write latency in freshness.
            # This callback finishes before probe/instrumentation, never in the
            # armed creation rendezvous. Failed admission MUST raise, not return
            # a truthy {"allowed": false} object to run_slot.
            return fresh
        entered = True
        receipt = adapter.run_slot(interface, parent, guard=guard,
                                   dispatch_freshness=lambda fresh: admit(fresh, admission))
        require(isinstance(receipt, dict), "adapter_receipt_unrecognized")
        consumed = receipt.get("launch_dispatch_consumed")
        result["launch_dispatch_consumed"] = consumed if type(consumed) is bool else None
        result["requires_root_reconciliation"] = receipt.get("requires_root_reconciliation") is not False
        result["adapter_receipt"] = receipt
        save("adapter-receipt.json", receipt)
        require(receipt.get("terminal_status") == "known_exit"
                and type(receipt.get("instrumentation_exit_code")) is int and receipt["instrumentation_exit_code"] == 0
                and receipt.get("launch_dispatch_consumed") is True and receipt.get("errors") == []
                and receipt.get("transcript_complete") is True and receipt.get("receipt_persisted") is True
                and receipt.get("unread_output_possible") is False
                and receipt.get("transcript_retention_failed") is False
                and receipt.get("requires_root_reconciliation") is False, "adapter_incomplete_or_failed")
        result["status"] = "orchestration_complete"
    except (Exception, KeyboardInterrupt) as error:
        result["errors"].append(failure("run", error))
        if entered and result["adapter_receipt"] is None:
            result["launch_dispatch_consumed"] = None
            result["requires_root_reconciliation"] = True
    finally:
        try:
            after = observe(q, interface)
            save("after.json", after)
            # Admission expiry bounds starting, not the duration of an admitted workload.
            require(not after["errors"], "after_observation_failed")
            require(before is not None, "before_observation_missing")
            checks = preservation(q, before, after, interface)
            save("preservation.json", checks)
            require(checks["checks_passed"], "snapshot_preservation_failed")
        except (Exception, KeyboardInterrupt) as error:
            result["errors"].append(failure("after", error))
            result["requires_root_reconciliation"] |= entered
        if result["errors"]:
            result["status"] = "held"
        result["physical_performance_acceptance"] = False
        try:
            save("outer-receipt.json", result)
        except Exception:
            result["status"] = "held"
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("preflight", "run"))
    for name in ("interface", "adapter", "admission", "plan"):
        parser.add_argument("--" + name, type=Path, required=True)
        parser.add_argument("--" + name + "-sha256", required=True)
    parser.add_argument("--qa-recovery", type=Path, required=True)
    parser.add_argument("--observer", type=Path, required=True)
    parser.add_argument("--output-parent", type=Path)
    parser.add_argument("--evidence-dir", type=Path)
    args = parser.parse_args(argv)
    previous_umask = None
    try:
        require(args.mode == "preflight" or (args.output_parent and args.evidence_dir), "run_output_paths_required")
        loaded = load(args)
        if args.mode == "run":
            previous_umask = os.umask(0o077)
        result = operate(args, *loaded)
    except Exception as error:
        result = dict(status="held", errors=[failure("outer", error)], evidence_complete=False,
                      launch_dispatch_consumed=False, requires_root_reconciliation=False)
    finally:
        if previous_umask is not None:
            os.umask(previous_umask)
    summary = {key: result[key] for key in ("status", "evidence_complete", "launch_dispatch_consumed",
                                            "requires_root_reconciliation")}
    summary.update(schema="control-perf-root-wrapper-summary-v1",
                   errors=[{"stage": e["stage"], "type": e["type"]} for e in result["errors"]],
                   physical_performance_acceptance=False,
                   scope="Point observations and orchestration only; no workload or performance acceptance.")
    print(json.dumps(summary, separators=(",", ":")))
    return 0 if not result["errors"] and result["evidence_complete"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
