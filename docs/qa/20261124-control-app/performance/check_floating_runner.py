#!/usr/bin/env python3
"""Read-only root receipt review; never substitutes for phone qualification or CPU/frame analysis."""
import argparse
import json
import re
from pathlib import Path
import analyze_recordings as ar
import retrieve
from floating_profiles import PROFILES, USB_V4, require_usb_observer


def check(reference, phases, result, external, observer_profile=None):
    issues = []
    def need(value, reason):
        if not value: issues.append(reason)
    try:
        version = reference["version"]
        need(version in PROFILES, "wrong reference version")
        need(external["data_kind"] in ("android_capture", "synthetic_test"), "unlabelled data")
        need(external["fresh_process_verified"] is True, "fresh instrumentation process unverified")
        selected = tuple(reference[k] for k in
                         ("content_width_px", "content_height_px", "density_dpi", "rotation", "display_id"))
        need(all(type(v) is int for v in selected)
             and selected in PROFILES.get(version, ()), "fixed content contract differs")
        armed = [p for p in phases if p.get("qa_phase") == "physical_float_launch_armed"]
        visible = [p for p in phases if p.get("qa_phase") == "physical_float_before_visible"]
        need(len(armed) == len(visible) == 1, "missing/duplicate floating lifecycle receipts")
        if len(armed) == len(visible) == 1:
            a, v = armed[0], visible[0]
            if version == USB_V4:
                require_usb_observer(observer_profile, a, v, result)
            need(int(a["qa_sequence"]) < int(v["qa_sequence"]), "reversed floating lifecycle")
            for p in (a, v):
                need(p["physical_window_contract"] == version
                     and ar.strict_json(p["physical_floating_reference"]) == reference,
                     "different reference in lifecycle")
            task = int(v["physical_owned_task_id"])
            need(task >= 0 and task not in external["before"]["task_ids"], "existing task adopted")
            need(task == int(result["physical_owned_task_id"]), "cleanup owner differs")
            need(task not in external["after"]["task_ids"], "owned task remains")
            bounds = list(map(int, v["physical_observed_logical_bounds"].split()))
            need(len(bounds) == 4 and bounds[2]-bounds[0] == reference["content_width_px"]
                 and bounds[3]-bounds[1] == reference["content_height_px"],
                 "previsibility logical size mismatch")
            for key, field in (("density_dpi", "physical_observed_density_dpi"), ("rotation", "physical_observed_rotation")):
                need(int(v[field]) == reference[key], "previsibility " + key + " mismatch")
            need(v["physical_observed_multi_window"] == "true", "previsibility multi-window absent")
            f = external["first_app_frame"]
            need(f["task_id"] == task and f["windowing_mode"] == 5, "wrong task or not externally verified freeform")
            for key in ("density_dpi", "rotation", "display_id"):
                need(f[key] == reference[key], "first app frame " + key + " mismatch")
            need(f["focused"] is True and f["focusable"] is True, "mini/unfocused first app frame")
            need(f["logical_bounds"] == bounds == external["expected_visual"]["logical_bounds"]
                 and f["physical_bounds"] == external["expected_visual"]["physical_bounds"]
                 and f["scale"] == external["expected_visual"]["scale"]
                 and f["coordinate_space"] == external["expected_visual"]["coordinate_space"],
                 "visual bounds/scale/coordinate space mismatch")
        need(external["starting_preview_fit_verified"] is True, "starting-preview fit not established")
        for key in ("physical_cleanup_complete", "physical_ime_selection_unchanged", "physical_launch_contract_complete"):
            need(result.get(key) == "true", "missing final " + key)
        need(result.get("physical_rejected_creations") == "0", "late/duplicate tagged task rejected")
        need(external["strict_test_passed"] is True, "strict test failed or incomplete (preserved)")
    except (KeyError, TypeError, ValueError, ar.Invalid) as error:
        issues.append("missing/invalid evidence: " + str(error))
    return {"schema": "control-floating-review-v1", "data_kind": external.get("data_kind"),
            "issues": issues, "recorded_contract": "incomplete_or_failed" if issues else "consistent",
            "qualification": "insufficient", "physical_performance_acceptance": False,
            "note": "Root receipts only; no independent visual verification, cold launch, CPU/frame or whole-app qualification."}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path); parser.add_argument("--evidence-root", type=Path, required=True)
    args = parser.parse_args(); root = args.evidence_root.resolve(strict=True)
    data = ar.read_json(args.manifest)
    ar.require(data["schema"] == "control-floating-review-input-v1", "review schema")
    reference_source = ar.bound_file(root, data["reference_source"], 4 * 1024 * 1024)
    ar.require(data["reference"]["reference_sha256"] == data["reference_source"]["sha256"], "reference source differs")
    transcript = ar.bound_file(root, data["transcript"])
    external = ar.read_json(ar.bound_file(root, data["external_observations"], 4 * 1024 * 1024))
    with transcript.open() as stream: phases = list(retrieve.statuses(stream))
    result = {}
    with transcript.open() as stream:
        for line in stream:
            if line.startswith("INSTRUMENTATION_RESULT: "):
                key, sep, value = line[len("INSTRUMENTATION_RESULT: "):].rstrip().partition("=")
                if sep:
                    ar.require(key not in result, "duplicate final result key")
                    result[key] = value
    raw = transcript.read_text()
    success = re.search(r"(?m)^OK \((?:1 test|2 tests)\)\s*$", raw) is not None
    failed = re.search(r"(?m)^INSTRUMENTATION_STATUS_CODE: -", raw) is not None
    if not success or failed: external["strict_test_passed"] = False
    profile = None
    if data["reference"]["version"] == USB_V4:
        profile = ar.read_json(ar.bound_file(root, data.get("observer_profile"), 16 * 1024))
    report = check(data["reference"], phases, result, external, profile)
    print(json.dumps(report, indent=2, allow_nan=False))
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
