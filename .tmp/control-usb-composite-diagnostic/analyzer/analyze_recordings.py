#!/usr/bin/env python3
"""Offline v2/v3 raw-recorder comparisons, without fabricated full-analyzer proof fields.

Reads a campaign manifest and only its explicitly bound files below --evidence-root.
No device, network, subprocess, mutation, performance acceptance or source attestation.
See RECORDED_ANALYSIS.md. All full-mode prefixes and unsuccessful attempts stay visible.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import statistics
import sys

from analyze import Invalid, cpu_upper_bound, digest, number, percentile, require, strict_json
from floating_profiles import PROFILES, USB_V4, require_usb_observer
import usb_campaign_order
import retrieve

SCHEMA = "control-perf-campaign-v2"
WORKLOAD_V2 = "control-physical-workload-v2"
WORKLOAD_V3 = "control-physical-workload-v3"
ACTIVE_CPU_AMENDMENT_ID = "control-active-cpu-per-cycle-v1"
ACTIVE_CPU_AMENDMENT_SHA256 = "dd98f7f5c6634f53de2e3b6c9e4ba165c0fa41a84ffc2a794b83c1d1c93286c3"
AMENDED_INPUTS = {
    "active_cpu_interpretation": ACTIVE_CPU_AMENDMENT_SHA256,
    "workload_document": "73fca8dfc6718641a88d6fed2d435c0d4b9119ab64dc9fd3f93fad6b5e723bc4",
    "collector_source": "1a48573b8f0c51318f9b4f3cceeb53e382780e9c160e81525811232322cc851e",
}
ACTIVE = ("navigation-100", "settings-edit-100", "theme-draft-100")
IDLE = "idle-no-session-ui-10min"
EVENTS = {ACTIVE[0]: ("nav.settings", "nav.home"), ACTIVE[1]: ("edit.id", "edit.key", "edit.undo"),
          ACTIVE[2]: ("theme.select", "theme.undo")}
IDENTITY = {"controlqa_app_sha256": 64, "controlqa_test_sha256": 64,
            "controlqa_source_revision": 40, "controlqa_library_revision": 40}
LOSSES = ("platform_reports_dropped", "queue_lost_records", "frames_queue_lost", "frame_copy_errors",
          "write_lost_records", "file_cap_lost_records", "serialization_lost_records", "snapshot_errors", "errors")
CONFIG = ("mode_id", "mode_width", "mode_height", "mode_hz", "reported_hz", "window_bounds",
          "decor_width", "decor_height", "system_insets", "density_dpi", "font_scale", "ui_mode",
          "orientation", "locales", "layout_direction", "multi_window", "picture_in_picture", "power_save")
MISSING = [
    "Root audit of source/build/adaptation/normal-flow receipts and device/boot identity is independent of file hashes.",
    "No Celsius temperature-band, fixed environment cadence/boundary coverage or per-frame panel refresh proof.",
    "No proof of floating vs split-screen mode; actual recorded Window bounds must match the intended production mode.",
    "No compositor presentation/opportunities: draw_state is a logical proxy; no ready-Home or two-opportunity acceptance.",
    "No cold/warm startup cohort, external TTID receipts or five controlled 20-second steady-render blocks in these files.",
    "CPU covers the instrumented main process; independence/exchangeability and observer calibration remain unproven.",
    "Memory peaks are sampled; no fixed active sampling cadence, baseline noise calibration, FDs/threads or retired-owner witnesses.",
    "One UI-idle pair is descriptive, not a five-pair CPU result or proof of connected/disconnected transport.",
]


def planned_slots():
    slots = []
    for pair in range(5):
        for role in (("baseline", "candidate") if pair % 2 == 0 else ("candidate", "baseline")):
            slots.append(("perf-active", pair, role))
    return slots + [("perf-record", 0, role) for role in ("baseline", "candidate")]


def registered_slots(data, root):
    """Validate explicit USB ordering without inferring it from observed attempts."""
    if "campaign_order" not in data:
        require("campaign_order_registration" not in data, "campaign order registration lacks selector")
        return planned_slots(), None
    require(data["campaign_order"] == usb_campaign_order.ORDER, "unsupported campaign order")
    require(data.get("floating_window_contract") == USB_V4, "USB campaign order requires explicit v4 profile")
    profile = read_json(bound_file(root, data.get("observer_profile"), 16 * 1024))
    require_usb_observer(profile)
    spec = data.get("campaign_order_registration")
    document = read_json(bound_file(root, spec, 16 * 1024))
    expected = usb_campaign_order.registration()
    require(json.dumps(document, sort_keys=True, allow_nan=False)
            == json.dumps(expected, sort_keys=True, allow_nan=False),
            "campaign order registration differs from exact USB schedule")
    slots = [(s["mode"], s["pair_index"], s["role"]) for s in expected["slots"]]
    return slots, dict(selector=usb_campaign_order.ORDER, registration=spec, slots=expected["slots"])


def contained(root, relative):
    path = Path(relative)
    require(path.parts and not path.is_absolute() and ".." not in path.parts, "relative contained evidence path required")
    current = root
    for part in path.parts:
        current /= part
        require(not current.is_symlink(), "symlink evidence refused")
    require(current.is_file(), "evidence is not a regular file")
    return current


def bound_file(root, spec, limit=256 * 1024 * 1024):
    require(isinstance(spec, dict) and digest(spec.get("sha256")), "missing/invalid bound evidence hash")
    path = contained(root, spec["path"])
    require(path.stat().st_size <= limit, "evidence file exceeds bound")
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(65536), b""):
            h.update(block)
    require(h.hexdigest() == spec["sha256"], "evidence hash mismatch: " + spec["path"])
    return path


def read_json(path, limit=4 * 1024 * 1024):
    require(path.stat().st_size <= limit, "JSON file exceeds bound")
    return strict_json(path.read_bytes())


def validate_config(config):
    for key in ("reported_hz", "mode_hz", "font_scale"):
        number(config[key], key, minimum=.001)
    for key in ("mode_id", "mode_width", "mode_height", "decor_width", "decor_height", "density_dpi"):
        number(config[key], key, minimum=1, integer=True)
    for key in ("orientation", "ui_mode", "layout_direction"):
        number(config[key], key, integer=True)
    for key in ("multi_window", "picture_in_picture", "power_save"):
        require(type(config[key]) is bool, "invalid config boolean: " + key)
    require(isinstance(config["locales"], str) and config["locales"], "missing locale")
    for key in ("window_bounds", "system_insets"):
        require(isinstance(config[key], list) and len(config[key]) == 4, "invalid geometry: " + key)
        for value in config[key]:
            number(value, key, minimum=-(2**31) if key == "window_bounds" else 0, integer=True)
    left, top, right, bottom = config["window_bounds"]
    require(right > left and bottom > top, "empty/reversed Window bounds")
    # Display.Mode is in physical orientation; do not equate its axes to rotated Window bounds.


def read_transcript(path, *, final_results=None):
    """Bind exporter hashes/identity to original output, plus final runner cleanup/JUnit outcome."""
    files, final, results = {}, [], {}
    junit_ok = False
    failures, issues = [], []
    try:
        with path.open(encoding="utf-8") as stream:
            for row in retrieve.statuses(stream):
                if row.get("qa_phase") == "perf_file_begin":
                    name = row.get("perf_file")
                    require(name in retrieve.FILES and name not in files, "duplicate/unknown exported file")
                    files[name] = {"sha256": row["perf_raw_sha256"], "bytes": int(row["perf_raw_bytes"]),
                                   "session": row["perf_session"]}
                if row.get("qa_phase") == "perf_capture_finished":
                    final.append(row)
                if row.get("qa_phase") == "perf_failure_owned_state":
                    failures.append({"phase": "perf_failure_owned_state", "sequence": row.get("qa_sequence")})
    except (Invalid, ValueError, KeyError) as error:
        issues.append("partial/invalid status stream: " + str(error))
    with path.open(encoding="utf-8") as stream:
        for line in stream:
            if line.rstrip() == "OK (2 tests)":
                junit_ok = True
            if line.startswith("INSTRUMENTATION_STATUS_CODE: "):
                code = int(line.partition(":")[2].strip())
                if code < 0:
                    failures.append({"non_success_test_status_code": code})
            if line.startswith("INSTRUMENTATION_RESULT: "):
                key, separator, value = line[len("INSTRUMENTATION_RESULT: "):].rstrip("\r\n").partition("=")
                if separator:
                    require(key not in results, "duplicate instrumentation result key")
                    results[key] = value
    require(len(final) <= 1, "multiple final capture receipts")
    cleanup = (results.get("physical_cleanup_complete") == "true"
               and results.get("physical_ime_selection_unchanged") == "true"
               and results.get("physical_owned_activities") == "1")
    if final_results is not None:
        final_results.update(results)
    return files, final[0] if final else {}, junit_ok and cleanup, failures, issues


def v3_environment(proof, terminal, intended, out):
    """Validate existing v3 admission evidence, not compositor/first-frame presentation."""
    require(isinstance(intended, str) and re.fullmatch(r"[1-9][0-9]{0,4}x[1-9][0-9]{0,4}@[0-3]", intended),
            "missing/invalid campaign intended_geometry")
    admission = proof["geometry_admission"]
    require(isinstance(admission, dict) and admission.get("complete") is True, "incomplete geometry admission")
    require(intended == proof["intended_geometry"] == terminal.get("perf_intended_geometry") == admission["intended"],
            "campaign/workload/terminal/admission intended geometry mismatch")
    for key in ("admitted_ns", "draw_ns", "first_frame_ns", "last_frame_ns", "stable_frame_opportunities"):
        number(admission[key], key, minimum=1, integer=True)
    require(admission["stable_frame_opportunities"] >= 2
            and admission["first_frame_ns"] < admission["last_frame_ns"] <= admission["admitted_ns"]
            and admission["draw_ns"] <= admission["admitted_ns"], "invalid geometry admission chronology")
    env = proof["environment"]
    out["environment"] = env  # Setup transitions remain visible; never rewrite the bound workload.
    for row in env:
        number(row["at_ns"], "environment timestamp", minimum=1, integer=True)
    positions = [i for i, row in enumerate(env) if row.get("reason") == "geometry_admitted"]
    require(len(positions) == 1, "missing/duplicate geometry_admitted sample")
    measured = env[positions[0]:]  # The admission sample precedes admitted_ns in the actual producer.
    require(admission["last_frame_ns"] <= measured[0]["at_ns"] <= admission["admitted_ns"],
            "geometry_admitted timestamp outside admission boundary")
    config = {k: measured[0][k] for k in (*CONFIG, "rotation")}
    validate_config(config)
    number(config["rotation"], "rotation", integer=True)
    width, height, rotation = map(int, re.split("[x@]", intended))
    bounds = config["window_bounds"]
    require(config["decor_width"] == bounds[2] - bounds[0] == width
            and config["decor_height"] == bounds[3] - bounds[1] == height
            and config["rotation"] == rotation, "admitted configuration differs from intended geometry")
    for row in measured:
        validate_config(row)
        number(row["rotation"], "rotation", integer=True)
        number(row["thermal_status"], "thermal status", integer=True)
        number(row["display_id"], "display id", integer=True)
        number(row["display_state"], "display state", integer=True)
        require(all(row[k] == v for k, v in config.items()) and row.get("focused") is True
                and row.get("interactive") is True and row["thermal_status"] == 0 and row.get("ime_visible") is False
                and row["display_id"] == 0 and row.get("display_valid") is True
                and row["display_state"] == 2 and row.get("destroyed") is False,
                "post-admission configuration/focus/thermal/IME/display/lifecycle change")
    for reason in ["before_cleanup"] + [f"{prefix}_{i}" for prefix in ("navigation", "edit", "theme") for i in range(1, 101)]:
        require(sum(row.get("reason") == reason for row in measured) == 1,
                "missing/duplicate post-admission environment: " + reason)
    out.update(geometry_admission=admission, intended_geometry=intended,
               setup_environment_samples_retained=positions[0], measured_environment_samples=len(measured))
    return config


def v3_runner(terminal, final, config, observer_profile=None):
    """Cross-check versioned floating receipts without requiring a new capture barrier."""
    window_contract = terminal.get("physical_window_contract")
    require(window_contract in PROFILES, "unsupported floating window contract")
    if window_contract == USB_V4:
        require_usb_observer(observer_profile, terminal, final)
    expected = {"qa_contract": "control-physical-perf-v2",
                "qa_selection": "dev.aicore.app.phone.qa.ControlPhysicalPerfTest",
                "physical_window_contract": window_contract,
                "physical_launch_scope": "external_new_task_fresh_instrumentation_process"}
    for key, value in expected.items():
        require(terminal.get(key) == final.get(key) == value, "v3 runner contract mismatch: " + key)
    for key in ("qa_mode", "qa_target_package", "qa_target_uid", "verified_app_sha256", "verified_test_sha256",
                "operator_source_revision", "operator_library_revision", "physical_floating_reference"):
        require(key in terminal and terminal[key] == final.get(key), "v3 final runner identity mismatch: " + key)
    require(final.get("physical_launch_contract_complete") == "true"
            and final.get("physical_rejected_creations") == "0", "v3 floating launch contract incomplete/rejected")
    for key in ("physical_owned_task_id", "qa_target_uid"):
        require(re.fullmatch(r"[0-9]+", final.get(key, "")), "invalid v3 final runner integer: " + key)
        number(int(final[key]), key, integer=True)
    reference = strict_json(terminal["physical_floating_reference"])
    require(set(reference) == {"version", "nonce", "reference_sha256", "content_width_px", "content_height_px",
                               "density_dpi", "rotation", "display_id"}, "invalid floating reference fields")
    require(reference["version"] == expected["physical_window_contract"]
            and digest(reference["nonce"], 32) and digest(reference["reference_sha256"]), "invalid floating reference identity")
    for key, observed in (("content_width_px", config["decor_width"]), ("content_height_px", config["decor_height"]),
                          ("density_dpi", config["density_dpi"]), ("rotation", config["rotation"]), ("display_id", 0)):
        require(number(reference[key], key, integer=True) == observed, "floating reference/config mismatch: " + key)
    selected = tuple(reference[k] for k in
                     ("content_width_px", "content_height_px", "density_dpi", "rotation", "display_id"))
    require(selected in PROFILES[window_contract],
            "unsupported " + window_contract + " reference tuple")
    require(config["multi_window"] is True and config["picture_in_picture"] is False,
            "v3 floating reference requires multi-window without PiP")


def v3_run_environment(proof, runs):
    admission = proof["geometry_admission"]["admitted_ns"]
    env = proof["environment"]
    for prefix, label in zip(("navigation", "edit", "theme"), ACTIVE):
        run = next((r for r in runs if r["label"] == label), None)
        require(run is not None and run["start_ns"] >= admission, "active block starts before geometry admission: " + label)
        samples = [e for e in env if str(e.get("reason", "")).startswith(prefix + "_")]
        require([e["reason"] for e in samples] == [f"{prefix}_{i}" for i in range(1, 101)]
                and all(run["start_ns"] <= e["at_ns"] <= run["end_ns"] for e in samples),
                "cycle environment outside its ordered active block: " + label)
    idle = [e for e in env if str(e.get("reason", "")).startswith("idle_")]
    if proof["mode"] == "perf-record":
        run = next((r for r in runs if r["label"] == IDLE), None)
        require(run is not None and run["start_ns"] >= admission, "idle block starts before geometry admission/missing")
        require(proof["idle_samples"] <= len(env)
                and [e["reason"] for e in idle] == [f"idle_{i}" for i in range(1, proof["idle_samples"] + 1)]
                and all(run["start_ns"] <= e["at_ns"] <= run["end_ns"] for e in idle),
                "missing/duplicate/unordered/out-of-block idle environment")
    else:
        require(not idle, "active mode claims idle environment")
    cleanup = [e for e in env if e.get("reason") == "before_cleanup"]
    require(len(cleanup) == 1 and all(r.get("end_ns") is not None and r["end_ns"] <= cleanup[0]["at_ns"] for r in runs),
            "before_cleanup environment precedes completed work")


def v3_cycle_environment(proof, runs, rows):
    """Join existing environment samples to their actual action/draw/snapshot records."""
    env = {e["reason"]: e["at_ns"] for e in proof["environment"]}
    cases = list(zip(("navigation", "edit", "theme"), ACTIVE, ("home.cycle", "settings.cycle", "theme.cycle")))
    if proof["mode"] == "perf-record":
        cases.append(("idle", IDLE, "idle"))
    for prefix, label, snapshot_prefix in cases:
        run = next(r for r in runs if r["label"] == label)
        owned = [r for r in rows if r.get("run_id") == run["id"]]
        def one(kind, name):
            found = [r for r in owned if r["type"] == kind and r.get("label") == name]
            require(len(found) == 1, "missing/duplicate v3 cycle record: " + name)
            return found[0]["at_ns"]
        total = proof["idle_samples"] if prefix == "idle" else 100
        previous = (one("snapshot", "idle.0") if prefix == "idle" else
                    one("snapshot", "home.cycle.000") if prefix == "navigation" else run["start_ns"])
        for i in range(1, total + 1):
            sample = env[f"{prefix}_{i}"]
            snapshot = one("snapshot", f"{snapshot_prefix}.{i}")
            require(previous <= sample <= snapshot, "v3 environment/snapshot order mismatch: " + f"{prefix}_{i}")
            if label in ACTIVE:
                draws = [one("event", f"{event}.{i}.draw_state") for event in EVENTS[label]]
                require(max(draws) <= sample, "v3 environment precedes cycle draw_state: " + f"{prefix}_{i}")
                if i < total:
                    actions = [one("event", f"{event}.{i+1}.action") for event in EVENTS[label]]
                    require(sample <= min(actions), "v3 environment follows next cycle action: " + f"{prefix}_{i}")
            previous = snapshot


def describe_block(run, rows, issues, *, include_frames=True):
    label = run["label"]
    start, end = run.get("start_ns"), run.get("end_ns")
    number(start, "run start", integer=True)
    if end is None:
        issues.append(label + ": run never ended")
        return {"label": label, "complete": False, "records": len(rows)}, None
    number(end, "run end", integer=True)
    require(end > start, "empty/reversed run")
    boundaries = {}
    for kind, ns_key, cpu_key in (("begin", "start_ns", "cpu_start_ms"), ("end", "end_ns", "cpu_end_ms")):
        found = [r for r in rows if r["type"] == kind]
        require(len(found) == 1, "missing/duplicate raw run boundary")
        require(found[0]["at_ns"] == run[ns_key] and found[0]["cpu_ms"] == run[cpu_key]
                and found[0]["label"] == label, "raw/summary boundary mismatch")
        number(run[cpu_key], "CPU counter", integer=True)
        number(found[0]["cpu_sample_after_ns"], "CPU timestamp", integer=True)
        require(found[0]["cpu_sample_after_ns"] >= found[0]["at_ns"], "CPU timestamp precedes boundary")
        boundaries[kind] = found[0]
    cpu = run["cpu_end_ms"] - run["cpu_start_ms"]
    require(cpu >= 0, "CPU counter reset")
    duration = (end - start) / 1e9
    frames = [r for r in rows if r["type"] == "frame"]
    samples = [r for r in rows if r["type"] == "snapshot"]
    events = [r for r in rows if r["type"] == "event"]
    require(run["counts"]["frames_written"] == len(frames)
            and run["counts"]["snapshots_written"] == len(samples)
            and run["counts"]["events_written"] == len(events), "raw/summary per-run count mismatch")
    over, frame_ids, unsupported, first_draw = [], set(), 0, 0
    for frame in frames if include_frames else ():
        metrics = frame["metrics"]
        fields = ("intended_vsync_ns", "vsync_ns", "vsync_id", "total_duration_ns", "deadline_ns", "first_draw_frame")
        if any(type(metrics.get(k)) is not int or metrics[k] < 0 for k in fields) or metrics["deadline_ns"] == 0:
            unsupported += 1
            continue
        require(metrics["first_draw_frame"] in (0, 1), "invalid first-draw flag")
        require(start <= metrics["intended_vsync_ns"] < end and metrics["vsync_ns"] >= metrics["intended_vsync_ns"],
                "frame ownership/timestamp mismatch")
        require(frame["dropped_since_last_callback"] == 0, "platform dropped frames")
        identity = (frame["window_id"], metrics["vsync_id"])
        require(identity not in frame_ids, "duplicate frame/window timeline ID")
        frame_ids.add(identity)
        if metrics["vsync_ns"] >= end:
            issues.append(label + ": actual vsync crosses run end")
        if metrics["first_draw_frame"]:
            first_draw += 1
        else:
            over.append((metrics["total_duration_ns"] - metrics["deadline_ns"]) / 1e6)
    if unsupported:
        issues.append(label + ": unsupported/invalid frame metrics: " + str(unsupported))
    markers = {}
    for row in events:
        require(row["label"] not in markers and start <= row["at_ns"] <= end, "duplicate/outside event marker")
        markers[row["label"]] = row["at_ns"]
    latencies = {}
    if label in EVENTS:
        expected = {f"{prefix}.{i}.{suffix}" for prefix in EVENTS[label] for i in range(1, 101)
                    for suffix in ("action", "draw_state")}
        if set(markers) != expected:
            issues.append(label + ": incomplete/unexpected action/draw_state pairs")
        for prefix in EVENTS[label]:
            values = []
            for i in range(1, 101):
                a, b = (markers.get(f"{prefix}.{i}.{suffix}") for suffix in ("action", "draw_state"))
                if a is not None and b is not None:
                    require(b >= a, "negative action/draw_state latency")
                    values.append((b - a) / 1e6)
            latencies[prefix] = values
    sample_labels, pss = [], []
    last = -1
    for row in samples:
        require(start <= row["at_ns"] <= row["sample_start_ns"] <= row["sample_end_ns"] <= end,
                "snapshot request/actual-sample interval mismatch")
        require(row["sample_start_ns"] > last, "unordered memory samples")
        last = row["sample_start_ns"]
        for key in ("pss_kib", "java_used_bytes", "native_heap_allocated_bytes", "cpu_ms"):
            number(row[key], key, integer=True)
        sample_labels.append(row["label"])
        pss.append(row["pss_kib"])
    expected_samples = ({ACTIVE[0]: ["home.cycle.000"] + [f"home.cycle.{i}" for i in range(1, 101)],
                         ACTIVE[1]: [f"settings.cycle.{i}" for i in range(1, 101)],
                         ACTIVE[2]: [f"theme.cycle.{i}" for i in range(1, 101)]}).get(label)
    if expected_samples is not None and sample_labels != expected_samples:
        issues.append(label + ": missing/reordered/extra settled memory cycles")
    work = None
    if label in EVENTS:
        prefixes = EVENTS[label]
        completed_cycles = sum(all(f"{prefix}.{i}.{suffix}" in markers for prefix in prefixes
                                   for suffix in ("action", "draw_state")) for i in range(1, 101))
        completed_actions = sum(len(values) for values in latencies.values())
        exact = set(markers) == expected and sample_labels == expected_samples
        work = {"expected_cycles": 100, "completed_cycles": completed_cycles,
                "expected_actions": 100 * len(prefixes), "completed_actions": completed_actions,
                "started_actions": sum(f"{prefix}.{i}.action" in markers for prefix in prefixes for i in range(1, 101)),
                "completed_actions_by_category": {k: len(v) for k, v in latencies.items()},
                "exact_completed_work": exact,
                # Whole-block cost includes observer/setup/settling work; no per-action CPU attribution.
                "cpu_ms_per_completed_cycle": cpu / completed_cycles if exact else None,
                "cpu_ms_per_completed_action": cpu / completed_actions if exact else None,
                "wall_ms_per_completed_cycle": duration * 1000 / completed_cycles if exact else None,
                "completed_cycles_per_second": completed_cycles / duration if exact else None}
    stats = {"label": label, "complete": True, "start_ns": start, "end_ns": end, "seconds": duration,
             "cpu_ms": cpu, "cpu_ms_per_wall_second": cpu / duration, "frames": len(frames),
             "first_draw_excluded": first_draw, "unsupported_frames": unsupported,
             "non_first_draw_frames": len(over), "overrun_p95_ms": percentile(over, .95),
             "overrun_p99_ms": percentile(over, .99), "missed_fraction": sum(x > 0 for x in over) / len(over) if over else None,
             "events": {k: {"complete_pairs": len(v), "p95_ms": percentile(v, .95)} for k, v in latencies.items()},
             "snapshots": len(pss), "sampled_peak_pss_kib": max(pss, default=None),
             "last20_median_pss_kib": statistics.median(pss[-20:]) if pss else None,
             "late_pss_delta_kib": statistics.median(pss[-20:]) - statistics.median(pss[-40:-20]) if len(pss) >= 40 else None}
    if work is not None:
        stats["fixed_work"] = work
    return stats, {"over": over, "latencies": latencies, "pss": pss, "seconds": duration, "cpu": cpu, "work": work}


def inspect_attempt(attempt, build, root, data_kind="android_capture", intended_geometry=None,
                    observer_profile=None):
    out = {k: attempt.get(k) for k in ("id", "sequence", "pair_index", "role", "mode")}
    out.update(issues=[], failures=list(attempt.get("failures", [])), blocks={}, qualification="insufficient")
    internal = {}
    issues = out["issues"]
    try:
        transcript = bound_file(root, attempt["transcript"])
        final = {}
        exported, terminal, junit_ok, failures, transcript_issues = read_transcript(transcript, final_results=final)
        issues.extend(transcript_issues)
        out["failures"].extend(failures)
        out["terminal_receipt"] = terminal
        out["junit_and_final_cleanup"] = junit_ok
        if terminal.get("perf_failures_json"):
            out["failures"].extend(strict_json(terminal["perf_failures_json"]))
        if not junit_ok:
            issues.append("missing final OK (2 tests)/owned cleanup/unchanged IME receipt")
        receipt_path = bound_file(root, attempt["retrieval"], 4 * 1024 * 1024)
        receipt = read_json(receipt_path)
        out["retrieval_complete"] = receipt.get("transport_complete") is True
        if not out["retrieval_complete"]:
            issues.append("incomplete retrieval; preserve original transcript and all partial files")
        elif receipt.get("capture_receipt") != terminal:
            issues.append("retrieval/original terminal receipt mismatch")
        files = {}
        for name in ("workload.json", "summary.json", "records.jsonl"):
            spec = receipt.get("files", {}).get(name) or exported.get(name)
            if not spec:
                issues.append("missing exported " + name)
                continue
            path = receipt_path.parent / name
            relative = str(path.relative_to(root))
            files[name] = bound_file(root, {"path": relative, "sha256": spec["sha256"]}, 64 * 1024 * 1024)
            require(path.stat().st_size == spec["bytes"] and name in exported
                    and exported[name]["sha256"] == spec["sha256"] and exported[name]["bytes"] == spec["bytes"],
                    "retrieval/original-transcript export mismatch")
        if "workload.json" in files:
            proof = read_json(files["workload.json"])
            out["failures"].extend(proof.get("failures", []))
            out["workload_counts"] = {k: proof.get(k) for k in ("navigation_cycles", "edit_cycles", "theme_cycles", "idle_samples", "idle_status")}
        else:
            return out, internal
        out["workload_version"] = proof["format"]
        require(proof["format"] in (WORKLOAD_V2, WORKLOAD_V3) and proof["mode"] == attempt["mode"], "workload version/mode mismatch")
        v3 = proof["format"] == WORKLOAD_V3
        require(proof.get("data_kind") == data_kind, "synthetic/runtime data kind mismatch")
        for key, size in IDENTITY.items():
            require(digest(build.get(key), size) and proof[key] == build[key], "role/build identity mismatch: " + key)
        mapping = {"controlqa_app_sha256": "verified_app_sha256", "controlqa_test_sha256": "verified_test_sha256",
                   "controlqa_source_revision": "operator_source_revision", "controlqa_library_revision": "operator_library_revision"}
        if terminal:
            for key, field in mapping.items():
                require(terminal.get(field) == build[key], "terminal/build identity mismatch: " + field)
            require(terminal.get("qa_mode") == attempt["mode"] == terminal.get("perf_mode")
                    and terminal.get("perf_workload_version") == proof["format"], "terminal mode/version mismatch")
        if proof.get("workload_complete") is not True or terminal.get("perf_workload_complete") != "true":
            issues.append("workload incomplete/failed")
        if v3:
            out["final_runner_receipt"] = final
            for key in ("functional_work_complete", "recorder_closed", "tasks_closed"):
                if proof.get(key) is not True or terminal.get("perf_" + key) != "true":
                    issues.append("v3 incomplete/failed " + key)
        for key in ("navigation_cycles", "edit_cycles", "theme_cycles"):
            if v3:
                number(proof[key], key, integer=True)
            if proof.get(key) != 100:
                issues.append("incomplete " + key)
        full = attempt["mode"] == "perf-record"
        idle = number(proof["idle_samples"], "idle sample count", integer=True)
        require(proof["idle_scheduled"] is full and proof["idle_requested_ms"] == (600000 if full else 0), "idle preset mismatch")
        if not full:
            require(idle == 0 and proof["idle_status"] == "not_scheduled" and proof["idle_completed"] is False, "active mode claims idle")
        elif proof["idle_status"] != "completed" or proof["idle_completed"] is not True:
            issues.append("full idle incomplete")
        if v3:
            require(terminal.get("perf_idle_status") == proof["idle_status"], "v3 terminal/workload idle status mismatch")
            require(not full or idle > 0, "v3 full mode missing periodic idle samples")
        require(proof["physical_display_id"] == 0, "not physical display 0")
        out["image_policy_outcomes"] = [{k: picture.get(k) for k in ("file", "status", "width", "height", "failure_class")}
                                        for picture in proof.get("pictures", [])]
        env = proof["environment"]
        require(isinstance(env, list) and env, "environment samples missing")
        require(all(a["at_ns"] <= b["at_ns"] for a, b in zip(env, env[1:])), "environment timestamps unordered")
        if proof.get("environment_overflow") or any(e.get("thermal_status") != 0 or not e.get("interactive") for e in env):
            issues.append("environment overflow/non-NONE thermal status/noninteractive state")
        if v3:
            require(proof.get("environment_overflow") is False and len(env) <= 4096, "v3 environment overflow/missing disposition")
            config = v3_environment(proof, terminal, intended_geometry, out)
            profile = None
            if terminal.get("physical_window_contract") == USB_V4:
                profile = read_json(bound_file(root, observer_profile, 16 * 1024))
            v3_runner(terminal, final, config, profile)
            if profile is not None:
                out["observer_profile"] = dict(observer_profile,
                    observer_source_commit=profile["observer_source_commit"])
            out["floating_window_contract"] = terminal["physical_window_contract"]
        else:
            complete_env = [e for e in env if all(k in e for k in CONFIG)]
            require(complete_env, "actual Window configuration missing")
            config = {k: complete_env[0][k] for k in CONFIG}
            validate_config(config)
            if any(any(e[k] != config[k] for k in CONFIG) for e in complete_env) or any(
                    e.get("mode_id") != config["mode_id"] or e.get("reported_hz") != config["reported_hz"] for e in env):
                issues.append("recorded configuration/refresh changed")
        out["recorded_config"] = config
        out["environment_samples"] = len(env)
        if not all(k in files for k in ("summary.json", "records.jsonl")):
            return out, internal
        summary = read_json(files["summary.json"])
        out["failures"].extend(summary.get("errors", []))
        require(summary.get("format") == "control-perf-raw-v1" and summary.get("type") == "summary", "summary format mismatch")
        out["recorder_counts"] = summary["counts"]
        for key in LOSSES:
            if number(summary["counts"][key], key, integer=True):
                issues.append("recorder loss/error: " + key)
        if not all(summary.get(k) is True for k in ("local_recorder_complete", "data_synced", "frame_worker_joined", "writer_joined")):
            issues.append("recorder did not complete/drain/sync")
        if summary.get("listeners_remaining") != 0 or summary["counts"]["windows_attached"] != 1 or summary["counts"]["windows_detached"] != 1:
            issues.append("retained Window attachment accounting mismatch")
        expected_snapshots = 301 + (1 + idle if full else 0)
        if summary["counts"]["snapshots_completed"] != expected_snapshots:
            issues.append("mode-specific snapshot count mismatch")
        rows = []
        with files["records.jsonl"].open("rb") as stream:
            for line in stream:
                require(len(line) <= 1024 * 1024 and len(rows) < 250000, "raw record bounds exceeded")
                rows.append(strict_json(line))
        require(rows and rows[0].get("type") == "header" and rows[0].get("format") == "control-perf-raw-v1", "raw header missing")
        header = rows[0]
        require(header["clock"] == "System.nanoTime" and header["process_scope"] == "main_process_only", "unsupported clock/process scope")
        for key in ("pid", "uid", "process_start_uptime_ms", "process_start_elapsed_ms", "package"):
            require(summary[key] == header[key], "raw/summary process identity mismatch")
        require(header["process_name"] == header["package"], "main-process name/package mismatch")
        if terminal:
            require(header["package"] == terminal.get("qa_target_package"), "terminal main-process package mismatch")
        if v3:
            require(header["uid"] == int(final["qa_target_uid"]), "v3 raw/final runner UID mismatch")
        for key in ("pid", "uid", "process_start_uptime_ms", "process_start_elapsed_ms"):
            number(header[key], key, minimum=1, integer=True)
        out["process"] = {k: header[k] for k in ("pid", "uid", "process_start_uptime_ms", "process_start_elapsed_ms", "package", "fingerprint", "api")}
        require(header["api"] >= 36, "unsupported FrameMetrics API level")
        require(summary["counts"]["records_written"] == len(rows), "raw/summary total record mismatch")
        require(summary["counts"]["frames_written"] == sum(r["type"] == "frame" for r in rows)
                and summary["counts"]["snapshots_completed"] == sum(r["type"] == "snapshot" for r in rows), "global raw/summary count mismatch")
        runs = summary["runs"]
        require(len({r["id"] for r in runs}) == len(runs) and len({r["label"] for r in runs}) == len(runs), "duplicate run ID/label")
        ids = {r["id"] for r in runs}
        expected_runs = ["instrumentation-launch", "fixture-admission", "fixture-return", ACTIVE[0],
                         "settings-setup", ACTIVE[1], ACTIVE[2], "return-home"] + ([IDLE] if full else [])
        if [r["label"] for r in runs] != expected_runs:
            issues.append("incomplete/unexpected workload block sequence")
        if v3:
            v3_run_environment(proof, runs)
        require(all(r.get("run_id") is None or r["run_id"] in ids for r in rows), "unknown raw run owner")
        out["unattributed_frames"] = sum(r["type"] == "frame" and r.get("run_id") is None for r in rows)
        global_frame_ids = set()
        for row in rows:
            if row["type"] != "frame":
                continue
            if number(row["dropped_since_last_callback"], "raw platform dropped count", integer=True):
                issues.append("platform dropped report, including unattributed frames")
            vsync = row["metrics"].get("vsync_id")
            if type(vsync) is int and vsync >= 0:
                identity = (row["window_id"], vsync)
                require(identity not in global_frame_ids, "duplicate global frame/window timeline ID")
                global_frame_ids.add(identity)
        attached = [r["window_id"] for r in rows if r["type"] == "window_attach"]
        detached = [r["window_id"] for r in rows if r["type"] == "window_detach"]
        require(len(attached) == 1 and attached == detached and all(
            r["window_id"] == attached[0] for r in rows if r["type"] == "frame"), "frame/window attachment mismatch")
        require(all(a.get("end_ns") is not None and a["end_ns"] <= b["start_ns"] for a, b in zip(runs, runs[1:])),
                "overlapping/unordered run boundaries")
        require(all(a.get("cpu_end_ms") is not None and a["cpu_end_ms"] <= b["cpu_start_ms"] for a, b in zip(runs, runs[1:])),
                "CPU counter reset between blocks")
        for run in runs:
            owned = [r for r in rows if r.get("run_id") == run["id"]]
            stats, normalized = describe_block(run, owned, issues)
            out["blocks"][run["label"]] = stats
            if normalized:
                internal[run["label"]] = normalized
        if v3:
            v3_cycle_environment(proof, runs, rows)
        if not set(ACTIVE) <= out["blocks"].keys() or (IDLE in out["blocks"]) != full:
            issues.append("missing active blocks or wrong idle cohort")
        if full and out["blocks"].get(IDLE, {}).get("seconds", 0) < 600:
            issues.append("idle capture below ten minutes")
    except (Invalid, ValueError, KeyError, TypeError, AttributeError, OSError) as error:
        issues.append(str(error))
    return out, internal


def observed(ok=None, **values):
    return {"observed_budget": "insufficient" if ok is None else "within" if ok else "exceeds",
            "qualification": "insufficient", **values}


def fixed_work_description(pairs, problems):
    """Descriptive counts, time and amortized CPU; no acceptance limit or CPU-gate substitution."""
    rows = []
    for index, pair in enumerate(pairs):
        row = {"pair_index": pair.get("_pair_index", index), "matched_exact_work": False}
        for role in ("baseline", "candidate"):
            block = pair[role]
            row[role] = {"block_cpu_ms": block["cpu"], "block_wall_seconds": block["seconds"],
                         "cpu_ms_per_wall_second": block["cpu"] / block["seconds"], "work": block.get("work")}
        b, c = pair["baseline"].get("work"), pair["candidate"].get("work")
        matched = bool(b and c and b["exact_completed_work"] and c["exact_completed_work"] and
                       b["completed_cycles"] == c["completed_cycles"] and
                       b["completed_actions_by_category"] == c["completed_actions_by_category"])
        row["matched_exact_work"] = matched
        row["candidate_to_baseline_cpu_per_cycle_ratio"] = (
            c["cpu_ms_per_completed_cycle"] / b["cpu_ms_per_completed_cycle"]
            if matched and not problems and b["cpu_ms_per_completed_cycle"] > 0 else None)
        row["candidate_to_baseline_wall_per_cycle_ratio"] = (
            c["wall_ms_per_completed_cycle"] / b["wall_ms_per_completed_cycle"]
            if matched and not problems and b["wall_ms_per_completed_cycle"] > 0 else None)
        rows.append(row)
    return {"scope": "descriptive_amortized_whole_block_cost", "acceptance_gate": "not_declared",
            "capture_comparability": "blocked" if problems else "recorded_fields_match",
            "note": "Cycle/action denominators require exact completed work; observer/scroll/settling CPU is included. "
                    "Action averages are not individual action-category CPU costs. No duration-equality assumption.",
            "pairs": rows}


def active_cpu_cost(label, pairs, problems):
    """Approved fixed-work estimator; incomplete/unequal work is never a cheaper cost sample."""
    expected_categories = {prefix: 100 for prefix in EVENTS[label]}
    work_rows, costs, ratios = [], [], []
    for pair in pairs:
        row, cost = {}, {}
        for role in ("baseline", "candidate"):
            block = pair[role]
            work = block.get("work")
            exact = isinstance(work, dict) and work.get("exact_completed_work") is True and (
                work.get("expected_cycles") == work.get("completed_cycles") == 100 and
                work.get("expected_actions") == work.get("completed_actions") == work.get("started_actions") == 100 * len(EVENTS[label]) and
                work.get("completed_actions_by_category") == expected_categories)
            row[role] = {"present": isinstance(work, dict), "exact_100_cycles": exact,
                         "cycles": work.get("completed_cycles") if isinstance(work, dict) else None,
                         "actions_by_category": work.get("completed_actions_by_category") if isinstance(work, dict) else None}
            # Recompute from the validated raw CPU delta, not cached normalized diagnostics.
            cost[role] = block["cpu"] / 100 if exact else None
        work_rows.append(row); costs.append(cost)
        b, c = cost["baseline"], cost["candidate"]
        ratios.append(c / b if b is not None and b > 0 and c is not None else None)
    present = bool(pairs) and all(r[role]["present"] for r in work_rows for role in ("baseline", "candidate"))
    exact = present and all(r[role]["exact_100_cycles"] for r in work_rows for role in ("baseline", "candidate"))
    eligible = not problems and len(pairs) == 5 and exact and all(r is not None for r in ratios)
    bound = cpu_upper_bound(ratios) if eligible else None
    return observed(bound["upper"] <= 1.10 if bound else None,
        metric="cpu_ms_per_completed_cycle", amendment=ACTIVE_CPU_AMENDMENT_ID,
        amendment_sha256=ACTIVE_CPU_AMENDMENT_SHA256,
        estimator="population median of independent paired CPU-ms/completed-cycle ratios",
        eligibility_status="fail" if present and not exact else "eligible" if eligible else "insufficient",
        work_counts=work_rows, paired_cpu_ms_per_cycle=costs, ratios=ratios, bound=bound, limit=1.10,
        duration_matching_required=False,
        reason="numeric cost bound only; root independence/calibration and other qualification proofs remain outstanding"
               if eligible else "requires five complete pairs, exact 100-cycle work, positive baseline CPU and matched capture/configuration")


def compare_block(label, pairs, hz, problems, independent_required=True, active_cpu_amendment=False):
    """Every pair is a whole invocation; never treat polling ticks/correlated cases as CPU pairs."""
    result = {"issues": list(problems), "pairs_observed": len(pairs)}
    amended_active = active_cpu_amendment and label in ACTIVE and independent_required
    if label in ACTIVE:
        result["fixed_work_descriptive"] = fixed_work_description(pairs, problems)
        if amended_active:
            result["fixed_work_descriptive"]["acceptance_gate"] = "cpu"
            result["cpu"] = active_cpu_cost(label, pairs, problems)
    if problems or not pairs or not hz:
        result["comparison"] = observed(reason="matching/cohort/capture evidence incomplete; see individual attempts")
        return result
    t_ms = 1000 / hz
    arms = {role: [pair[role] for pair in pairs] for role in ("baseline", "candidate")}
    for prefix in EVENTS.get(label, ()):
        values = {role: [v for block in blocks for v in block["latencies"].get(prefix, [])] for role, blocks in arms.items()}
        b, c = (percentile(values[role], .95) for role in ("baseline", "candidate"))
        enough = all(len(v) == 100 * len(pairs) for v in values.values())
        allowance = max(2 * t_ms, .10 * b) if b is not None else None
        result[prefix] = observed(c - b <= allowance if enough and b is not None and c is not None else None,
                                 scope="logical_draw_state_proxy_only", baseline_p95_ms=b, candidate_p95_ms=c,
                                 allowance_ms=allowance, counts={r: len(v) for r, v in values.items()})
    if label in ACTIVE:
        over = {role: [v for block in blocks for v in block["over"]] for role, blocks in arms.items()}
        enough = all(len(block["over"]) >= 100 for blocks in arms.values() for block in blocks)
        if all(over.values()):
            p95, p99 = percentile(over["candidate"], .95), percentile(over["candidate"], .99)
            missed = {r: sum(v > 0 for v in values) / len(values) for r, values in over.items()}
            result["frame_overrun"] = observed(p95 <= 0 and p99 <= t_ms if enough else None,
                candidate_p95_ms=p95, candidate_p99_ms=p99, baseline_p95_ms=percentile(over["baseline"], .95),
                baseline_p99_ms=percentile(over["baseline"], .99), p95_limit_ms=0, p99_limit_ms=t_ms)
            result["missed_fraction"] = observed(missed["candidate"] <= missed["baseline"] + .01 if enough else None,
                                                baseline=missed["baseline"], candidate=missed["candidate"], allowance=.01)
    ratios, duration_deltas = [], []
    for pair in pairs:
        b, c = pair["baseline"], pair["candidate"]
        duration_deltas.append(abs(c["seconds"] - b["seconds"]) * 1000)
        ratios.append((c["cpu"] / c["seconds"]) / (b["cpu"] / b["seconds"]) if b["cpu"] > 0 else None)
    bound = cpu_upper_bound(ratios) if len(pairs) == 5 and all(r is not None for r in ratios) else None
    matching = all(delta <= t_ms for delta in duration_deltas)
    if amended_active:
        result["cpu_rate_descriptive"] = {"metric": "cpu_ms_per_wall_second", "acceptance_gate": "not_applicable",
            "ratios": ratios, "descriptive_bound": bound, "duration_delta_ms": duration_deltas,
            "paired_rates": [{role: p[role]["cpu"] / p[role]["seconds"] for role in ("baseline", "candidate")} for p in pairs],
            "duration_matching_required": False}
    else:
        result["cpu"] = observed(bound["upper"] <= 1.10 if independent_required and bound and matching else None,
            metric="cpu_ms_per_wall_second", ratios=ratios, limit=1.10, bound=bound,
            duration_delta_ms=duration_deltas, maximum_duration_delta_ms=t_ms,
            duration_rule_origin="legacy_active_extension_without_bound_amendment" if label in ACTIVE else "original_steady_idle_rule",
            reason="numeric bound only; root independence/calibration proof outstanding" if bound and matching
                   else "requires five positive-baseline pairs and windows matching within one T; idle remains descriptive")
    for key, estimator in (("sampled_peak_pss", max), ("last20_median_pss", lambda x: statistics.median(x[-20:]))):
        values = []
        for pair in pairs:
            b, c = (estimator(pair[r]["pss"]) if pair[r]["pss"] else None for r in ("baseline", "candidate"))
            values.append({"baseline_kib": b, "candidate_kib": c, "ratio": c / b if b and c is not None else None})
        complete = all(v["ratio"] is not None for v in values)
        result[key] = observed(all(v["ratio"] <= 1.10 for v in values) if complete else None, pairs=values, limit_ratio=1.10)
    result["feedback"] = observed(reason="no compositor/presentation-opportunity proof")
    result["plateau_and_retired_owners"] = observed(reason="late PSS deltas are descriptive; no calibrated noise/resource/retirement proof")
    return result


def analyze_campaign(data, root):
    report = {"schema": SCHEMA, "attempts": [], "campaign_issues": [], "failures": [], "comparisons": {},
              "missing_coverage": MISSING, "physical_performance_acceptance": False, "real_ime_acceptance": False,
              "whole_app_acceptance": False, "full_analyzer_conversion": "unsupported_without_additional_proof"}
    problems = report["campaign_issues"]
    # Recorded operator failures survive malformed provenance, unlike successful samples which need validation.
    if isinstance(data, dict) and isinstance(data.get("attempts"), list):
        report["failures"] = [{"id": a.get("id"), "failures": a["failures"]} for a in data["attempts"]
                              if isinstance(a, dict) and a.get("failures")]
    try:
        require(data["schema"] == SCHEMA and data["data_kind"] in ("android_capture", "synthetic_test"), "unknown campaign/data kind")
        report["data_kind"] = data["data_kind"]
        for spec in data["protocol"].values():
            bound_file(root, spec)
        require({"workload_document", "collector_source"} <= data["protocol"].keys(), "protocol identity artifacts missing")
        amended = "active_cpu_interpretation" in data["protocol"]
        if amended:
            for key, expected in AMENDED_INPUTS.items():
                require(data["protocol"][key]["sha256"] == expected, "unapproved active CPU amendment/input digest: " + key)
        report["cpu_interpretation"] = {
            "active_metric": "cpu_ms_per_completed_cycle" if amended else "legacy_cpu_ms_per_wall_second",
            "amendment": ACTIVE_CPU_AMENDMENT_ID if amended else None,
            "amendment_artifact": data["protocol"].get("active_cpu_interpretation"),
            "activation": "explicit_hash_bound_protocol" if amended else "absent_amendment_legacy_behavior",
            "registration_chronology_verified_by_analyzer": False,
        }
        for role in ("baseline", "candidate"):
            build = data["builds"][role]
            require(all(digest(build.get(k), n) for k, n in IDENTITY.items()), "invalid expected build identity")
            bound_file(root, build["receipt"])
        expected_slots, order_binding = registered_slots(data, root)
        if order_binding is not None:
            report["campaign_order"] = order_binding
        attempts = data["attempts"]
        require(isinstance(attempts, list) and len(attempts) <= 64, "invalid/oversized attempts list")
        ids, sequences, slots = set(), set(), {}
        contexts = {}
        for attempt in attempts:
            require(isinstance(attempt["id"], str) and attempt["id"] not in ids, "duplicate attempt ID")
            number(attempt["sequence"], "attempt sequence", integer=True)
            number(attempt["pair_index"], "pair index", integer=True)
            require(attempt["sequence"] not in sequences, "duplicate attempt sequence")
            ids.add(attempt["id"]); sequences.add(attempt["sequence"])
            slot = (attempt["mode"], attempt["pair_index"], attempt["role"])
            require(slot in expected_slots, "undeclared cohort/pair/role")
            slots.setdefault(slot, []).append(attempt)
            result, contexts[attempt["id"]] = inspect_attempt(attempt, data["builds"][attempt["role"]], root,
                                                           data["data_kind"], data.get("intended_geometry"),
                                                           data.get("observer_profile"))
            declared_window = data.get("floating_window_contract")
            observed_window = result.get("floating_window_contract")
            if (observed_window in ("external-floating-fresh-v3", USB_V4) or declared_window is not None) and observed_window != declared_window:
                result["issues"].append("campaign/receipt floating window contract mismatch")
            report["attempts"].append(result)
            if result["failures"]:
                report["failures"].append({"id": attempt["id"], "failures": result["failures"]})
        for slot in expected_slots:
            if len(slots.get(slot, [])) != 1:
                problems.append("missing/duplicate slot (no automatic retry substitution): " + str(slot))
        ordered = sorted(attempts, key=lambda a: a["sequence"])
        if order_binding is not None:
            selected = [{k: a[k] for k in ("sequence", "mode", "pair_index", "role")} for a in ordered]
            if selected != order_binding["slots"]:
                problems.append("perf-active/perf-record: registered global sequence/order differs")
        for mode in ("perf-active", "perf-record"):
            order = [(a["mode"], a["pair_index"], a["role"]) for a in ordered if a["mode"] == mode]
            if order != [s for s in expected_slots if s[0] == mode]:
                problems.append(mode + ": cohort order differs from preregistered sequence")
        by_id = {a["id"]: a for a in report["attempts"]}
        for mode in ("perf-active", "perf-record"):
            cohort = [a for a in ordered if a["mode"] == mode]
            issues = [p for p in problems if mode in p]
            versions = {by_id[a["id"]].get("workload_version") for a in cohort}
            if WORKLOAD_V3 in versions:
                if versions != {WORKLOAD_V3}:
                    issues.append("mixed/missing workload versions in v3 cohort")
                if data["builds"]["baseline"]["controlqa_test_sha256"] != data["builds"]["candidate"]["controlqa_test_sha256"]:
                    issues.append("v3 cohort requires the same observer APK in both arms")
                windows = {by_id[a["id"]].get("floating_window_contract") for a in cohort}
                if len(windows) != 1 or None in windows:
                    issues.append("mixed/missing floating window contracts in observer cohort")
            configs = [by_id[a["id"]].get("recorded_config") for a in cohort]
            if not configs or not all(configs) or any(c != configs[0] for c in configs):
                issues.append("unmatched/missing actual recorded configuration")
            images = [by_id[a["id"]].get("image_policy_outcomes") for a in cohort]
            if not images or not all(images) or any(image != images[0] for image in images):
                issues.append("optional Window-image outcome/allocation policy differs or is missing")
            processes = [by_id[a["id"]].get("process") for a in cohort]
            if not all(processes):
                issues.append("missing process identity")
            elif len({(p["fingerprint"], p["api"]) for p in processes}) != 1:
                issues.append("OS/API mismatch")
            for role in ("baseline", "candidate"):
                arm = [by_id[a["id"]].get("process") for a in cohort if a["role"] == role]
                if arm and all(arm) and len({(p["pid"], p["process_start_elapsed_ms"]) for p in arm}) != len(arm):
                    issues.append("reused instrumented process in repeated captures: " + role)
                if arm and all(arm) and len({p["uid"] for p in arm}) != 1:
                    issues.append("UID changed within arm: " + role)
            for a in cohort:
                issues.extend(a["id"] + ": " + issue for issue in by_id[a["id"]]["issues"])
                if by_id[a["id"]]["failures"]:
                    issues.append(a["id"] + ": recorded failure; no survivor-only pooling")
            labels = ACTIVE if mode == "perf-active" else (IDLE,)
            for label in labels:
                pairs = []
                block_issues = list(issues)
                for pair in range(5 if mode == "perf-active" else 1):
                    members = [a for a in cohort if a["pair_index"] == pair]
                    if len(members) != 2 or {a["role"] for a in members} != {"baseline", "candidate"}:
                        block_issues.append("missing/ambiguous pair " + str(pair)); continue
                    if abs(members[0]["sequence"] - members[1]["sequence"]) != 1:
                        block_issues.append("pair arms are not adjacent")
                    if all(label in contexts[a["id"]] for a in members):
                        pairs.append({"_pair_index": pair, **{a["role"]: contexts[a["id"]][label] for a in members}})
                    else:
                        block_issues.append("missing block " + label)
                report["comparisons"][mode + ":" + label] = compare_block(label, pairs,
                    configs[0]["reported_hz"] if configs and configs[0] else None, block_issues, mode == "perf-active", amended)
        def exceeded(value):
            return isinstance(value, dict) and (value.get("observed_budget") == "exceeds" or value.get("eligibility_status") == "fail"
                                                or any(exceeded(v) for v in value.values()))
        incomplete = bool(problems) or any(a["issues"] for a in report["attempts"]) or any(
            comparison.get("issues") for comparison in report["comparisons"].values())
        report["status"] = "fail" if report["failures"] or exceeded(report["comparisons"]) else (
            "synthetic_test_only" if data["data_kind"] == "synthetic_test" and not incomplete else "insufficient")
    except (Invalid, KeyError, TypeError, AttributeError, ValueError, OSError) as error:
        problems.append(str(error)); report["status"] = "invalid"
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("campaign", type=Path)
    parser.add_argument("--evidence-root", type=Path, required=True)
    args = parser.parse_args()
    raw = None
    try:
        require(args.campaign.stat().st_size <= 4 * 1024 * 1024, "campaign manifest exceeds bound")
        raw = args.campaign.read_bytes()
        report = analyze_campaign(strict_json(raw), args.evidence_root.resolve(strict=True))
    except (Invalid, ValueError, KeyError, TypeError, AttributeError, OSError) as error:
        report = {"status": "invalid", "campaign_issues": [str(error)], "physical_performance_acceptance": False,
                  "real_ime_acceptance": False, "whole_app_acceptance": False}
    report["campaign_sha256"] = hashlib.sha256(raw).hexdigest() if raw is not None else None
    json.dump(report, sys.stdout, indent=2, sort_keys=True, allow_nan=False)
    print()
    return 1 if report["status"] == "fail" else 0 if report["status"] == "synthetic_test_only" else 2


if __name__ == "__main__":
    sys.exit(main())
