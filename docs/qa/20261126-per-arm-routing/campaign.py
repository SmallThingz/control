"""Narrow routing derivative; all original campaign checks retained."""
from analyze_recordings import *

def analyze_campaign(data, root, route):
    report = {"schema": SCHEMA, "attempts": [], "campaign_issues": [], "failures": [], "comparisons": {},
              "missing_coverage": MISSING, "physical_performance_acceptance": False, "real_ime_acceptance": False,
              "whole_app_acceptance": False, "full_analyzer_conversion": "unsupported_without_additional_proof"}
    problems = report["campaign_issues"]
    # Recorded operator failures survive malformed provenance, unlike successful samples which need validation.
    if isinstance(data, dict) and isinstance(data.get("attempts"), list):
        report["failures"] = [{"id": a.get("id"), "failures": a["failures"]} for a in data["attempts"]
                              if isinstance(a, dict) and a.get("failures")]
    try:
        route.validate_campaign(data, root)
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
            result, contexts[attempt["id"]] = route.inspect_attempt(attempt, data["builds"][attempt["role"]], root,
                                                           data["data_kind"], data.get("intended_geometry"),
                                                           data.get("observer_profiles"))
            declared_window = data.get("floating_window_contract")
            observed_window = result.get("floating_window_contract")
            if (observed_window in ("external-floating-fresh-v3", USB_V4, wide.VERSION) or declared_window is not None) and observed_window != declared_window:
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
