"""Synthetic transport tests only. No Android runtime or performance measurements."""
import base64
import gzip
import hashlib
from pathlib import Path
import tempfile
import unittest
import retrieve


def bundle(**values):
    return [f"INSTRUMENTATION_STATUS: {k}={v}\n" for k, v in values.items()] + ["INSTRUMENTATION_STATUS_CODE: 0\n"]


def fixture(complete="true"):
    rows = []
    session = "control-perf-12345678-1234-1234-1234-123456789abc"
    for name in sorted(retrieve.REQUIRED):
        raw = (name + "\n").encode()
        zipped = gzip.compress(raw, mtime=0)
        identity = dict(perf_session=session, perf_file=name)
        digest = hashlib.sha256(raw).hexdigest()
        rows += bundle(qa_phase="perf_file_begin", **identity, perf_raw_bytes=len(raw),
                       perf_raw_sha256=digest, perf_encoding="gzip-base64-chunks-v1")
        rows += bundle(qa_phase="perf_file_chunk", **identity, perf_chunk_index=0,
                       perf_chunk_base64=base64.b64encode(zipped).decode())
        rows += bundle(qa_phase="perf_file_end", **identity, perf_chunk_count=1,
                       perf_gzip_bytes=len(zipped), perf_gzip_sha256=hashlib.sha256(zipped).hexdigest(),
                       perf_raw_sha256=digest, perf_transfer_complete="true")
    rows += bundle(qa_phase="perf_file_absent", perf_file="home.png")
    rows += bundle(qa_phase="perf_file_absent", perf_file="settings.png")
    rows += bundle(qa_phase="perf_capture_finished", perf_workload_complete=complete)
    return rows


class TransportTest(unittest.TestCase):
    def decode(self, rows):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            result = retrieve.reconstruct(rows, path)
            for name in retrieve.REQUIRED:
                self.assertEqual((name + "\n").encode(), (path / name).read_bytes())
            return result

    def test_complete_bytes_not_performance_pass(self):
        result = self.decode(fixture())
        self.assertTrue(result["transport_complete"])
        self.assertFalse(result["physical_performance_acceptance"])

    def test_capture_failure_is_preserved_with_valid_bytes(self):
        result = self.decode(fixture("false"))
        self.assertEqual("false", result["capture_receipt"]["perf_workload_complete"])

    def test_missing_chunk_rejected_and_partial_evidence_retained(self):
        rows = fixture()
        rows = [line.replace("perf_chunk_index=0", "perf_chunk_index=1") for line in rows]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            with self.assertRaisesRegex(ValueError, "chunk"):
                retrieve.reconstruct(rows, path)
            self.assertTrue(list(path.glob("*.part")))

    def test_wrong_hash_rejected(self):
        rows = fixture()
        rows = ["INSTRUMENTATION_STATUS: perf_gzip_sha256=" + "0" * 64 + "\n"
                if "perf_gzip_sha256=" in line else line for line in rows]
        with self.assertRaisesRegex(ValueError, "digest"):
            self.decode(rows)

    def test_truncated_final_rejected(self):
        with self.assertRaisesRegex(ValueError, "truncated"):
            self.decode(fixture()[:-3])

    def test_traversal_filename_rejected(self):
        rows = [line.replace("perf_file=records.jsonl", "perf_file=../records.jsonl") for line in fixture()]
        with self.assertRaisesRegex(ValueError, "file/session"):
            self.decode(rows)

    def test_mixed_session_rejected(self):
        rows = fixture()
        positions = [i for i, line in enumerate(rows) if "perf_session=" in line]
        rows[positions[1]] = rows[positions[1]].replace("12345678", "87654321")
        with self.assertRaisesRegex(ValueError, "mixed"):
            self.decode(rows)

    def test_expansion_bound_rejected(self):
        rows = ["INSTRUMENTATION_STATUS: perf_raw_bytes=0\n" if "perf_raw_bytes=" in line else line for line in fixture()]
        with self.assertRaisesRegex(ValueError, "bound"):
            self.decode(rows)

    def test_duplicate_file_rejected(self):
        rows = fixture()
        next_file = next(i for i in range(1, len(rows)) if "qa_phase=perf_file_begin" in rows[i])
        rows = rows[:next_file] + rows
        with self.assertRaisesRegex(ValueError, "duplicate/overlapping"):
            self.decode(rows)


if __name__ == "__main__":
    unittest.main()
