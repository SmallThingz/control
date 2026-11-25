# Actual b13 Java sampling attempt01

Root completed a fresh fit and warmup, corrected a failed readonly binding,
started one sampler, held at the status file-mode guard, stopped the owned
profiler, exported and validated its artifact, then closed the owned UI and
restored Reverb. **No measured navigation inputs ran.** Decoder completion is
format evidence only; this attempt makes no performance or navigation-coverage
claim.

This is a host-only archive, not a future invocation packet. The archiver did
not import or execute controllers, call devices, view private screenshots,
rerun the decoder, analyze the trace, build, or run new tests. The earlier
[normal navigation/trace archive](../20261125-b13-normal-navigation-trace-01/README.md)
remains unchanged.

## Actual sequence

| Stage | Retained outcome and limits |
| --- | --- |
| Fresh fit | Owned task37336, activity25062565, window488fc3d, display0, bounds[40,300,1040,1900], content1000x1600, density421/r0. Original machine visual/onboarding flags remain false. |
| Warmup | Settings click and Back terminals both exit0/drained before sampling. Saved Home/Settings/Home images stay private on RD. No additional visual semantic pass is inferred from terminal success. |
| Bind01 | Root reported failure. V1 required exact QA plus one NUL, while the retained command line is 99 bytes: QA34bytes plus65NULs, SHA256 `c2d294664fd1cab4d05c8dace6e3bbf4744259e0b77c39293ea76834350337d4`. Readonly command receipts are retained; no separate failure traceback/final-result file exists in this attempt. |
| Bind02 | V3 accepts only exact QA with required NUL termination and NUL-only padding, while comparing SHA over every raw byte. Successful binding receipt has `phone_mutations=false`. Private actual/attempt bindings match by bytes; their SHA256 is `c3a757a7555600b9fb203be6acda3067f02075168790726c954153ca35255a61`. |
| Fresh process | App PID12488, UID11519, birth93408027. Retained PID/birth, all four UID fields, and full command-line hash comparisons match the fresh binding. Historical PID31364 was not reused as admission. |
| Start | V3 start command terminal0/drained. Original `runtime_acknowledged=false` remains unchanged. Unfiltered AMS samples immediately before start contain no profiler block under the inspected source contract. |
| Status hold | Exact owned AMS app/PID/user/private-path/settings block was observed. File stat was `regular file:2000:770:1:200210:283`, under pinned `directory:2000:700:200388`. V3 held at `remote_file_owner_links_mode`; it did not reach header/runtime acknowledgment. Original held receipt is preserved. |
| Owned stop | Immediate single targeted stop command terminal0/drained; original `completion=false` remains unchanged. No measured navigation or sampler restart followed the hold. |
| V4 export | Parent identity remained pinned. Before/after file stat was `regular file:2000:770:1:200210:6721`; hashes matched before/after and the retained host file. AMS was inactive on both export samples. Original export `completion=false` remains unchanged. |
| V4 validation | Root's retained decoder result has exit0, `complete_art_stream=true`, 94 slices, and `errors=[]`. Original `performance_acceptance=false` and `clock_alignment_to_boottime=false` remain unchanged. No attribution or performance analysis is inferred. |
| Close | `b13-sampling-owned-close-01/remove.terminal.json` exit0/drained; `closed.json` reports task37336 closed with scoped samples restored. Reverb task37175/activity49513882/window48c0110 restored. Target, observer, focus, IME, external-activity hash, device identity and exact production samples compare equal. |
| Release/yield | Root reported claim `6e710...` release **true**, followed by yield message25179. These are attributed root reports; no separate raw release/message tool receipt was included in the named host evidence. |

The prepared `root-b13-sampling-navigation-01.py` source is indexed, but root
reported that it was not executed. Its output directory was absent at archive.
This does not erase the two earlier warmup inputs, and directory absence alone
is not a continuous-monitoring claim.

## Source versions and actual scope

| Source | SHA256 | Role |
| --- | --- | --- |
| V1 | `1f742ae2d8b662cb9ebe71293aac40e0cfa1ff0f86b155c48ebfcfe2cde004cf` | Preserved original; used by failed bind01. |
| V3 | `e49194affc25bd3f1676b34e6b9490ba8eb0189f9f5da4992cd3ceb851af6ef0` | Two NUL-padding/raw-SHA admission edits; successful bind02 and start/status/stop. |
| V4 | `804fa330a60717cfac6f9abaef35821db81c014d5a5ce20fa838c45fa9fa3289` | Exact mode770 acceptance under the existing private-parent controls; used here for export/validate. |

The actual V4 delta is one line in shared `Capture.file()`. **Export-only use was
operational in this attempt, not a phase restriction enforced by the source.**
This archive does not clear future V4 start/status use. No chmod, mode
normalization, restart, input fallback, or capture cap was added. All other
source bytes, including parent, UID/link count, inode/SHA, PID-birth and AMS
checks, match V3. The source-bound delta is preserved in
[source-bindings.json](source-bindings.json).

Eight small source files are copied exactly: V1/V3/V4, root fit/continue,
bind01/bind02, and the preparation receipt. Original preparation
`executed=false` fields remain historical and unchanged. Actual outcomes are
recorded separately. Candidate remains combined b13/e990/a0 with observer06;
there is no isolated marker-effect claim.

The earlier OEM-absence review blocker was withdrawn: no actual dump or source
contradiction justified it. This attempt subsequently retained the exact
AOSP-shaped active owner block and later idle samples. These are observations
of this attempt, not a race-free lock or universal OEM guarantee. Exclusive
coordination and the documented non-atomic observation/dispatch limitation
remain distinct from the recorded outcomes.

## Privacy, evidence, and checks

RD bases:

```text
B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124
P=/mnt/downloads/control-usb-b13-update-fit-prep-20261125-01
```

The raw ART artifact remains at `B/b13-java-sampling-01/export-01/trace.stdout`:
**6,721 bytes**, SHA256
`6629da3966bd9828d6f4011fdc31175b9edba39c79ba3cf13601a7325f08771f`.
Raw screenshots, complete AMS/process dumps, private bindings, runtime device/transport
records, private remote path, and full context/baseline records remain on RD.
The original fit source retains its static device-serial pin; no full runtime
binding/device object is copied. No original file was overwritten. Decoder stdout/stderr are retained exactly,
including carriage returns; the decoder was not rerun.

[evidence-index.json](evidence-index.json) contains 340 original-file descriptors.
Four receipt bundles preserve 164 selected original UTF-8 files as JSON strings;
decoding each value reproduces its original bytes. All receipt/source hashes
were verified. [binding-redacted.json](binding-redacted.json) records descriptors,
safe summaries and binding-equality checks, never full private bindings.
[runtime-reduced.json](runtime-reduced.json) contains redacted AMS owner lines,
file stats and 31 retained-process comparisons, four device-binding equalities,
three context-hash equalities and export hash checks. These are focused host
evidence checks, not new functional tests.

[closure-reduced.json](closure-reduced.json) retains every full-record difference:
collection counters/times and whole QA-registry stdout hash differ. The immediate
post-remove projection still had an invisible finishing `STOPPING` record and
task references, with no QA input/windows. Later after/closed receipts establish
the helper-scoped checks; all-task/process absence, private-data preservation,
whole-dump equality, and continuous isolation are not claimed.

[root-observations.json](root-observations.json) separates root reports from
original machine flags. Intent `outcome=unknown` records remain historical;
later terminal receipts do not overwrite them. [archive-integrity.json](archive-integrity.json)
and `SHA256SUMS` describe host archive verification only.
