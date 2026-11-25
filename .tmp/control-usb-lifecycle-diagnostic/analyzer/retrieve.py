#!/usr/bin/env python3
"""Reconstruct this workload's bounded status exports. Never deletes partial evidence.

Usage: python3 retrieve.py complete-am-instrument-output.txt OWNED_OUTPUT_PARENT
Transport integrity is not a performance, UI, image, or APK provenance verdict.
"""
import base64
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import tempfile

FILES = {"records.jsonl", "summary.json", "workload.json", "home.png", "settings.png"}
REQUIRED = {"records.jsonl", "summary.json", "workload.json"}
MAX_BYTES = 64 * 1024 * 1024
SHA = re.compile(r"[0-9a-f]{64}\Z")
SESSION = re.compile(r"control-perf-[0-9a-f-]{36}\Z")


def require(value, message):
    if not value:
        raise ValueError(message)


def statuses(lines):
    row = {}
    for line in lines:
        require(len(line) <= 131072, "oversized status line")
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, separator, value = line[len("INSTRUMENTATION_STATUS: "):].rstrip("\r\n").partition("=")
            require(separator and key not in row, "malformed/duplicate status key")
            row[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            yield row
            row = {}
    require(not row, "truncated status bundle")


def reconstruct(lines, output):
    """output must be a newly created, private directory. Keeps *.part on failure."""
    active = None
    session = None
    seen = set()
    complete = {}
    final = None
    absent = set()
    try:
        for row in statuses(lines):
            phase = row.get("qa_phase", "")
            if phase == "perf_capture_finished":
                require(final is None, "duplicate final capture receipt")
                final = row
            elif phase == "perf_file_absent":
                name = row.get("perf_file")
                require(name in FILES and name not in seen and name not in absent, "bad absent-file receipt")
                absent.add(name)
            elif phase in {"perf_file_begin", "perf_file_chunk", "perf_file_end"}:
                name = row.get("perf_file")
                run = row.get("perf_session", "")
                require(name in FILES and SESSION.fullmatch(run), "invalid file/session")
                if session is None:
                    session = run
                require(run == session and final is None, "mixed/late capture export")
                if phase == "perf_file_begin":
                    require(active is None and name not in seen and name not in absent, "duplicate/overlapping file")
                    size = int(row["perf_raw_bytes"])
                    expected = row.get("perf_raw_sha256", "")
                    require(0 <= size <= MAX_BYTES and SHA.fullmatch(expected), "invalid raw size/hash")
                    require(row.get("perf_encoding") == "gzip-base64-chunks-v1", "unsupported encoding")
                    seen.add(name)
                    path = output / (name + ".gz.part")
                    active = dict(name=name, size=size, expected=expected, path=path,
                                  stream=path.open("xb"), count=0, bytes=0, hash=hashlib.sha256())
                else:
                    require(active is not None and active["name"] == name, "unmatched export record")
                    if phase == "perf_file_chunk":
                        require(int(row["perf_chunk_index"]) == active["count"], "missing/reordered/duplicate chunk")
                        chunk = base64.b64decode(row["perf_chunk_base64"], validate=True)
                        require(0 < len(chunk) <= 8192, "invalid chunk size")
                        active["bytes"] += len(chunk)
                        require(active["bytes"] <= MAX_BYTES + 1024 * 1024, "compressed export bound")
                        active["stream"].write(chunk)
                        active["hash"].update(chunk)
                        active["count"] += 1
                    else:
                        active["stream"].close()
                        require(row.get("perf_transfer_complete") == "true", "incomplete file export")
                        require(int(row["perf_chunk_count"]) == active["count"]
                                and int(row["perf_gzip_bytes"]) == active["bytes"]
                                and row.get("perf_gzip_sha256") == active["hash"].hexdigest()
                                and row.get("perf_raw_sha256") == active["expected"], "transport digest/count mismatch")
                        raw_path = output / (name + ".part")
                        digest = hashlib.sha256()
                        size = 0
                        with gzip.open(active["path"], "rb") as compressed, raw_path.open("xb") as raw:
                            while chunk := compressed.read(65536):
                                size += len(chunk)
                                require(size <= active["size"], "expanded file exceeds declared bound")
                                digest.update(chunk)
                                raw.write(chunk)
                            raw.flush()
                            os.fsync(raw.fileno())
                        require(size == active["size"] and digest.hexdigest() == active["expected"], "raw digest/count mismatch")
                        raw_path.rename(output / name)
                        active["path"].rename(output / (name + ".gz"))
                        complete[name] = {"bytes": size, "sha256": digest.hexdigest()}
                        active = None
        require(active is None and final is not None, "truncated capture export")
        require(REQUIRED <= complete.keys(), "required evidence file missing")
        require(set(complete) | absent == FILES, "missing optional-image disposition")
        return {"transport_complete": True, "session": session, "files": complete,
                "absent": sorted(absent), "capture_receipt": final,
                "physical_performance_acceptance": False}
    finally:
        if active is not None:
            active["stream"].close()


def main():
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    source, parent = map(Path, sys.argv[1:])
    require(parent.is_dir(), "existing owned output parent required")
    output = Path(tempfile.mkdtemp(prefix="control-perf-export-", dir=parent))
    print(output, flush=True)
    try:
        with source.open(encoding="utf-8") as lines:
            receipt = reconstruct(lines, output)
    except Exception as error:
        # Preserve source transcript separately. No arbitrary source line or UI text is copied into errors.
        receipt = {"transport_complete": False, "failure_class": type(error).__name__,
                   "failure": str(error), "physical_performance_acceptance": False}
    with (output / "retrieval.json").open("x", encoding="utf-8") as out:
        json.dump(receipt, out, indent=2)
        out.write("\n")
    print(json.dumps(receipt, sort_keys=True))
    return 0 if (receipt["transport_complete"] and
                 receipt["capture_receipt"].get("perf_workload_complete") == "true") else 1


if __name__ == "__main__":
    sys.exit(main())
