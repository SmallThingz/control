# One separate strict reanalysis: original USB active diagnostic

The single authorized strict call completed with **exit 0**, **issues []** and
**failures []**, using exact analyzer/profile commit
`19c9ca43449233bd70f0f43b301c5589364ca438`. All eight blocks pass the unchanged
structural checks. Qualification remains **insufficient**: this is one existing
untraced candidate diagnostic, with no baseline or campaign. Absolute performance,
paired performance and production acceptance remain false.

RD evidence directory:
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/active-diagnostic-01/strict-reanalysis-usb-v4-19c9-01`.
The full new `strict-attempt.json` stays there, **292,851 bytes**, SHA256
`a37c61c052eeda43961151e981a4981a2ed496aa7560e52b2f282a80175f4a0f`.
The copied [compact result](result.json) is **11,080 bytes**, SHA256
`0328ae8f91f56aad52e98f299e2004ea246cfd02bbf7c358e1338e42bc4c05e5`.

## Exact invocation and retained inputs

[The invocation](invocation.json) records one `analyze_recordings.inspect_attempt`
call against the original `active-diagnostic-01` root, unchanged f233/a78/e4/e17
expected identities, `data_kind=android_capture`, intended geometry
`1000x1600@0`, and the explicit bound USB profile SHA256
`20da871436c9941e5e9d7678c68aa65d065b48481b13908dd6f1e729d9f32f61`.
No campaign sequence, pair index or role was invented for this diagnostic.

The host command was `python3 -B -u run.py`, with exclusive new stdout/stderr
paths. [The runner](run.py), SHA256
`d0008089bf810fb361c4be733d04ab5dcd835e1498dd2e9f99217db7671039ba`,
verifies the exact [code manifest](code-manifest.json) before importing the frozen
analyzer. The analyzer SHA is `50eeafa21f13d55cbf0795f64a662895c6e88a42da9c8eeb4dc872135ae7648b`.
The separate later campaign-order amendment was not used.
[The DC execution receipt](execution-receipt.json) records terminal exit 0,
chunk `chunk-3964`, 0.626569029 seconds. Stderr is empty.

The original decode remains
`export-inspection-01/control-perf-export-ztlabr98` under the attempt root.
Retrieval SHA256 remains
`2d56dc8eca04e0d5b117a75f43b53f813188497d3561fa06306aeeb4686506c6`;
raw stdout remains `814280c82b54a79aebfced6c6e907913ac82d9e01ef0c97c6e05dd6a0ff9a503`.
There was no new retrieval, decoding, raw-payload copy, metric alteration, build
or device action. The original strict report remains byte-identical:
`53eef60794ec0b9b017d1f3e74310857f8e08e50bc2c78e3651ec4b6319f9b74`,
with its original `unsupported floating window contract` insufficiency preserved.
[Before](inputs-before.json) and [after](inputs-after.json) inventories verify all
original reports, raw/decoded payloads and exact reanalysis code unchanged.

## Structural result and performance boundary

Strict output records 4,217 records, 2,488 frames and 301 snapshots; all loss/error
counters are zero, the owned window attaches/detaches once, and JUnit/final cleanup
is complete. Navigation, editing and theme workloads each retain 100 completed
cycles. The full unchanged environment, chronology, frame-ID, deadline, process,
snapshot, cycle and accounting checks run through the strict one-attempt path.

| Active block | Frames | Miss fraction | p95 frame overrun |
| --- | ---: | ---: | ---: |
| Navigation | 430 | 50.4651% | 39.831921 ms |
| Settings editing | 1,082 | 26.1553% | 8.560276 ms |
| Theme draft | 965 | 39.4819% | 26.509042 ms |

Clean structure does not remove these measured costs. No frame was deduplicated,
discarded or repaired by this compatibility extension. Presentation, idle,
baseline/candidate comparison, campaign eligibility and production readiness are
not established. The root's original component report and runtime archive remain
separate; no historical failure or qualification gate was rewritten.

[The transfer manifest](transfer-manifest.json) verifies seven small RD receipts,
24,830 bytes in total. Only those receipts and the small invocation script are
archived here; the full strict report, all five decoded payloads and original
instrumentation stdout remain on RD.
