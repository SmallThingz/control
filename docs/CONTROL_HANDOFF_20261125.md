# Control continuation — 25 November 2026

Work remains active. **Production readiness is not accepted.** The user authorized parallel implementation, actual phone QA, readable floating windows, live QA updates and continued work. No user answer or new permission is pending. Reverb coordination remains active; no cancellation of its work or replacement of the shared contract was observed.

## Current source and artifacts

The continuation branch is `codex/resume-control-ui` in `/workspace/control`. Main includes lifecycle/library `31cbe7e`, marker lookup `b3a8189`, Undo feedback fix `df3575e`, spacing library pin `16c695f`, and disabled-controller rendering optimization `045b571`. Documentation HEAD is not an APK build identity.

Both QA handsets currently have **3c16ae6ce82fdf32f9edabd7109ec595a19b82168e43e563530c1dae3ca2baaa**, built from **01be3f8e1f87b9a7668b64a2ab84df34ff406583**, library **d3aced695a49d193f32edfb9abb21236c5147bfc**. The candidate is published on `codex/segmented-spacing-candidate-20261125`; the library is published on `codex/segmented-content-spacing-20261125`. Root's separately published344a4d8 has the same full tree, but is not the actual build commit.

| Spacing artifact | Bytes | SHA256 |
| --- | ---: | --- |
| QA, signer52e | 34,568,537 | `3c16ae6ce82fdf32f9edabd7109ec595a19b82168e43e563530c1dae3ca2baaa` |
| Undeployed release, signer7ec | 34,494,635 | `180c341660e0585853cfb357ffc0391f399822d19717c6341cf2157cd23c48a8` |
| Separate native UI test APK | 16,076,509 | `95724a2dab228af444f08f47d24592dd14f8b4a8eab25a212abe5ca09c38409a` |

The library change adds8dp side padding to segmented content. Of925 previous library files, only NativeSegmentedControl changes; the new two-method geometry test raises the manifest to926. All924 other previous hashes are unchanged. QA/release builds, explicit Android compilation, signing and audits passed. **57 targeted JVM tests passed**, zero failures/errors/skips; this is not a fresh rerun of the earlier200 b13 tests. Lint retained150 warnings and zero errors. Root verified all96 files in the [build archive](qa/20261125-segmented-spacing-build/README.md).

**Next build, not yet installed:** source **b4d1fae436b01b18ee74a29929b34837977dbbaa**, direct parent01be3, unchanged d3 library, published on `codex/hidden-controller-render-candidate-20261125`. Its four-line guard skips hidden controller bindings when immutable `externalBridge=false`; enabled behavior is unchanged. Exact-method host controls passed341 cases, including negative controls. These do not prove Android speedup. QA/release builds, signing and audits have completed;57 targeted JVM tests passed. Signed QA1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8 is34,552,153 bytes; undeployed release688ddcedce27399bf46c9cc9909d1160778c7f7d392be0e54e5c14efc8bb1daf is34,478,251 bytes. Sealed handoff SHA256 is444fa7017d5d465b47cf098dc3498bd309cb911e3ddda6fe5192d157dd373f49. New R8 mapping is9b78dfa6…, so observer reuse needs a fresh compatibility supplement. [Host evidence](../.tmp/control-hidden-controller-render-v1/README.md) is integrated as3667ddb.

## Actual USB results

Root is the **sole USB operator**. The b13→3c16 normal same-key update completed with target UID11519, observer UID11522, production and caller preserved. Root opened task37347 in a1000×1600 content window at421dpi/r0, individually viewed Home, Settings, lower fields and Home again, and confirmed separated Provider labels and readable controls. Empty credential placeholders were observed; no credential or Start input was sent.

The first Settings helper held on `module_drift` **before input** because its APP/DRIVER constants still referenced the prior candidate. The original is retained. A separate corrected helper changed only those constants, preserving all function ASTs. Fresh Settings02, lower scroll01, Back01 and exact owned close01 completed. Caller Reverb task37175/activity49513882/window94c2496 returned. Epicurus is archiving those actual receipts and source corrections; [earlier preparation](qa/20261125-spacing-usb-update-fit-prep-01/README.md) remains historical.

Observer06 static compatibility with3c16 passed: zero DEX collisions/missing references, all67 external method/field references reconciled, eight shared JAR hashes and75 keep types checked. Static checks do not prove runtime behavior. See [compatibility and full-run preparation](qa/20261125-observer06-spacing-host/README.md).

**Actual3c16 full100 completed naturally:** instrumentation exit0, **two JUnit tests passed in145.639s**. Its raw stdout is4,253,945 bytes, SHA256 `4b076172c80ab4b6d3d41fd2fe4bfe36cc4cdfcf2c071e58e2e22b31dadafe49`; stderr is empty. Strict analysis retained100/100/100 cycles,301 snapshots and2,881 frames, with no structural failures or recorder loss. **Performance gates failed:** p95 overruns are31.414557/7.537468/4.715449ms for navigation/edit/theme; navigation p99 is40.121941ms. Edit/theme p99 are13.128620/9.132144ms. Budgets remain p95≤0 and p99≤16.666667ms at recorded60Hz. Root verified all30 exact copied files in the [actual analysis archive](qa/20261125-spacing-full100-analysis-01/README.md). Fourteen expanded semantic endpoint checks are true, and the exact Reverb caller is restored. An earlier message incorrectly called seven aggregate checks fourteen; that report was corrected before a distinct actual fourteen-check file was produced. The raw global QA registry hash changed; full raw equality is not claimed. Final root lease release returnedtrue; message25260 records actual terminal/yield. Root has no USB UI, profiler, job or restoration debt.

Full run lives on RD under:
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/active-spacing-full100-01/`.

Earlier903 full100 passed two functional tests but failed p95 frame-overrun budgets for all three workloads and navigation p99. Those failures remain retained. The thresholds remain p95 overrun≤0 and p99≤one recorded refresh interval. No budget waiver or shortened replacement campaign is implied.

## Method attribution and next optimization

Both b13 Java attempts are now archived. [Attempt01](qa/20261125-b13-java-sampling-attempt-01/README.md) corrected Android's NUL-padded command-line parsing, then stopped immediately at a trace-file mode guard with **no measured navigation**. Its6,721-byte complete ART stream has94 slices. Mode770 was accepted only beneath the unchanged shell-owned private700 directory; no chmod occurred.

[Capture02](qa/20261125-b13-java-sampling-capture-02/README.md) used a fresh process and corrected private-parent checks. Two ordinary Settings/Home cycles, four inputs, exact owned stop/export and closure completed. Root individually verified all four images. Its200,005-byte ART stream has3,305 slices and errors[]. SHA256 is `abf6105757d2236f6411e49ff43e069200bb0fa5a79e0a193ad5c8ada40f2386`. Caller restoration passed. The expired lease release returned `INVALID_ARGUMENT`, not success; actual yield was reported separately. Old capture/task identities must never become new admission.

The [method analysis](qa/20261125-b13-java-method-analysis-02/README.md) found repeated rendering, credential binding and selection-contrast work. Render's eight closed sampled intervals total71.667ms inclusive wall time; credential binding11 intervals total31.687ms and selection preparation14 intervals total19.569ms. These overlap, are sampled wall time rather than CPU share, and do not establish frame causality. All3,305 rows remain, including94 unfinished intervals. No BOOTTIME/frame join is claimed.

Planck is assessing whether only the initial ChatGPT bind can be deferred to the already-required render without changing retained drafts, selection, editor state or exceptions. Cloudflare restoration cannot simply be removed. Newton is independently testing exact runtime-generated256-channel luminance lookup equivalence and cold initialization cost in an isolated library worktree. Neither experiment is stacked into the candidate before the b4 comparison.

Native CPU sampling remains unexecuted. Halley prepared a temporary ordinary traced_perf lifecycle; root found a cleanup gap when enable acknowledges and no producer starts. A separate correction27e8464 adds explicit known-terminal pre-capture abort with34 focused host controls passing; root source review remains pending before device use. No security/kernel property changes, daemon killing, foreign producer stop or unknown-outcome replay is authorized. Native capture is only useful if the new candidate's ordinary trace leaves native attribution unresolved.

## Actual CM results and connected-MCP gap

Averroes is the **sole CM operator**. The isolated native UI fixture was freshly installed as UID10743. **Exactly two NativeSegmentedSpacingIntegrationTest methods passed in0.582s**, terminal instrumentation code−1, command exit0 and empty stderr. They cover real unattached View measurement for compact widths, font scale, RTL, insets and rebound selection; they do not establish rendered pixels or performance. Root read the named statuses and verified55 archived files. See [actual headless run](qa/20261125-segmented-spacing-cm-headless/README.md).

The3c16 same-key update passed12 preservation checks. Owned task8886 was resized to logical1560×1220, scale0.7, physical1092×854 at464dpi/r0. Home/Settings were readable. Dark selection then Auto restoration completed with final hierarchy equal to the original and Apply disabled. Provider labels were visibly separated.

**Provider selection/Undo is not yet accepted.** Its tap held after input on `ime_input_conflict`; the empty Tunnel ID editor was focused. The driver captured an image before settling and admitted a point without requiring the intended control in the current hierarchy. That is a concrete QA-driver admission defect, not evidence of an app Provider defect. No text, Apply or Start was sent. One owned editor Back and one owned task close occurred; separate read-only reconciliation confirmed QA task/window absence, hidden IME, caller restoration and12 checks. All streams reached terminal empty EOF and the lease released. Averroes is preparing a fresh settled target-present attempt after peer handback. See [bounded actual UI outcome](qa/20261125-segmented-cm-ui-01/README.md).

Earlier local integration checks remain valid for their exact artifacts: plain/missing/long descriptions, genuine provider Deny and distinct-provider Allow, saved ON across navigation, then local OFF/Apply/reopen. The b13 fix was verified by persisted-Deny Apply then Undo: footer absent, all three switches OFF, Apply disabled, hierarchy matching clean state. This does not revoke provider grants. [Actual b13 result](qa/20261124-control-app/e990-cm-undo-runtime-01/README.md) and [closure](qa/20261124-control-app/e990-cm-undo-runtime-01/CLOSURE.md) remain separate.

CM's saved `control-user-floating-size` preference is logical1560×1220, scale0.7; preserve later user adjustments. Do not reopen old absent or closed tasks. No fullscreen fallback or global font/density/rotation changes.

A legitimate fresh connector credential remains unavailable. The direct issuer attempt had no HTTP response; a separate normal verified-TLS proxy request returned **HTTP403, “Your request was blocked.”** Neither produced a credential. No bypass, spoofing, fake credentials or production-secret reuse. ExternalBridge is unsupported in this artifact; no supported credential-free startup path was found.

Real connected MCP remains unverified: agent-requested Control Reject/Accept plus provider Deny/Allow, readyConnections>0, authenticated status/echo/read/write, inactive→active discovery, revocation/stale routes, zero disabled-provider binds, and persisted-grant recovery after process death/same-key update. The exposed CM connector metadata still has the old schema; implemented active/inactive discovery and request_enable do not prove deployment.

No independent recovery route to the same CM handset is verified. CM Termux still traverses Control; a detached script is not an independent interactive channel, and the separate USB phone does not provide CM recovery. Genuine QA recovery, independent same-handset recovery and exact compatible installed-production grant/signature/rollback evidence remain necessary before production self-update. Production is untouched. See [recovery assessment](qa/20261124-control-app/recovery/README.md).

## Parallel ownership and continuation

- Root: source/evidence integration, handoff, sole USB operation; next verify sealed b4 artifact and fresh observer compatibility, then same-method comparison.
- Pascal: b4 QA/release signing, audits and immutable build handoff; no library fixture rebuild because d3 is unchanged.
- Aristotle: actual3c16 full100 analysis complete; b4 observer compatibility and fresh full100 preparation.
- Averroes: sole CM operator; correct settled target admission and finish Provider selection/Undo after actual peer handback.
- Planck: initial ChatGPT binding source-equivalence assessment, without premature implementation.
- Newton: isolated exact256-channel luminance experiment; no phone action or candidate merge.
- Halley: native pre-capture cleanup fix and focused negative controls; no native capture yet.
- Epicurus: host-only USB3c16 actual update/fit/correction archive.

Use isolated RD worktrees; never edit shared tracked RD checkout or inspect, existence-check, query or signal protected RD PID21768. No broad RD process scans, emulators or runtime/build/compute caps. Preserve artifacts, caches, failures, history and credentials. Keep secrets/private raw UI out of Git. Expired leases do not establish device availability; actual jobs and restoration debts govern handoff. Main commits are root-owned; agents return isolated commits.

Cloud root disk is scarce. Heavy outputs belong in cloud `/dev/shm` or RD disk, not RD's full `/dev/shm`. The old plugin-discovery worktree was preserved in RAM with its original alias and repaired Git metadata. Earlier qualification history and failed gates remain in [production qualification](CONTROL_PRODUCTION_QUALIFICATION_20261124.md).
