# Actual b13 update, normal fit, and navigation trace

Host-only archive of root's actual b13 update, Home/Settings/Home fit, four
ordinary navigation inputs, stopped/restored/exported trace, and completed
close03. Close01 and close02 both refused before input/removal and remain
separate failed attempts. **Historical external preservation is false:** close03
used an explicitly reconciled fresh external baseline. Both lease-release
attempts returned `INVALID_ARGUMENT`; neither is recorded as successful.

No device calls, replay, target-source imports/execution, builds, new tests,
screenshot viewing, or trace analysis were performed by this archiver. Planck
owns analysis. This archive makes no performance or production acceptance claim.

## Actual outcomes and limits

| Stage | Retained evidence / attributed root observation |
| --- | --- |
| Same-key update | `P/b13-app-update-01/install.final.json` records `replacement_verified` for b13, 34,568,537 bytes. Check/stage/install public preservation comparisons are true; original `physical_qualification=false` and `production_ready=false` remain unchanged. Observer06 was preserved. |
| Candidate scope | Source e990 combines the provider-marker change and real Undo-footer fix. Any later comparison concerns the whole combined candidate versus 903; this archive makes no isolated marker-effect claim. |
| Normal fit | Root reported viewing Home, Settings, Home. Display0 task37297, activity239653194, window82bcaa, UID11519, bounds[40,300,1040,1900], density421, rotation0. Original machine fit flags remain false. Caller: Launcher task37296, activity51631433, window2c0d286. |
| Readiness | First `ready/result.json` is false; its query has no SurfaceFlinger source registration. Later readonly `ready-1/result.json` is true. Start has its own fresh readiness query. These are distinct retained records. |
| Capture start | Start acknowledgment exit0, drained. Android capture owner PID1116, UID2000, birth93145317; exact config and owner identity recorded in `start/ready.json`. |
| Navigation | Four input terminals exit0, drained: Settings, Home, Settings, Home. Root reported visually reviewing all four saved images at 1000x1600, density421, rotation0, with no obscuring dialog. Lower fields were not scrolled. Original `semantic_review_pending=true` remains unchanged. |
| Process samples | App PID31364 / UID11519 / birth93133925 and SurfaceFlinger PID1068 / UID1000 / birth2128 match exactly before and after; CLK_TCK100. These are retained Android samples, not live RD-process inspection or continuous monitoring. |
| Stop and restoration | TERM exit0, followed by owned-process absence and zero sessions. Restore commands completed; a separate restore-check confirms raw property `false` and traced/traced_probes/traced_relay all `stopped`. Export binds that check by SHA256. |
| Export | Export terminal0, drained; 3,645,145 bytes, SHA256 `f5d923395dd968bc2c69e8209847e8a178af58745acb38b9378ad33b058a2066`. Byte hash verified on the retained host file; trace was not parsed. |
| Close01 | Root reported terminal1 at `instrumentation_active`, **before any remove**, DC chunk6067. Only `context.json` was saved before the guard. No original guard raw/traceback exists in this attempt; none is reconstructed here. |
| Later readonly reconciliation | Root reported Email `app.smallthings.email.visual.tests/AndroidJUnitRunner`, `mFinished=false`, virtual display659, while physical0 still had the same owned identity and geometry. The later raw snapshot is indexed separately and is not the original failure raw. |
| Close02 source and attempt | `root-b13-close-after-email-02.py`, 1,823 bytes, SHA256 `856ff61bfac260e48ee28d22e26ae8d6103253ec3d4f12bd3febb172ef6fb2d7`. Static comparison shows only close output `-01` -> `-02` changed; all guards remain. Root later executed it: terminal1 `external_activities_changed`, before input/removal, after the owned/geometry/no-instrumentation guards passed. Only `context.json` is saved; the refusal is attributed to root. |
| Close03 | Root reported one execution, terminal0, DC chunk6214. Retained removal terminal0/drained and `closed.json` report exact owned task37297 closed with scoped samples restored. Original Launcher task37296/activity51631433/window2c0d286 restored; fresh external snapshot preserved. |
| Endpoint limits | Immediate post-removal projection still contains an invisible finishing/DESTROYING record, with no QA input/window. Later `after.json` and `closed.json` establish helper-scoped restoration. This is not proof that every Android task/process reference is absent. |
| Lease releases | Original expired claim `179ac...`: `INVALID_ARGUMENT`. Separate fresh cleanup claim `33c2f37d...`: also `INVALID_ARGUMENT`; absent/expired/other cause unresolved. Root-reported tool errors, not true/false or release success. No guessed message IDs. |
| Current root endpoint | Root reported no Root USB jobs/UI/debt and yielding to Reverb. This is attributed to root, separately from retained endpoint samples; no live inspection by the archiver. |
| Earlier c93 refusal | Root reported Gallery draft-dialog refusal before stage/install/launch/input, with readonly reconciliation and release true. No saved original raw was located in the named c93 operation directory. This remains attributed narrative, not a fabricated receipt. |

After Reverb observed no instrumentation and an unowned broker, root obtained
the separate fresh claim and attempted close02. External record drift was
observed after foreign instrumentation; **its cause remains unresolved**. Root
preserved the original before/claims and derived a separate close03 baseline:

- Original external SHA256: `54a1b546ad30dfccf93d1c39a81769db254cad907fb17ab92f2dc2ddb8303ffb`.
- Fresh external SHA256: `864121f46bb62b72c38415bd36fc6fa5d78f44238529a8c732ccc96c25fa0a1d`.

Host comparison confirms only `external_activity_sha256` changed in the derived
before record. Original guard and owned identity are equal, original record
hashes are retained, and the derived before hash is bound separately. Close03
preserved that fresh external snapshot. Historical external preservation remains
false; it is not relabeled as unchanged.

[closure-reduced.json](closure-reduced.json) includes endpoint comparisons and
every full-record difference: collection counters/times and the whole QA-registry
stdout hash differ. The unchanged helper public predicate compares device
identity and exact production samples. Target, observer, focus, IME, and fresh
external hash also match. Neither whole-dump equality nor continuous global
isolation is claimed. Close01/02 have no removal dispatch marker; close03's
original `remove.unknown.json` dispatch marker and later terminal0 are both kept.

## Source and config bindings

The [source packet](../20261125-b13-usb-update-fit-prep-01/RUN.md) was committed as
`992cbcbbeb5f5fb04349d4e98b9e42bc1f555e74`. Its bindings remain unchanged:

- Signed QA: `b13e227f40b9fca124e17b5cf75cc3f5b07f3b436c86fde669db2827186401f4`.
- Source: `e99027b893339fa7bf0bca0d1e8f4221b2294be9`; library a0; observer06 unchanged.
- Actual V3 controller: `8e712094d0c96aaccf06b890159714b693c3fe0c256ae49a6dbd8be280296259`.
- Actual navigation source: `9e2eb80c5f6f2a713ef619570c22b7f544eb9d02d58673da9085d1d950095242`.
- Actual config: `5c9860fe241acecd0bc739712ffdeb1499e0044cb4e2a58a2a11d867fc4edc73`, 1,055 bytes.
- Actual close03 source: `ef4acc2d9e731a6efbfb5ade5ff17472eba911ac792f7c9bbeab294b27f49f65`, 2,878 bytes.

The actual V3 controller equals the [reviewed c93 V3](../20261125-c93-trace-controller-v3-review/README.md)
after the literal `c93` -> `b13` substitution only. The reviewed
startup-identity and independent restoration/export controls remain. Numeric TERM
still has the acknowledged non-atomic interval after its final birth read.
[source-bindings.json](source-bindings.json) records this host text comparison,
actual packet/source hashes, the close02 output-only delta, and close03's explicit
baseline derivation. The original packet and failed attempts remain unchanged.

Config path is `/data/misc/perfetto-configs/control-normal-nav-b13-20261125-01.pbtxt`;
copy and start readback hashes are retained. The config has no file-size or
duration stop; 16MiB is its service buffer allocation, not a lossless-capture claim.
Navigation uses structural guards and 500ms quiet before/after each input, with
full APK hashing outside the input sequence. The helper's `/dev/tty` acknowledgment
is not XML or semantic proof.

## Retention and archive integrity

`B` is `/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124`.
`P` is `/mnt/downloads/control-usb-b13-update-fit-prep-20261125-01`.
Raw private screenshots, trace, queries, process records, contexts, and baseline
dumps remain on RD. Originals were not overwritten. No peer analysis is copied.

[evidence-index.json](evidence-index.json) records 557 retained-file hashes.
The six `receipts-*.json` bundles preserve 309 original UTF-8 files as JSON
strings; decoding each value reproduces the exact original bytes. All decoded
receipts and six copied source/config files were hash-verified. This is archive
integrity verification only, not functional testing or performance validation.

[root-observations.json](root-observations.json) attributes root's actual visual
read states separately from original false/pending fields. Historical
`capture_active=true`, `service_settlement_pending=true`, initial unknown records,
and later terminal results remain intact. Private context is omitted from
[navigation-reduced.json](navigation-reduced.json); original context and image
hashes bind the derived entries. [query-reduced.json](query-reduced.json) retains
literal readiness/session lines with source hashes. Public preservation checks
are point samples and do not qualify inaccessible private app data or migration.
