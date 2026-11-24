#!/usr/bin/env python3
"""Offline, whitelist-only reducer for AOSP 16 IME diagnostic text. No device access.

Feed a transient stream; do not save the raw dump. Output never includes editor
values, field names/options, window titles, external packages, or tracker tags.
An external request is evidence of origin, not proof of a human or of causality.
"""
import argparse
import json
import re
import sys

QA_PACKAGE = "smallthingz.ui.cloudqa"


def number(text, key):
    match = re.search(r"\b" + re.escape(key) + r"=(-?\d+)\b", text)
    return int(match[1]) if match else None


def window(text):
    # Retain only a process-local WM identity; never emit the title after u<id>.
    match = re.search(r"\bWindow\{([0-9a-fA-F]+) u(\d+)\b", text)
    if text.strip() == "null":
        return {"kind": "null"}
    return {"kind": "window" if match else "unknown",
            "id": match[1] if match else None,
            "user": int(match[2]) if match else None,
            "qa": bool(re.search(r"(?<![\w.])" + re.escape(QA_PACKAGE) + r"(?=/|\s|\]|\}|$)", text))}


def reduce_metadata(lines):
    result = {"schema": 1, "clients": [], "input_shown": [], "windows": {},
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
        for key in ("mCurrentFocus", "mCurFocusedWindow", "mImeInputTarget", "mImeLayeringTarget",
                    "mImeControlTarget"):
            if line.startswith(key + "="):
                result["windows"].setdefault(key, []).append(window(line.split("=", 1)[1]))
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
                current["reason"] = match[1]
        if line.startswith("requestClient="):
            current["client"] = {key: number(line, source) for key, source in
                                  (("uid", "mUid"), ("pid", "mPid"),
                                   ("display", "mSelfReportedDisplayId"))}
        for key in ("focusedWindowName", "requestWindowName", "imeControlTargetName",
                    "imeTargetNameFromWm", "imeSurfaceParentName"):
            if line.startswith(key + "="):
                current[key] = window(line.split("=", 1)[1])
        if line.startswith("imeToken="):
            current["ime_display"] = number(line, "imeDisplayId")
        if line.startswith("targetWin="):
            # The Binder token is not comparable to Window{...}; use routing IDs and QA membership.
            current["target_display"] = number(line, "targetDisplayId")
            current["target_user"] = number(line, "targetUserId")
            current["target_qa"] = "[" + QA_PACKAGE + "]" in line
    return result


def interval_evidence(before, after, qa_uid, qa_display, primary_uid):
    """Conservative history delta; never converts absence of records into isolation acceptance."""
    new = {}
    coverage = {}
    for family in ("show_hide", "start_input", "tracker"):
        old_rows, rows = before[family], after[family]
        old = {row["seq"] for row in old_rows}
        ids = {row["seq"] for row in rows}
        # Ring reset/wrap, empty baselines, or unrecognized formats remain explicitly unproven.
        coverage[family] = "overlap" if old and max(old) in ids else "unproven"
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
    target_keys = ("mCurFocusedWindow", "mImeInputTarget", "mImeLayeringTarget", "mImeControlTarget")
    for snapshot in (before, after):
        qa |= any(client.get("uid") == qa_uid or client.get("display") == qa_display
                  for client in snapshot["clients"])
        # Ordinary private-display window focus is expected; it is not itself an IME route.
        qa |= any(value.get("qa", False) for key in target_keys
                  for value in snapshot["windows"].get(key, []))
    target_changed = any(key in before["windows"] and key in after["windows"]
                         and before["windows"][key] != after["windows"][key] for key in target_keys)
    expected_targets = {value["id"] for key in target_keys for value in before["windows"].get(key, [])
                        if value.get("kind") == "window"}
    # A history-observed detour also matters even if endpoints have already returned to normal.
    for row in new["show_hide"]:
        for key in ("focusedWindowName", "imeControlTargetName", "imeTargetNameFromWm"):
            target = row.get(key, {})
            if expected_targets and target.get("kind") == "window" and target["id"] not in expected_targets:
                target_changed = True
    state_changed = before["input_shown"] != after["input_shown"]
    attribution = ("qa_involvement_observed" if qa else
                   "target_change_unattributed" if target_changed else
                   "external_primary_request_observed" if external_primary else "unattributed")
    return {"attribution": attribution, "input_shown_changed": state_changed,
            "external_primary_request_observed": external_primary,
            "target_change_observed": target_changed,
            "allowed_exogenous": False,
            "history_coverage": coverage, "new_history": new,
            "isolation_acceptance": "not_established"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--before", help="Already reduced metadata JSON; never a raw dump")
    parser.add_argument("--qa-uid", type=int)
    parser.add_argument("--qa-display", type=int)
    parser.add_argument("--primary-uid", type=int)
    args = parser.parse_args()
    after = reduce_metadata(sys.stdin)
    output = {"snapshot": after}
    if args.before:
        if args.qa_uid is None or args.qa_display is None or args.primary_uid is None:
            parser.error("Interval comparison requires QA UID/display and primary UID")
        if args.qa_display <= 0 or args.qa_uid == args.primary_uid:
            parser.error("QA and primary identities must be distinct")
        with open(args.before, encoding="utf-8") as source:
            before = json.load(source)["snapshot"]
        output["interval"] = interval_evidence(before, after, args.qa_uid, args.qa_display, args.primary_uid)
    json.dump(output, sys.stdout, sort_keys=True)
    print()


if __name__ == "__main__":
    main()
