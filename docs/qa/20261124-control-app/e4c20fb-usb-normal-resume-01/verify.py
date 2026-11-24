#!/usr/bin/env python3
"""Verify retained evidence only. Never import a runtime driver or contact a device."""
import hashlib
import json
from pathlib import Path
import re

BASE = Path(__file__).resolve().parent


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read(name):
    return json.loads((BASE / name).read_text())


def verify():
    manifest = read("manifest.json")
    for name, item in manifest["files"].items():
        path = BASE / name
        assert path.stat().st_size == item["bytes"] and digest(path) == item["sha256"], name
    originals = read("source-manifest.json")["files"]
    assert len(originals) == 25
    for name, item in originals.items():
        assert digest(BASE / name) == item["sha256"], name
    prefix = "normal-resume-01/"
    raw = (BASE / prefix / "instrument.stdout").read_text()
    terminal = read(prefix + "instrument.terminal.json")
    unknown = read(prefix + "instrument.unknown.json")
    admission = read(prefix + "admission.json")
    plan = read(prefix + "plan.json")
    root = read(prefix + "root-reconciliation.json")
    assert terminal["exit_code"] == 0 and terminal["output_drained"] is True
    assert digest(BASE / prefix / "instrument.stdout") == terminal["stdout_sha256"] == root["stdout_sha256"]
    assert (BASE / prefix / "instrument.stderr").read_bytes() == b""
    assert digest(BASE / prefix / "instrument.stderr") == terminal["stderr_sha256"]
    assert unknown["outcome"] == "unknown" and unknown["retry_allowed"] is False
    assert unknown["admission_sha256"] == plan["admission_sha256"] == digest(BASE / prefix / "admission.json")
    assert unknown["argv"] == plan["argv"] and unknown["argv"].count("-e") == 8
    assert not any("#" in arg for arg in unknown["argv"])
    assert admission["allowed"] is True and all(v is True for v in admission["checks"].values())
    assert unknown["host_wall_ns"] < admission["not_after_host_wall_ns"]
    assert admission["closed_task_receipt_sha256"] == digest(BASE / prefix / "closed-task.json")
    assert admission["driver_sha256"] == digest(BASE / "sources/run-normal-resume-b38a8f.py")
    assert plan["engine_sha256"] == digest(BASE / "sources/usb-stage-install-f6f85f45.py")
    assert read(prefix + "device-before.json") == admission["device"]
    assert read(prefix + "target-before.json")["uid"] == admission["qa_uid"] == 11519
    assert raw.count("OK (1 test)") == 1 and raw.count("INSTRUMENTATION_CODE: -1") == 1
    assert "Time: 2.447\n" in raw and raw.rstrip().endswith("INSTRUMENTATION_CODE: -1")
    assert "FAILURES!!!" not in raw and "INSTRUMENTATION_FAILED:" not in raw
    records, fields = [], {}
    for line in raw.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, value = line[len("INSTRUMENTATION_STATUS: "):].split("=", 1)
            assert key not in fields
            fields[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            records.append((fields, int(line.split(": ", 1)[1])))
            fields = {}
    assert not fields
    tests = [(r, code) for r, code in records if "test" in r]
    assert [code for r, code in tests] == [1, 0]
    assert all(r["numtests"] == r["current"] == "1" for r, code in tests)
    assert all(r["test"] == "postOnboardingDraftRecreationAndPreferencePersistence" for r, code in tests)
    phases = [r for r, code in records if "qa_phase" in r]
    assert len(phases) == 27 and [r["qa_phase"] for r in phases] == root["phases"]
    assert [int(r["qa_sequence"]) for r in phases if "qa_sequence" in r] == list(range(1, 27))
    for r in phases:
        for key, expected in admission["profile"].items():
            actual_key = ("verified_" if key.endswith("sha256") else "operator_") + key
            assert r[actual_key] == expected
        assert r["qa_target_uid"] == "11519"
        assert r["verified_certificate_sha256"] == "52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654"
    assert "INSTRUMENTATION_STATUS: owned_display=547\nINSTRUMENTATION_STATUS: owned_display_flags=6276" in raw
    assert "INSTRUMENTATION_RESULT: owned_activities=4\n" in raw
    assert "INSTRUMENTATION_RESULT: owned_display_released=true\n" in raw
    closure = "owned-task37023-close-01/"
    first, settled = read(closure + "after-projection.json"), read(closure + "settled-projection.json")
    keys = ("qa_reference_lines", "qa_activity_details", "qa_task_headers", "qa_windows", "qa_input")
    assert any(first[k] for k in keys)  # The original immediate-absence assertion FAILS.
    assert "state=STOPPING delayedResume=false finishing=true" in first["qa_activity_details"][0]
    assert not any(settled[k] for k in keys)
    assert read(closure + "terminal.json") == dict(exit_code=0, stdout="", stderr="")
    assert read(closure + "unknown.json")["command"] == "/system/bin/am stack remove 37023"
    assert settled == read(prefix + "external-after-projection.json")
    samples = [read(closure + name) for name in ("before-public.json", "after-public.json", "settled-public.json")]
    samples.append(read(prefix + "external-after-public.json"))
    assert all(s["production"] == samples[0]["production"] and s["device"] == samples[0]["device"] for s in samples)
    assert all(v is True for v in root["checks"].values()) and len(root["checks"]) == 10
    closed = read(prefix + "closed-task.json")
    assert closed["ime"] == root["ime"] and closed["primary_focus"] == root["primary_focus"]
    assert root["production_ready"] is False and terminal["production_ready"] is False
    return dict(status="archive_verified", original_files=25, original_bytes=sum(v["bytes"] for v in originals.values()),
                junit_tests=1, junit_reported_seconds=2.447, phases=27, owned_activities=4,
                owned_display=547, owned_display_released=True, immediate_closure_absence_check="failed_preserved",
                settled_closure="separate_readonly_reconciliation", external_checks="10 root-reported; subset recomputed",
                production_ready=False, device_actions=False, android_tests_rerun=False)


if __name__ == "__main__":
    print(json.dumps(verify(), indent=2))
