#!/usr/bin/env python3
"""Host-only, one-shot f233 USB stage/install via an already running ADB server.

Import does no I/O. Only main() connects. No ADB CLI, server management, root,
UI, retry, process signal, runtime deadline, or private app-data access.
"""
import argparse
import contextlib
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import socket
import stat
import struct
import time

SERIAL = "MZONCYTO5DW8Y9S8"
USB = "3-2"
SERVER = ("127.0.0.1", 5037)
QA = "app.smallthingz.control.uiqa.cloud"
PRODUCTION = "app.smallthingz.control"
APK_SHA = "f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e"
APK_BYTES = 34564441
SOURCE = "e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9"
LIBRARY = "e17bec64e38a2d4f1758f993dc1199a57b321a1a"
HOST_APK = Path("/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/control-uiqa-f233.apk")
REMOTE_DIR = "/data/local/tmp/control-usb-e4-20261124"
REMOTE_APK = REMOTE_DIR + "/control-uiqa-f233.apk"
INSTALL = ["/system/bin/pm", "install", "-R", "--user", "0", REMOTE_APK]
LIMITS = {
    "private_app_data": "inaccessible; not read, preserved, or migration-qualified by this helper",
    "production_sample": "shell-readable package/APK, AM process records and service metadata; point samples, not continuous isolation or kernel process-birth proof",
    "physical_qualification": "pending; no UI launch or common-v8 geometry admission",
}


class Hold(Exception):
    pass


def need(ok, code):
    if not ok:
        raise Hold(code)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def readn(stream, size):
    chunks = []
    while size:
        chunk = stream.recv(min(size, 65536))
        need(bool(chunk), "transport_closed_before_complete_record")
        chunks.append(chunk)
        size -= len(chunk)
    return b"".join(chunks)


def request(stream, service):
    raw = service.encode("utf-8")
    need(len(raw) <= 65535, "smart_socket_service_length")
    stream.sendall(f"{len(raw):04x}".encode() + raw)
    status = readn(stream, 4)
    if status == b"FAIL":
        readn(stream, int(readn(stream, 4), 16))
        raise Hold("adb_service_refused")
    need(status == b"OKAY", "adb_service_status")


def shell_packets(stream, stdout, stderr):
    """Preserve bytes through EOF; an exit packet alone is not a drained stream."""
    code = None
    while True:
        first = stream.recv(1)
        if not first:
            need(code is not None, "shell_exit_unknown")
            return code
        kind = first[0]
        length = struct.unpack("<I", readn(stream, 4))[0]
        need(code is None, "shell_packet_after_exit")
        if kind in (1, 2):
            target = stdout if kind == 1 else stderr
            while length:
                chunk = readn(stream, min(length, 65536))
                target(chunk)
                length -= len(chunk)
        elif kind == 3:
            need(length == 1, "shell_exit_length")
            code = readn(stream, 1)[0]
        else:
            raise Hold("unexpected_shell_packet")


class Adb:
    def __init__(self):
        self.selected = self.inventory()

    def connect(self):
        stream = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        try:
            # No create_connection timeout, CLI auto-start, reconnect or fallback.
            stream.connect(SERVER)
        except BaseException:
            stream.close()
            raise
        return stream

    def inventory(self):
        with self.connect() as stream:
            request(stream, "host:devices-l")
            raw = readn(stream, int(readn(stream, 4), 16)).decode("utf-8")
        matches = [line.split() for line in raw.splitlines() if line.split() and line.split()[0] == SERIAL]
        need(len(matches) == 1, "exact_usb_serial_missing")
        row = matches[0]
        need(row[1] == "device" and "usb:" + USB in row, "exact_usb_transport_required")
        ids = [v.split(":", 1)[1] for v in row[2:] if v.startswith("transport_id:")]
        need(len(ids) == 1 and ids[0].isdigit(), "transport_id_missing")
        return dict(serial=SERIAL, usb=USB, transport_id=int(ids[0]))

    @contextlib.contextmanager
    def service(self, name):
        need(self.inventory() == self.selected, "usb_transport_changed")
        with self.connect() as stream:
            # Pin the observed transport instance, not a reconnect with the same serial.
            request(stream, "host:transport-id:" + str(self.selected["transport_id"]))
            request(stream, name)
            yield stream

    def shell(self, argv, *, script=False, sinks=None):
        command = argv if script else shlex.join(argv)
        out, err = [], []
        with self.service("shell,v2,raw:" + command) as stream:
            stream.sendall(struct.pack("<BI", 4, 0))  # Explicit stdin EOF; no PTY.
            code = shell_packets(stream, *(sinks if sinks else (out.append, err.append)))
        return dict(exit_code=code, stdout=b"".join(out), stderr=b"".join(err))

    def send(self, source):
        """One v1 SEND, no LIST/DELETE/RECV, no automatic retry or resume."""
        hashed, count = hashlib.sha256(), 0
        with self.service("sync:") as stream:
            # v1 mode is an ASCII integer; 384 decimal is 0600. adbd broadens it.
            spec = (REMOTE_APK + ",384").encode()
            stream.sendall(b"SEND" + struct.pack("<I", len(spec)) + spec)
            while chunk := source.read(65536):
                hashed.update(chunk)
                count += len(chunk)
                stream.sendall(b"DATA" + struct.pack("<I", len(chunk)) + chunk)
            stream.sendall(b"DONE" + struct.pack("<I", int(time.time())))
            kind, size = struct.unpack("<4sI", readn(stream, 8))
            payload = readn(stream, size)
            need(kind == b"OKAY" and not payload, "sync_send_failed_or_unknown")
        need(count == APK_BYTES and hashed.hexdigest() == APK_SHA, "source_changed_during_send")


def checked(adb, argv, *, script=False):
    result = adb.shell(argv, script=script)
    need(result["exit_code"] == 0 and not result["stderr"], "public_metadata_command_failed")
    return result["stdout"].decode("utf-8", errors="strict")


def identity(adb):
    def value(*argv):
        return checked(adb, list(argv)).strip()
    result = dict(transport=adb.selected,
                  serial=value("/system/bin/getprop", "ro.serialno"),
                  shell_uid=value("/system/bin/id", "-u"),
                  user=value("/system/bin/am", "get-current-user"),
                  sdk=value("/system/bin/getprop", "ro.build.version.sdk"),
                  boot_id=value("/system/bin/cat", "/proc/sys/kernel/random/boot_id"))
    need(result["serial"] == SERIAL and result["shell_uid"] == "2000"
         and result["user"] == "0" and result["sdk"] == "36", "usb_shell_user_or_sdk_mismatch")
    need(re.fullmatch(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", result["boot_id"]), "boot_id_unknown")
    return result


def package_rows(raw):
    rows = []
    for line in raw.splitlines():
        match = re.fullmatch(r"package:([A-Za-z0-9_.]+) uid:(\d+(?:,\d+)*)", line)
        need(match is not None, "package_list_unrecognized")
        rows.extend(dict(package=match[1], uid=int(uid)) for uid in match[2].split(","))
    return rows


def qa_inventory(adb):
    # Observed USB: --user all fails on protected user22, sometimes with exit0.
    # Never issue it, retry it, or convert stderr/empty ambiguous output to absence.
    registry = checked(adb, ["/system/bin/dumpsys", "package", QA])
    if registry == "Unable to find package: " + QA + "\n":
        global_state = "exact_absent"
    elif re.search(r"(?m)^\s*Package \[" + re.escape(QA) + r"\] \([0-9a-f]+\):\s*$", registry):
        global_state = "present"
    else:
        raise Hold("global_qa_registry_unrecognized")
    result = dict(global_registry=global_state, global_registry_stdout_sha256=digest(registry.encode()))
    for retained in (False, True):
        argv = ["/system/bin/cmd", "package", "list", "packages", "-U"]
        if retained:
            argv.append("-u")
        argv += ["--user", "0", QA]
        rows = package_rows(checked(adb, argv))
        result["0_including_retained" if retained else "0_installed"] = [r for r in rows if r["package"] == QA]
    return result


def require_absent(inventory):
    need(inventory["global_registry"] == "exact_absent" and not inventory["0_installed"]
         and not inventory["0_including_retained"], "qa_installed_or_retained_registry_or_user0")


def apk_identity(adb, path):
    need(path.startswith("/data/app/") and path.endswith("/base.apk") or path == REMOTE_APK,
         "apk_path_outside_exact_scope")
    need(".." not in Path(path).parts and not any(ord(c) < 32 for c in path), "apk_path_unrecognized")
    raw = checked(adb, ["/system/bin/stat", "-c", "%s", path]).strip()
    need(raw.isdigit(), "apk_size_unknown")
    hashed = checked(adb, ["/system/bin/sha256sum", path]).strip()
    match = re.fullmatch(r"([0-9a-f]{64})  " + re.escape(path), hashed)
    need(match is not None, "apk_hash_unknown")
    return dict(path=path, bytes=int(raw), sha256=match[1])


def package_identity(adb, package):
    need(package in (QA, PRODUCTION), "package_scope")
    rows = package_rows(checked(adb, ["/system/bin/cmd", "package", "list", "packages", "-U", "--user", "0", package]))
    rows = [row for row in rows if row["package"] == package]
    need(len(rows) == 1 and rows[0]["uid"] >= 10000, "package_uid_unknown")
    paths = checked(adb, ["/system/bin/pm", "path", "--user", "0", package]).splitlines()
    need(len(paths) == 1 and paths[0].startswith("package:/data/app/") and paths[0].endswith("/base.apk"), "single_base_apk_required")
    return dict(package=package, uid=rows[0]["uid"], apk=apk_identity(adb, paths[0][8:]))


def process_sample(raw, uid):
    need(raw.startswith("ACTIVITY MANAGER RUNNING PROCESSES"), "process_metadata_unrecognized")
    result = []
    for line in raw.splitlines():
        if not re.search(r"\*(?:APP|PERS)\*", line):
            continue
        match = re.fullmatch(r"\s*\*(?:APP|PERS)\* UID (\d+) ProcessRecord\{([0-9a-f]+) (\d+):([^/\s]+)/([^}\s]+)\}\s*", line)
        need(match is not None, "process_record_unrecognized")
        need(match[4] == PRODUCTION or match[4].startswith(PRODUCTION + ":"), "process_outside_production")
        need(int(match[1]) == uid and int(match[3]) > 1, "process_uid_unknown")
        result.append(dict(uid=int(match[1]), record=match[2], pid=int(match[3]), name=match[4], user_tag=match[5]))
    # No per-PID files, command lines, signals or host process queries.
    return sorted(result, key=lambda row: (row["pid"], row["name"]))


def service_sample(raw):
    need(raw.startswith("ACTIVITY MANAGER SERVICES"), "service_metadata_unrecognized")
    result = []
    blocks = re.split(r"(?=^[ \t]*\* ServiceRecord\{)", raw, flags=re.M)[1:]
    for block in blocks:
        first = block.lstrip().splitlines()[0]
        match = re.fullmatch(r"\* ServiceRecord\{([0-9a-f]+) u(\d+) ([A-Za-z0-9_.$/]+)\}", first)
        need(match is not None, "service_record_unrecognized")
        need(match[3].split("/", 1)[0] == PRODUCTION, "service_outside_production")
        apps = re.findall(r"(?m)^\s*app=(null|ProcessRecord\{[0-9a-f]+ \d+:[^\s}]+\})\s*$", block)
        need(len(apps) == 1, "service_process_unknown")
        result.append(dict(record=match[1], user=int(match[2]), component=match[3], app=apps[0],
                           foreground=re.findall(r"\bisForeground=(true|false)\b", block),
                           start_requested=re.findall(r"\bstartRequested=(true|false)\b", block)))
    return sorted(result, key=lambda row: (row["user"], row["component"], row["record"]))


def filtered_dump(adb, argv, kind):
    """Filter on the RD host while draining; never save/print global raw dumps.

    Even package-filtered AMS output contains unrelated pending/dead records.
    Only target primary process/service records enter the stable comparison.
    """
    retained, pending = [], bytearray()
    count, dropped, stderr_bytes = 0, 0, 0
    selected_service = False
    header_seen, boundary = False, None
    def line(raw):
        nonlocal dropped, selected_service, header_seen, boundary
        text = raw.decode("utf-8")
        # Native dumpsys can print its timeout to stdout and still exit0. Reject
        # diagnostics BEFORE dropping unrelated lines; a partial header is no proof.
        need(not re.search(r"DUMP TIMEOUT|DUMP FAILED|PERMISSION DENIAL|PERMISSION DENIED|"
                           r"SECURITYEXCEPTION|REMOTEEXCEPTION|DEADOBJECTEXCEPTION|"
                           r"(?:^|\n)\s*(?:ERROR\b|EXCEPTION\b|FAILED\b|FAILURE\b|UNABLE\b|TIMED OUT\b|CAN'T FIND SERVICE|"
                           r"CANNOT FIND SERVICE|SERVICE .* NOT FOUND)", text, re.I),
             "public_dump_stdout_diagnostic")
        expected_header = "ACTIVITY MANAGER " + ("RUNNING PROCESSES" if kind == "processes" else "SERVICES")
        if text.startswith(expected_header):
            need(not header_seen, "duplicate_dump_header")
            header_seen = True
        if re.fullmatch(r"\s*mForceBackgroundCheck=(?:true|false)\s*", text) and kind == "processes":
            need(header_seen, "dump_boundary_before_header")
            boundary = "mForceBackgroundCheck"
        if kind == "services" and text.strip() in ("Connection bindings to services:", "(nothing)"):
            need(header_seen, "dump_boundary_before_header")
            # ActiveServices dumps active records before dumpRemainsLocked's
            # connection section. (nothing) is its terminal empty-scope branch.
            boundary = text.strip()
            selected_service = False
        keep = text.startswith("ACTIVITY MANAGER ")
        if kind == "processes":
            if re.match(r"^\s*\*(?:APP|PERS)\*", text):
                # Anchored process-name boundary excludes control.qafixture etc.
                keep = re.search(r"ProcessRecord\{[0-9a-f]+ \d+:" + re.escape(PRODUCTION)
                                 + r"(?::[A-Za-z0-9_.$-]+)?/", text) is not None
                need(keep or not re.search(re.escape(PRODUCTION) + r"(?=[:/\s}])", text),
                     "production_process_header_unrecognized")
        else:
            if re.match(r"^\s*\* ", text):
                selected_service = re.match(r"^\s*\* ServiceRecord\{[0-9a-f]+ u\d+ "
                                             + re.escape(PRODUCTION) + r"/", text) is not None
                need(selected_service or not ("ServiceRecord{" in text and PRODUCTION + "/" in text),
                     "production_service_header_unrecognized")
                keep = selected_service
            elif selected_service and re.match(r"^\s*(?:app=|isForeground=|startRequested=)", text):
                keep = True
            elif text.strip() and not text.startswith((" ", "\t")):
                selected_service = False
        if keep:
            retained.append(text)
        else:
            dropped += 1
    def out(chunk):
        nonlocal count
        count += len(chunk)
        pending.extend(chunk)
        while True:
            split = pending.find(b"\n")
            if split < 0:
                break
            raw = bytes(pending[:split + 1]); del pending[:split + 1]
            line(raw)
    def err(chunk):
        nonlocal stderr_bytes
        stderr_bytes += len(chunk)
    response = adb.shell(argv, sinks=(out, err))
    if pending:
        line(bytes(pending))
    need(response["exit_code"] == 0 and stderr_bytes == 0, "public_dump_failed")
    need(header_seen and boundary is not None, "public_dump_completion_unknown")
    return "".join(retained), dict(raw_stdout_bytes=count, discarded_lines=dropped,
                                 raw_dump_saved=False, completion_boundary=boundary,
                                 scope="only exact production primary records retained; unrelated output may be present and is discarded; service boundary covers active ServiceRecords, not dead connections")


def public_sample(adb):
    started = time.time_ns()
    package = package_identity(adb, PRODUCTION)
    processes, process_collection = filtered_dump(adb, ["/system/bin/dumpsys", "activity", "-p", PRODUCTION, "processes"], "processes")
    services, service_collection = filtered_dump(adb, ["/system/bin/dumpsys", "activity", "services", PRODUCTION], "services")
    return dict(started_host_wall_ns=started, finished_host_wall_ns=time.time_ns(),
                device=identity(adb), qa=qa_inventory(adb),
                production=dict(**package, processes=process_sample(processes, package["uid"]),
                                services=service_sample(services)),
                collection=dict(processes=process_collection, services=service_collection), limits=LIMITS)


def unchanged(before, after):
    return dict(device_identity_equal=before["device"] == after["device"],
                production_public_samples_equal=before["production"] == after["production"])


def no_symlinks(path):
    need(path.is_absolute() and ".." not in path.parts, "absolute_nontraversing_path_required")
    need(not any(p.is_symlink() for p in (path, *path.parents)), "symlink_path")


def private_directory(path):
    no_symlinks(path)
    info = path.stat()
    need(stat.S_ISDIR(info.st_mode) and info.st_uid == os.geteuid() and stat.S_IMODE(info.st_mode) == 0o700,
         "private_host_state_required")


def save(state, name, value):
    with open(state / name, "x", encoding="utf-8",
              opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW, 0o600)) as out:
        json.dump(value, out, indent=2, sort_keys=True)
        out.write("\n")
        out.flush()
        os.fsync(out.fileno())
    fd = os.open(state, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def load_private(path):
    no_symlinks(path)
    with open(path, "rb", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW)) as src:
        info = os.fstat(src.fileno())
        need(stat.S_ISREG(info.st_mode) and info.st_uid == os.geteuid() and stat.S_IMODE(info.st_mode) == 0o600,
             "private_receipt_required")
        raw = src.read()
    return json.loads(raw), digest(raw)


@contextlib.contextmanager
def host_apk():
    no_symlinks(HOST_APK)
    with open(HOST_APK, "rb", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW)) as stream:
        before = os.fstat(stream.fileno())
        need(stat.S_ISREG(before.st_mode) and before.st_size == APK_BYTES, "host_apk_size_or_type")
        need(hashlib.file_digest(stream, "sha256").hexdigest() == APK_SHA, "host_apk_hash")
        stream.seek(0)
        yield stream
        after = os.fstat(stream.fileno())
        need(tuple(getattr(before, k) for k in ("st_dev", "st_ino", "st_size", "st_mtime_ns", "st_ctime_ns"))
             == tuple(getattr(after, k) for k in ("st_dev", "st_ino", "st_size", "st_mtime_ns", "st_ctime_ns")), "host_apk_changed")


def remote_artifact(adb):
    for path, expected in ((REMOTE_DIR, "directory:2000:700"), (REMOTE_APK, "regular file:2000:600")):
        # stat without -L, plus explicit symlink rejection.
        checked(adb, "test ! -L " + shlex.quote(path), script=True)
        observed = checked(adb, ["/system/bin/stat", "-c", "%F:%u:%a", path]).strip()
        need(observed == expected, "remote_private_owner_mode_or_type")
    result = apk_identity(adb, REMOTE_APK)
    need(result["bytes"] == APK_BYTES and result["sha256"] == APK_SHA, "remote_apk_identity")
    return result


def mutation(state, name, adb, argv, *, script=False):
    # This immutable record is durable BEFORE the service may execute its command.
    save(state, name + ".unknown.json", dict(outcome="unknown", argv=argv, shell_script=script,
         host_wall_ns=time.time_ns(), retry_allowed=False, transport=adb.selected))
    with (state / (name + ".stdout")).open("xb") as out, (state / (name + ".stderr")).open("xb") as err:
        result = adb.shell(argv, script=script, sinks=(out.write, err.write))
        for stream in (out, err):
            stream.flush(); os.fsync(stream.fileno())
    receipt = dict(outcome="known_exit", exit_code=result["exit_code"], output_drained=True,
                   stdout_sha256=digest((state / (name + ".stdout")).read_bytes()),
                   stderr_sha256=digest((state / (name + ".stderr")).read_bytes()))
    save(state, name + ".result.json", receipt)
    need(result["exit_code"] == 0, name + "_nonzero")
    return receipt


def execute(operation, state, adb_factory=Adb):
    no_symlinks(state)
    # Read-only compatibility check creates the host-only state. Each later phase
    # has an exclusive reservation; never replay even a failed/unknown dispatch.
    if operation == "check":
        state.mkdir(mode=0o700, parents=False, exist_ok=False)
    private_directory(state)
    save(state, operation + ".start.json", dict(operation=operation, outcome="not_dispatched",
         host_wall_ns=time.time_ns(), serial=SERIAL, sha256=APK_SHA, bytes=APK_BYTES,
         source_revision=SOURCE, library_revision=LIBRARY, retry_allowed=False, limits=LIMITS))
    adb, before, attempted, error = None, None, False, None
    result = dict(operation=operation, status="held", device_mutation_attempted=False,
                  production_ready=False, physical_qualification=False, limits=LIMITS)
    try:
        stage = None
        if operation in ("stage", "install"):
            compat, compat_sha = load_private(state / "check.final.json")
            need(compat.get("status") == "readonly_compatible", "actual_readonly_compatibility_required")
            result["compatibility_receipt_sha256"] = compat_sha
        if operation == "install":
            stage, stage_sha = load_private(state / "stage.final.json")
            need(stage.get("status") == "staged" and stage.get("artifact") == dict(path=REMOTE_APK, bytes=APK_BYTES, sha256=APK_SHA), "successful_exact_stage_required")
            result["stage_receipt_sha256"] = stage_sha
        adb = adb_factory()
        before = public_sample(adb)
        save(state, operation + ".before.json", before)
        require_absent(before["qa"])
        if operation in ("stage", "install"):
            need(compat["device"] == before["device"], "compatibility_device_or_boot_changed")
        if stage:
            need(stage["device"] == before["device"], "stage_device_or_boot_changed")
        result["device"] = before["device"]
        if operation == "check":
            with host_apk():
                result["host_apk_verified"] = dict(path=str(HOST_APK), sha256=APK_SHA, bytes=APK_BYTES)
        elif operation == "stage":
            with host_apk() as source:
                # Plain mkdir (not -p): existing destination is NEVER reused/unlinked.
                attempted = True
                mutation(state, "stage-mkdir", adb, ["/system/bin/mkdir", "-m", "700", REMOTE_DIR])
                need(checked(adb, ["/system/bin/stat", "-c", "%F:%u:%a", REMOTE_DIR]).strip()
                     == "directory:2000:700", "new_private_directory_required")
                save(state, "stage-send.unknown.json", dict(outcome="unknown", remote=REMOTE_APK,
                     sha256=APK_SHA, bytes=APK_BYTES, retry_allowed=False, host_wall_ns=time.time_ns()))
                adb.send(source)
                save(state, "stage-send.result.json", dict(outcome="sync_okay", sha256=APK_SHA, bytes=APK_BYTES))
                # AOSP SEND broadens mode bits; only this newly created file is changed.
                mutation(state, "stage-chmod", adb, ["/system/bin/chmod", "600", REMOTE_APK])
                result["artifact"] = remote_artifact(adb)
        else:
            result["artifact"] = remote_artifact(adb)
            # Recheck supported global registry and user0 retained absence.
            admission = dict(device=identity(adb), qa=qa_inventory(adb))
            save(state, "install.admission.json", admission)
            need(admission["device"] == before["device"], "install_device_changed")
            require_absent(admission["qa"])
            attempted = True
            mutation(state, "install-pm", adb, INSTALL)
            need((state / "install-pm.stdout").read_bytes().strip() == b"Success", "pm_success_missing")
            installed = package_identity(adb, QA)
            save(state, "install.qa-identity.json", installed)
            need(installed["apk"]["sha256"] == APK_SHA and installed["apk"]["bytes"] == APK_BYTES
                 and installed["uid"] != before["production"]["uid"], "installed_qa_identity_mismatch")
    except (Exception, KeyboardInterrupt) as caught:
        error = caught
        result["error"] = str(caught) if isinstance(caught, Hold) else type(caught).__name__
    finally:
        result["device_mutation_attempted"] = attempted
        if adb is not None and before is not None:
            try:
                after = public_sample(adb)
                save(state, operation + ".after.json", after)
                result["checks"] = unchanged(before, after)
                if operation in ("check", "stage"):
                    require_absent(after["qa"])
                    result["checks"]["qa_remains_absent"] = True
                else:
                    result["checks"]["qa_installed_user0"] = len(after["qa"]["0_installed"]) == 1
                if error is None and all(result["checks"].values()):
                    result["status"] = {"check": "readonly_compatible", "stage": "staged", "install": "fresh_install_verified"}[operation]
            except (Exception, KeyboardInterrupt) as caught:
                result["after_error"] = str(caught) if isinstance(caught, Hold) else type(caught).__name__
        result["requires_root_reconciliation"] = attempted and result["status"] == "held"
        save(state, operation + ".final.json", result)
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("check", "stage", "install"))
    parser.add_argument("--state-dir", type=Path, required=True, help="absolute new private host directory for check; same directory for stage/install; parent must exist")
    args = parser.parse_args(argv)
    old_umask = os.umask(0o077)
    try:
        result = execute(args.operation, args.state_dir)
    except (Exception, KeyboardInterrupt) as error:
        result = dict(status="held", error=str(error) if isinstance(error, Hold) else type(error).__name__,
                      retry_allowed=False, production_ready=False)
    finally:
        os.umask(old_umask)
    print(json.dumps(result, sort_keys=True))
    return 0 if result["status"] in ("readonly_compatible", "staged", "fresh_install_verified") else 1


if __name__ == "__main__":
    raise SystemExit(main())
