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
verifies directory identity before removing the mkdtemp name. It does not recurse,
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
