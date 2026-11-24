#!/usr/bin/env python3
"""Offline recorded-data gates, never a collector or a whole-app/physical-IME verdict.

Only Python's standard library. See FORMAT.md for provenance and measurement limits.
Input is immutable; JSON output goes to stdout. No device, subprocess, network or build API.
"""
import argparse
import hashlib
import json
import math
from pathlib import Path
import statistics
import sys

SCHEMA = "control-performance-v1"
ROLES = ("baseline", "candidate")
KINDS = {"cold_start", "warm_start", "interaction", "steady", "lifecycle",
         "idle_connected", "idle_disconnected"}
BUILD_HASHES = {"control_commit": 40, "library_commit": 40, "app_sha256": 64,
                "test_apk_sha256": 64, "signer_sha256": 64,
                "source_manifest_sha256": 64, "adaptation_sha256": 64}
CONFIG_KEYS = {"device_id_sha256", "os_fingerprint", "api", "abi", "display_kind",
               "display_px", "floating_bounds_px", "insets_px", "density_dpi", "font_scale",
               "orientation", "window_mode", "refresh_hz", "refresh_mode_id", "locale",
               "animator_scale", "webview_version", "network_mode", "fixture_sha256",
               "seed", "memory_interval_ms", "environment_interval_ms", "thermal_band_c",
               "input_mode", "process_scope", "power_mode"}
RESOURCE_KEYS = ("threads", "fds", "windows", "retired_owners", "retired_callbacks")


class Invalid(ValueError):
    pass


def require(condition, message):
    if not condition:
        raise Invalid(message)


def number(value, label, minimum=0, integer=False):
    require(type(value) in ((int,) if integer else (int, float)), label + ": wrong numeric type")
    require(minimum <= value <= 2**63 - 1 and math.isfinite(value), label + ": nonfinite/out of range")
    return value


def digest(value, length=64):
    return isinstance(value, str) and len(value) == length and all(c in "0123456789abcdef" for c in value)


def percentile(values, p):
    """Nearest-rank percentile; no interpolation or deletion of slow samples."""
    ordered = sorted(values)
    return ordered[max(0, math.ceil(p * len(ordered)) - 1)] if ordered else None


def cpu_upper_bound(ratios):
    """Distribution-free >=95% upper confidence bound for the population median.

    Independent paired blocks are the observations, not CPU polling ticks. For five
    blocks the bound is their maximum, with coverage 31/32. No normality assumption.
    """
    n = len(ratios)
    for k in range(1, n + 1):
        coverage = sum(math.comb(n, j) for j in range(k)) / 2 ** n
        if coverage >= .95:
            return {"upper": sorted(ratios)[k - 1], "coverage": coverage,
                    "order_statistic": k, "pairs": n, "median_ratio": statistics.median(ratios)}
    return None


def strict_json(raw):
    def pairs(items):
        result = {}
        for key, value in items:
            require(key not in result, "duplicate JSON key: " + key)
            result[key] = value
        return result

    def reject(value):
        raise Invalid("nonfinite JSON number: " + value)

    def finite_float(value):
        parsed = float(value)
        require(math.isfinite(parsed), "nonfinite JSON number: " + value)
        return parsed

    return json.loads(raw, object_pairs_hook=pairs, parse_constant=reject, parse_float=finite_float)


def verify_artifacts(artifacts, root):
    """Hash only explicitly listed, regular evidence files beneath the supplied root."""
    problems = []
    require(isinstance(artifacts, dict), "artifacts must be an object")
    for key, item in artifacts.items():
        require(isinstance(item, dict) and digest(item.get("sha256")), "invalid artifact digest: " + key)
        path = Path(item.get("path", ""))
        require(path.parts and not path.is_absolute() and ".." not in path.parts,
                "artifact path must be relative and contained: " + key)
        if root is None:
            problems.append("artifact not verified (no --evidence-root): " + key)
            continue
        target = root
        try:
            for part in path.parts:
                target = target / part
                require(not target.is_symlink(), "artifact symlink refused: " + key)
            require(target.is_file(), "artifact is not a regular file: " + key)
            hasher = hashlib.sha256()
            with target.open("rb") as stream:
                for block in iter(lambda: stream.read(1024 * 1024), b""):
                    hasher.update(block)
            require(hasher.hexdigest() == item["sha256"], "artifact hash mismatch: " + key)
        except OSError as error:
            problems.append("artifact unavailable: " + key + ": " + str(error))
    return problems


def validate_run(run, builds, artifacts):
    require(isinstance(run, dict), "run must be an object")
    for key in ("id", "workload", "role", "order", "process", "config", "observed_build",
                "environment", "capture", "frames", "events", "memory", "failures"):
        require(key in run, "missing run field: " + key)
    require(isinstance(run["id"], str) and run["id"], "empty run id")
    require(all(isinstance(run[k], dict) for k in ("process", "config", "observed_build", "capture")),
            "process/config/observed_build/capture must be objects")
    require(run["role"] in ROLES and run["order"] in ("AB", "BA"), "invalid role/order")
    for key in ("sequence", "pair_index", "start_ns", "end_ns"):
        number(run[key], key, integer=True)
    require(run["end_ns"] > run["start_ns"], "empty/negative run interval")
    require(run["observed_build"] == builds[run["role"]], "run/source/APK/build identity mismatch")
    process = run["process"]
    for key in ("pid", "uid", "start_uptime_ms"):
        number(process[key], key, minimum=1, integer=True)
    require(process["name"] == builds[run["role"]]["package"], "wrong main process")
    require(process["start_uptime_ms"] * 1000000 <= run["end_ns"], "process starts after run")
    config = run["config"]
    require(isinstance(config, dict) and CONFIG_KEYS <= config.keys(), "missing configuration fields")
    require(config["display_kind"] in ("physical", "private_virtual"), "unknown display kind")
    require(config["process_scope"] == "main_process_only", "v1 measures only the app main process")
    for key in ("device_id_sha256", "fixture_sha256"):
        require(digest(config[key]), "invalid config hash: " + key)
    for key in ("refresh_hz", "density_dpi", "font_scale", "memory_interval_ms", "environment_interval_ms"):
        number(config[key], key, minimum=.001)
    band = config["thermal_band_c"]
    require(isinstance(band, list) and len(band) == 2, "missing preregistered temperature band")
    number(band[0], "temperature band minimum")
    number(band[1], "temperature band maximum")
    require(band[0] <= band[1], "reversed temperature band")
    for key in ("api", "refresh_mode_id", "seed"):
        number(config[key], key, integer=True)
    number(config["animator_scale"], "animator_scale")
    for key, size in (("display_px", 2), ("floating_bounds_px", 4), ("insets_px", 4)):
        require(isinstance(config[key], list) and len(config[key]) == size, "invalid geometry: " + key)
        for v in config[key]:
            number(v, key, integer=True)
    x, y, width, height = config["floating_bounds_px"]
    dw, dh = config["display_px"]
    require(width > 0 and height > 0 and x + width <= dw and y + height <= dh, "invalid floating bounds")
    require(config["window_mode"] == "floating", "actual floating-window mode required")
    require(all(isinstance(config[k], str) and config[k] for k in
                ("os_fingerprint", "abi", "orientation", "locale", "webview_version", "network_mode",
                 "input_mode", "power_mode")), "empty config identity")
    require(isinstance(run["failures"], list), "failures must be retained as an array")
    for key in ("environment", "frames", "events", "memory"):
        require(isinstance(run[key], list), key + " must be an array")
    for item in run["environment"]:
        number(item["at_ns"], "environment timestamp", integer=True)
        number(item["refresh_hz"], "sample refresh", minimum=.001)
        number(item["mode_id"], "sample mode", integer=True)
        number(item["thermal_status"], "thermal status", integer=True)
        require(item["thermal_status"] <= 6, "unknown Android thermal status")
        number(item["battery_c"], "battery temperature")
    capture = run["capture"]
    for key in ("raw_artifact", "proof_artifact"):
        require(capture.get(key) in artifacts, "missing capture artifact: " + key)
    for key in ("complete", "workload_verified", "all_owned_windows", "independent_pair", "cold_process_proven",
                "warm_process_proven", "presentation_correlated", "retirement_observed", "environment_continuous"):
        require(type(capture.get(key)) is bool, "capture boolean required: " + key)
    number(capture["dropped_records"], "dropped records", integer=True)
    require(capture["frame_source"] == "android.view.FrameMetrics", "wrong frame source")
    require(capture["memory_source"] == "android.os.Debug.MemoryInfo", "wrong memory source")
    require(capture["clock"] == "monotonic_ns", "clock domains must be explicitly mapped")
    for frame in run["frames"]:
        for key in ("intended_vsync_ns", "vsync_ns", "total_duration_ns", "deadline_ns",
                    "vsync_id", "dropped_since_last_callback"):
            number(frame[key], key, integer=True)
        require(frame["deadline_ns"] > 0, "FrameMetrics.DEADLINE unavailable/zero")
        require(type(frame["first_draw"]) is bool and isinstance(frame["window_id"], str), "invalid frame ownership")
        require(run["start_ns"] <= frame["intended_vsync_ns"] <= frame["vsync_ns"] <= run["end_ns"],
                "frame outside capture interval")
    require(len({(f["window_id"], f["vsync_id"]) for f in run["frames"]}) == len(run["frames"]),
            "duplicate frame/window id")
    for event in run["events"]:
        require(isinstance(event["id"], str) and type(event["ok"]) is bool, "invalid event")
        number(event["start_ns"], "event start", integer=True)
        number(event["complete_ns"], "event completion", integer=True)
        require(run["start_ns"] <= event["start_ns"] <= event["complete_ns"] <= run["end_ns"],
                "event outside capture interval")
        if event.get("feedback") is not None:
            feedback = event["feedback"]
            require(feedback["source"] == "surfaceflinger_frame_timeline", "feedback is not presentation evidence")
            number(feedback["presented_ns"], "feedback presentation", integer=True)
            times = feedback["opportunities_ns"]
            require(isinstance(times, list) and times, "missing presentation opportunities")
            for t in times:
                number(t, "presentation opportunity", integer=True)
            require(times == sorted(set(times)) and event["start_ns"] < times[0] and
                    times[-1] == feedback["presented_ns"] <= event["complete_ns"], "invalid opportunity sequence")
            require(times[-1] - event["start_ns"] <= (len(times) + 1) * 1e9 / config["refresh_hz"],
                    "feedback opportunity list cannot cover elapsed refresh periods")
            require(any(f["vsync_id"] == feedback["vsync_id"] and f["window_id"] == feedback["window_id"]
                        and event["start_ns"] - 1e9 / config["refresh_hz"] <= f["vsync_ns"] <= feedback["presented_ns"]
                        for f in run["frames"]), "feedback frame correlation missing")
    require(len({e["id"] for e in run["events"]}) == len(run["events"]), "duplicate event id")
    last = -1
    for sample in run["memory"]:
        number(sample["at_ns"], "memory timestamp", integer=True)
        require(run["start_ns"] <= sample["at_ns"] <= run["end_ns"] and sample["at_ns"] > last,
                "unordered/out-of-interval memory sample")
        last = sample["at_ns"]
        for key in ("pss_kib", "java_used_bytes", "native_heap_bytes") + RESOURCE_KEYS:
            number(sample[key], key, integer=True)
        if "cycle" in sample:
            number(sample["cycle"], "lifecycle cycle", minimum=1, integer=True)
    if run.get("cpu") is not None:
        cpu = run["cpu"]
        require(cpu["source"] == "android.os.Process.getElapsedCpuTime", "wrong CPU source")
        for key in ("start_ms", "end_ms"):
            number(cpu[key], key, integer=True)
        require(cpu["end_ms"] >= cpu["start_ms"], "CPU counter reset/process changed")


def evaluate_workload(kind, runs, pairing_issues, plateau_noise_kib):
    gates = {}

    def gate(name, ok=None, **values):
        gates[name] = {"status": "insufficient" if ok is None else "pass" if ok else "fail", **values}

    split = {role: sorted((r for r in runs if r["role"] == role), key=lambda r: r["sequence"]) for role in ROLES}
    if pairing_issues or not all(split.values()):
        gate("paired_capture", reasons=pairing_issues or ["missing baseline/candidate"])
        return gates
    gate("paired_capture", True, pairs=len(split["baseline"]))
    hz = runs[0]["config"]["refresh_hz"]
    t_ms = 1000 / hz
    events = {role: [e for r in split[role] for e in r["events"]] for role in ROLES}
    if kind in ("cold_start", "warm_start", "interaction"):
        required = 100 if kind == "interaction" else 20
        enough = all(len(events[role]) >= required for role in ROLES)
        gate("event_count", True if enough else None, counts={k: len(v) for k, v in events.items()}, required=required)
        successful = {role: [(e["complete_ns"] - e["start_ns"]) / 1e6 for e in events[role] if e["ok"]] for role in ROLES}
        if all(successful.values()):
            estimator = (lambda x: percentile(x, .95)) if kind == "interaction" else statistics.median
            base, candidate = (estimator(successful[role]) for role in ROLES)
            allowance = max(2 * t_ms, .10 * base) if kind == "interaction" else max(t_ms, .05 * base)
            gate("latency", candidate - base <= allowance, baseline_ms=base, candidate_ms=candidate,
                 allowance_ms=allowance, increase_ms=candidate - base, T_ms=t_ms,
                 estimator="p95" if kind == "interaction" else "median", successful_only=True)
        else:
            gate("latency", reason="no successful observations in one arm")
        if kind == "interaction":
            feedback = [e.get("feedback") for e in events["candidate"]]
            proven = all(r["capture"]["presentation_correlated"] for r in runs)
            if not feedback or not all(feedback) or not proven:
                gate("feedback", reason="actual presentation correlation/opportunities missing")
            else:
                worst = max(len(f["opportunities_ns"]) for f in feedback)
                gate("feedback", worst <= 2, worst_opportunities=worst, limit=2)
    if kind in ("interaction", "steady"):
        frames = {role: [f for r in split[role] for f in r["frames"] if not f["first_draw"]] for role in ROLES}
        gate("frame_count", True if all(len(f) >= 100 for f in frames.values()) else None,
             counts={k: len(v) for k, v in frames.items()}, minimum_per_arm=100)
        if all(frames.values()):
            over = {role: [(f["total_duration_ns"] - f["deadline_ns"]) / 1e6 for f in frames[role]] for role in ROLES}
            missed = {role: sum(v > 0 for v in over[role]) / len(over[role]) for role in ROLES}
            p95, p99 = percentile(over["candidate"], .95), percentile(over["candidate"], .99)
            gate("frame_overrun", p95 <= 0 and p99 <= t_ms,
                 candidate_p95_ms=p95, candidate_p99_ms=p99, p95_limit_ms=0, p99_limit_ms=t_ms,
                 baseline_p95_ms=percentile(over["baseline"], .95), baseline_p99_ms=percentile(over["baseline"], .99))
            gate("missed_fraction", missed["candidate"] <= missed["baseline"] + .01,
                 baseline=missed["baseline"], candidate=missed["candidate"], allowance=.01)
        else:
            gate("frame_overrun", reason="no non-first-draw frames")
        gate("first_draw_accounting", True,
             excluded={role: sum(f["first_draw"] for r in split[role] for f in r["frames"]) for role in ROLES})
    if kind == "steady" or kind.startswith("idle_"):
        minimum = 600 if kind.startswith("idle_") else 20
        durations = [(r["end_ns"] - r["start_ns"]) / 1e9 for r in runs]
        gate("duration", True if all(d >= minimum for d in durations) else None,
             minimum_seconds_per_run=minimum, observed_seconds=durations)
        paired = {r["pair_index"]: {s["role"]: s for s in runs if s["pair_index"] == r["pair_index"]} for r in runs}
        ratios = []
        for pair in paired.values():
            rates = {}
            for role in ROLES:
                r = pair[role]
                if r.get("cpu"):
                    rates[role] = (r["cpu"]["end_ms"] - r["cpu"]["start_ms"]) / ((r["end_ns"] - r["start_ns"]) / 1e9)
            if len(rates) == 2 and rates["baseline"] > 0:
                ratios.append(rates["candidate"] / rates["baseline"])
        bound = cpu_upper_bound(ratios) if len(ratios) == len(paired) else None
        if bound and all(r["capture"]["independent_pair"] for r in runs):
            gate("cpu", bound["upper"] <= 1.10, **bound, limit=1.10, ratios=ratios,
                 estimator="population median of independent paired CPU-ms/wall-second ratios")
        else:
            gate("cpu", ratios=ratios, reason="need >=5 independent complete pairs with positive baseline CPU")
    if kind in ("steady", "lifecycle", "idle_connected", "idle_disconnected"):
        memory = {role: [m for r in split[role] for m in r["memory"]] for role in ROLES}
        complete = all(memory.values())
        for r in runs:
            stamps = [r["start_ns"]] + [m["at_ns"] for m in r["memory"]] + [r["end_ns"]]
            if max(b - a for a, b in zip(stamps, stamps[1:])) > r["config"]["memory_interval_ms"] * 2e6:
                complete = False
        gate("memory_sampling", True if complete else None, reason="fixed matched cadence; peak is observed, not allocator high-water")
        if all(memory.values()):
            for label, estimator in (("peak_pss", lambda v: max(v)),
                                     ("retained_pss", lambda v: statistics.median(v[-20:]))):
                base, candidate = (estimator([m["pss_kib"] for m in memory[role]]) for role in ROLES)
                comparisons = []
                for pair_index in sorted({r["pair_index"] for r in runs}):
                    pair = {r["role"]: r for r in runs if r["pair_index"] == pair_index}
                    if all(pair[role]["memory"] for role in ROLES):
                        b, c = (estimator([m["pss_kib"] for m in pair[role]["memory"]]) for role in ROLES)
                        comparisons.append({"pair_index": pair_index, "baseline_kib": b, "candidate_kib": c,
                                            "ratio": c / b if b else None})
                ratios = [p["ratio"] for p in comparisons]
                valid_ratios = ratios and all(r is not None for r in ratios) and len(ratios) == len(split["baseline"])
                gate(label, all(r <= 1.10 for r in ratios) if valid_ratios else None,
                     aggregate_baseline_kib=base, aggregate_candidate_kib=candidate, pairs=comparisons, limit_ratio=1.10)
        else:
            gate("peak_pss", reason="missing memory samples")
        if kind == "lifecycle":
            cycles = {role: [m for m in memory[role] if "cycle" in m] for role in ROLES}
            count_ok = all([m["cycle"] for m in cycles[role]] == list(range(1, 101)) for role in ROLES)
            same_process = all(len({(r["process"]["pid"], r["process"]["start_uptime_ms"]) for r in split[role]}) == 1 for role in ROLES)
            gate("lifecycle_100", True if count_ok and same_process else None,
                 counts={k: len(v) for k, v in cycles.items()}, same_process=same_process)
            witnessed = all(r["capture"]["retirement_observed"] for r in runs)
            alive = [{"role": role, "sample": m} for role in ROLES for m in memory[role]
                     if m["retired_owners"] or m["retired_callbacks"]]
            gate("retired_owners", False if alive else True if witnessed and count_ok else None,
                 nonzero_samples=alive, note="requires explicit retirement observation; stable PSS alone is not proof")
            if count_ok and same_process and plateau_noise_kib is not None:
                deltas = {role: statistics.median(m["pss_kib"] for m in cycles[role][-20:]) -
                          statistics.median(m["pss_kib"] for m in cycles[role][-40:-20]) for role in ROLES}
                growth = {role: {key: statistics.median(m[key] for m in cycles[role][-20:]) -
                          statistics.median(m[key] for m in cycles[role][-40:-20]) for key in ("threads", "fds", "windows")} for role in ROLES}
                gate("plateau", all(d <= plateau_noise_kib for d in deltas.values()) and
                     all(d <= 0 for arm in growth.values() for d in arm.values()),
                     pss_delta_kib=deltas, baseline_calibrated_noise_kib=plateau_noise_kib, resource_delta=growth)
            else:
                gate("plateau", reason="need 100 retained-process cycles and preregistered baseline noise calibration")
    return gates


def analyze(data, evidence_root=None):
    report = {"schema": SCHEMA, "input_issues": [], "qualification_issues": [], "failures": [],
              "workloads": {}, "physical_performance_acceptance": False,
              "real_ime_acceptance": False, "whole_app_acceptance": False,
              "claim": "Offline consistency and recorded-budget checks only; provenance receipts require root review."}
    invalid, incomplete = report["input_issues"], report["qualification_issues"]
    # Preserve recorded failures even if top-level provenance is invalid.
    if isinstance(data, dict) and isinstance(data.get("runs"), list):
        for index, run in enumerate(data["runs"]):
            if isinstance(run, dict):
                if run.get("failures"):
                    report["failures"].append({"run": run.get("id", index), "failures": run["failures"]})
                if isinstance(run.get("events"), list):
                    report["failures"].extend({"run": run.get("id", index), "event": e} for e in run["events"]
                                              if isinstance(e, dict) and e.get("ok") is False)
    try:
        require(isinstance(data, dict) and data.get("schema") == SCHEMA, "unknown schema")
        require(data["data_kind"] in ("android_capture", "synthetic_test"), "unknown data kind")
        report["data_kind"] = data["data_kind"]
        builds, protocol, artifacts = data["builds"], data["protocol"], data["artifacts"]
        incomplete.extend(verify_artifacts(artifacts, evidence_root))
        for role in ROLES:
            build = builds[role]
            require(isinstance(build, dict), "build must be an object: " + role)
            require(all(digest(build.get(k), n) for k, n in BUILD_HASHES.items()), "invalid build hashes: " + role)
            require(build["build_receipt"] in artifacts, "missing build receipt: " + role)
            for field in ("app", "test_apk", "signer", "source_manifest", "adaptation"):
                reference = build.get(field + "_artifact")
                require(reference in artifacts and artifacts[reference]["sha256"] == build[field + "_sha256"],
                        "unbound build artifact: " + role + ": " + field)
            require(all(isinstance(build[k], str) and build[k] for k in ("package", "variant")), "missing build identity")
            require(all(type(build[k]) is bool for k in ("debuggable", "profileable", "minified")), "missing build flags")
            if build["debuggable"] or not build["profileable"] or not build["minified"]:
                incomplete.append(role + ": requires minified, non-debuggable, profileable production-derived artifact")
            flow = protocol["normal_flow"][role]
            require(isinstance(flow, dict) and flow.get("status") in ("pass", "fail", "not_run"), "invalid normal-flow state")
            if flow["status"] == "fail":
                report["failures"].append({"role": role, "normal_flow": flow})
            if flow.get("status") != "pass" or flow.get("receipt") not in artifacts:
                incomplete.append(role + ": actual normal flow has not passed with a receipt")
        require(builds["baseline"]["signer_sha256"] == builds["candidate"]["signer_sha256"], "signer mismatch")
        for key in ("collector_sha256", "workload_contract_sha256"):
            require(digest(protocol[key]), "invalid protocol identity: " + key)
            reference = protocol.get(key.replace("_sha256", "_artifact"))
            require(reference in artifacts and artifacts[reference]["sha256"] == protocol[key], "unbound protocol artifact: " + key)
        noise = protocol.get("plateau_noise_kib")
        if noise is not None:
            number(noise, "plateau noise", integer=True)
            require(protocol.get("plateau_calibration_receipt") in artifacts, "missing plateau calibration receipt")
        workloads = protocol["workloads"]
        require(isinstance(workloads, dict) and workloads, "empty declared scope")
        require(all(kind in KINDS for kind in workloads.values()), "unknown workload kind")
        require(isinstance(data["runs"], list), "runs must be an array")
    except (Invalid, KeyError, TypeError, ValueError) as error:
        invalid.append(str(error))
        report["status"] = "invalid"
        return report
    valid = []
    ids, sequences = set(), set()
    for index, run in enumerate(data["runs"]):
        try:
            validate_run(run, builds, artifacts)
            require(run["workload"] in workloads, "undeclared workload")
            require(run["id"] not in ids and run["sequence"] not in sequences, "duplicate run id/sequence")
            ids.add(run["id"])
            sequences.add(run["sequence"])
            valid.append(run)
        except (Invalid, KeyError, TypeError, ValueError) as error:
            invalid.append("run " + str(index) + ": " + str(error))
    chronology = sorted(valid, key=lambda r: r["sequence"])
    if any(a["end_ns"] > b["start_ns"] for a, b in zip(chronology, chronology[1:])):
        invalid.append("overlapping/out-of-order paired runs")
    for workload, kind in workloads.items():
        runs = [r for r in valid if r["workload"] == workload]
        issues = []
        if not runs:
            issues.append("declared workload has no valid capture")
        pairs = {}
        for r in runs:
            pairs.setdefault(r["pair_index"], []).append(r)
        ordered = sorted(pairs)
        if ordered != list(range(len(ordered))) or len(ordered) < 2:
            issues.append("need contiguous pair_index from zero and both AB/BA orders")
        expected_order = None
        last_pair_sequence = -1
        reference = runs[0]["config"] if runs else None
        for position, pair_index in enumerate(ordered):
            pair = sorted(pairs[pair_index], key=lambda r: r["sequence"])
            if len(pair) != 2 or {r["role"] for r in pair} != set(ROLES):
                issues.append("unmatched/duplicate arm in pair " + str(pair_index))
                continue
            actual_order = "AB" if pair[0]["role"] == "baseline" else "BA"
            if pair[0]["sequence"] <= last_pair_sequence:
                issues.append("pair indices disagree with chronological sequence")
            last_pair_sequence = pair[0]["sequence"]
            if position == 0:
                expected_order = actual_order
            if actual_order != expected_order or any(r["order"] != actual_order for r in pair):
                issues.append("nonalternating/mislabeled AB/BA pair " + str(pair_index))
            expected_order = "BA" if expected_order == "AB" else "AB"
            if pair[1]["sequence"] != pair[0]["sequence"] + 1:
                issues.append("pair arms are not adjacent")
            if [e["id"] for e in pair[0]["events"]] != [e["id"] for e in pair[1]["events"]]:
                issues.append("unequal paired event identities/work counts")
            if kind == "steady" or kind.startswith("idle_"):
                duration_delta = abs((pair[0]["end_ns"] - pair[0]["start_ns"]) -
                                     (pair[1]["end_ns"] - pair[1]["start_ns"]))
                if duration_delta > 1e9 / pair[0]["config"]["refresh_hz"]:
                    issues.append("CPU comparison windows differ by more than one refresh period")
        for r in runs:
            if r["config"] != reference:
                issues.append(r["id"] + ": configuration/seed/refresh/window mismatch")
            env, c = r["environment"], r["capture"]
            if any(c.get(key) != protocol[key] for key in ("collector_sha256", "workload_contract_sha256")):
                issues.append(r["id"] + ": collector/workload contract identity mismatch")
            if not env or env[0]["at_ns"] != r["start_ns"] or env[-1]["at_ns"] != r["end_ns"] or any(
                    a["at_ns"] >= b["at_ns"] for a, b in zip(env, env[1:])):
                issues.append(r["id"] + ": environmental coverage missing/unordered")
            if any(e["refresh_hz"] != r["config"]["refresh_hz"] or e["mode_id"] != r["config"]["refresh_mode_id"] or
                   e["thermal_status"] != 0 for e in env):
                issues.append(r["id"] + ": refresh/mode drift or non-NONE thermal status")
            low, high = r["config"]["thermal_band_c"]
            if any(not low <= e["battery_c"] <= high for e in env):
                issues.append(r["id"] + ": outside preregistered paired temperature band")
            if not c["environment_continuous"] or any(b["at_ns"] - a["at_ns"] >
                    2e6 * r["config"]["environment_interval_ms"] for a, b in zip(env, env[1:])):
                issues.append(r["id"] + ": incomplete environment/change coverage")
            if not c["complete"] or not c["all_owned_windows"] or c["dropped_records"] or any(
                    f["dropped_since_last_callback"] for f in r["frames"]):
                issues.append(r["id"] + ": incomplete/dropped capture")
            if not c["workload_verified"]:
                issues.append(r["id"] + ": workload state/work-completion proof missing")
            if r["config"]["display_kind"] != "physical":
                incomplete.append(r["id"] + ": private virtual output is diagnostic, not physical performance evidence")
            if kind in ("cold_start", "warm_start") and not c[kind.replace("_start", "_process_proven")]:
                issues.append(r["id"] + ": startup process state unproven")
            if kind in ("cold_start", "warm_start"):
                if not c["presentation_correlated"]:
                    issues.append(r["id"] + ": presented ready-state startup endpoint unproven")
                if len(r["events"]) != 1:
                    issues.append(r["id"] + ": each startup run must contain exactly one launch")
                elif kind == "cold_start" and not (r["events"][0]["start_ns"] // 1000000 <=
                        r["process"]["start_uptime_ms"] <= r["events"][0]["complete_ns"] // 1000000):
                    issues.append(r["id"] + ": cold process birth is outside the launch interval")
                elif kind == "warm_start" and r["process"]["start_uptime_ms"] * 1000000 > r["events"][0]["start_ns"]:
                    issues.append(r["id"] + ": warm process did not preexist launch")
        for role in ROLES:
            arm = [r for r in runs if r["role"] == role]
            identities = [(r["process"]["pid"], r["process"]["start_uptime_ms"]) for r in arm]
            if kind == "cold_start" and len(set(identities)) != len(identities):
                issues.append(role + ": reused cold process identity")
            if kind == "warm_start" and len(set(identities)) != 1:
                issues.append(role + ": warm process restarted")
            if len({r["process"]["uid"] for r in arm}) > 1:
                issues.append(role + ": UID changed within workload")
        report["workloads"][workload] = {"kind": kind, "pairing_issues": issues,
            "observed_valid_runs": [{"id": r["id"], "role": r["role"], "events": len(r["events"]),
                "frames": len(r["frames"]), "seconds": (r["end_ns"] - r["start_ns"]) / 1e9,
                "cpu_ms": r["cpu"]["end_ms"] - r["cpu"]["start_ms"] if r.get("cpu") else None,
                "sampled_peak_pss_kib": max((m["pss_kib"] for m in r["memory"]), default=None)} for r in runs],
            "gates": evaluate_workload(kind, runs, issues, noise)}
    statuses = [g["status"] for w in report["workloads"].values() for g in w["gates"].values()]
    report["budget_status"] = "fail" if report["failures"] or "fail" in statuses else "insufficient" if "insufficient" in statuses else "pass"
    report["status"] = ("invalid" if invalid else "fail" if report["budget_status"] == "fail" else
                        "insufficient" if incomplete or report["budget_status"] == "insufficient" else
                        "synthetic_test_only" if data["data_kind"] == "synthetic_test" else "recorded_scope_gates_met")
    return report


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("--evidence-root", type=Path, help="explicit root of public, scrubbed receipts; never credentials")
    args = parser.parse_args(argv)
    raw = None
    try:
        with args.input.open("rb") as stream:
            raw = stream.read(128 * 1024 * 1024 + 1)
        if len(raw) > 128 * 1024 * 1024:
            raw = None
            raise Invalid("input exceeds 128 MiB")
        report = analyze(strict_json(raw), args.evidence_root.resolve() if args.evidence_root else None)
    except (Invalid, ValueError, TypeError, OSError) as error:
        report = {"status": "invalid", "input_issues": [str(error)], "physical_performance_acceptance": False,
                  "real_ime_acceptance": False, "whole_app_acceptance": False}
    report["raw_input_sha256"] = hashlib.sha256(raw).hexdigest() if raw is not None else None
    json.dump(report, sys.stdout, indent=2, sort_keys=True, allow_nan=False)
    sys.stdout.write("\n")
    return 0 if report["status"] in ("recorded_scope_gates_met", "synthetic_test_only") else 1 if report["status"] == "fail" else 2


if __name__ == "__main__":
    sys.exit(main())
