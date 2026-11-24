#!/usr/bin/env python3
"""One read-only QA Cloudflare edge-readiness sample, never an ingress/MCP claim.

Root supplies the current audited QA APK hash. Inspect only that package's one
main process and descendants reached through /proc/PID/task/PID/children. This
per-thread interface can omit worker-thread children or exiting children: absence
fails closed, never triggers a broader process search or means the edge is down.
No environment, credentials, private app files, raw command line or body output.
Only the verified connector's loopback metrics /ready receives one GET; no
redirects, retries, signals, overall deadline, background work or provisioning.

Readiness contract: cloudflare/cloudflared tag 2026.10.7, metrics/readiness.go:
HTTP 200 and positive readyConnections indicate an active edge connection.
Identity/socket checks bracket the request; these are point samples, not proof
that ownership or readiness remained continuous between observations.
"""

import argparse
import http.client
import json
import os
from pathlib import Path
import re

from qa_recovery import QA, PROTECTED_PID, Failure, package_snapshot, require, sha_arg


PROC = Path("/proc")
CONNECTOR = "librc_cloudflared.so"
FORBIDDEN_PORTS = {8765, 8766, 18765, 18766}
MAX_PROCESSES = 64
MAX_BODY = 4096


def read_limited(path, maximum=8192):
    with path.open("rb") as stream:
        data = stream.read(maximum + 1)
    require(len(data) <= maximum, "metadata_too_large")
    return data


def identity(pid, uid):
    require(type(pid) is int and 1 < pid <= 0x7fffffff and pid != PROTECTED_PID,
            "protected_or_invalid_pid")
    status = read_limited(PROC / str(pid) / "status").decode("ascii")
    for name in ("Pid", "Tgid"):
        match = re.search(r"^" + name + r":\s+(\d+)\s*$", status, re.M)
        require(match is not None and int(match[1]) == pid, "process_identity_mismatch")
    owners = re.search(r"^Uid:\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s*$", status, re.M)
    require(owners is not None and all(int(v) == uid for v in owners.groups()), "process_uid_mismatch")
    raw = read_limited(PROC / str(pid) / "stat")
    require(raw.startswith(str(pid).encode() + b" ("), "process_stat_mismatch")
    fields = raw[raw.rindex(b")") + 2:].split()
    require(len(fields) >= 20, "process_stat_unrecognized")
    parent, start = int(fields[1]), int(fields[19])
    require(start > 0 and fields[0] not in (b"Z", b"X", b"x"), "process_not_live")
    return {"pid": pid, "start_ticks": start, "ppid": parent}


def metrics_port(raw):
    require(0 < len(raw) <= 8192 and raw.endswith(b"\0"), "cmdline_unrecognized")
    args = raw[:-1].split(b"\0")
    require(len(args) <= 64 and all(args), "cmdline_unrecognized")
    values = []
    for index, arg in enumerate(args[1:], 1):
        if arg == b"--metrics":
            require(index + 1 < len(args), "metrics_argument_missing")
            values.append(args[index + 1])
        elif arg.startswith(b"--metrics="):
            values.append(arg[len(b"--metrics="):])
    require(len(values) == 1, "metrics_argument_ambiguous")
    match = re.fullmatch(rb"127\.0\.0\.1:([1-9][0-9]{0,4})", values[0])
    require(match is not None, "metrics_not_literal_loopback")
    port = int(match[1])
    require(1024 <= port <= 65535 and port not in FORBIDDEN_PORTS, "metrics_port_forbidden")
    return port


def connector(package):
    require(package["package"] == QA and type(package["uid"]) is int and package["uid"] >= 10000,
            "qa_package_identity_invalid")
    processes = package["processes"]
    require(len(processes) == 1 and set(processes[0]) == {"pid", "start_ticks"}, "qa_main_ambiguous")
    uid, main = package["uid"], processes[0]
    root = identity(main["pid"], uid)
    require(root["start_ticks"] == main["start_ticks"], "qa_main_changed")
    pending, seen, found = [(root, [root])], {root["pid"]}, []
    while pending:
        parent, lineage = pending.pop()
        pid = parent["pid"]
        require(identity(pid, uid) == parent, "process_changed")
        raw = read_limited(PROC / str(pid) / "task" / str(pid) / "children")
        require(re.fullmatch(rb"(?:[0-9]+\s*)*", raw) is not None, "children_unrecognized")
        children = [int(value) for value in raw.split()]
        require(len(children) <= MAX_PROCESSES, "too_many_descendants")
        require(identity(pid, uid) == parent, "process_changed")
        for child_pid in children:
            require(child_pid not in seen and len(seen) < MAX_PROCESSES and len(lineage) < 8,
                    "descendants_ambiguous_or_excessive")
            child = identity(child_pid, uid)
            require(child["ppid"] == pid and child["start_ticks"] >= parent["start_ticks"],
                    "descendant_relationship_changed")
            seen.add(child_pid)
            path = PROC / str(child_pid)
            executable = os.readlink(path / "exe")
            if Path(executable).name == CONNECTOR:
                port = metrics_port(read_limited(path / "cmdline"))
                found.append({"lineage": lineage + [child], "port": port})
            require(identity(child_pid, uid) == child, "process_changed")
            pending.append((child, lineage + [child]))
    require(len(found) == 1, "qa_connector_absent_or_ambiguous")
    selected = found[0]
    for member in selected["lineage"]:
        require(identity(member["pid"], uid) == member, "process_changed")
    return selected


def listener_inode(port, uid):
    require(1024 <= port <= 65535 and port not in FORBIDDEN_PORTS, "metrics_port_forbidden")
    matches = []
    for table in ("tcp", "tcp6"):
        path = PROC / "net" / table
        if table == "tcp6" and not path.exists():
            continue
        lines = read_limited(path, 4 * 1024 * 1024).splitlines()
        require(bool(lines) and b"local_address" in lines[0], "tcp_metadata_unrecognized")
        for line in lines[1:]:
            fields = line.split()
            require(len(fields) >= 10, "tcp_metadata_unrecognized")
            address, raw_port = fields[1].split(b":")
            if int(raw_port, 16) != port or fields[3] != b"0A":
                continue
            matches.append((table, address, int(fields[7]), int(fields[9])))
    require(len(matches) == 1, "metrics_listener_absent_or_ambiguous")
    table, address, owner, inode = matches[0]
    require(table == "tcp" and address == b"0100007F" and owner == uid and inode > 0,
            "metrics_listener_not_qa_loopback")
    return inode


def candidate(package):
    selected = connector(package)
    uid = package["uid"]
    inode = listener_inode(selected["port"], uid)
    child = selected["lineage"][-1]
    # Bind the QA-UID listener to this exact descendant, not another QA process.
    matches, count = 0, 0
    with os.scandir(PROC / str(child["pid"]) / "fd") as entries:
        for entry in entries:
            count += 1
            require(count <= 1024 and entry.name.isdecimal(), "fd_inventory_unrecognized")
            try:
                target = os.readlink(entry.path)
            except FileNotFoundError:
                continue  # An unrelated descriptor may close during this point sample.
            matches += target == "socket:[" + str(inode) + "]"
    require(matches > 0, "metrics_socket_not_owned_by_connector")
    for member in selected["lineage"]:
        require(identity(member["pid"], uid) == member, "process_changed")
    require(listener_inode(selected["port"], uid) == inode, "metrics_socket_changed")
    return dict(selected, inode=inode)


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "readiness_json_duplicate_key")
        result[key] = value
    return result


def ready_response(response):
    require(response.status in (200, 503), "readiness_http_status_unexpected")
    require(response.getheader("Content-Encoding") in (None, "identity"), "readiness_encoding_unexpected")
    length = response.getheader("Content-Length")
    if length is not None:
        require(re.fullmatch(r"[0-9]{1,10}", length) is not None and int(length) <= MAX_BODY,
                "readiness_body_too_large")
    raw = response.read(MAX_BODY + 1)
    require(0 < len(raw) <= MAX_BODY, "readiness_body_too_large")
    if length is not None:
        require(len(raw) == int(length), "readiness_body_truncated")
    body = json.loads(raw, object_pairs_hook=unique_object)
    require(type(body) is dict and type(body.get("status")) is int and body["status"] == response.status,
            "readiness_status_invalid")
    count = body.get("readyConnections")
    require(type(count) is int and 0 <= count <= 0xffffffff, "readiness_count_invalid")
    require((response.status == 200) == (count > 0), "readiness_status_count_mismatch")
    return count


def probe(expected_sha):
    package = package_snapshot(QA)
    require(package["apk_sha256"] == expected_sha, "qa_apk_hash_mismatch")
    selected = candidate(package)
    connection = http.client.HTTPConnection("127.0.0.1", selected["port"])
    try:
        connection.connect()
        connection.auto_open = 0  # Never reconnect implicitly after ownership admission.
        require(candidate(package) == selected, "qa_connector_or_listener_changed")
        connection.request("GET", "/ready", headers={"Connection": "close"})
        response = connection.getresponse()
        count = ready_response(response)
        require(candidate(package) == selected, "qa_connector_or_listener_changed")
        require(package_snapshot(QA) == package, "qa_package_or_process_changed")
        return {"schema": 1, "edge_ready": response.status == 200 and count > 0,
                "qa_package": QA, "apk_sha256": expected_sha, "uid": package["uid"],
                "main": package["processes"][0],
                "connector": {key: selected["lineage"][-1][key] for key in ("pid", "start_ticks")},
                "metrics_port": selected["port"], "http_status": response.status,
                "ready_connections": count}
    finally:
        connection.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--expected-qa-sha256", required=True, type=sha_arg)
    args = parser.parse_args()
    try:
        require(os.getuid() == 0 and Path("/system/bin/cmd").is_file(), "android_root_required")
        result = probe(args.expected_qa_sha256)
        print(json.dumps(result, sort_keys=True, separators=(",", ":")))
        return 0 if result["edge_ready"] else 1
    except Failure as error:
        code = str(error)
    except Exception:
        code = "readiness_probe_failed"  # Never expose command lines, HTTP bodies or exception detail.
    print(json.dumps({"schema": 1, "edge_ready": False, "error": code}, sort_keys=True))
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
