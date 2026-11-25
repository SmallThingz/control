# sRGB numeric CM fixture: host preparation

This packet contains two concrete derivatives for Averroes, the sole CM operator.
Newton owns their implementation and host review (ownership message25379).
No phone, installer, instrumentation, APK build, production code, or main checkout
was operated or changed while preparing it. Runtime qualification is still pending.

The exact artifact source identity is Control
`7530138778fd37429fe5d9f00834b32426edfd2e` with library
`7e4b0c382d255d4251e60c81306c35a2eeb1977d`; a root cherry-pick is not substituted.
The frozen Android fixture source SHA-256 is
`2efa7da5c3497a78508858be114be232669b1ca9a4ebee8a20c509a0c796f14f`.

## Three-method headless derivative

[`source/run_headless_srgb.py`](source/run_headless_srgb.py) derives from the archived
`run_headless_segmented.py` SHA-256
`b60cd2338ef64b6c328569b98c787f144457c30063f047a3ece308651d55fb2a`.
It selects exactly these `smallthingz.ui.controls.SrgbLuminanceAndroidTest` methods:

- `everyRuntimeTableEntryMatchesTheOriginalChannelBits`
- `fullArgbLuminanceMatchesOriginalBitsAcrossRepresentativeColors`
- `alphaIsIgnoredForEveryPrefixAcrossRepresentativeRgb`

The package remains `app.smallthingz.control.nativeui.tests`, self-targeting through
`androidx.test.runner.AndroidJUnitRunner`. The parser requires three paired named
successes, unique indices1/2/3, `numtests=3`, one `OK (3 tests)`, a final terminal
instrumentation code−1, and command exit0. Premature/duplicate terminal records,
trailing failures, omissions, wrong identities and unknown command exits cannot pass.
The new reserved attempt prefix is `srgb-7e-`; existing attempts are never reused.

Only `reserve_attempt` and `validate_stdout` differ as functions: the former changes
only the prefix; the latter changes count/index/qualification labels. All other
functions, including identity admission, private sinks, helper verification, dispatch,
stream retention and no-replay handling, are AST-identical to the reviewed parent.
No hard runtime timeout, polling killer, signal, or automatic retry was added.

## Preserving replacement derivative

[`source/replace_nativeui_srgb.py`](source/replace_nativeui_srgb.py) derives from the
archived fresh-only installer SHA-256
`f78f028fc89deed6af92eafb2928303e7f57b84e8be05fb82e9dbd15f2dda379`.
The original stays unchanged. Its absence admission and `pm install -R` cannot be
used for the fixture already installed on CM.

The replacement requires the old monolithic APK
`95724a2dab228af444f08f47d24592dd14f8b4a8eab25a212abe5ca09c38409a`
(16,076,509 bytes), UID10743, exact package and self-target runner before admission
and again before dispatch. It checks the staged new payload twice, invokes exactly
one `pm install -r --user 0`, then requires the exact new APK and the same UID10743.
There is no uninstall, clear, downgrade, permission-grant, fresh fallback, or test
dispatch. The existing QA/production snapshots and comparison remain in place.

The installed fixture's archived public certificate is
`8f5ae8eba6876572b86c6838f395e74402e1b79d1ff2fbef4cc279fa28455825`,
distinct from the QA app's signer. A sealed audit must establish that the new APK
has that same certificate, genuine package, self-target runner, no shared UID and
no testOnly requirement. The helper requires the audited certificate and sealed
handoff/fixture-receipt hashes as bindings. It does not extract a certificate from
DEX or rerun a signer tool on the phone; Android package replacement enforces
signature compatibility. Successful `pm` output alone is insufficient: postidentity
and preservation checks must also pass.

`Runtime.command` and every other Runtime method except `installed` are unchanged;
`absent` is removed because exact existing identity replaces it. Partial stdout and
stderr remain in exclusive files, with an unknown receipt before dispatch. Unknown
or interrupted operations are never replayed. A new attempt name is not permission
to retry an unknown operation. Before/after observations are point samples, not
continuous isolation; the final admission and package-manager operation are not
atomic. Private fixture-data byte equality is not independently measured; no
data-clearing operation is requested.

## Artifact binding and later invocation

**This source packet is not artifact-bound or ready for device execution.** The new
APK path/hash/size, current installed QA hash, audited certificate, sealed-handoff
hash and fixture-receipt hash are deliberately `None` in the replacement source.
`validate_bindings` refuses them before Runtime creation or any metadata command.
No sealed APK identity is inferred from build progress, a signer-label wrapper
failure, or its later successful metadata reconciliation.

After Pascal supplies the sealed handoff, the source owner must bind only those
seven fields from the actual audit/current CM baseline, require the same8f5a signer,
and report the resulting source hash to Averroes. `APK` must be the established
staging child `nativeui-tests-srgb-<first-eight-APK-hash>.apk`; helper8cd277 and the
existing boot/QA UID guards remain unchanged. Retain the original wrapper failure
and reconciliation as separate evidence. APK/runner/package/source audit and
Averroes's fresh exclusive device admission remain required.

Invocation shapes, **not executable sealed commands yet**:

```text
python -B replace_nativeui_srgb.py check --attempt cm-nativeui-srgb-check-01
python -B replace_nativeui_srgb.py replace --attempt cm-nativeui-srgb-replace-01
python -B run_headless_srgb.py --apk-sha256 <SEALED_FIXTURE_SHA256> \
  --runner androidx.test.runner.AndroidJUnitRunner \
  --attempt-dir /data/local/.tmp/control-cm-provider-e4-20261124/code/srgb-7e-01
```

The optional headless `--app-sha256` is an independently audited current QA hash,
not the fixture hash. Its samples do not establish continuous global preservation.
Averroes handles actual staging, replacement, execution and any unknown outcome.

## Focused host evidence

- [Parser controls](review/parser-controls-result.json): 17/17 passed against the
  actual derivative, using only selected pure AST and the argv expression. No
  operational module import, helper, subprocess, or device call occurred.
- [Source delta](review/source-delta.json): exact parent/source pins and unchanged
  functions. Existing transport controls are reused by AST identity, not rerun.
- [Replacement controls](review/replacement-controls-result.json): 46/46 passed on
  the first run, using selected AST and in-memory fake metadata/command results.
  These cover pending/invalid bindings, zero-operation preflight refusal, one exact
  replacement, initial/late old identity and payload drift, unchanged UID, false
  preservation, existing receipts, failed/unknown terminals and interruption with
  no postwork/replay. All identities used by the fakes are labeled synthetic. The
  five retained parent transport controls were not rerun; exact command-AST
  identity permits reusing their bounded evidence. This is not Android install proof.

Original archives and the earlier14 JVM tests remain untouched; that suite was
not rerun. Host controls use owned RAM output under
`/dev/shm/codex-srgb-cm-review-20261125/` and exercise only this parser/replacement
delta. No performance or Android numeric acceptance is claimed.
