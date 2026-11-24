#!/usr/bin/env python3
"""Offline, whitelist-only reducer for AOSP 16 IME diagnostic text. No device access.

Feed a transient stream; do not save the raw dump. Output never includes editor
values, field names/options, window titles, external packages, or tracker tags.
An external request is evidence of origin, not proof of a human or of causality.
"""
import argparse
import hashlib
import json
import re
import sys

QA_PACKAGE = "smallthingz.ui.cloudqa"
QA_PACKAGES = (QA_PACKAGE, "app.smallthingz.control.uiqa.cloud")
FAMILIES = ("show_hide", "start_input", "tracker")
TARGET_KEYS = ("mCurFocusedWindow", "mImeInputTarget", "mImeLayeringTarget", "mImeControlTarget")
WINDOW_KEYS = ("mCurrentFocus", "mFocusedWindow", *TARGET_KEYS)
MAX_OUTPUT_BYTES = 16 * 1024 - 1  # Includes the trailing newline; never fills a 16 KiB recorder slot.


def validate_qa_package(value):
    if value not in QA_PACKAGES:
        # A rejected argument may contain private text. Never echo it, including on stderr.
        raise ValueError("QA package must be one of the two approved fixture packages")
    return value


def qa_package_argument(value):
    try:
        return validate_qa_package(value)
    except ValueError as error:
        raise argparse.ArgumentTypeError(str(error)) from None


def snapshot_package(snapshot):
    # Archived receipts predate package selection and were reduced for the library fixture.
    return validate_qa_package(snapshot.get("qa_package", QA_PACKAGE))


def require_matching_packages(before, after):
    if snapshot_package(before) != snapshot_package(after):
        raise ValueError("Baseline QA package does not match the selected QA package")


def number(text, key):
    match = re.search(r"\b" + re.escape(key) + r"=(-?\d{1,18})\b", text)
    return int(match[1]) if match else None


def window(text, qa_package=QA_PACKAGE):
    qa_package = validate_qa_package(qa_package)
    # WindowState.toString(): Window{hash uN title}; getName(): hash title.
    # Both hashes have the same identity namespace. A bare name does not disclose a user ID.
    match = re.match(r"^Window\{([0-9a-fA-F]{1,16}) u(\d{1,10})\b", text.strip())
    bare = re.match(r"^([0-9a-fA-F]{1,16})\s+\S", text.strip()) if match is None else None
    if text.strip() == "null":
        return {"kind": "null"}
    return {"kind": "window" if match or bare else "unknown",
            "id": (match[1] if match else bare[1]).lower() if match or bare else None,
            "user": int(match[2]) if match else None,
            "qa": bool(re.search(r"(?<![\w.])" + re.escape(qa_package) + r"(?=/|\s|\]|\}|$)", text))}


def reduce_metadata(lines, qa_package=QA_PACKAGE):
    qa_package = validate_qa_package(qa_package)
    result = {"schema": 1, "qa_package": qa_package, "clients": [], "input_shown": [], "windows": {},
              "show_hide": [], "start_input": [], "tracker": []}
    current = None
    entry_indent = -1
    for raw in lines:
        line = raw.strip()
        indent = len(raw) - len(raw.lstrip())
        if line and current is not None and indent <= entry_indent:
            current = None
        match = re.fullmatch(r"SoftInputShowHide\[(\d+)\] #(\d+):", line)
        if match:
            current = {"user": int(match[1]), "seq": int(match[2])}
            entry_indent = indent
            result["show_hide"].append(current)
            continue
        match = re.fullmatch(r"StartInput #(\d+):", line)
        if match:
            current = {"seq": int(match[1])}
            entry_indent = indent
            result["start_input"].append(current)
            continue
        match = re.match(r"#(\d+) (TYPE_[A-Z_]+) - (STATUS_[A-Z_]+) - .+ \((\d+)ms\):$", line)
        if match:
            current = {"seq": int(match[1]), "type": match[2], "status": match[3],
                       "duration_ms": int(match[4])}
            entry_indent = indent
            result["tracker"].append(current)
            continue
        # Current-client metadata is distinct from historical requestClient records.
        if line.startswith("mCurClient="):
            result["clients"].append({key: number(line, source) for key, source in
                                      (("uid", "mUid"), ("pid", "mPid"),
                                       ("display", "mSelfReportedDisplayId"))})
        match = re.search(r"\bmInputShown=(true|false)\b", line)
        if match:
            result["input_shown"].append(match[1] == "true")
        for key in WINDOW_KEYS:
            if line.startswith(key + "="):
                result["windows"].setdefault(key, []).append(window(line.split("=", 1)[1], qa_package))
        if current is None:
            continue
        if line.startswith("time="):
            current["uptime_ms"] = number(line, "timestamp")
        if line.startswith("startTime="):
            # Tracker uses wall time, not uptime. Retain only fixed-format timestamp + enum origin.
            match = re.match(r"startTime=(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) (ORIGIN_[A-Z_]+)$", line)
            if match:
                current.update(wall_time=match[1], origin=match[2])
        if line.startswith(("time=", "reason=")):
            match = re.search(r"\breason=([A-Z][A-Z_0-9]*)\b", line)
            if match:
                current["reason"] = match[1] if len(match[1]) <= 96 else "UNRECOGNIZED_ENUM"
        if line.startswith("requestClient="):
            current["client"] = {key: number(line, source) for key, source in
                                  (("uid", "mUid"), ("pid", "mPid"),
                                   ("display", "mSelfReportedDisplayId"))}
        for key in ("focusedWindowName", "requestWindowName", "imeControlTargetName",
                    "imeTargetNameFromWm", "imeSurfaceParentName"):
            if line.startswith(key + "="):
                current[key] = window(line.split("=", 1)[1], qa_package)
        if line.startswith("imeToken="):
            current["ime_display"] = number(line, "imeDisplayId")
        if line.startswith("targetWin="):
            # The Binder token is not comparable to Window{...}; use routing IDs and QA membership.
            current["target_display"] = number(line, "targetDisplayId")
            current["target_user"] = number(line, "targetUserId")
            current["target_qa"] = "[" + qa_package + "]" in line
    return result


def compare_endpoint_state(before, after):
    """Compare only retained endpoint identities; never infer a cause or a transient route.

    Accept raw reductions or compact snapshots so archived, already minimized state can be
    examined without reconstructing discarded histories or rewriting its original receipt.
    Missing, unrecognized or truncated observations are unproven, not unchanged.
    """
    require_matching_packages(before, after)

    def unpack(snapshot):
        if snapshot.get("schema") == 2:
            return snapshot["state"], snapshot["state_summary"]["details_complete"]
        return snapshot, True

    left, left_complete = unpack(before)
    right, right_complete = unpack(after)
    complete = left_complete and right_complete

    def compare(values, next_values, identity, include=lambda value: True):
        if not complete or not values or not next_values:
            return "unproven"
        old = [identity(value) for value in values]
        new = [identity(value) for value in next_values]
        if None in old or None in new:
            return "unproven"
        # Dumps may enumerate identical observations in a different order. Without per-user /
        # per-display association, compare identity membership, not an invented positional pairing.
        old_ids = {value for value in old if include(value)}
        new_ids = {value for value in new if include(value)}
        if not old_ids and not new_ids:
            return "unproven"
        return "unchanged" if old_ids == new_ids else "changed"

    def client_identity(client):
        identity = tuple(client.get(key) for key in ("uid", "pid", "display"))
        if any(type(value) is not int for value in identity):
            return None
        return identity

    def window_identity(value):
        if value.get("kind") == "null":
            return ("null",)
        if value.get("kind") != "window" or not value.get("id"):
            return None
        return tuple(window_ids([value])[0])

    def windows(key):
        return compare(left["windows"].get(key, []), right["windows"].get(key, []), window_identity)

    # Unlabelled multi-user visibility rows cannot be paired reliably.
    shown = (compare(left["input_shown"], right["input_shown"],
                     lambda value: value if isinstance(value, bool) else None)
             if len(left["input_shown"]) == len(right["input_shown"]) == 1 else "unproven")
    targets = {key: windows(key) for key in TARGET_KEYS}
    states = {"primary_client": compare(left["clients"], right["clients"], client_identity,
                                        include=lambda value: value[2] == 0),
              # This key is not inherently display-qualified; do not label a private-display
              # focus change an IME route or assert primary focus from an unqualified producer.
              "current_focus": windows("mCurrentFocus"),
              # Repeated service/client/display sections use this name. Preserve its own
              # coverage; it is neither a display-qualified focus nor an alias for an IME target.
              "focused_window": windows("mFocusedWindow"),
              "input_shown": shown, "ime_targets": targets}
    return {"endpoint_state_change_observed": "changed" in
            [states["primary_client"], states["current_focus"], states["focused_window"], shown, *targets.values()],
            "target_comparison_complete": all(value != "unproven" for value in targets.values()),
            "state_comparison": states}


def interval_evidence(before, after, qa_uid, qa_display, primary_uid):
    """Conservative history delta; never converts absence of records into isolation acceptance."""
    require_matching_packages(before, after)
    new = {}
    coverage = {}
    compact_before = before.get("schema") == 2
    baseline = before["state"] if compact_before else before
    for family in FAMILIES:
        anchor = before["history"][family].get("anchor") if compact_before else None
        old_rows = ([{"seq": anchor["seq"]}] if anchor else []) if compact_before else before[family]
        rows = after[family]
        old = {row["seq"] for row in old_rows}
        ids = {row["seq"] for row in rows}
        # Ring reset/wrap, empty baselines, or unrecognized formats remain explicitly unproven.
        overlaps = old and max(old) in ids
        if compact_before:
            overlaps = overlaps and anchor.get("clock_known", False) and any(row["seq"] == anchor["seq"] and
                                        anchor_identity(row) == anchor["identity_sha256"] for row in rows)
        elif old_rows:
            old_anchor = max(old_rows, key=lambda row: row["seq"])
            overlaps = overlaps and (old_anchor.get("uptime_ms") is not None or old_anchor.get("wall_time") is not None)
            overlaps = overlaps and any(row["seq"] == old_anchor["seq"] and
                                        anchor_identity(row) == anchor_identity(old_anchor) for row in rows)
        coverage[family] = "overlap" if overlaps else "unproven"
        # Without a recognizable baseline, these records cannot be dated to this probe interval.
        new[family] = [row for row in rows if old and row["seq"] > max(old)]
    qa = False
    external_primary = False
    for row in new["show_hide"]:
        client = row.get("client", {})
        qa |= client.get("uid") == qa_uid or client.get("display") == qa_display
        qa |= any(value.get("qa", False) for value in row.values() if isinstance(value, dict))
        external_primary |= client.get("uid") == primary_uid and client.get("display") == 0
    qa |= any(row.get("target_qa") or row.get("target_display") == qa_display for row in new["start_input"])
    qa |= any(row.get("requestWindowName", {}).get("qa", False) for row in new["tracker"])
    target_keys = TARGET_KEYS
    for snapshot in (baseline, after):
        qa |= any(client.get("uid") == qa_uid or client.get("display") == qa_display
                  for client in snapshot["clients"])
        # Ordinary private-display window focus is expected; it is not itself an IME route.
        qa |= any(value.get("qa", False) for key in target_keys
                  for value in snapshot["windows"].get(key, []))
    if compact_before:
        qa |= bool(before["state_summary"]["qa_relations"])
    target_changed = any(key in baseline["windows"] and key in after["windows"]
                         and window_ids(baseline["windows"][key]) != window_ids(after["windows"][key])
                         for key in target_keys)
    expected_targets = {value["id"] for key in target_keys for value in baseline["windows"].get(key, [])
                        if value.get("kind") == "window"}
    # A history-observed detour also matters even if endpoints have already returned to normal.
    for row in new["show_hide"]:
        for key in ("focusedWindowName", "imeControlTargetName", "imeTargetNameFromWm"):
            target = row.get(key, {})
            if expected_targets and target.get("kind") == "window" and target["id"] not in expected_targets:
                target_changed = True
    state_changed = baseline["input_shown"] != after["input_shown"]
    attribution = ("qa_involvement_observed" if qa else
                   "target_change_unattributed" if target_changed else
                   "external_primary_request_observed" if external_primary else "unattributed")
    return {"attribution": attribution, "input_shown_changed": state_changed,
            "external_primary_request_observed": external_primary,
            "target_change_observed": target_changed,
            "baseline_state_complete": not compact_before or before["state_summary"]["details_complete"],
            "allowed_exogenous": False,
            "history_coverage": coverage, "new_history": new,
            "isolation_acceptance": "not_established", **compare_endpoint_state(before, after)}


def window_ids(values):
    # Missing uN in getName() is not an input-target transition.
    return [(value.get("kind"), value.get("id"), value.get("qa", False)) for value in values]


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def anchor_identity(row):
    # Tracker status/duration/requestWindow may settle after baseline; identity is stable.
    return digest({key: row.get(key) for key in ("seq", "uptime_ms", "wall_time", "type")})


def bounds(values):
    values = [value for value in values if value is not None]
    return [min(values), max(values)] if values else None


def qa_roles(row, qa_uid, qa_display):
    roles = []
    client = row.get("client", {})
    if qa_uid is not None and client.get("uid") == qa_uid:
        roles.append("client_uid")
    if qa_display is not None and client.get("display") == qa_display:
        roles.append("client_display")
    if row.get("target_qa"):
        roles.append("start_target_package")
    if qa_display is not None and row.get("target_display") == qa_display:
        roles.append("start_target_display")
    for key in ("focusedWindowName", "requestWindowName", "imeControlTargetName",
                "imeTargetNameFromWm", "imeSurfaceParentName"):
        if row.get(key, {}).get("qa"):
            roles.append(key)
    return roles


def relation_summary(rows, qa_uid, qa_display):
    grouped = {}
    for row in rows:
        for role in qa_roles(row, qa_uid, qa_display):
            grouped.setdefault(role, []).append(row)
    return {role: {"count": len(items), "seq": bounds(row["seq"] for row in items),
                   "uptime_ms": bounds(row.get("uptime_ms") for row in items),
                   "wall_time": bounds(row.get("wall_time") for row in items),
                   "unknown_uptime": sum(row.get("uptime_ms") is None for row in items)}
            for role, items in grouped.items()}


def summarize_history(rows, qa_uid=None, qa_display=None, probe=None):
    """Aggregate ALL records before discarding details, including every QA role and interval hit."""
    seqs = [row["seq"] for row in rows]
    result = {"count": len(rows), "seq": bounds(seqs), "unique_sequences": len(set(seqs)),
              "uptime_ms": bounds(row.get("uptime_ms") for row in rows),
              "unknown_uptime": sum(row.get("uptime_ms") is None for row in rows),
              "wall_time": bounds(row.get("wall_time") for row in rows),
              "unknown_windows": sum(value.get("kind") == "unknown" for row in rows
                                     for value in row.values() if isinstance(value, dict)),
              "qa_relations": relation_summary(rows, qa_uid, qa_display),
              "metadata_sha256": digest(rows), "details_retained": False}
    if rows:
        anchor = max(rows, key=lambda row: row["seq"])
        result["anchor"] = {"seq": anchor["seq"], "identity_sha256": anchor_identity(anchor),
                            "clock_known": anchor.get("uptime_ms") is not None or anchor.get("wall_time") is not None}
    if probe is not None:
        start, end = probe
        inside = [row for row in rows if row.get("uptime_ms") is not None and start <= row["uptime_ms"] <= end]
        earliest = result["uptime_ms"][0] if result["uptime_ms"] else None
        result["probe_interval"] = {
            "uptime_ms": [start, end], "known_uptime_events": len(inside),
            "retained_events": len(inside) if not result["unknown_uptime"] else None,
            "qa_relations": relation_summary(inside, qa_uid, qa_display),
            "unplaced_qa_relations": relation_summary([row for row in rows if row.get("uptime_ms") is None],
                                                       qa_uid, qa_display),
            "oldest_retained_at_or_before_start": earliest is not None and earliest <= start,
            "clock_coverage": "uptime_only" if not result["unknown_uptime"] and rows else "unproven",
            "capture_after_interval_verified": False,
        }
    return result


def compact_snapshot(snapshot, qa_uid=None, qa_display=None, probe=None):
    clients, shown, windows = snapshot["clients"], snapshot["input_shown"], snapshot["windows"]
    state_roles = {}
    for role, count in (("client_uid", sum(qa_uid is not None and c.get("uid") == qa_uid for c in clients)),
                        ("client_display", sum(qa_display is not None and c.get("display") == qa_display for c in clients))):
        if count:
            state_roles[role] = count
    for key in TARGET_KEYS:
        count = sum(value.get("qa", False) for value in windows.get(key, []))
        if count:
            state_roles[key] = count
    state = {"clients": clients[-4:], "input_shown": shown[-4:],
             "windows": {key: values[-4:] for key, values in windows.items()}}
    focused = windows.get("mFocusedWindow", [])
    return {"schema": 2, "qa_package": snapshot_package(snapshot),
            "qa_uid": qa_uid, "qa_display": qa_display, "state": state,
            "state_summary": {"client_count": len(clients), "shown_true": shown.count(True),
                              "shown_false": shown.count(False), "window_counts": {k: len(v) for k, v in windows.items()},
                              "details_complete": len(clients) <= 4 and len(shown) <= 4 and all(len(v) <= 4 for v in windows.values()),
                              "primary_focus_present": bool(windows.get("mCurrentFocus")),
                              "focused_window_coverage": {
                                  "window_rows": sum(v.get("kind") == "window" for v in focused),
                                  "null_rows": sum(v.get("kind") == "null" for v in focused),
                                  "unknown_rows": sum(v.get("kind") == "unknown" for v in focused),
                                  "qa_membership_rows": sum(bool(v.get("qa")) for v in focused),
                                  "source_section_qualified": False, "display_qualified": False},
                              "qa_relations": state_roles, "metadata_sha256": digest([clients, shown, windows])},
            "history": {family: summarize_history(snapshot[family], qa_uid, qa_display, probe) for family in FAMILIES},
            "uid_display_matching_complete": qa_uid is not None and qa_display is not None}


def compact_report(snapshot, before=None, qa_uid=None, qa_display=None, primary_uid=None, probe=None):
    report = {"snapshot": compact_snapshot(snapshot, qa_uid, qa_display, probe),
              "allowed_exogenous": False, "isolation_acceptance": "not_established"}
    if before is not None:
        interval = interval_evidence(before, snapshot, qa_uid, qa_display, primary_uid)
        interval["new_history"] = {family: summarize_history(rows, qa_uid, qa_display, probe)
                                   for family, rows in interval["new_history"].items()}
        report["interval"] = interval
    return report


def encode_bounded(report):
    """One complete JSON record, including newline, strictly below 16 KiB. No byte slicing."""
    report["output"] = {"max_bytes": MAX_OUTPUT_BYTES, "history_details": "aggregated_all_parsed_records"}
    encoded = json.dumps(report, sort_keys=True, separators=(",", ":")) + "\n"
    if len(encoded.encode()) > MAX_OUTPUT_BYTES:
        # Never silently shorten critical evidence. Keep every role/count/time bound, signal failure.
        snapshot = report["snapshot"]
        interval = report.get("interval")
        report = {"error": "compact_output_budget_exceeded", "allowed_exogenous": False,
                  "isolation_acceptance": "not_established", "timeline_coverage": "unproven",
                  "qa_package": snapshot["qa_package"],
                  "focused_window_coverage": snapshot["state_summary"]["focused_window_coverage"],
                  "state_qa_relations": snapshot["state_summary"]["qa_relations"],
                  "history": {family: {k: v for k, v in summary.items() if k in
                              ("count", "seq", "uptime_ms", "unknown_uptime", "qa_relations", "probe_interval")}
                              for family, summary in snapshot["history"].items()}}
        if interval:
            # Endpoint changes and missing target coverage must survive the error fallback too.
            observations = ("attribution", "input_shown_changed", "external_primary_request_observed",
                            "target_change_observed", "baseline_state_complete", "allowed_exogenous",
                            "isolation_acceptance", "history_coverage", "endpoint_state_change_observed",
                            "target_comparison_complete", "state_comparison")
            report["interval"] = {key: value for key, value in interval.items() if key in observations}
            report["interval"]["new_history"] = {family: {k: v for k, v in summary.items() if k in
                                                  ("count", "seq", "uptime_ms", "unknown_uptime", "qa_relations", "probe_interval")}
                                                  for family, summary in interval["new_history"].items()}
        encoded = json.dumps(report, sort_keys=True, separators=(",", ":")) + "\n"
        if len(encoded.encode()) > MAX_OUTPUT_BYTES:
            raise ValueError("Critical metadata cannot fit the bounded protocol; no snapshot emitted")
    return encoded


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--before", help="Already reduced metadata JSON; never a raw dump")
    parser.add_argument("--qa-package", type=qa_package_argument, default=QA_PACKAGE,
                        help="Exact approved fixture package; defaults to the library QA fixture")
    parser.add_argument("--qa-uid", type=int)
    parser.add_argument("--qa-display", type=int)
    parser.add_argument("--primary-uid", type=int)
    parser.add_argument("--probe-start-ms", type=int, help="Probe start in device uptime, not elapsed/wall time")
    parser.add_argument("--probe-end-ms", type=int)
    args = parser.parse_args()
    after = reduce_metadata(sys.stdin, args.qa_package)
    if (args.probe_start_ms is None) != (args.probe_end_ms is None):
        parser.error("Both probe uptime boundaries are required")
    probe = None if args.probe_start_ms is None else (args.probe_start_ms, args.probe_end_ms)
    if probe and not 0 <= probe[0] <= probe[1]:
        parser.error("Probe uptime boundaries must be ordered and nonnegative")
    before = None
    if args.before:
        if args.qa_uid is None or args.qa_display is None or args.primary_uid is None:
            parser.error("Interval comparison requires QA UID/display and primary UID")
        if args.qa_display <= 0 or args.qa_uid == args.primary_uid:
            parser.error("QA and primary identities must be distinct")
        with open(args.before, encoding="utf-8") as source:
            before = json.load(source)["snapshot"]
        try:
            require_matching_packages(before, after)
        except ValueError as error:
            parser.error(str(error))
    output = compact_report(after, before, args.qa_uid, args.qa_display, args.primary_uid, probe)
    sys.stdout.write(encode_bounded(output))


if __name__ == "__main__":
    main()
