# Native V4 failed attempt and owned cleanup

**No measured navigation inputs; no sampling or measurement acceptance.**
This host-only archive preserves the failed native V4 attempt, diagnostic
export, all cleanup fallbacks, owned warm fit and final closure. Planck owns
trace analysis; Halley owns the controller lifecycle fix. Neither lane is
duplicated here. Previous archives and the completed relocation receipts are
unchanged.

P is `/mnt/downloads/control-usb-b4-native-fit-prep-20261125-01`.
B is `/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124`.
Capture receipts are under `B/native-cpu-normal-trace-v4-01`; owned fit receipts
are under `B/b4-native-observer06-*`. The bound candidate remains
`1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8`, source
`b4d1fae436b01b18ee74a29929b34837977dbbaa`, library
`d3aced695a49d193f32edfb9abb21236c5147bfc`.

## Failed attempt and cleanup distinctions

| Saved stage | Outcome retained |
| --- | --- |
| Native ready | registration/service ready only; `sampling_success=false`; owned daemon 5074 / UID 9999 / birth 93890335 |
| Capture start | acknowledged owner 5209 / UID 2000 / birth 93891360 |
| Process-before | phase exit 1: expected `traced.lazy.traced_perf` value `1`, observed empty; failed before target/SF process-receipt completion; navigation never dispatched |
| Capture stop | exact owned 5209 stop terminal 0; absent afterward; zero sessions |
| Host restore typo | chunk 7392 exit 1, wrong binding path; `FileNotFoundError` before phase directory/device call; corrected invocation chunk 7393 restore 0 |
| General restore / first restore-check | general tracing `false` and three services stopped; native still running; overall `restoration_confirmed=false` |
| Native property normalization to `0` | terminal 0, but owned daemon remained running; stop checks 0 and 1 false |
| Explicit empty-property trigger | separate admitted action, terminal 0; settlement pending; stop check 2 still false |
| Exact owned ordinary `ctl.stop` | separate guarded request for `traced_perf`, one retained terminal 0; stop check 3 true |
| Native persistent-property restore | original `false` restored; final check initially pending |
| Final restore-check-1 | cleanup confirmation true, properties exact; native service initially unset, now stopped; service-state byte equality false |

[Failed-attempt projections](evidence/failed-attempt.json) retain the actual
empty-property query result, incomplete process-before receipt inventory,
capture ownership and stop, original pending flags, and host-only typo. The
phase failure and absence of measured navigation are attributed to the exact
corrected root journal. No complete target/SF process-before receipt is claimed.
The prior target identity in the binding is not promoted to that missing receipt.

[Cleanup fallback projections](evidence/cleanup-fallbacks.json) preserve the
known property-command terminals, separate admissions, all three false native
stop checks, the later true check, original false restoration check, and final
true restoration check. Successful command acknowledgment did not establish
daemon termination. The explicit empty trigger did not settle the lifecycle.
The ordinary init stop is a distinct root-admitted fallback, not property-only
cleanup success or replay of an unknown operation. No lazy/LSM/kernel/security
write or direct native-daemon PID signal is claimed by those admissions.

Final cleanup acceptance explicitly records
`properties_exact=true`, `service_state_byte_equal=false`, and
`owned_initialized_stopped_transition=true`. The initial unset native-service
state became `stopped`; this is not byte-equivalent restoration. The final
receipt retains `pre_capture_abort_complete=false`: capture had already started.
Cleanup completion does not turn this attempt into an accepted measurement.

## Diagnostic export and owned warm fit

[Diagnostic export](evidence/diagnostic-export.json): **637,323 bytes**, SHA-256
`9ab4923e12fb0597609c2414013249995bd518ef77411fe988773adcc950ff1b`.
The export terminal and original trace bytes match; the export binds the final
`restore-check-1/result.json` hash. The trace is hash-only here: no trace bytes,
parser/query results, frame selections or analysis are committed.

[Owned-fit/cleanup projections](evidence/owned-fit-and-cleanup.json) retain task
37361, activity 71812684, window c1e4c86 at 1000x1600 / 421 dpi / rotation 0.
Root individually reviewed **warm Home, Settings and returned Home only**;
the exact [root fit review](evidence/root-fit-review.json) preserves readable
controls, no credential/Start/Apply input and untouched foreign Reverb sheet.
All three image hashes and the fresh context pins verify. This lane did not
view images or inspect UI. Warmup input is separate from measured navigation,
which never dispatched.

Owned close exited 0 and drained, root chunk 7429. Reverb task 37175, activity
49513882, **window a5de599** was restored. All 14 semantic checks in the exact
[root postcheck receipt](evidence/root-postchecks.json) were recomputed from
saved before/after records. The raw registry hash differs, and
`raw_qa_registry_sha256_equal=false` / `raw_whole_dump_preservation_claimed=false`
remain unchanged.

## Authoritative root receipts and limits

The exact corrected [root terminal journal](evidence/root-terminal-journal.json)
has SHA-256 `d4c152aa035f094adfa31df768427c12f8a48ca4b70e599a25103579c050400e`.
It explicitly says the hold occurred **before target/SF process-receipt
completion**. Root postchecks retain SHA-256
`23fec1807b725399721283740d0a6e40731ba6f03b7b7e6c3f773522f9c87d21`.
The journal preserves the host typo and corrected invocation; no standalone
typo traceback receipt is invented.

Lease release returned **`INVALID_ARGUMENT expired, nottrue`**, not success.
Actual return to AllDoc was **25415**. Root separately reports no remaining
USB UI/job/profiler/restoration debt. Expired lease release, actual return and
observed cleanup are distinct facts; historical prior Java/ordinary release
flags are not reused as this attempt's release result.

[Source/binding evidence](evidence/source-and-binding.json) verifies the five
host-source hashes and identical P/trace binding copies. [Integrity](integrity.json)
and [source-manifest.json](source-manifest.json) bind 77 selected original files
(6,375,884 bytes), stable on a second read. [manifest.json](manifest.json) hashes
every archive payload except itself. The three compact root reports are exact
original-byte copies; remaining evidence is allowlisted projection or hashes.
Original failure, false and pending flags are preserved without rewriting them.

No device/ADB/UI/process-control calls, device queries, reruns, builds,
protected-PID inspection/existence/signals, broad process scans, runtime/deadline
caps, controller edits or shared RD writes were performed. No raw trace,
screenshots, private UI/device dumps or APKs enter Git. Point-sample equality
does not prove continuous isolation, migration or private-data preservation.
No sampling, measurement, performance or production acceptance is inferred.
Main and other worktrees remain untouched; nothing is pushed.
