#!/usr/bin/env python3
"""Bounded phone-files protocol qualification; stdlib only, no shell or device control.

Only helpers pinned by both expected SHA-256 values execute. All request paths and
fixture writes stay in one owned mkdtemp. JSON on stdout contains measurements and
digests, never helper stdout/stderr, payloads, environment values or channel keys.
"""

import argparse
import contextlib
import datetime
import errno
import hashlib
import json
import math
import os
from pathlib import Path
import platform
import re
import resource
import secrets
import selectors
import signal
import socket
import stat
import statistics
import struct
import subprocess
import sys
import tempfile
import threading
import time

MIB = 1024 * 1024
CHUNK = 32 * 1024
MAX_CAPTURE = 64 * 1024
COUNTS = {"cold_spawn_cd": 20, "small_read": 100, "small_write": 100,
          "read_1mib_hash_page": 10, "upload_1mib": 10, "download_1mib": 10}
ERRORS = {"not_found", "permission_denied", "wrong_file_type", "invalid_utf8",
          "invalid_offset", "too_large", "changed", "context_missing",
          "context_ambiguous", "busy", "expired", "metadata_unsupported",
          "committed_durability_unknown", "io"}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def boot_ms():
    # The Rust helper uses CLOCK_BOOTTIME, including suspend. MONOTONIC is not equivalent.
    return time.clock_gettime_ns(getattr(time, "CLOCK_BOOTTIME", 7)) // 1_000_000


def issue(exc):
    # Exception messages can contain raw helper output or user paths. Do not serialize them.
    return {"type": type(exc).__name__, "errno": getattr(exc, "errno", None)}


class CheckError(Exception):
    pass


def require(condition, code):
    if not condition:
        raise CheckError(code)


class PinnedHelper:
    def __init__(self, path, expected):
        require(re.fullmatch(r"[0-9a-f]{64}", expected) is not None, "expected_sha256_format")
        self.path = Path(path).resolve(strict=True)
        self.fd = os.open(self.path, os.O_RDONLY | os.O_CLOEXEC | os.O_NOFOLLOW)
        try:
            self.identity = os.fstat(self.fd)
            require(stat.S_ISREG(self.identity.st_mode), "helper_not_regular")
            require(0 < self.identity.st_size <= 64 * MIB, "helper_size_limit")
            require(os.access(self.path, os.X_OK), "helper_not_executable")
            digest = hashlib.sha256()
            while True:
                block = os.read(self.fd, 128 * 1024)
                if not block:
                    break
                digest.update(block)
            self.digest = digest.hexdigest()
            require(self.digest == expected, "helper_hash_mismatch")
            self.check_identity()
        except BaseException:
            os.close(self.fd)
            raise

    def check_identity(self):
        current = os.fstat(self.fd)
        fields = ("st_dev", "st_ino", "st_size", "st_mtime_ns", "st_ctime_ns")
        require(all(getattr(current, k) == getattr(self.identity, k) for k in fields), "helper_changed")

    def close(self):
        os.close(self.fd)

    def metadata(self):
        return {"sha256": self.digest, "bytes": self.identity.st_size,
                "exec_via_pinned_fd": True}


class Fixture:
    """Flat, descriptor-relative cleanup: no recursive deletion or link traversal."""
    def __init__(self, parent):
        self.parent = Path(parent).resolve(strict=True)
        require(self.parent.is_dir(), "fixture_parent_not_directory")
        require(len(os.fsencode(self.parent)) < 1800, "fixture_parent_too_long")
        self.parent_fd = os.open(self.parent, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        self.path = None
        self.fd = None
        try:
            self.path = Path(tempfile.mkdtemp(prefix="rc-native-qa-", dir=self.parent))
            self.fd = os.open(self.path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
            self.identity = os.fstat(self.fd)
            self.check_identity()
        except BaseException:
            if self.fd is not None:
                os.close(self.fd)
            if self.path is not None:
                os.rmdir(self.path.name, dir_fd=self.parent_fd)
            os.close(self.parent_fd)
            raise

    def check_identity(self):
        now = os.stat(self.path, follow_symlinks=False)
        require((now.st_dev, now.st_ino) == (self.identity.st_dev, self.identity.st_ino), "fixture_moved")
        require(stat.S_ISDIR(now.st_mode), "fixture_not_directory")

    def file(self, name):
        require(re.fullmatch(r"(?:baseline|candidate)\.[a-z0-9_.-]+", name) is not None, "fixture_name")
        self.check_identity()
        return self.path / name

    def validate_request(self, request):
        self.check_identity()
        if request["op"] == "cd":
            require(request["path"] == "." and request["cwd"] == str(self.path), "cd_outside_fixture")
        else:
            require(request["op"] in {"read", "write", "patch", "transfer"}, "operation_not_scoped")
            path = Path(request["path"])
            require(path == self.file(path.name), "request_outside_fixture")

    def put(self, name, data):
        require(len(data) <= MIB, "fixture_size_limit")
        self.file(name)
        fd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600, dir_fd=self.fd)
        with os.fdopen(fd, "wb") as stream:
            info = os.fstat(stream.fileno())
            require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "fixture_write_type")
            stream.truncate(0)
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())

    def get(self, name):
        self.file(name)
        fd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=self.fd)
        with os.fdopen(fd, "rb") as stream:
            require(stat.S_ISREG(os.fstat(stream.fileno()).st_mode), "fixture_not_regular")
            data = stream.read(MIB + 1)
        require(len(data) <= MIB, "fixture_over_size")
        return data

    def metadata(self, name):
        self.file(name)
        value = os.stat(name, dir_fd=self.fd, follow_symlinks=False)
        return {"mode": stat.S_IMODE(value.st_mode), "uid": value.st_uid, "gid": value.st_gid}

    def chmod(self, name, mode):
        self.file(name)
        fd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=self.fd)
        try:
            require(stat.S_ISREG(os.fstat(fd).st_mode), "fixture_chmod_type")
            os.fchmod(fd, mode)
        finally:
            os.close(fd)

    def probe_mode(self, role, mode):
        # Downloads can ignore chmod while briefly synthesizing a different ctime.
        # Calibrate on a separate owned file, never on a pending write's target.
        name = role + ".permission-probe"
        self.put(name, b"owned permission capability probe\n")
        error = None
        try:
            self.chmod(name, mode)
        except OSError as exc:
            if exc.errno not in (errno.EPERM, errno.EOPNOTSUPP, errno.ENOSYS):
                raise
            error = issue(exc)
        observed = self.metadata(name)
        return {"role": role, "requested_mode": mode, "observed": observed,
                "chmod_error": error, "separate_probe_file": True,
                "requested_mode_applied": error is None and observed["mode"] == mode}

    def entries(self):
        # A retained/duplicated directory descriptor can share a consumed readdir cursor.
        # Android Downloads returned an empty retained-fd scan while a fresh open saw the
        # owned files. Open '.' relative to the pinned fixture, not its replaceable path,
        # for an independent cursor on every stage/readiness/cleanup scan. dup() is not enough.
        fd = os.open(".", os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC,
                     dir_fd=self.fd)
        try:
            current = os.fstat(fd)
            require((current.st_dev, current.st_ino) == (self.identity.st_dev, self.identity.st_ino),
                    "enumeration_identity_changed")
            return os.listdir(fd)
        finally:
            os.close(fd)

    def stages(self):
        return [n for n in self.entries() if re.fullmatch(r"\.rc-file-[0-9a-f]{16}", n)]

    def backend(self):
        result = {"directory_mode": stat.S_IMODE(self.identity.st_mode),
                  "directory_uid": self.identity.st_uid}
        try:
            fd = os.open(".", os.O_WRONLY | os.O_TMPFILE, 0o600, dir_fd=self.fd)
            os.close(fd)
            result["python_o_tmpfile"] = "supported"
        except (OSError, AttributeError) as exc:
            result.update(python_o_tmpfile="unavailable", probe_error=issue(exc))
        return result

    def cleanup(self):
        errors = []
        removed = 0
        try:
            for name in self.entries():
                # Unlink the entry itself, including a symlink; never descend into directories.
                try:
                    info = os.stat(name, dir_fd=self.fd, follow_symlinks=False)
                    require(not stat.S_ISDIR(info.st_mode), "unexpected_fixture_directory")
                    os.unlink(name, dir_fd=self.fd)
                    removed += 1
                except Exception as exc:
                    errors.append({"code": str(exc) if isinstance(exc, CheckError) else "cleanup_entry", **issue(exc)})
            # Do not remove a replacement installed under our former directory name.
            current = os.stat(self.path.name, dir_fd=self.parent_fd, follow_symlinks=False)
            require((current.st_dev, current.st_ino) == (self.identity.st_dev, self.identity.st_ino), "cleanup_identity_changed")
            os.rmdir(self.path.name, dir_fd=self.parent_fd)
        except Exception as exc:
            errors.append({"code": str(exc) if isinstance(exc, CheckError) else "cleanup_root", **issue(exc)})
        finally:
            os.close(self.fd)
            os.close(self.parent_fd)
        return {"status": "ok" if not errors else "failed", "unlinked_entries": removed, "errors": errors}


class BinaryExchange:
    """One short-lived listener, 127.0.0.1 only, bounded native framing (not HTTP)."""
    def __init__(self, kind, data, fixture, timeout, corrupt=False, approve=True):
        self.kind, self.data, self.fixture = kind, data, fixture
        self.timeout, self.corrupt, self.approve = timeout, corrupt, approve
        self.key = secrets.token_hex(32)
        self.listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.listener.bind(("127.0.0.1", 0))
        self.listener.listen(1)
        self.listener.settimeout(0.1)
        self.port = self.listener.getsockname()[1]
        self.stop = threading.Event()
        self.connection = None
        self.errors = []
        self.observed = {}
        self.thread = threading.Thread(target=self.serve, daemon=True)
        self.closed = False
        self.end = time.monotonic() + timeout

    def start(self):
        self.thread.start()

    def remaining(self):
        require(not self.stop.is_set(), "wire_cancelled")
        left = self.end - time.monotonic()
        require(left > 0, "wire_deadline")
        self.connection.settimeout(left)

    def receive(self, size):
        data = bytearray()
        while len(data) < size:
            self.remaining()
            block = self.connection.recv(size - len(data))
            require(bool(block), "wire_eof")
            data.extend(block)
        return bytes(data)

    def send(self, data):
        self.remaining()
        self.connection.sendall(data)

    def serve(self):
        try:
            while not self.stop.is_set() and time.monotonic() < self.end:
                try:
                    self.connection, peer = self.listener.accept()
                    require(peer[0] == "127.0.0.1", "wire_peer")
                    break
                except socket.timeout:
                    continue
            require(self.connection is not None, "wire_no_connection")
            require(secrets.compare_digest(self.receive(64), self.key.encode("ascii")), "wire_key")
            self.send(b"\x01")
            if self.kind == "upload":
                for offset in range(0, len(self.data), CHUNK):
                    chunk = self.data[offset:offset + CHUNK]
                    self.send(struct.pack("!I", len(chunk)) + chunk)
                digest = bytes(32) if self.corrupt else hashlib.sha256(self.data).digest()
                self.send(bytes(4) + digest)
                if self.corrupt:
                    return  # Deliberate negative transaction; no commit permission is sent.
                require(self.receive(1) == b"\x02", "wire_commit_request")
                self.observed["stage_at_ready"] = "named" if self.fixture.stages() else "anonymous_or_unobserved"
                self.observed["bytes"] = len(self.data)
                self.send(b"\x01" if self.approve else b"\x00")
            else:
                data = bytearray()
                while True:
                    size = struct.unpack("!I", self.receive(4))[0]
                    if size == 0:
                        break
                    require(size <= CHUNK and len(data) + size <= len(self.data), "wire_size")
                    data.extend(self.receive(size))
                digest = self.receive(32)
                require(secrets.compare_digest(digest, hashlib.sha256(data).digest()), "wire_digest")
                require(data == self.data, "wire_bytes")
                self.observed.update(bytes=len(data), sha256=sha(data))
        except Exception as exc:
            self.errors.append(str(exc) if isinstance(exc, CheckError) else type(exc).__name__)
        finally:
            if self.connection is not None:
                self.connection.close()

    def close(self):
        if self.closed:
            return
        self.closed = True
        if self.thread.ident is not None:
            # A successful helper may exit just before the reader consumes the final digest.
            self.thread.join(timeout=0.2)
        self.stop.set()
        if self.connection is not None:
            with contextlib.suppress(OSError):
                self.connection.shutdown(socket.SHUT_RDWR)
        if self.thread.ident is not None:
            self.thread.join(timeout=0.5)
        self.listener.close()
        require(not self.thread.is_alive(), "wire_thread_not_reaped")


def invoke(helper, request, fixture, timeout, exchange=None):
    fixture.validate_request(request)
    helper.check_identity()
    payload = json.dumps({"uid": os.getuid(), "deadline": boot_ms() + int(timeout * 1000),
                          "file": request}, ensure_ascii=True).encode("ascii")
    require(len(payload) <= 256 * 1024, "request_size")
    before = resource.getrusage(resource.RUSAGE_CHILDREN)
    started = time.perf_counter_ns()
    result = {"started_monotonic_ns": started, "returncode": None, "transport_failures": []}
    captured = {"stdout": bytearray(), "stderr": bytearray()}
    proc = None
    try:
        if exchange:
            exchange.start()
        # No inherited LD_LIBRARY_PATH/LD_PRELOAD or other environment secrets reach Android ELF.
        # The descriptor pins the verified inode even if a helper path is replaced concurrently.
        proc = subprocess.Popen([str(helper.path)], executable=f"/proc/self/fd/{helper.fd}",
                                pass_fds=(helper.fd,), cwd=fixture.path,
                                env={"LANG": "C", "LC_ALL": "C"},
                                stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        with selectors.DefaultSelector() as selector:
            for stream, label in [(proc.stdin, "stdin"), (proc.stdout, "stdout"), (proc.stderr, "stderr")]:
                os.set_blocking(stream.fileno(), False)
                selector.register(stream, selectors.EVENT_WRITE if label == "stdin" else selectors.EVENT_READ, label)
            sent = 0
            end = time.monotonic() + timeout
            while selector.get_map():
                left = end - time.monotonic()
                require(left > 0, "helper_timeout")
                for key, _ in selector.select(left):
                    stream, label = key.fileobj, key.data
                    if label == "stdin":
                        sent += os.write(stream.fileno(), payload[sent:])
                        if sent == len(payload):
                            selector.unregister(stream)
                            stream.close()
                    else:
                        block = os.read(stream.fileno(), 8192)
                        if not block:
                            selector.unregister(stream)
                            stream.close()
                        else:
                            captured[label].extend(block)
                            require(len(captured[label]) <= MAX_CAPTURE, "helper_output_limit")
            proc.wait(timeout=max(0.001, end - time.monotonic()))
    except Exception as exc:
        result["transport_failures"].append(str(exc) if isinstance(exc, CheckError) else type(exc).__name__)
    finally:
        if proc is not None:
            if proc.poll() is None:
                proc.kill()
            proc.wait()
            result["returncode"] = proc.returncode
            for stream in (proc.stdin, proc.stdout, proc.stderr):
                if not stream.closed:
                    stream.close()
        result["wall_ns"] = time.perf_counter_ns() - started
        after = resource.getrusage(resource.RUSAGE_CHILDREN)
        result["child_user_s"] = after.ru_utime - before.ru_utime
        result["child_system_s"] = after.ru_stime - before.ru_stime
        if exchange:
            exchange.close()
            result["transport_failures"].extend(exchange.errors)
            result["wire"] = exchange.observed
    result.update({name + "_bytes": len(data) for name, data in captured.items()})
    result.update({name + "_sha256": sha(data) for name, data in captured.items()})
    reply = None
    try:
        reply = json.loads(captured["stdout"])
        require(isinstance(reply, dict), "reply_not_object")
    except (ValueError, CheckError):
        result["transport_failures"].append("invalid_json_reply")
    # Only recognized vocabulary is emitted. Unexpected response text remains a digest.
    if isinstance(reply, dict):
        result["reply"] = {"status": reply.get("status") if reply.get("status") in ("ok", "error") else "unknown",
                           "error": reply.get("error") if isinstance(reply.get("error"), str) and reply["error"] in ERRORS else None}
    return result, reply


class Run:
    def __init__(self, args, helpers, fixture, report):
        self.args, self.helpers, self.fixture, self.report = args, helpers, fixture, report
        self.rows = report["samples"]

    def skip(self, role, workload, iteration, reason, phase="functional"):
        self.rows.append(dict(role=role, workload=workload, iteration=iteration, phase=phase,
                              status="skip", reason=reason))

    def call(self, role, workload, iteration, request, *, phase="functional", data=None,
             expected_error=None, disk=None, mode=None, corrupt=False, approve=True, page=None):
        op = request.get("kind", request["op"])
        if role == "baseline" and request["op"] in self.args.baseline_unsupported:
            self.skip(role, workload, iteration, "operator_declared_unsupported_" + request["op"], phase)
            return
        row = dict(role=role, workload=workload, iteration=iteration, phase=phase,
                   sequence=len(self.rows), operation=op, status="fail", failures=[])
        self.rows.append(row)
        exchange = None
        stages_before = set(self.fixture.stages())
        row["preexisting_stage_count"] = len(stages_before)
        try:
            if request["op"] == "transfer":
                exchange = BinaryExchange(op, data, self.fixture, self.args.timeout, corrupt, approve)
                request = dict(request, channel={"port": exchange.port, "key": exchange.key},
                               id=secrets.token_hex(32))
            observed, reply = invoke(self.helpers[role], request, self.fixture, self.args.timeout, exchange)
            row.update(observed)
            row["failures"].extend(observed["transport_failures"])
            if observed["returncode"] != 0:
                row["failures"].append("nonzero_exit")
            if not isinstance(reply, dict):
                reply = {}
            allowed = {"uid", "op", "status"} | ({"error"} if expected_error else {
                "cd": {"cwd"}, "read": {"text", "sha256", "next_offset"},
                "write": {"sha256"}, "patch": {"sha256"},
                "transfer": {"sha256", "transfer_id", "bytes", "name"},
            }[request["op"]])
            checks = {"uid": type(reply.get("uid")) is int and reply["uid"] == os.getuid(),
                      "reply_fields": not (set(reply) - allowed), "operation": reply.get("op") == op,
                      "status": reply.get("status") == ("error" if expected_error else "ok"),
                      "error": reply.get("error") == expected_error}
            if not expected_error:
                if request["op"] == "cd":
                    checks["physical_cwd"] = reply.get("cwd") == str(self.fixture.path)
                else:
                    checks["sha256"] = reply.get("sha256") == sha(data)
                if request["op"] == "read":
                    limit = request.get("limit", 8192)
                    checks["text_bytes"] = reply.get("text") == data[:limit].decode("utf-8")
                    checks["next_offset"] = reply.get("next_offset") == page
                if request["op"] == "transfer":
                    checks.update(transfer_id=reply.get("transfer_id") == request["id"],
                                  transfer_bytes=reply.get("bytes") == len(data),
                                  transfer_name=reply.get("name") == Path(request["path"]).name)
            else:
                checks["error_has_no_success_fields"] = not any(k in reply for k in (
                    "sha256", "text", "bytes", "name", "transfer_id", "cwd", "entries", "next_offset"))
            if disk:
                name, wanted = disk
                actual = self.fixture.get(name)
                checks["disk_bytes"] = actual == wanted
                row["expected_disk_sha256"], row["observed_disk_sha256"] = sha(wanted), sha(actual)
                if mode is not None:
                    current = self.fixture.metadata(name)
                    checks["metadata_preserved"] = current == mode
                    row["observed_metadata"] = current
            row["checks"] = checks
            row["failures"].extend(key for key, passed in checks.items() if not passed)
            row["status"] = "fail" if row["failures"] else "pass"
        except Exception as exc:
            row["failures"].append(str(exc) if isinstance(exc, CheckError) else type(exc).__name__)
            row["exception"] = issue(exc)
        except BaseException as exc:
            row["failures"].append(type(exc).__name__)
            raise
        finally:
            if exchange:
                try:
                    exchange.close()
                except Exception as exc:
                    row["status"] = "fail"
                    row["failures"].append(str(exc) if isinstance(exc, CheckError) else type(exc).__name__)
            try:
                leaked = set(self.fixture.stages()) - stages_before
                row.setdefault("checks", {})["no_staging_leak"] = not leaked
                row["staging_artifacts_after_exit"] = len(leaked)
                if leaked:
                    row["status"] = "fail"
                    row["failures"].append("staging_leak")
                # Reaped helper, owned flat directory only. Preserve failure evidence as counts;
                # release leaked stages so baseline failures cannot contaminate candidate samples
                # or accumulate 1 MiB per failed transfer during the remaining fixed workload.
                for name in leaked:
                    os.unlink(name, dir_fd=self.fixture.fd)
                row["staging_artifacts_cleaned"] = len(leaked)
            except Exception as exc:
                row["status"] = "fail"
                row["failures"].append("staging_cleanup_failed")
                row["staging_cleanup_exception"] = issue(exc)

    def path(self, role, suffix):
        return str(self.fixture.file(role + "." + suffix))

    def functional(self, role):
        original = "alpha α\nunique-marker\nomega\n".encode()
        replaced = "start\nunique-marker\nend שלום\n".encode()
        patched = replaced.replace(b"unique-marker", b"new value")
        name = role + ".functional.txt"
        path = self.path(role, "functional.txt")
        self.call(role, "create", 0, dict(op="write", path=path, text=original.decode(), expected_sha256="missing"),
                  data=original, disk=(name, original))
        # Restore fixtures outside timed calls: one failed operation cannot invalidate later cases.
        self.fixture.put(name, original)
        self.call(role, "read", 0, dict(op="read", path=path), data=original)
        self.call(role, "create_existing_refusal", 0,
                  dict(op="write", path=path, text="not published", expected_sha256="missing"),
                  expected_error="changed", disk=(name, original))
        self.fixture.put(name, original)
        self.call(role, "stale_guard_refusal", 0,
                  dict(op="write", path=path, text="not published", expected_sha256="0" * 64),
                  expected_error="changed", disk=(name, original))
        self.fixture.put(name, original)
        probe = self.fixture.probe_mode(role, 0o640)
        self.report.setdefault("permission_probes", []).append(probe)
        if probe["requested_mode_applied"]:
            self.fixture.chmod(name, 0o640)
        mode = self.fixture.metadata(name)  # Downloads may synthesize/ignore POSIX permission bits.
        self.call(role, "guarded_replace", 0,
                  dict(op="write", path=path, text=replaced.decode(), expected_sha256=sha(original)),
                  data=replaced, disk=(name, replaced), mode=mode)
        self.fixture.put(name, replaced)
        mode = self.fixture.metadata(name)
        self.call(role, "patch", 0,
                  dict(op="patch", path=path, old_text="unique-marker", new_text="new value", expected_sha256=sha(replaced)),
                  data=patched, disk=(name, patched), mode=mode)
        self.fixture.put(name, replaced)
        self.call(role, "patch_missing_context", 0,
                  dict(op="patch", path=path, old_text="not present", new_text="new value", expected_sha256=sha(replaced)),
                  expected_error="context_missing", disk=(name, replaced))
        self.symlink_cases(role, original)
        self.binary_cases(role)

    def symlink_cases(self, role, original):
        victim, link = role + ".victim.txt", role + ".link.txt"
        self.fixture.put(victim, original)
        self.fixture.file(link)
        try:
            os.symlink(victim, link, dir_fd=self.fixture.fd)  # Relative link points only inside this fixture.
        except OSError as exc:
            if exc.errno not in (errno.EPERM, errno.EOPNOTSUPP, errno.ENOSYS):
                raise
            for op in ("read", "write", "patch"):
                self.skip(role, "symlink_" + op, 0, "fixture_symlink_unavailable_errno_" + str(exc.errno))
            return
        for request in [dict(op="read"), dict(op="write", text="not published", expected_sha256=sha(original)),
                        dict(op="patch", old_text="alpha", new_text="not published", expected_sha256=sha(original))]:
            self.call(role, "symlink_" + request["op"], 0, dict(request, path=self.path(role, "link.txt")),
                      expected_error="wrong_file_type", disk=(victim, original))

    def binary_cases(self, role):
        initial, new = b"original\x00\xff", b"replacement\x00\xfe\x80"
        name, path = role + ".binary.bin", self.path(role, "binary.bin")
        self.call(role, "binary_create", 0, dict(op="transfer", kind="upload", path=path, expected_sha256="missing"),
                  data=initial, disk=(name, initial))
        for label, corrupt, approve, error in [("binary_replace", False, True, None),
                                              ("binary_corrupt_refusal", True, True, "changed"),
                                              ("binary_commit_refusal", False, False, "expired")]:
            self.fixture.put(name, initial)
            mode = self.fixture.metadata(name)
            self.call(role, label, 0, dict(op="transfer", kind="upload", path=path, expected_sha256=sha(initial)),
                      data=new, disk=(name, initial if error else new), mode=mode,
                      corrupt=corrupt, approve=approve, expected_error=error)
        self.fixture.put(name, new)
        self.call(role, "binary_download", 0, dict(op="transfer", kind="download", path=path), data=new)

    def paired(self, workload, count, operation):
        for index in range(count):
            order = ("baseline", "candidate") if index % 2 == 0 else ("candidate", "baseline")
            for role in order:
                operation(role, index)

    def benchmark(self):
        self.paired("cold_spawn_cd", 20, lambda role, i: self.call(role, "cold_spawn_cd", i,
                    dict(op="cd", cwd=str(self.fixture.path), path="."), phase="benchmark"))
        small = payload(self.args.seed, "small", 1024, text=True)
        large_text = payload(self.args.seed, "hash", MIB, text=True)
        binary = payload(self.args.seed, "binary", MIB)
        replacement = payload(self.args.seed, "replacement", MIB)
        self.report["payloads"] = {name: {"bytes": len(data), "sha256": sha(data)} for name, data in
                                   [("small", small), ("hash", large_text), ("binary", binary), ("replacement", replacement)]}
        for role in self.helpers:
            for suffix, data in [("small.txt", small), ("hash.txt", large_text), ("download.bin", binary)]:
                self.fixture.put(role + "." + suffix, data)
        self.paired("small_read", 100, lambda role, i: self.call(role, "small_read", i,
                    dict(op="read", path=self.path(role, "small.txt")), data=small, phase="benchmark"))

        def write(role, index):
            name = role + ".write.txt"
            self.fixture.put(name, small)
            new = payload(self.args.seed, "write-" + str(index), 1024, text=True)
            self.call(role, "small_write", index,
                      dict(op="write", path=self.path(role, "write.txt"), text=new.decode(), expected_sha256=sha(small)),
                      data=new, disk=(name, new), phase="benchmark")
        self.paired("small_write", 100, write)
        self.paired("read_1mib_hash_page", 10, lambda role, i: self.call(role, "read_1mib_hash_page", i,
                    dict(op="read", path=self.path(role, "hash.txt"), limit=4096),
                    data=large_text, page=4096, phase="benchmark"))

        def upload(role, index):
            name = role + ".upload.bin"
            self.fixture.put(name, binary)
            self.call(role, "upload_1mib", index,
                      dict(op="transfer", kind="upload", path=self.path(role, "upload.bin"), expected_sha256=sha(binary)),
                      data=replacement, disk=(name, replacement), phase="benchmark")
        self.paired("upload_1mib", 10, upload)
        self.paired("download_1mib", 10, lambda role, i: self.call(role, "download_1mib", i,
                    dict(op="transfer", kind="download", path=self.path(role, "download.bin")),
                    data=binary, phase="benchmark"))


def payload(seed, label, size, text=False):
    # Reproducible without relying on Python's PRNG algorithm/version.
    block = hashlib.sha256((str(seed) + ":" + label).encode("ascii")).digest()
    if text:
        block = block.hex().encode("ascii")
    return (block * ((size + len(block) - 1) // len(block)))[:size]


def distribution(values):
    if not values:
        return {"n": 0, "median": None, "p95_nearest_rank": None}
    ordered = sorted(values)
    return {"n": len(values), "median": statistics.median(values),
            "p95_nearest_rank": ordered[math.ceil(0.95 * len(ordered)) - 1]}


def summarize(rows):
    summaries, pairs = {}, {}
    for workload in COUNTS:
        for role in ("baseline", "candidate"):
            samples = [s for s in rows if s["phase"] == "benchmark" and s["workload"] == workload and s["role"] == role]
            passed = [s for s in samples if s["status"] == "pass"]
            summaries[role + ":" + workload] = {
                "planned": COUNTS[workload], "observed": len(samples),
                "failed": sum(s["status"] == "fail" for s in samples),
                "skipped": sum(s["status"] == "skip" for s in samples),
                "wall_ns_success_only": distribution([s["wall_ns"] for s in passed]),
                "child_cpu_s_success_only": distribution([s["child_user_s"] + s["child_system_s"] for s in passed])}
        indexed = {(s["role"], s["iteration"]): s for s in rows if
                   s["phase"] == "benchmark" and s["workload"] == workload and s["status"] == "pass"}
        complete = [(indexed[("baseline", i)], indexed[("candidate", i)]) for i in range(COUNTS[workload])
                    if ("baseline", i) in indexed and ("candidate", i) in indexed]
        pairs[workload] = {"complete_pairs": len(complete), "planned_pairs": COUNTS[workload],
                           "candidate_minus_baseline_wall_ns": distribution([c["wall_ns"] - b["wall_ns"] for b, c in complete])}
    return summaries, pairs


def parser():
    p = argparse.ArgumentParser(description=__doc__)
    for name in ("baseline", "candidate", "baseline-sha256", "candidate-sha256", "fixture-parent"):
        p.add_argument("--" + name, required=True)
    p.add_argument("--mode", choices=("root", "termux", "host"), required=True)
    p.add_argument("--backend", choices=("posix", "downloads"), required=True,
                   help="Operator's backing-store label; never inferred from directory spelling")
    p.add_argument("--baseline-unsupported", action="append", choices=("cd", "transfer"), default=[],
                   help="Only for operations known absent in the installed baseline; explicit incomplete result")
    p.add_argument("--seed", type=int, default=20261124)
    p.add_argument("--timeout", type=float, default=15.0)
    p.add_argument("--refresh-hz", type=float, default=None, help="Optional operator measurement; not queried")
    p.add_argument("--thermal-before", choices=("none", "light", "moderate", "severe", "critical", "emergency", "shutdown"))
    return p


def main(argv=None):
    args = parser().parse_args(argv)
    started = time.perf_counter_ns()
    report = {"schema": "control-native-files-qa-v1", "protocol": "phone-files HelperRequest + binary framing; no wire version negotiation",
              "created_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
              "scope": "helper_only_not_app_performance", "mode": args.mode, "uid": os.getuid(), "euid": os.geteuid(),
              "backend_operator_label": args.backend, "seed": args.seed, "samples": [], "failures": [],
              "host": {"system": platform.system(), "release": platform.release(), "machine": platform.machine(),
                       "python": platform.python_version()},
              "operator_metadata": {"refresh_hz": args.refresh_hz if args.refresh_hz is None or math.isfinite(args.refresh_hz) else None,
                                    "thermal_before": args.thermal_before,
                                    "thermal_after": None},
              "baseline_unsupported_declared": args.baseline_unsupported,
              "workload": {"counts_per_helper": COUNTS, "max_file_bytes": MIB, "wire_chunk_bytes": CHUNK,
                           "timeout_s": args.timeout if math.isfinite(args.timeout) else None,
                           "order": "AB then BA, alternating by index within each workload",
                           "new_process_each_request": True, "cache_control": "none",
                           "fixture_setup_fsync": True, "child_environment_keys": ["LANG", "LC_ALL"]},
              "cleanup": {"status": "not_created"}, "timing_acceptance_budget": None}
    helpers, fixture = {}, None
    previous_handlers = {}
    try:
        require(os.getuid() == os.geteuid(), "mixed_real_effective_uid")
        require(args.mode != "root" or os.getuid() == 0, "root_mode_requires_uid_zero")
        require(args.mode != "termux" or os.getuid() >= 10000, "termux_mode_requires_app_uid")
        require(1 <= args.timeout <= 60 and math.isfinite(args.timeout), "timeout_range")
        require(args.refresh_hz is None or 1 <= args.refresh_hz <= 1000, "refresh_range")
        boot_ms()
        for role in ("baseline", "candidate"):
            helpers[role] = PinnedHelper(getattr(args, role), getattr(args, role + "_sha256"))
        report["helpers"] = {role: helper.metadata() for role, helper in helpers.items()}
        report["comparison"] = "same_binary_smoke" if helpers["baseline"].digest == helpers["candidate"].digest else "paired_binaries"
        # Both hashes have matched before the first filesystem mutation or child execution.
        def interrupt(_signum, _frame):
            raise KeyboardInterrupt()
        for sig in (signal.SIGINT, signal.SIGTERM):
            previous_handlers[sig] = signal.signal(sig, interrupt)
        fixture = Fixture(args.fixture_parent)
        report["fixture"] = {"basename": fixture.path.name, "parent_path_sha256": sha(os.fsencode(fixture.parent)),
                             "backend_probe": fixture.backend()}
        run = Run(args, helpers, fixture, report)
        for role in helpers:
            run.functional(role)
        run.benchmark()
    except BaseException as exc:
        report["failures"].append({"code": str(exc) if isinstance(exc, CheckError) else type(exc).__name__, **issue(exc)})
    finally:
        # A handled interrupt still reaps the active helper before owned fixture cleanup.
        for sig in previous_handlers:
            signal.signal(sig, signal.SIG_IGN)
        if fixture is not None:
            report["cleanup"] = fixture.cleanup()
        for helper in helpers.values():
            helper.close()
        for sig, handler in previous_handlers.items():
            signal.signal(sig, handler)
    report["summary"], report["paired_summary"] = summarize(report["samples"])
    report["counts"] = {state: sum(row["status"] == state for row in report["samples"]) for state in ("pass", "fail", "skip")}
    incomplete = any(summary["observed"] != summary["planned"] for summary in report["summary"].values())
    failed = bool(report["failures"] or report["counts"]["fail"] or report["cleanup"]["status"] == "failed")
    code = 1 if failed else 2 if incomplete or report["counts"]["skip"] else 0
    report["result"] = {"exit_code": code, "functional_outcome": "failed" if failed else "incomplete" if code else "checks_passed",
                        "performance_verdict": "not_assessed"}
    report["harness_elapsed_ns"] = time.perf_counter_ns() - started
    json.dump(report, sys.stdout, indent=2, sort_keys=True, allow_nan=False)
    sys.stdout.write("\n")
    return code


if __name__ == "__main__":
    sys.exit(main())
