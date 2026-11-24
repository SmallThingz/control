#!/usr/bin/env python3
"""Root-only campaign2 stdout retention/transfer. No experiment acceptance.

Only prepare is offline. put/reconcile are separate, explicit one-shot commands.
No response bodies, exception messages or authorization values are logged.
"""
import argparse
from contextlib import contextmanager
import gzip
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import ssl
import stat
import sys

ORIGIN = "https://marble-yarn-photograph-sorry.trycloudflare.com"
HOST = "marble-yarn-photograph-sorry.trycloudflare.com"
AUTH_FILE = "/data/local/tmp/control-qa-transfer-auth-20261124"
OWNER = 0
MAX_BYTES = 64 * 1024 * 1024
BLOCK = 64 * 1024
IDLE_SECONDS = 30
FLAGS = os.O_NOFOLLOW | os.O_CLOEXEC | os.O_NONBLOCK
SCHEMA = "control-campaign2-artifact-v1"
SHA = re.compile(r"[0-9a-f]{64}", re.ASCII)


class Refused(Exception):
    """Only fixed, non-sensitive error codes may be attached."""


def need(condition, code):
    if not condition:
        raise Refused(code)


def strict_json(data):
    def pairs(items):
        result = {}
        for key, value in items:
            need(key not in result, "duplicate_json_key")
            result[key] = value
        return result
    try:
        return json.loads(data, object_pairs_hook=pairs,
                          parse_constant=lambda _: need(False, "nonfinite_json"))
    except (ValueError, UnicodeError, RecursionError):
        raise Refused("invalid_json") from None


def slot_name(slot):
    need(isinstance(slot, str) and re.fullmatch(r"(?:0[0-9]|1[01])", slot), "slot_required_00_to_11")
    return "control-perf-campaign2-" + slot + ".txt.gz"


def fingerprint(s):
    return (s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns, s.st_ctime_ns, s.st_mode, s.st_nlink)


@contextmanager
def directory(path):
    # Reject symlinks in every component, including ancestors of auth/spool.
    path = Path(path)
    need(path.is_absolute() and ".." not in path.parts, "absolute_directory_required")
    fd = os.open("/", os.O_RDONLY | os.O_DIRECTORY | FLAGS)
    try:
        for part in path.parts[1:]:
            child = os.open(part, os.O_RDONLY | os.O_DIRECTORY | FLAGS, dir_fd=fd)
            os.close(fd)
            fd = child
        yield fd
    finally:
        os.close(fd)


def private_directory(fd):
    s = os.fstat(fd)
    need(s.st_uid == OWNER and stat.S_IMODE(s.st_mode) == 0o700, "private_directory_required")


@contextmanager
def read_file(dirfd, name, mode=None):
    fd = os.open(name, os.O_RDONLY | FLAGS, dir_fd=dirfd)
    with os.fdopen(fd, "rb") as stream:
        s = os.fstat(fd)
        need(stat.S_ISREG(s.st_mode) and s.st_uid == OWNER and s.st_nlink == 1
             and stat.S_IMODE(s.st_mode) in ((mode,) if mode else (0o400, 0o600)),
             "private_regular_file_required")
        yield stream
        need(fingerprint(s) == fingerprint(os.fstat(fd)), "input_changed")


@contextmanager
def create_file(dirfd, name):
    fd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | FLAGS, 0o600, dir_fd=dirfd)
    # Persist reservation first. Interrupted files stay in place and block replay.
    with os.fdopen(fd, "wb") as stream:
        os.fsync(dirfd)
        yield stream
        stream.flush()
        os.fchmod(fd, 0o400)
        os.fsync(fd)
    os.fsync(dirfd)


def save(dirfd, name, value):
    with create_file(dirfd, name) as stream:
        stream.write((json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False) + "\n").encode("ascii"))


def load(dirfd, name, mode=None):
    with read_file(dirfd, name, mode) as stream:
        data = stream.read(256 * 1024 + 1)
        need(len(data) <= 256 * 1024, "metadata_too_large")
    result = strict_json(data)
    need(type(result) is dict, "metadata_object_required")
    return result, hashlib.sha256(data).hexdigest()


def digest(stream):
    hasher, count = hashlib.sha256(), 0
    while True:
        data = stream.read(BLOCK)
        if not data:
            break
        hasher.update(data)
        count += len(data)
    return count, hasher.hexdigest()


class BoundedWriter:
    def __init__(self, stream):
        self.stream, self.count = stream, 0

    def write(self, data):
        need(self.count + len(data) <= MAX_BYTES, "compressed_size_exceeds_64mib")
        self.stream.write(data)
        self.count += len(data)
        return len(data)

    def flush(self):
        self.stream.flush()


def prepare(slot, run_directory, spool):
    """Retain a complete transcript even when instrumentation/acceptance failed."""
    need(os.geteuid() == OWNER, "root_required")
    name = slot_name(slot)
    with directory(run_directory) as source, directory(spool) as parent:
        private_directory(source)
        private_directory(parent)
        interface, interface_sha = load(source, "run-interface.json")
        receipt, receipt_sha = load(source, "orchestration.json")
        need(interface.get("schema") == "control-perf-floating-run-v1"
             and type(interface.get("planned_sequence")) is int
             and interface["planned_sequence"] == int(slot), "slot_interface_mismatch")
        attempt = interface.get("planned_attempt_id")
        need(isinstance(attempt, str) and re.fullmatch(r"[A-Za-z0-9_-]+", attempt), "attempt_id_required")
        raw_path = interface.get("raw_transcript_path")
        need(isinstance(raw_path, str) and raw_path and receipt.get("raw_transcript_path") == raw_path,
             "transcript_binding_mismatch")
        need(receipt.get("terminal_status") == "known_exit"
             and type(receipt.get("instrumentation_exit_code")) is int
             and receipt.get("transcript_complete") is True
             and receipt.get("unread_output_possible") is False
             and receipt.get("transcript_retention_failed") is False
             and type(receipt.get("retention_bytes_at_risk")) is int
             and receipt["retention_bytes_at_risk"] == 0
             and receipt.get("receipt_persisted") is True, "completed_stdout_required")
        need(type(receipt.get("raw_bytes")) is int and receipt["raw_bytes"] >= 0
             and isinstance(receipt.get("raw_sha256"), str) and SHA.fullmatch(receipt["raw_sha256"]),
             "source_digest_required")
        os.mkdir(slot, 0o700, dir_fd=parent)  # An existing/partial slot is never reused.
        os.fsync(parent)
        with directory(Path(spool) / slot) as target:
            private_directory(target)
            with read_file(source, "stdout.txt") as raw, create_file(target, name) as compressed:
                hasher, count = hashlib.sha256(), 0
                with gzip.GzipFile(filename="", mode="wb", fileobj=BoundedWriter(compressed),
                                   compresslevel=9, mtime=0) as zipped:
                    while True:
                        data = raw.read(BLOCK)
                        if not data:
                            break
                        count += len(data)
                        hasher.update(data)
                        zipped.write(data)
                need((count, hasher.hexdigest()) == (receipt["raw_bytes"], receipt["raw_sha256"]),
                     "completed_stdout_digest_mismatch")
            # Detect edits to either binding during compression; originals remain untouched.
            need(load(source, "run-interface.json")[1] == interface_sha
                 and load(source, "orchestration.json")[1] == receipt_sha, "binding_changed")
            with read_file(target, name, 0o400) as compressed:
                size, sha = digest(compressed)
            result = dict(schema=SCHEMA, slot=slot, filename=name, bytes=size, sha256=sha,
                          origin=ORIGIN, planned_attempt_id=attempt, raw_transcript_path=raw_path,
                          raw_bytes=count, raw_sha256=hasher.hexdigest(),
                          interface_sha256=interface_sha, orchestration_sha256=receipt_sha,
                          instrumentation_exit_code=receipt["instrumentation_exit_code"],
                          physical_performance_acceptance=False)
            save(target, "prepared.json", result)  # Publication marker after gzip/hash/fsync.
            return result


def authorization():
    path = Path(AUTH_FILE)
    with directory(path.parent) as parent, read_file(parent, path.name, 0o600) as stream:
        data = stream.read(256)
    match = re.fullmatch(rb"Authorization: (Bearer [!-~]{64})(?:\r?\n)?", data)
    need(match is not None, "private_auth_header_invalid")
    return match.group(1).decode("ascii")


class IdleHTTPSConnection(http.client.HTTPSConnection):
    def send(self, data):
        # sendall's timeout covers a whole supplied buffer. Instead reset the socket
        # idle wait after each successful send; never impose a transfer deadline.
        need(self.sock is not None, "connection_not_open_no_reconnect")
        view = memoryview(data)
        while view:
            sent = self.sock.send(view)
            need(sent > 0, "socket_send_stalled")
            view = view[sent:]


def connection():
    client = IdleHTTPSConnection(HOST, timeout=IDLE_SECONDS, context=ssl.create_default_context())
    client.auto_open = 0
    return client


def manifest(target, slot):
    value, sha = load(target, "prepared.json", 0o400)
    need(value.get("schema") == SCHEMA and value.get("slot") == slot
         and value.get("filename") == slot_name(slot) and value.get("origin") == ORIGIN
         and type(value.get("bytes")) is int and 0 <= value["bytes"] <= MAX_BYTES
         and isinstance(value.get("sha256"), str) and SHA.fullmatch(value["sha256"])
         and value.get("physical_performance_acceptance") is False, "prepared_manifest_invalid")
    return value, sha


def one(response, name):
    values = response.headers.get_all(name, [])
    need(len(values) == 1, "response_header_missing_or_duplicate")
    return values[0]


def identity(value):
    return {key: value[key] for key in ("filename", "bytes", "sha256")}


def dispatch(slot, spool, reconcile=False):
    """Exactly one PUT or explicit GET. A dispatch reservation is never removed."""
    need(os.geteuid() == OWNER, "root_required")
    slot_name(slot)
    with directory(spool) as parent, directory(Path(spool) / slot) as target:
        private_directory(parent)
        private_directory(target)
        value, prepared_sha = manifest(target, slot)
        method, journal, result_file = ("GET", "reconcile-dispatch.json", "reconcile.json") if reconcile else (
            "PUT", "dispatch.json", "put.json")
        binding = dict(schema=SCHEMA, method=method, origin=ORIGIN, slot=slot,
                       prepared_sha256=prepared_sha, **identity(value))
        if reconcile:
            previous, _ = load(target, "dispatch.json", 0o400)
            need(previous == dict(binding, method="PUT", fixedContentLength=value["bytes"]),
                 "original_dispatch_required")
        else:
            binding["fixedContentLength"] = value["bytes"]
        # Keep the verified descriptor open for PUT. Reconcile also verifies the
        # retained local artifact before comparing the GET with that source hash.
        with read_file(target, value["filename"], 0o400) as artifact:
            need(digest(artifact) == (value["bytes"], value["sha256"]), "artifact_digest_mismatch")
            artifact.seek(0)
            before = fingerprint(os.fstat(artifact.fileno()))
            auth = authorization()
            save(target, journal, binding)  # Durable dispatch BEFORE connecting/sending.
            client = None
            result = dict(schema=SCHEMA, method=method, slot=slot, **identity(value),
                          outcome="unknown", http_status=None, physical_performance_acceptance=False)
            try:
                client = connection()
                client.connect()
                client.putrequest(method, "/artifacts/" + value["filename"], skip_accept_encoding=True)
                client.putheader("Authorization", auth)
                client.putheader("Connection", "close")
                if not reconcile:
                    client.putheader("Content-Type", "application/gzip")
                    client.putheader("Content-Length", str(binding["fixedContentLength"]))
                    client.putheader("X-Content-SHA256", value["sha256"])
                client.endheaders()
                if not reconcile:
                    remaining = value["bytes"]
                    while remaining:
                        block = artifact.read(min(BLOCK, remaining))
                        need(block, "artifact_short_read")
                        client.send(block)
                        remaining -= len(block)
                    need(not artifact.read(1) and before == fingerprint(os.fstat(artifact.fileno())),
                         "artifact_changed_during_put")
                response = client.getresponse()
                result["http_status"] = response.status
                if reconcile:
                    need(response.status == 200, "get_not_200")
                    need(not response.headers.get_all("Transfer-Encoding")
                         and not response.headers.get_all("Content-Encoding"), "response_encoding_forbidden")
                    need(one(response, "Content-Length") == str(value["bytes"])
                         and one(response, "X-Content-SHA256") == value["sha256"]
                         and one(response, "ETag") == '"' + value["sha256"] + '"'
                         and one(response, "Content-Type") == "application/gzip", "get_headers_mismatch")
                    need(digest(response) == (value["bytes"], value["sha256"]), "get_body_mismatch")
                    result["outcome"] = "reconciled"
                else:
                    if response.status in (400, 401, 404, 409, 411, 413, 422):
                        result["outcome"] = "rejected"
                    need(response.status == 201, "put_not_201")
                    need(not response.headers.get_all("Transfer-Encoding")
                         and not response.headers.get_all("Content-Encoding"), "response_encoding_forbidden")
                    length = one(response, "Content-Length")
                    need(re.fullmatch(r"(?:0|[1-9][0-9]{0,3})", length)
                         and int(length) <= 4096 and one(response, "Content-Type") == "application/json",
                         "put_receipt_framing_invalid")
                    body = response.read(4097)
                    need(len(body) == int(length), "put_receipt_incomplete")
                    receipt = strict_json(body)
                    need(type(receipt) is dict and type(receipt.get("bytes")) is int
                         and receipt == dict(identity(value), status="stored"), "put_receipt_mismatch")
                    result.update(outcome="stored", receipt=receipt)
                need(before == fingerprint(os.fstat(artifact.fileno())), "artifact_changed")
            except Exception as error:
                if result["outcome"] != "rejected":
                    result["outcome"] = "unknown"
                result["error"] = str(error) if isinstance(error, Refused) else "transport_or_local_failure"
            finally:
                auth = None
                if client is not None:
                    try:
                        client.close()
                    except Exception:
                        pass
            save(target, result_file, result)
            return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    for command in ("prepare", "put", "reconcile"):
        options = sub.add_parser(command)
        options.add_argument("--slot", required=True)
        options.add_argument("--spool", required=True, help="existing root-owned mode0700 directory; reuse same campaign spool")
        if command == "prepare":
            options.add_argument("--run-directory", required=True)
    args = parser.parse_args()
    try:
        result = prepare(args.slot, args.run_directory, args.spool) if args.command == "prepare" else dispatch(
            args.slot, args.spool, args.command == "reconcile")
        # Only locally constructed fields or a fully validated receipt reach stdout.
        print(json.dumps(result, sort_keys=True))
        return 0 if args.command == "prepare" or result["outcome"] in ("stored", "reconciled") else 1
    except Exception as error:
        print(json.dumps({"error": str(error) if isinstance(error, Refused) else "local_failure_no_replay"}), file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
