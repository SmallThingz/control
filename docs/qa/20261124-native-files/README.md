# Native file-helper qualification sidecar

`qualify.py` is a Python 3, standard-library-only operator tool for the actual
`phone-files` executable. It compares a public installed baseline helper with a
candidate using the same request bytes, fixture sizes, caller UID and filesystem.
It does not invoke CM, build anything, extract an APK, change permissions on the
supplied executables, use a shell, or contact an external server.

This is **helper qualification**, not app startup/frame/PSS qualification. There
is no performance acceptance budget or inferred production-ready verdict.
Android execution and interpretation belong to root.

## Operator inputs and execution

Root supplies two executable paths and their independently established, full
lowercase SHA-256 values. The installed APK's public `librc_files.so` can be
extracted by root to an owned executable location; this script does not perform
that extraction or discover private application files. Preserve the APK/version
and extraction receipt alongside the run. A same-hash comparison is explicitly
labelled `same_binary_smoke` and is not a candidate-improvement comparison.

Supply an **existing, approved, quiescent fixture parent owned by this QA run**.
Do not point it at a directory being renamed or edited by another operator. The
script creates one random `rc-native-qa-*` child with `mkdtemp`, and it never
operates on pre-existing files in the supplied parent.

Run from a Termux Python process in the intended execution mode. For the root
qualification, enter root using the operator's established mechanism, verify the
UID, then run:

```sh
python3 -B qualify.py \
  --baseline "$baseline_helper" --baseline-sha256 "$baseline_sha256" \
  --candidate "$candidate_helper" --candidate-sha256 "$candidate_sha256" \
  --fixture-parent "$approved_parent" --mode root --backend posix
```

Both hashes must match **before the first fixture mutation or helper execution**.
Helpers execute through the verified, retained `/proc/self/fd` descriptor; inode,
size, mtime and ctime are checked before each invocation. Keep supplied binaries
immutable throughout the run. Hash verification is not a sandbox for an untrusted
executable: use only reviewed public baseline/candidate artifacts.

Do not strip Termux's linker variables from the Python interpreter if that Python
installation needs them. Every helper child receives only `LANG=C, LC_ALL=C`:
`LD_LIBRARY_PATH`, `LD_PRELOAD` and all other inherited environment values are
absent. The script uses `os.getuid()` in requests and requires real/effective UID
equality. `--mode root` requires UID 0; `--mode termux` requires an app UID of at
least 10000. `--mode host` labels Linux harness checks and makes no Android claim.

Run the same command again with an approved **actual Downloads-backed parent**
and `--backend downloads`. For example, root may pre-provision a dedicated QA
parent within the device's Downloads storage, then supply that path. The script
does not create or select a Downloads parent automatically. The backend flag is
an operator label, not proof of mount identity; root must retain that provenance.
The canonical parent path is represented by its SHA-256 in the report, not its
contents. Each invocation cleans its own child before printing JSON to stdout.
Root may capture stdout in its chosen evidence store; there is no destination or
report-file argument that can affect helper operations.

Optional `--refresh-hz` and `--thermal-before` are operator-supplied metadata only.
The script does not query display, thermal, power, scheduler or Android settings.
`thermal_after` remains null for root to annotate separately from its observation.
Default seed is `20261124`; `--seed` changes deterministic fixture bytes and is
recorded. Per-request timeout defaults to 15 seconds, with an allowed 1–60 second
range. These are cancellation bounds, not performance acceptance thresholds.

## Narrow protocol contract

The source reviewed is the `files` implementation through native commit
`79c8be6` (named staging on unsupported filesystems). Relevant source:

- `native/bridge/src/bin/phone-files.rs`: one JSON request on stdin, terminated by
  EOF; one JSON result on stdout; request pipe capped at 256 KiB.
- `native/bridge/src/files.rs`: `FileRequest`, `FileResult`, enum spellings, guards
  and limits. There is no version-negotiation verb.
- `native/bridge/src/files/backend.rs`: `HelperRequest {uid, deadline, file}`,
  `geteuid` admission, `CLOCK_BOOTTIME` milliseconds, no-follow final file opens,
  guarded text mutation, staging/commit and metadata preservation.
- `native/bridge/src/files/backend/binary.rs` and
  `native/bridge/tests/file_transfer_transactions.rs`: native loopback handshake,
  framing, checksums, upload approval and refusal semantics.

Request operations exercised are `cd`, `read`, `write`, `patch`, and
`transfer {kind: upload|download}`. All file paths are fixed generated leaves of
the owned fixture; `cd` uses `path: "."` with that fixture as `cwd`. No request
accepts a caller-specified destination. **`context` is deliberately excluded**:
its production semantics can inspect instruction files in ancestor directories.
There is no context, HTTP, attachment-download URL, MediaStore, SAF, app transport,
UI or cross-UID qualification in this sidecar.

For binary transfer the Python side binds an ephemeral port on `127.0.0.1` only.
The child connects and sends its 64 ASCII hex-byte channel key; the server checks
it and acknowledges with byte `1`. Chunks have a four-byte big-endian length and
at most 32768 payload bytes. A zero length terminates data and is followed by
the raw 32-byte SHA-256 digest. Upload waits for helper byte `2` (staged and ready)
before sending commit byte `1`; a negative test sends `0`. This is **not HTTP**.
The fixture never exceeds 1 MiB per file or transfer. The returned UID, operation,
status, digest, transfer ID, byte count and filename are checked. Downloads are
compared byte-for-byte and against the wire checksum; uploads are read back from
the owned fixture after the child exits.

If root has source/version evidence that the **baseline** lacks `cd` or
`transfer`, it may repeat `--baseline-unsupported cd` or
`--baseline-unsupported transfer`. Those exact baseline operations become
explicit skips, the run exits incomplete, and they never contribute passing
samples or paired comparisons. Candidate operations are never skipped through
this option. Parser rejection, nonzero exit, filesystem errors and malformed
wire data are failures, **not automatic unsupported-operation guesses**.
The common `read/write/patch` protocol is required. A differently shaped legacy
protocol needs a reviewed adapter, not a permissive response parser.

## Functional and paired workloads

Each helper receives 15 functional cases: create, read, existing-file create
refusal, stale-guard refusal, guarded replacement, unique patch, missing-context
patch refusal, final-component symlink refusal for read/write/patch, binary
create/replacement/download, checksum refusal and commit refusal. Refused writes
must leave the victim's bytes unchanged. Replace/patch/upload check the observed
file mode, UID and GID before and after, including synthesized Downloads modes.
If the fixture's chmod probe is unsupported or ignored, that observation is
recorded and replacement must preserve the actual observed metadata; it is not
reported as successful permission-mode setting.
The symlink's relative target is another generated file **in the same fixture**.
If that filesystem rejects symlink creation with EPERM/EOPNOTSUPP/ENOSYS, the
three cases are explicitly skipped, yielding incomplete qualification. Qualify
symlink behavior on the POSIX-backed run; do not call the Downloads skips passes.

The Downloads run uses the real helper and filesystem, with no seccomp shim or
forced backend. A small owned `O_TMPFILE` capability probe records availability
and errno. At upload readiness the script records whether canonical named
staging is visible. Missing visibility is labelled `anonymous_or_unobserved`,
not proof that the helper chose anonymous staging. Staging leaks are failures;
after the child is reaped, new canonical `.rc-file-*` artifacts are unlinked in
the owned directory so one baseline failure cannot contaminate candidate cases
or accumulate large files. The failure and cleanup counts remain in the sample.
`committed_durability_unknown` is a failure requiring reconciliation, never
treated as an unchanged destination or silently retried. Readback hashes record
the actual visible bytes. Setup resets only these disposable fixtures between
independent cases.

Each benchmark index executes baseline/candidate, then candidate/baseline on the
next index. There are no concurrent helper children:

| Workload | Samples per helper | Exact operation |
| --- | ---: | --- |
| `cold_spawn_cd` | 20 | New process + JSON + UID/deadline admission + cwd probe |
| `small_read` | 100 | Read and hash identical 1024-byte ASCII text |
| `small_write` | 100 | SHA-guarded 1024-byte replacement, readback and digest check |
| `read_1mib_hash_page` | 10 | Read's real whole-file 1 MiB hash path, returning a 4096-byte page |
| `upload_1mib` | 10 | Guarded replacement of 1 MiB binary data through native TCP |
| `download_1mib` | 10 | Native 1 MiB binary download, framing/digest/exact-byte check |

“Cold” means a new helper process, **not a cold filesystem/page cache**. Functional
checks precede measurement; caches are not dropped. All helper requests use new
processes, matching this executable's single-request contract. The 100 reads and
100 writes are separate workloads, not a persistent helper session. Setup writes
and fsync, listener creation and post-exit disk verification are outside the
reported child wall interval. Timed transfer includes the Python loopback peer's
framing/validation overhead; it does not measure the app's HTTP/network stack.
The no-leak fixture footprint is under 10 MiB; transfer **file size** is always
1 MiB, never 100 MiB. Ten iterations per direction move 40 MiB total payload
across both helpers over the full benchmark.

JSON includes every attempted sample in execution order, monotonic start time,
elapsed nanoseconds, child user/system CPU deltas from `resource.RUSAGE_CHILDREN`,
return code, byte/digest checks, errors and skips. Children are serial and reaped
before CPU is sampled. CPU excludes the Python parent and relay thread; it is not
whole-app CPU or PSS. Raw stdout/stderr are capped and represented by size/digest;
their contents, channel keys, fixture text and inherited environment are not
emitted. Seed, helper hashes and payload hashes allow reproduction.

Median and nearest-rank p95 are reported for **successful samples only**, with
failed/skipped/planned/observed counts adjacent. Failed timings remain in raw
samples. Paired deltas use only indexes where both sides passed. There is no
claim that 10 samples establish a stable tail-latency distribution, no regression
threshold, and no pass/fail decision based on a timing percentile.

Exit 0 means all attempted functional/byte checks passed with all planned samples
and no skips; exit 1 means a check, preflight, interruption or cleanup failure;
exit 2 means incomplete/skipped qualification. `performance_verdict` is always
`not_assessed`.

## Cleanup and local evidence

Normal completion, exceptions, timeouts and handled SIGINT/SIGTERM reap the owned
child and close its pipes/socket before cleanup. Fixture cleanup uses retained
directory descriptors, unlinks flat entries without following symlinks, and
verifies directory identity before removing the mkdtemp name. Every enumeration
opens a fresh `.` descriptor relative to the retained fixture descriptor and
checks its identity before scanning. This gives stage detection, upload-readiness
inspection and cleanup independent directory cursors; duplicating the retained
descriptor would still share its cursor. No enumeration reopens the fixture by
its replaceable absolute path. Cleanup does not recurse,
delete the supplied parent, glob external paths, or remove a replacement
directory. An unexpected subdirectory or identity change is a reported cleanup
failure. The random fixture basename is retained in the report for operator
reconciliation. SIGKILL, power loss and a kernel-hung process cannot have a Python
cleanup guarantee; root must inspect only the specific owned fixture in that
case. There is deliberately no broad recovery/cleanup command.

Harness safety tests:

```sh
python3 -B -m unittest discover -s docs/qa/20261124-native-files -p 'test_*.py' -v
```

The committed host receipt and compressed raw report exercise the archived
`.tmp/qa-native-host-helper` as **both sides**. They validate the harness protocol
against a real existing executable; no build or old Cargo target access was
needed. They do not establish Android execution, installed-baseline compatibility,
Downloads behavior, thermal parity or candidate performance. Root separately
reported 168 native tests across nine suites with zero failures/ignored tests;
that report is not counted as execution evidence from this sidecar.

### Initial Android findings and enumeration correction

Root reported the initial POSIX run as 530 passing samples, zero failures/skips,
with 18 entries cleaned. The initial Downloads run reported 522 passes, two
failures and six symlink skips (ENOSYS/38); all benchmark operations passed.
`O_TMPFILE` was unsupported (EOPNOTSUPP/95). Cleanup reported zero unlinks and
ENOTEMPTY/39, while a fresh descriptor subsequently enumerated 16 expected
regular fixture files and no visible canonical stage file. The retained-fd
enumeration could therefore hide both files to clean and staging artifacts.
The fresh-descriptor correction addresses that harness observation. Its host
regression models a consumed kernel directory offset, verifies repeated scans
discover later-created files/stages, and demonstrates that `dup` would not fix it.
It is not an Android FUSE implementation or a device rerun.

The two initial Downloads failures are preserved: both helpers' functional
`guarded_replace` returned `changed`. The actual readback hash was the original
`7b4f89f575f141a98329d8b4a9ae15e15411aa5de6a062f93dda843182d74377`, rather than
the requested replacement
`4c812ab5006d49719e3305d86e5d5523fe8026a4c522b7ec6777997daaf5d178`.
Observed mode 432 (0660), UID 10292 and GID 1023 were preserved. This was not a
`metadata_preserved` assertion mismatch. The chmod probe, subsequent guarded
request and all assertions remain unchanged; no retry, delay or cache-warming
operation is inserted to turn the failure into a pass.

`read_file` and `commit_replacement` can return `changed` for source metadata
instability; `mutate` can return it for a hash mismatch and named-stage validation
can return it for an identity mismatch. The helper's stability comparison uses
device/inode/length/mtime/ctime, not permission mode or UID/GID. A delayed FUSE
metadata/cache effect after chmod is a hypothesis, not an established cause;
the current result cannot identify the failing guard. Root owns further
fixture-scoped device diagnosis and reruns. Preserve the original raw reports;
the enumeration correction does not reclassify any failure or establish product
acceptance. Historical host receipts describe their recorded script hash, not
the corrected script unless separately rerun and recorded.

### Root-only owned-fixture diagnostic recipe

This is a separate, fixed diagnostic, not an extra benchmark or a relaxed test.
Run it from the sidecar directory with the same two verified helper paths/hashes
and an approved backing-store parent. It creates a **new** owned fixture; it does
not revisit the failed fixture root already reconciled. Repeat separately on
POSIX if a control is needed. No sleeps or retries are used.

Four independent files per helper compare: plain replacement; chmod followed by
the original retained-descriptor scan; chmod followed by a fresh-descriptor scan;
and chmod followed by a native read. The latter two deliberately test observer
effects and must not be used to erase the original failure. A fifth independent
file supplies a descriptor-only witness: fstat before/after reading, then a fresh
open/fstat/read, retaining exact byte hashes and the fields in Rust's
`same_metadata` comparison. This is ten helper requests total, not a rerun of the
530-sample workload. Root may save the resulting JSON beside the initial evidence.

```sh
python3 -B - "$baseline_helper" "$baseline_sha256" \
  "$candidate_helper" "$candidate_sha256" "$approved_parent" <<'PY'
import json, os, signal, sys
import qualify as q

old = "alpha α\nunique-marker\nomega\n".encode()
new = "start\nunique-marker\nend שלום\n".encode()
report = {"scope": "owned_chmod_diagnostic_not_qualification", "uid": os.getuid(),
          "old_sha256": q.sha(old), "new_sha256": q.sha(new), "cases": [], "witnesses": [], "failures": []}
helpers, fixture = {}, None
def interrupted(signum, frame):
    raise KeyboardInterrupt()
handlers = {s: signal.signal(s, interrupted) for s in (signal.SIGINT, signal.SIGTERM)}
def snapshot(fd):
    st = os.fstat(fd)
    return {k: getattr(st, k) for k in ("st_dev", "st_ino", "st_size", "st_mtime_ns", "st_ctime_ns",
                                       "st_mode", "st_uid", "st_gid")}
def digest_fd(fd):
    data = bytearray()
    while len(data) <= q.MIB:
        chunk = os.read(fd, min(65536, q.MIB + 1 - len(data)))
        if not chunk:
            return q.sha(data)
        data.extend(chunk)
    raise q.CheckError("diagnostic_file_size")
def native(role, request):
    sample, reply = q.invoke(helpers[role], request, fixture, 15)
    reply = reply if isinstance(reply, dict) else {}
    digest = reply.get("sha256")
    sample["returned_sha256"] = digest if isinstance(digest, str) and q.re.fullmatch(r"[0-9a-f]{64}", digest) else None
    text = reply.get("text")
    sample["returned_text_sha256"] = q.sha(text.encode()) if isinstance(text, str) else None
    sample["uid_matches"] = type(reply.get("uid")) is int and reply["uid"] == os.getuid()
    return sample
try:
    q.require(os.getuid() == os.geteuid(), "mixed_uid")
    for role, path, digest in (("baseline", sys.argv[1], sys.argv[2]), ("candidate", sys.argv[3], sys.argv[4])):
        helpers[role] = q.PinnedHelper(path, digest)
    report["helpers"] = {r: h.metadata() for r, h in helpers.items()}
    fixture = q.Fixture(sys.argv[5])  # Both hashes matched before this first mutation.
    report["fixture_basename"] = fixture.path.name
    for role in helpers:
        for treatment in ("plain", "chmod-retained", "chmod-fresh", "chmod-native-read"):
            name = role + ".diag-" + treatment
            fixture.put(name, old)
            case = {"role": role, "treatment": treatment}
            report["cases"].append(case)
            # Prime the retained cursor before chmod, without reading this file's contents.
            os.listdir(fixture.fd)
            if treatment != "plain":
                fixture.chmod(name, 0o640)
            case["metadata_after_setup"] = fixture.metadata(name)
            if treatment == "chmod-retained":
                case["scanned_entries"] = len(os.listdir(fixture.fd))
            elif treatment == "chmod-fresh":
                case["scanned_entries"] = len(fixture.entries())
            path = str(fixture.file(name))
            if treatment == "chmod-native-read":
                case["native_read"] = native(role, {"op": "read", "path": path})
            case["native_write"] = native(role, {"op": "write", "path": path,
                "text": new.decode(), "expected_sha256": q.sha(old)})
            case["disk_sha256_after_write"] = q.sha(fixture.get(name))
            case["metadata_after_write"] = fixture.metadata(name)
        name = role + ".diag-stat-witness"
        fixture.put(name, old)
        fixture.chmod(name, 0o640)
        witness = {"role": role, "path_metadata_after_chmod": fixture.metadata(name)}
        report["witnesses"].append(witness)
        flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC
        fd = os.open(name, flags, dir_fd=fixture.fd)
        try:
            witness["before_read"] = snapshot(fd)
            witness["read_sha256"] = digest_fd(fd)
            witness["after_read"] = snapshot(fd)
            fresh = os.open(name, flags, dir_fd=fixture.fd)
            try:
                witness["fresh_before_read"] = snapshot(fresh)
                witness["fresh_read_sha256"] = digest_fd(fresh)
                witness["fresh_after_read"] = snapshot(fresh)
                witness["retained_after_fresh_read"] = snapshot(fd)
            finally:
                os.close(fresh)
        finally:
            os.close(fd)
except BaseException as exc:
    report["failures"].append({"code": str(exc) if isinstance(exc, q.CheckError) else type(exc).__name__, **q.issue(exc)})
finally:
    for sig in handlers:
        signal.signal(sig, signal.SIG_IGN)
    if fixture is not None:
        report["cleanup"] = fixture.cleanup()
    for helper in helpers.values():
        helper.close()
    for sig, handler in handlers.items():
        signal.signal(sig, handler)
    print(json.dumps(report, sort_keys=True, indent=2))
PY
```

Interpretation is deliberately narrow. If both witness reads hash to the
original bytes while one of device/inode/size/mtime/ctime changes, the witness
demonstrates a metadata guard discrepancy without a byte change. Matching
mode/UID/GID alone cannot establish stability. If only the fresh-scan or native-read
treatments succeed, that supports a cache/observer effect but does not identify
which native guard rejected the original request. If the witness is stable while
the actual write still returns `changed`, its cause remains unresolved: root needs
the actual helper's fixture-scoped metadata/syscall evidence around `read_file`,
named-stage identity validation and `commit_replacement`, rather than relaxing
the guard or counting a warmed/retried write as the original case passing.

### Observed Downloads chmod instability and isolated calibration

The actual device diagnostic is retained in
`device-evidence/chmod-diagnostic.json.gz`. For both helpers, the first read after
an ignored chmod changed ctime backwards by 4 ms while device, inode, length,
mtime and exact bytes stayed equal. Plain guarded writes succeeded; writes after
chmod returned `changed` without modifying the target, regardless of retained or
fresh directory scanning. A separate native read also returned `changed`, after
which the independent write succeeded. This is evidence of metadata instability
and conservative refusal, not justification to weaken the native guard or retry
an uncertain mutation. Diagnostic cleanup removed all ten owned entries.

The qualifier now probes permission-mode capability on a **separate owned file**.
It applies the requested mode to the actual replacement target only if the probe
observed that mode applied. On a filesystem that ignores/rejects it, replacement
still must preserve the target's actual mode/UID/GID, and the report explicitly
records `requested_mode_applied=false`. It makes no successful chmod claim.
No failed helper operation is retried, no delay/cache-warming read is inserted,
and the original failed reports remain unchanged. The original post-chmod
behavior is covered by the separate diagnostic; the revised ordinary-write
case deliberately excludes that unsupported setup operation. New Android
receipts are required for this revised harness before qualification.
