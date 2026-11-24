#!/usr/bin/env python3
"""Prospective v3 CPU/PSS observations. Never rewrites or upgrades a strict report.

Uses the same fixed-work estimator and numeric budgets as analyze_recordings.py.
Requires the separately registered metric-eligibility amendment and v3 source bytes.
No device calls, subprocesses, discarded callbacks or repaired measurements.
"""
import argparse
import collections
import hashlib
import json
from pathlib import Path
import re
import statistics

import analyze_recordings as ar

AMENDMENT_ID = "control-metric-eligibility-v1"
# Filled from the reviewed document/source bytes; no arbitrary caller switch enables this policy.
INPUTS = {
    **ar.AMENDED_INPUTS,
    "metric_specific_eligibility": "a64028e7f5932dc6f383bd8f71d5a74da994c544f0ec33e8a759d12ed496c630",
    "physical_workload_source": "f2b48d1f107b6523aabfaad9096222c96394e732fe09141245fce9803837179a",
    "physical_contract_source": "c08a094fdf92d837a14e30a2ac6d6ec03e7c35ae3c879842712520166ff1b536",
}
CONFIG = (*ar.CONFIG, "rotation")
CLOSE_FAILURE = {"stage": "recorder_close", "class": "java.io.IOException"}


def read(path):
    return ar.strict_json(path.read_bytes())


def load(root, spec, limit=64 * 1024 * 1024):
    return ar.bound_file(root, spec, limit)


def inspect(attempt, build, root, kind, intended):
    out = {"id": attempt["id"], "issues": [], "strict_failures": list(attempt.get("failures", [])),
           "blocks": {}, "eligible": False, "frame_qualification": "insufficient"}
    try:
        ar.require(not attempt.get("disposition") and attempt.get("matched_pair_eligible") is not False,
                   "diagnostic/unmatched attempt cannot enter prospective paired cohort")
        transcript = load(root, attempt["transcript"])
        exports, terminal, junit_ok, failures, problems = ar.read_transcript(transcript)
        out["strict_failures"].extend(failures)
        ar.require(not problems, "invalid/partial transcript")
        receipt_path = load(root, attempt["retrieval"], 4 * 1024 * 1024)
        receipt = read(receipt_path)
        ar.require(receipt.get("transport_complete") is True and receipt["capture_receipt"] == terminal,
                   "incomplete or mismatched retrieval")
        files = {}
        for name in ("records.jsonl", "summary.json", "workload.json"):
            spec = receipt["files"][name]
            path = receipt_path.parent / name
            load(root, {"path": str(path.relative_to(root)), "sha256": spec["sha256"]})
            ar.require(path.stat().st_size == spec["bytes"] and spec["sha256"] == exports[name]["sha256"]
                       and spec["bytes"] == exports[name]["bytes"], "export byte identity mismatch")
            files[name] = path
        proof, summary = read(files["workload.json"]), read(files["summary.json"])
        rows = []
        with files["records.jsonl"].open("rb") as stream:
            for line in stream:
                ar.require(len(line) <= 1024 * 1024 and len(rows) < 250000, "raw record bound")
                rows.append(ar.strict_json(line))
        ar.require(proof["format"] == "control-physical-workload-v3" and proof["data_kind"] == kind,
                   "prospective v3 capture required; old data cannot be retrovalidated")
        ar.require(proof["mode"] == attempt["mode"] == terminal["perf_mode"] == terminal["qa_mode"]
                   and terminal["perf_workload_version"] == proof["format"], "mode/version mismatch")
        for key, field in (("controlqa_app_sha256", "verified_app_sha256"),
                           ("controlqa_test_sha256", "verified_test_sha256"),
                           ("controlqa_source_revision", "operator_source_revision"),
                           ("controlqa_library_revision", "operator_library_revision")):
            ar.require(proof[key] == build[key] == terminal[field], "build identity mismatch: " + key)
        ar.require(proof["functional_work_complete"] is True
                   and terminal["perf_functional_work_complete"] == "true", "functional work incomplete")
        ar.require(all(proof[k] == 100 for k in ("navigation_cycles", "edit_cycles", "theme_cycles")),
                   "incomplete work counts")
        full = attempt["mode"] == "perf-record"
        idle = ar.number(proof["idle_samples"], "idle count", integer=True)
        ar.require(proof["idle_scheduled"] is full and proof["idle_requested_ms"] == (600000 if full else 0),
                   "fixed idle preset mismatch")
        ar.require((full and proof["idle_completed"] is True and proof["idle_status"] == "completed")
                   or (not full and idle == 0 and proof["idle_completed"] is False
                       and proof["idle_status"] == "not_scheduled"), "idle disposition mismatch")
        ar.require(proof["physical_display_id"] == 0 and not proof["environment_overflow"], "physical/environment proof")
        admission = proof["geometry_admission"]
        ar.require(proof["intended_geometry"] == intended == terminal["perf_intended_geometry"] == admission["intended"],
                   "declared intended geometry mismatch")
        ar.require(admission["complete"] is True and admission["stable_frame_opportunities"] >= 2
                   and 0 < admission["first_frame_ns"] < admission["last_frame_ns"] <= admission["admitted_ns"]
                   and 0 < admission["draw_ns"] <= admission["admitted_ns"], "missing observed geometry settling")
        env = proof["environment"]
        ar.require(env and all(a["at_ns"] <= b["at_ns"] for a, b in zip(env, env[1:])), "environment ordering")
        admitted = [e for e in env if e.get("reason") == "geometry_admitted"]
        ar.require(len(admitted) == 1 and admitted[0]["at_ns"] <= admission["admitted_ns"], "admission sample missing")
        config = {k: admitted[0][k] for k in CONFIG}
        ar.validate_config(config)
        width, height, rotation = map(int, re.split("[x@]", intended))
        bounds = config["window_bounds"]
        ar.require(config["decor_width"] == bounds[2] - bounds[0] == width
                   and config["decor_height"] == bounds[3] - bounds[1] == height
                   and config["rotation"] == rotation, "geometry does not match declared size/rotation")
        measured_env = [e for e in env if e["at_ns"] >= admitted[0]["at_ns"]]
        ar.require(all(all(e.get(k) == v for k, v in config.items()) and e.get("focused") is True
                       and e.get("interactive") is True and e.get("thermal_status") == 0
                       and e.get("ime_visible") is False for e in measured_env),
                   "post-admission geometry/configuration/focus/thermal change")
        for reason in ["before_cleanup"] + [f"{prefix}_{i}" for prefix in ("navigation", "edit", "theme") for i in range(1, 101)]:
            ar.require(sum(e.get("reason") == reason for e in measured_env) == 1, "missing/duplicate cycle environment: " + reason)
        out["recorded_config"] = config
        out["setup_environment_samples_retained"] = len(env) - len(measured_env)
        out["images"] = [{k: p.get(k) for k in ("file", "status", "width", "height", "failure_class")}
                         for p in proof["pictures"]]
        ar.require({p["file"] for p in out["images"]} == {"home.png", "settings.png"}, "image disposition missing")
        header = rows[0]
        ar.require(header["type"] == "header" and header["format"] == summary["format"] == "control-perf-raw-v1"
                   and header["clock"] == "System.nanoTime" and header["process_scope"] == "main_process_only"
                   and header["process_name"] == header["package"] == terminal["qa_target_package"], "process scope mismatch")
        for key in ("pid", "uid", "process_start_uptime_ms", "process_start_elapsed_ms", "package"):
            ar.require(header[key] == summary[key], "raw/summary identity mismatch")
        out["process"] = {k: header[k] for k in ("pid", "uid", "process_start_elapsed_ms", "fingerprint", "api")}
        counts = summary["counts"]
        ar.require(all(ar.number(counts[k], k, integer=True) == 0 for k in ar.LOSSES
                       if k != "platform_reports_dropped") and not summary["errors"], "non-platform recorder loss/error")
        ar.require(all(summary[k] is True for k in ("data_synced", "frame_worker_joined", "writer_joined"))
                   and summary["listeners_remaining"] == 0 and not summary.get("close_interrupted", False), "undrained recorder")
        ar.require(counts["records_written"] == len(rows)
                   and counts["frames_written"] == sum(r["type"] == "frame" for r in rows)
                   and counts["snapshots_completed"] == sum(r["type"] == "snapshot" for r in rows) == 301 + (1 + idle if full else 0),
                   "record/sample accounting mismatch")
        attached = [r["window_id"] for r in rows if r["type"] == "window_attach"]
        detached = [r["window_id"] for r in rows if r["type"] == "window_detach"]
        ar.require(counts["windows_attached"] == counts["windows_detached"] == len(attached) == 1
                   and attached == detached, "Window ownership mismatch")
        frames = [r for r in rows if r["type"] == "frame"]
        ar.require(all(r["window_id"] == attached[0] for r in frames), "unknown callback Window")
        ar.require(sum(ar.number(r["dropped_since_last_callback"], "drop count", integer=True) for r in frames)
                   == counts["platform_reports_dropped"], "callback drop accounting mismatch")
        ids = collections.Counter((r["window_id"], r["metrics"].get("vsync_id")) for r in frames)
        out["frame_quality"] = {"callbacks": len(frames), "platform_reports_dropped": counts["platform_reports_dropped"],
                                "repeated_nonnegative_ids": sum(type(k[1]) is int and k[1] >= 0 and n > 1 for k, n in ids.items()),
                                "unknown_ids": sum(n for k, n in ids.items() if type(k[1]) is not int or k[1] < 0),
                                "qualification": "insufficient", "deduplication": "none"}
        own_failures = proof["failures"]
        ar.require(own_failures == ar.strict_json(terminal["perf_failures_json"]), "terminal failure mismatch")
        out["strict_failures"].extend(own_failures)
        expected_close_only = own_failures == [CLOSE_FAILURE] and counts["platform_reports_dropped"] > 0
        text = transcript.read_text()
        for key, value in (("physical_cleanup_complete", "true"), ("physical_ime_selection_unchanged", "true"),
                           ("physical_owned_activities", "1")):
            ar.require("INSTRUMENTATION_RESULT: " + key + "=" + value in text, "cleanup/IME receipt missing")
        if expected_close_only:
            ar.require(re.search(r"Tests run: 2,\s+Failures: 1", text) is not None
                       and failures == [{"non_success_test_status_code": -2}]
                       and all("recorder_close" in str(f) or "recorder close" in str(f).lower()
                               for f in attempt.get("failures", [])), "failure beyond isolated frame-report loss")
            ar.require(proof["workload_complete"] is False and terminal["perf_workload_complete"] == "false"
                       and summary["local_recorder_complete"] is False, "frame-loss failure concealed")
            ar.require(proof["recorder_closed"] is False and terminal["perf_recorder_closed"] == "false",
                       "close failure disposition mismatch")
        else:
            ar.require(not own_failures and not failures and not attempt.get("failures") and junit_ok
                       and proof["workload_complete"] is True and summary["local_recorder_complete"] is True,
                       "non-frame functional/test failure")
            ar.require(proof["recorder_closed"] is True and terminal["perf_recorder_closed"] == "true",
                       "recorder close receipt missing")
        ar.require(proof["tasks_closed"] is True and terminal["perf_tasks_closed"] == "true",
                   "owned task cleanup incomplete")
        runs = summary["runs"]
        labels = ["instrumentation-launch", "fixture-admission", "fixture-return", ar.ACTIVE[0],
                  "settings-setup", ar.ACTIVE[1], ar.ACTIVE[2], "return-home"] + ([ar.IDLE] if full else [])
        ar.require([r["label"] for r in runs] == labels and len({r["id"] for r in runs}) == len(runs), "run sequence")
        ar.require(all(a["end_ns"] <= b["start_ns"] and a["cpu_end_ms"] <= b["cpu_start_ms"]
                       for a, b in zip(runs, runs[1:])), "run order/counter reset")
        ar.require(all(r.get("run_id") is None or r["run_id"] in {x["id"] for x in runs} for r in rows), "unknown run owner")
        for run in runs:
            problems = []
            stats, values = ar.describe_block(run, [r for r in rows if r.get("run_id") == run["id"]], problems,
                                              include_frames=False)
            ar.require(not problems and values is not None, "non-frame block invalid: " + "; ".join(problems))
            if run["label"] in ar.ACTIVE:
                ar.require(admission["admitted_ns"] <= run["start_ns"] and values["work"]["exact_completed_work"],
                           "active work precedes admission or is incomplete")
                out["blocks"][run["label"]] = values
            elif run["label"] == ar.IDLE:
                ar.require(values["seconds"] >= 600, "full idle below ten minutes")
        out["eligible"] = True
    except (ar.Invalid, KeyError, ValueError, TypeError, AttributeError, OSError) as error:
        out["issues"].append(str(error))
    return out


def analyze(data, root):
    report = {"schema": "control-metric-observations-v1", "attempts": [], "issues": [], "comparisons": {},
              "strict_failures_preserved": True, "physical_performance_acceptance": False,
              "whole_app_acceptance": False, "qualification": "insufficient",
              "scope": "Instrumented main-process CPU/PSS including recorder, node walks, sampling and settling; not app-only cost."}
    try:
        ar.require(data["schema"] == ar.SCHEMA and data["data_kind"] in ("android_capture", "synthetic_test"), "campaign schema")
        for key, digest in INPUTS.items():
            ar.require(data["protocol"][key]["sha256"] == digest, "unbound prospective input: " + key)
            load(root, data["protocol"][key])
        intended = data["intended_geometry"]
        ar.require(isinstance(intended, str) and re.fullmatch(r"[1-9][0-9]{0,4}x[1-9][0-9]{0,4}@[0-3]", intended), "intended geometry missing")
        for build in data["builds"].values():
            ar.require(all(ar.digest(build[k], n) for k, n in ar.IDENTITY.items()), "build identity")
            load(root, build["receipt"])
        ar.require(set(data["builds"]) == {"baseline", "candidate"}
                   and data["builds"]["baseline"]["controlqa_test_sha256"] == data["builds"]["candidate"]["controlqa_test_sha256"],
                   "identical common observer required")
        attempts = data["attempts"]
        ar.require(len(attempts) <= 64 and len({a["id"] for a in attempts}) == len(attempts)
                   and len({a["sequence"] for a in attempts}) == len(attempts), "duplicate/oversized attempts")
        for a in attempts:
            ar.number(a["sequence"], "attempt sequence", integer=True)
            ar.require((a["mode"], a["pair_index"], a["role"]) in ar.planned_slots(), "undeclared slot")
            report["attempts"].append(inspect(a, data["builds"][a["role"]], root, data["data_kind"], intended))
        by_id = {a["id"]: a for a in report["attempts"]}
        cohort = sorted((a for a in attempts if a["mode"] == "perf-active"), key=lambda a: a["sequence"])
        problems = []
        ar.require([(a["mode"], a["pair_index"], a["role"]) for a in cohort] == ar.planned_slots()[:10],
                   "missing/duplicate/out-of-order five active pairs; no survivor selection")
        for a in cohort:
            if not by_id[a["id"]]["eligible"]: problems.append(a["id"] + ": ineligible")
        if not problems:
            for field in ("recorded_config", "images"):
                if any(by_id[a["id"]][field] != by_id[cohort[0]["id"]][field] for a in cohort): problems.append("unmatched " + field)
            processes = [by_id[a["id"]]["process"] for a in cohort]
            if len({(p["fingerprint"], p["api"]) for p in processes}) != 1: problems.append("OS/API mismatch")
            for role in ("baseline", "candidate"):
                arm = [by_id[a["id"]]["process"] for a in cohort if a["role"] == role]
                if len({(p["pid"], p["process_start_elapsed_ms"]) for p in arm}) != 5: problems.append("reused process")
                if len({p["uid"] for p in arm}) != 1: problems.append("UID changed")
        report["issues"].extend(problems)
        for label in ar.ACTIVE:
            pairs = []
            for pair in range(5):
                members = [a for a in cohort if a["pair_index"] == pair]
                if abs(members[0]["sequence"] - members[1]["sequence"]) != 1: problems.append("nonadjacent pair")
                if all(label in by_id[a["id"]]["blocks"] for a in members):
                    pairs.append({a["role"]: by_id[a["id"]]["blocks"][label] for a in members})
            if len(pairs) != 5: problems.append("missing complete blocks for " + label)
            result = {"cpu": ar.active_cpu_cost(label, pairs, problems),
                      "fixed_work_descriptive": ar.fixed_work_description(pairs, problems)}
            for key, estimate in (("sampled_peak_pss", max), ("last20_median_pss", lambda x: statistics.median(x[-20:]))):
                ratios = [estimate(p["candidate"]["pss"]) / estimate(p["baseline"]["pss"])
                          if p["baseline"]["pss"] and estimate(p["baseline"]["pss"]) > 0 else None for p in pairs]
                ok = all(r <= 1.10 for r in ratios) if not problems and len(ratios) == 5 and all(r is not None for r in ratios) else None
                result[key] = ar.observed(ok, ratios=ratios, limit_ratio=1.10)
            result["frames"] = ar.observed(reason="callback/timeline ambiguity and completeness require separate correlation; no de-duplication")
            report["comparisons"][label] = result
        report["issues"] = list(dict.fromkeys(report["issues"] + problems))
        report["status"] = "observations_only"
    except (ar.Invalid, KeyError, ValueError, TypeError, AttributeError, OSError) as error:
        report["issues"].append(str(error)); report["status"] = "invalid_or_insufficient"
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("campaign", type=Path); parser.add_argument("--evidence-root", type=Path, required=True)
    args = parser.parse_args()
    raw = args.campaign.read_bytes()
    ar.require(len(raw) <= 4 * 1024 * 1024, "manifest bound")
    report = analyze(ar.strict_json(raw), args.evidence_root.resolve(strict=True))
    report["campaign_sha256"] = hashlib.sha256(raw).hexdigest()
    print(json.dumps(report, indent=2, allow_nan=False))
    return 2  # Never a whole-capture/application qualification pass.


if __name__ == "__main__":
    raise SystemExit(main())
