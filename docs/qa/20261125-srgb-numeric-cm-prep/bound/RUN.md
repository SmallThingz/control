# Sealed e055 fixture packet for Averroes

Host preparation only. Averroes is the sole device operator. Root reviewed the
unbound behavior; the bound source changes only seven input assignments and the
module's preparation-status wording. All functions are unchanged. The 17 parser
and 46 replacement controls remain historical and were not rerun.

Source identity: Control `7530138778fd37429fe5d9f00834b32426edfd2e`, library
`7e4b0c382d255d4251e60c81306c35a2eeb1977d`.
Sealed handoff SHA-256:
`feec95a7798df9b21b41cb607db32777a6fec2a292077f3fe703d5c37fcb891c`.
Fixture receipt SHA-256:
`85b0ca614155810dc3bb6c18e888d4c29c570340e891082dcfb8315b6a1e8da2`.

| Input | Exact binding |
| --- | --- |
| Fixture APK | `e0553260f86e55eafe368d03bed1e6e2f531a58451dc5af7e70617b69b8f985c`, 16,080,553 bytes |
| Fixture signer | `8f5ae8eba6876572b86c6838f395e74402e1b79d1ff2fbef4cc279fa28455825` — same as installed95724 |
| Expected QA **after its update** | `d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f`, 34,552,153 bytes |
| Existing fixture | `95724a2dab228af444f08f47d24592dd14f8b4a8eab25a212abe5ca09c38409a`, 16,076,509 bytes, UID10743 |
| Package / self-target | `app.smallthingz.control.nativeui.tests` |
| Runner | `androidx.test.runner.AndroidJUnitRunner` |

Both actual RAM APKs were whole-file hashed against the sealed receipts. The actual
manifest and signer logs were hash-checked and read: package/target/runner and8f5a
match, no shared UID or testOnly attribute. No signer/build command was rerun.
The original signer-label wrapper failure and separate successful reconciliation
are copied unchanged under `provenance/`; no original failure is relabeled a pass.

## Ordering and fresh operator admission

1. Averroes completes the separately owned QA update from b4/103785 to753/d3e8,
   obtains its known terminal/preservation receipts, and verifies d3e8 is installed.
   This fixture packet intentionally rejects the old b4 QA hash. It does not update QA.
2. Before replacement and again before instrumentation, obtain fresh operator evidence
   of **no owned fixture instrumentation and no owned fixture job active**. All prior
   fixture jobs must have known terminal outcomes. An unknown old job is a hold, not
   permission to reinstall or run again. Preserve normal caller/focus/IME state and
   coordinate the actual CM interval; no whole-phone idle claim is implied.
3. Confirm old fixture95724/UID10743 and the helper/boot guards. Stage only the exact
   audited fixture and bound sources using the established private staging protocol.
   These are operator preconditions; this host packet has performed none of them.

RAM fixture source:
`/dev/shm/control-srgb-channel-library-transfer-pascal-v1/.tmp/control-nativeui-tests.apk`.
Its device destination is exactly:
`/data/local/.tmp/control-cm-provider-e4-20261124/nativeui-tests-srgb-e0553260.apk`.

Stage these two bound sources under the established root-owned private `code/`
directory, beside exact helper `qa_recovery.py` SHA-256
`8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2`:

- `replace_nativeui_srgb.py`
- `run_headless_srgb.py`

Their full hashes are in [`manifest.json`](manifest.json) and
[`binding-freeze.json`](binding-freeze.json). Never substitute the unbound files in
`../source/`. Each attempt below must be new; never overwrite or remove an old attempt.

## Exact invocations

Run each step separately, inspect its retained known terminal result, and obtain
fresh admission before advancing. Do not chain them or retry an unknown outcome.

```sh
python -B /data/local/.tmp/control-cm-provider-e4-20261124/code/replace_nativeui_srgb.py check --attempt cm-nativeui-srgb-check-01
```

Only after the check succeeds and the operator's fresh fixture-inactivity admission:

```sh
python -B /data/local/.tmp/control-cm-provider-e4-20261124/code/replace_nativeui_srgb.py replace --attempt cm-nativeui-srgb-replace-01
```

Replacement success requires known exit0, exact `Success` stdout and empty stderr,
then e055 APK bytes/hash, unchanged UID10743, exact self-target runner, and the
existing QA/production preservation comparison. It performs one `pm install -r`;
there is no uninstall, clear, downgrade or fresh fallback. Before/after samples
and the final admission-to-install interval are not atomic or continuous isolation.

Only after replacement has a known successful result and a fresh confirmation of
no active owned fixture job/instrumentation:

```sh
python -B /data/local/.tmp/control-cm-provider-e4-20261124/code/run_headless_srgb.py --apk-sha256 e0553260f86e55eafe368d03bed1e6e2f531a58451dc5af7e70617b69b8f985c --runner androidx.test.runner.AndroidJUnitRunner --attempt-dir /data/local/.tmp/control-cm-provider-e4-20261124/code/srgb-7e-01 --app-sha256 d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f
```

The exact selector contains the three frozen methods of
`smallthingz.ui.controls.SrgbLuminanceAndroidTest`. Success requires three paired
named successes with unique indices1/2/3, one `OK (3 tests)`, final instrumentation
code−1, command exit0 and matching postidentity. Retain and inspect both complete
stdout and stderr streams; do not convert a partial stream or an unknown command
outcome into a pass. Premature/duplicate terminal and trailing failure records are
rejected. No timeout, signal, process kill, polling budget or automatic replay exists.

Retained evidence is under the named attempt directories. The host freeze is not
Android numerical acceptance, install acceptance, rendered UI proof or performance
acceptance. Averroes reports the actual terminal results separately.
