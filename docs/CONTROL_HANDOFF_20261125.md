# Control continuation — 25 November 2026

Work is active; production readiness is **not accepted**. The user authorized
parallel implementation, actual phone QA, readable floating windows, live QA
updates, and continued work. No new permission or user response is pending.

## Current source and artifacts

The installed b13 candidate is **e99027b893339fa7bf0bca0d1e8f4221b2294be9**, published
on `codex/settings-status-candidate-20261125`. Its parent is marker candidate
`462b65bd6051c9054e83221171ecb40f87e6358c`, itself on lifecycle candidate
`bd555487b3c746c65006b606fe1dab2ac7197977`. Shared library remains
**a0e6cc74e6a5b16e4a4717e614d08aadab02ba88**, published on
`codex/e17-icon-density-guard`. Reverb coordination remains active; there is no
observed cancellation of that work or permission to replace the shared contract.

The continuation branch is `codex/resume-control-ui` in `/workspace/control`.
Production changes are integrated there: lifecycle/library `31cbe7e`, marker
lookup `b3a8189`, and the actual Undo feedback fix `df3575e`. Native commit
`4534da1` adds tests only. Documentation branch HEAD is not an APK source identity.

| Final e990 artifact | Bytes | SHA256 |
| --- | ---: | --- |
| QA, signer52e | 34,568,537 | `b13e227f40b9fca124e17b5cf75cc3f5b07f3b436c86fde669db2827186401f4` |
| Release, signer7ec | 34,494,635 | `06c4ee6e5c297d24ac1674e8c808dfb20a5139d5737be807045ae5a99482ee17` |

The release is **undeployed**. QA and release builds, signing, payload pairing
and audits passed. **200 JVM tests passed**, zero failures/errors/skips; explicit
Android test compilation and lint passed. Both lint runs have the same 150 warning
signatures and zero errors/fatals. All 1691 Control and 925 library source hashes
were stable. Earlier locked/offline native execution passed 8 request-enable
tests plus the public HTTP transport test; native production source is unchanged.
See [the exact build archive](qa/20261125-settings-status-build/README.md).
Intermediate c93 marker-only APKs were built and preserved, but never installed.

The new built UI candidate is **01be3f8e1f87b9a7668b64a2ab84df34ff406583**,
direct parent e990, published on `codex/segmented-spacing-candidate-20261125`.
Root's separately published **344a4d8cbcd2442a01c18047a6e0662c0050a2c9** has the
identical full tree `c9337bf95d05b87da47c21c12d0a5d7edde63723`, but is not the
actual build commit. Preserve both identities; no rebuild or relabel is implied.
Its only Control change is the library manifest pin to
**d3aced695a49d193f32edfb9abb21236c5147bfc**. Of 925 previous library files, only
`NativeSegmentedControl.kt` changes; the new two-method geometry regression file
raises the manifest to 926. The production default adds 8dp horizontal padding on
each side of segment content. All 924 other previous file hashes are unchanged.
Shared wrapping, RTL/input semantics and explicit custom styles remain in place.
Independent source review passed; the two Android methods compile but have not
run. QA and release builds, signing and audits have completed; 57 targeted JVM
tests passed with zero failures, errors or skips. These are not a fresh rerun of
all 200 b13 tests. New QA SHA256 is
`3c16ae6ce82fdf32f9edabd7109ec595a19b82168e43e563530c1dae3ca2baaa`
(34,568,537 bytes); undeployed release is
`180c341660e0585853cfb357ffc0391f399822d19717c6341cf2157cd23c48a8`
(34,494,635 bytes). The isolated two-method test APK is
`95724a2dab228af444f08f47d24592dd14f8b4a8eab25a212abe5ca09c38409a`
(16,076,509 bytes), package `app.smallthingz.control.nativeui.tests`.
Averroes owns actual CM tests and post-fix fit. Installed USB b13 and its mapping
remain unchanged for the current sampling run; runtime acceptance is pending.
The [completed build archive](qa/20261125-segmented-spacing-build/README.md)
retains exact commands, signatures, source inventories and original wrapper
failures. Root verified all 96 archived files against its manifest.

## USB runtime and performance

Root is the **sole USB operator**. Exact b13 replaced903 successfully; target UID,
IME, observer06, production-app samples, caller and external activities passed
the declared update checks. Production remains untouched. Owned task 37297,
activity 239653194/window 82bcaa, is 1000×1600 at 421dpi/r0/display0. Fresh Home and
Settings were readable. Two ordinary Settings/Back cycles completed; root
individually viewed all four resulting screenshots. No credentials or Start were
used. Lower Settings fields were not separately scrolled in this b13 fit.

The ordinary-input trace is 3,645,145 bytes,
`f5d923395dd968bc2c69e8209847e8a178af58745acb38b9378ad33b058a2066`.
App 31364/UID11519/birth 93133925ticks and SurfaceFlinger 1068/UID1000/birth 2128
match before and after, CLK_TCK 100. Original tracing property `false` and all
three stopped services were restored; owned capture ended and zero sessions
remained. Initial source readiness lacked FrameTimeline; one later read-only
sample succeeded. No enable/start retry occurred. Planck is analyzing the same
four-input method with fresh trace identities. This compares the combined
marker+status candidate, not an isolated marker effect.

**Cleanup completed:** close01 refused before input on foreign Email
instrumentation; close02 refused before input on changed external activity
records. Original failures and raw reconciliation remain. Close03 preserved a
fresh foreign-activity baseline and removed only unchanged owned task 37297.
Original Launcher task 37296/activity 51631433/window 2c0d286 returned; target,
observer, production/public samples and IME passed. Historical external-record
preservation is explicitly **not claimed**, and the cause of that drift remains
unresolved. Both expired lease releases returned `INVALID_ARGUMENT`, not
success. That turn ended with no root USB job, UI or restoration debt; Reverb
received the immediate handoff. A new sampling turn owns task37336, activity
25062565/window488fc3d at the same geometry. Original caller is Reverb37175,
activity49513882/window48c0110. Warm Settings/Back completed and were visually
checked. Initial read-only process binding refused Android NUL-padded cmdline
before any profiler start; exact raw bytes and failure are retained. Cleanup of
this new task subsequently completed normally, restoring the exact Reverb caller
and passing the existing preservation checks. The final cooperative lease was
released successfully; message25179 records actual terminal/yield.

The corrected NUL-padding parser retained the full raw command-line hash. Java
sampler start succeeded for PID12488/UID11519/birth93408027ticks. Status verified
the exact owned AMS profiler, then refused Android's trace file mode770. Root
immediately stopped that owned profiler; **no measured navigation inputs ran**.
An export-only mode correction accepted this specific mode beneath the unchanged
shell-owned private700 directory, with no chmod. The inactive AMS state and
stable source/export hashes passed. The retained 6,721-byte diagnostic has SHA256
`6629da3966bd9828d6f4011fdc31175b9edba39c79ba3cf13601a7325f08771f`.
The pinned v49 decoder exited0 with 94 slices and no error/data-loss stats,
confirming a complete ART stream. This is sampler capability evidence, not
navigation attribution, clock alignment or performance acceptance. No profiler
restart occurred in that turn; next sampling needs fresh admission and binding.

The new [b13 analysis](qa/20261125-b13-normal-navigation-analysis-01/README.md)
reused two queries, both exit0, with matching config semantics. Settings
handler-to-frame time changed from 52.020/22.678 to 11.933/14.939 ms; main Running
changed from 48.430/20.943 to 10.978/13.875 ms. Residual RenderThread DrawFrames is
15.610/14.015 ms. All 69 app frames are retained: four deadline-miss labels and 65
buffer-stuffing labels. The latter also report on-time finish; they are not 65
independent over-budget executions. This short sequential comparison supports
neither isolated marker causality nor performance acceptance. Planck prepares
a separately owned Java-sampling diagnostic on unchanged b13; native rendering
cost remains separately unresolved.

Earlier 903 normal-input analysis found 48.430/20.943ms main-thread CPU before the
initial Settings frames, versus 2.944/1.735ms runnable delay. Both Settings frames
missed deadlines; Back reported no jank. Named slices did not attribute that CPU
to a Java method. No-flush/discard configuration flags remain explicit limits.
See [comparison method](qa/20261125-usb903-normal-navigation-analysis-01/NEXT_CAPTURE.md)
and [903 analysis](qa/20261125-usb903-normal-navigation-analysis-01/README.md).

Earlier full903/observer06 instrumentation completed 100 navigation, 100 edit/Undo
and100 theme/Undo cycles, 301 snapshots and 2,903 frames. Two JUnit tests and all 14
endpoint checks passed, with no workload/structural issues or recorder loss.
**Performance gates failed:** p95 overruns 34.114171/7.280563/5.238484ms; navigation
p99 also failed. Earlier F1 failures remain retained. Neither a small diagnostic
nor a source optimization establishes production performance acceptance.

## CM runtime and connected-MCP gap

Averroes is the **sole CM operator**. Actual 903 local Integrations checks completed:
plain/missing/long descriptions; genuine provider Deny; distinct-provider Allow;
saved ON after navigation; local OFF/Apply and reopened all-OFF state with Apply
disabled. These are local consent/opt-in checks, not remote MCP calls or provider
grant revocation. See [actual consent archive](qa/20261124-control-app/bd555-cm-local-integration-01/README.md).

Those checks exposed stale pending feedback after denied Apply then Undo.
The e990 fix clears obsolete draft feedback while preserving unrelated errors,
configuration-only feedback and authorization. Seven focused regression tests
passed with original-code and blanket-clear negative controls. **Actual b13 CM
verification passed:** persisted-Deny Apply then Undo clears the footer, returns
all three switches OFF and disables Apply; the final hierarchy matches the clean
pre-toggle state. No ledger reset, regrant or credential was used. See
[the runtime result](qa/20261124-control-app/e990-cm-undo-runtime-01/README.md).

Owned task8867 was closed exactly once. Its immediate finishing sample failed;
separate read-only reconciliation then confirmed absence, twelve preservation
checks, unchanged QA files and original YouTube caller restoration. The lease
was released; no CM job/UI/lease remains. See
[closure evidence](qa/20261124-control-app/e990-cm-undo-runtime-01/CLOSURE.md).

CM preference `control-user-floating-size` was saved and read back: logical
1560×1220 at scale 0.7, physical 1092×854. Preserve later user size changes. Do not
reopen old absent 8831 or closed 8851/8866/8867. No fullscreen fallback or global
font/density/rotation writes.

A legitimate fresh connector credential is still unavailable. The direct issuer
attempt had no HTTP response; the separate normal HTTPS proxy request returned
**403, “Your request was blocked.”** Neither produced a credential. No bypass,
spoofed headers, fake credentials or production-secret reuse is authorized.
ExternalBridge is unsupported in this artifact; source review found no supported
fresh credential-free local MCP startup path. Opening the installed production
app cannot be assumed read-only because it may resume a persisted controller.

A source-only recovery review also confirms that no independent recovery route
to the same CM handset is verified. CM Termux still traverses Control. The
candidate's same-key package-replacement recovery requires a compatible persisted
grant (formats 2–4), an unchanged provider, notification admission, the same boot
and an advanced update timestamp; it creates a new pairing and does not retain
in-flight request capabilities. The installed production version's compatible
grant is unverified. Complete genuine QA recovery and establish an independent
same-handset recovery route before a production self-update; the separate USB
phone does not supply one. See the retained
[recovery assessment](qa/20261124-control-app/recovery/README.md).

Still unverified: real agent-requested Control Reject/Accept plus provider
Deny/Allow, readyConnections>0, authenticated status/echo/read/write, inactive→
active discovery, revocation and stale-route rejection, zero disabled-provider
binds, and persisted-grant recovery after process death/same-key update. The
exposed CM connector metadata also still shows the old schema. Source/native
support for active/inactive discovery and request_enable does not establish its
deployment or external metadata refresh.

## Parallel ownership and next actions

- Root: USB cleanup is complete and the phone yielded. Review source/evidence
  and prepare the next method-attribution capture before fresh device admission.
- Averroes: b13 CM Undo verification and cleanup complete (`2236ffb`, `9e1e38f`);
  awaits the next sealed spacing candidate, with CM unclaimed.
- Planck: b13 analysis complete, integrated as `444649a`; prepares the smallest
  guarded Java-sampling diagnostic, host-only until root device admission.
- Halley: shared Provider spacing fix complete at library `d3aced695a49d193f32edfb9abb21236c5147bfc`,
  published on `codex/segmented-content-spacing-20261125`; one production line
  adds 8dp side padding, two Android test methods compile but have not run.
  Pascal independently reviewed it. Existing installed b13 still uses a0.
- Newton: actual b13 archive `eaab168` integrated as `bf419cd`; available for
  independent review of the pending Java-sampling controller.
- Pascal: prepares an exact e990-parent candidate with only the reviewed library
  pin update, then QA/release and two-method library-test packaging in parallel
  with root sampling of unchanged b13.

Use isolated RD worktrees; never edit the shared tracked RD checkout or inspect/
signal protected RD PID 21768. Do not cap workloads or use an emulator. Preserve
canonical artifacts, caches, raw evidence, installed data and credentials. Keep
secrets/private raw UI out of Git. Lease expiry does not establish availability;
actual commands and restoration debts govern shared-phone coordination.

The completed old plugin-discovery worktree was moved with 2,496 matching entries
to `/dev/shm/control-plugin-discovery-docs-v1-preserved`; its original path remains
an alias and Git metadata was repaired. Cloud disk is scarce; large new outputs
belong in cloud RAM or RD disk, not RD's full `/dev/shm`.

Full earlier evidence and failed gates remain in
[production qualification](CONTROL_PRODUCTION_QUALIFICATION_20261124.md).
