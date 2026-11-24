#!/usr/bin/env python3
"""Root-operated Android QA metadata snapshots; offline comparison. No install/kill/grant.

Only the exact QA package's preferences/records are hashed. Production is observed
through public APK/package/process/listener metadata, never its private data or HTTP.
No raw dumps, preference values, command lines or tokens are emitted.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import time

QA = "app.smallthingz.control.uiqa.cloud"
PRODUCTION = "app.smallthingz.control"
PORTS = {8765, 8766, 18765, 18766}
PROTECTED_PID = 21768
RECORDS = ("control-controller", "control-native-controller", "control-background-run",
           "control-chatgpt", "control-cloudflare", "control-chatgpt-seeded")


class Failure(Exception):
    """Only fixed, nonsecret diagnostic codes may be put in this exception."""


def require(ok, code):
    if not ok:
        raise Failure(code)


def command(*args, empty_ok=False):
    # No shell expansion, overall deadline, CPU cap, retry or background monitor.
    # Termux Python needs its own library directory, but Android system commands
    # must resolve Android's libraries. Keep the interpreter environment intact.
    android_env = dict(os.environ)
    android_env.pop("LD_LIBRARY_PATH", None)
    android_env.pop("LD_PRELOAD", None)
    result = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, env=android_env)
    require(result.returncode == 0 or (empty_ok and result.returncode == 1), "android_command_failed")
    require(len(result.stdout) <= 1024 * 1024, "android_metadata_too_large")
    return result.stdout.decode("utf-8", errors="replace")


def package_uid(text, package):
    values = re.findall(r"^package:" + re.escape(package) + r" uid:(\d+)\s*$", text, re.M)
    require(len(values) == 1 and int(values[0]) >= 10000, "package_uid_unresolved")
    return int(values[0])


def digest_file(path, uid=None, maximum=None):
    with open(path, "rb", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW)) as stream:
        before = os.fstat(stream.fileno())
        require(stat.S_ISREG(before.st_mode), "not_regular_file")
        require(uid is None or before.st_uid == uid, "file_owner_mismatch")
        require(maximum is None or before.st_size <= maximum, "file_too_large")
        h = hashlib.sha256()
        while True:
            chunk = stream.read(65536)
            if not chunk:
                break
            h.update(chunk)
        after = os.fstat(stream.fileno())
        require((before.st_size, before.st_mtime_ns, before.st_ctime_ns) ==
                (after.st_size, after.st_mtime_ns, after.st_ctime_ns), "file_changed_during_hash")
        return {"sha256": h.hexdigest(), "bytes": before.st_size, "uid": before.st_uid}


def process_identity(pid, expected_uid):
    require(pid > 1 and pid != PROTECTED_PID, "protected_or_invalid_pid")
    try:
        status = Path(f"/proc/{pid}/status").read_text()
        match = re.search(r"^Uid:\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)", status, re.M)
        require(match is not None and all(int(v) == expected_uid for v in match.groups()), "process_uid_mismatch")
        raw = Path(f"/proc/{pid}/stat").read_text()
        start_ticks = int(raw[raw.rindex(")") + 2:].split()[19])
        return {"pid": pid, "start_ticks": start_ticks}
    except FileNotFoundError:
        return {"pid": pid, "exited_during_sample": True}


def package_snapshot(package):
    require(package in (QA, PRODUCTION), "package_not_allowed")
    uid = package_uid(command("/system/bin/cmd", "package", "list", "packages", "-U",
                              "--user", "0", package), package)
    paths = command("/system/bin/pm", "path", "--user", "0", package).splitlines()
    require(len(paths) == 1 and paths[0].startswith("package:/data/app/") and
            paths[0].endswith("/base.apk"), "monolithic_apk_required")
    apk = digest_file(paths[0][8:])
    details = command("/system/bin/dumpsys", "package", package)
    version = re.search(r"\bversionCode=(\d+)\b", details)
    stopped = re.search(r"User 0:[^\n]*\bstopped=(true|false)\b", details)
    require(version is not None and stopped is not None, "package_state_unresolved")
    pids = command("/system/bin/pidof", package, empty_ok=True).split()
    require(len(pids) <= 8 and all(p.isdigit() for p in pids), "process_inventory_unresolved")
    return {"package": package, "uid": uid, "apk_sha256": apk["sha256"],
            "version_code": int(version[1]), "stopped": stopped[1] == "true",
            "processes": [process_identity(int(p), uid) for p in sorted(pids, key=int)]}


def listener_rows(text, ipv6=False):
    result = []
    for line in text.splitlines()[1:]:
        fields = line.split()
        require(len(fields) >= 10, "tcp_metadata_unrecognized")
        address, raw_port = fields[1].split(":")
        port = int(raw_port, 16)
        if port not in PORTS or fields[3] != "0A":
            continue
        result.append({"port": port, "ipv4_loopback": not ipv6 and address == "0100007F",
                       "uid": int(fields[7]), "inode": int(fields[9])})
    return result


def listeners():
    # Discard every unrelated row immediately; no table or remote address is retained.
    rows = listener_rows(Path("/proc/net/tcp").read_text())
    ipv6 = Path("/proc/net/tcp6")
    if ipv6.exists():
        rows += listener_rows(ipv6.read_text(), ipv6=True)
    return sorted(rows, key=lambda row: (row["port"], row["uid"], row["inode"]))


def owned_directory(path, uid):
    info = path.lstat()
    require(stat.S_ISDIR(info.st_mode) and info.st_uid == uid, "qa_directory_owner_or_type")


def qa_files(uid):
    result = {}
    for area, path in (("ce", Path("/data/user/0") / QA), ("de", Path("/data/user_de/0") / QA)):
        owned_directory(path, uid)
        prefs = path / "shared_prefs"
        if prefs.exists():
            owned_directory(prefs, uid)
            entries = sorted(prefs.iterdir())
            require(len(entries) <= 64, "too_many_qa_preferences")
            for entry in entries:
                require(re.fullmatch(r"[A-Za-z0-9_.-]+\.xml(?:\.bak)?", entry.name) is not None,
                        "unexpected_preference_entry")
                result[f"{area}/shared_prefs/{entry.name}"] = digest_file(entry, uid, 1024 * 1024)
        records = path / "no_backup"
        if records.exists():
            owned_directory(records, uid)
            for name in RECORDS:
                for suffix in ("", ".bak", ".new"):
                    entry = records / (name + suffix)
                    if entry.exists() or entry.is_symlink():
                        result[f"{area}/no_backup/{entry.name}"] = digest_file(entry, uid, 8192)
    return result


def service_snapshot(service):
    # Sample only this exact service's block, not neighboring diagnostics.
    component = QA + "/dev.aicore.app.phone.BridgeAvailabilityService"
    blocks = re.split(r"(?=^[ \t]*\* )", service, flags=re.M)
    matching = [b for b in blocks if b.lstrip().startswith("* ServiceRecord{") and
                re.search(r" " + re.escape(component) + r"[ }]", b.lstrip().splitlines()[0])]
    require(len(matching) <= 1, "ambiguous_service_metadata")
    require(matching or "dev.aicore.app.phone.BridgeAvailabilityService" not in service,
            "service_metadata_unrecognized")
    require(service.startswith("ACTIVITY MANAGER SERVICES"), "service_metadata_unrecognized")
    block = matching[0] if matching else ""
    return {"present": bool(matching),
            "foreground": re.search(r"^    isForeground=true(?: |$)", block, re.M) is not None,
            "start_requested": re.search(r"^    startRequested=true(?: |$)", block, re.M) is not None}


def snapshot(expected_qa_sha):
    require(os.getuid() == 0 and Path("/system/bin/cmd").is_file(), "android_root_required")
    qa = package_snapshot(QA)
    require(qa["apk_sha256"] == expected_qa_sha, "qa_apk_hash_mismatch")
    production = package_snapshot(PRODUCTION)
    require(qa["uid"] != production["uid"], "qa_uid_not_isolated")
    service = command("/system/bin/dumpsys", "activity", "-a", "services", QA)
    return {"schema": 1, "sample_wall_ms": time.time_ns() // 1000000,
            "boot_id": Path("/proc/sys/kernel/random/boot_id").read_text().strip(),
            "qa": qa, "production": production, "listeners": listeners(), "qa_files": qa_files(qa["uid"]),
            "qa_service": service_snapshot(service),
            "limits": "Point samples; no continuous isolation or transport recovery claim."}


def port_scope(snapshot, ports):
    return [row for row in snapshot["listeners"] if row["port"] in ports]


def owned_pair(snapshot, package, ports):
    rows = port_scope(snapshot, ports)
    return len(rows) == 2 and {row["port"] for row in rows} == ports and \
        all(row["uid"] == snapshot[package]["uid"] and row["ipv4_loopback"] for row in rows)


def process_observed(snapshot, package):
    processes = snapshot[package]["processes"]
    return bool(processes) and all(not p.get("exited_during_sample") for p in processes)


def compare(before, after, expected_after_sha, active=False):
    require(before.get("schema") == after.get("schema") == 1, "snapshot_schema")
    require(before["qa"]["package"] == after["qa"]["package"] == QA and
            before["production"]["package"] == after["production"]["package"] == PRODUCTION, "snapshot_packages")
    changed = sorted(k for k in before["qa_files"].keys() | after["qa_files"].keys()
                     if before["qa_files"].get(k) != after["qa_files"].get(k))
    grant = "de/no_backup/control-background-run"
    checks = {
        "same_boot": before["boot_id"] == after["boot_id"],
        "qa_uid_preserved": before["qa"]["uid"] == after["qa"]["uid"],
        "qa_uid_isolated": before["qa"]["uid"] != before["production"]["uid"] and
            after["qa"]["uid"] != after["production"]["uid"],
        "qa_after_hash_expected": after["qa"]["apk_sha256"] == expected_after_sha,
        "onboarding_hash_observed": "ce/shared_prefs/rc.onboarding.xml" in before["qa_files"],
        "qa_stable_file_hashes_preserved": not [k for k in changed if not (active and k == grant)],
        "production_public_identity_preserved": all(before["production"][k] == after["production"][k]
                                                    for k in ("uid", "apk_sha256", "version_code")),
        "production_process_samples_equal": before["production"]["processes"] == after["production"]["processes"],
        "production_listener_samples_equal": port_scope(before, {8765, 8766}) == port_scope(after, {8765, 8766}),
        "production_listeners_observed": owned_pair(before, "production", {8765, 8766}),
        "production_process_observed": process_observed(before, "production"),
    }
    qa_rows = port_scope(after, {18765, 18766})
    if active:
        checks.update({
            "before_active_grant_observed": grant in before["qa_files"] and
                before["qa_service"]["foreground"] and owned_pair(before, "qa", {18765, 18766}),
            "after_service_foreground_and_grant": after["qa_service"]["foreground"] and grant in after["qa_files"],
            "after_owned_loopback_pair": owned_pair(after, "qa", {18765, 18766}),
            "qa_process_replaced": process_observed(before, "qa") and process_observed(after, "qa")
                and before["qa"]["processes"] != after["qa"]["processes"],
        })
    else:
        checks["inactive_before_and_after"] = not qa_rows and not port_scope(before, {18765, 18766}) and \
            not before["qa_service"]["present"] and not after["qa_service"]["present"]
    return {"schema": 1, "checks": checks, "checks_passed": all(checks.values()),
            "changed_qa_files": changed, "same_apk_reinstall": before["qa"]["apk_sha256"] == expected_after_sha,
            "runtime_recovery_established": False,
            "limits": "File equality is byte equality, not semantic migration acceptance. Active recovery also needs authenticated operations. Production equality covers samples only."}


def sha_arg(value):
    if not re.fullmatch("[0-9a-f]{64}", value):
        raise argparse.ArgumentTypeError("full lowercase SHA-256 required")
    return value


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="op", required=True)
    snap = sub.add_parser("snapshot")
    snap.add_argument("--expected-qa-sha256", required=True, type=sha_arg)
    comp = sub.add_parser("compare")
    comp.add_argument("before", type=Path)
    comp.add_argument("after", type=Path)
    comp.add_argument("--expected-after-sha256", required=True, type=sha_arg)
    comp.add_argument("--active", action="store_true")
    args = parser.parse_args()
    try:
        if args.op == "snapshot":
            result = snapshot(args.expected_qa_sha256)
        else:
            result = compare(json.loads(args.before.read_text()), json.loads(args.after.read_text()),
                             args.expected_after_sha256, args.active)
        print(json.dumps(result, sort_keys=True, separators=(",", ":")))
        return 0 if result.get("checks_passed", True) else 1
    except Failure as error:
        print(json.dumps({"error": str(error), "passed": False}))
    except Exception as error:
        print(json.dumps({"error": type(error).__name__, "passed": False}))
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
