# Fixture validation — 2026-11-24

This is a historical build report, not validation of the current tooling.
Its artifact hashes and JSON record names describe that old run only; the files
may no longer be present. Current builds write `build-command.txt`,
`source-manifest.tsv` and `build-receipt.tsv` as documented in the README.

The 2026-11-28 Python retirement was checked with four passing built-in Node
utility tests, Node/Bash syntax checks and scoped diff/whitespace review. The
provider Java sources, original three Java tests, manifest, resources, AIDL and
floating helper were unchanged. No build, Java compilation/test execution,
device action or security probe ran. The replacement Java static checker was
source-reviewed but not executed. Actual-app feature acceptance remains manual
and unverified; see [MANUAL_ACCEPTANCE.md](MANUAL_ACCEPTANCE.md).

Aquinas explicitly acknowledged that fixture edits had stopped and handed over
`codex/mcp-provider-fixture` at base `44ee6c4cba35524b0dc39ae18847b275b6e470e9`.
All implementation and generated outputs remain inside this fixture directory.
Root later authorized the compact SDK build under a 15 MiB budget. No Control app
source, existing launch helper, phone or RD process was changed or queried.

## Commands and evidence

Commands ran from this directory using the installed Temurin JDK 21.0.13.1+2,
SDK platform `android-37`, build-tools `37.0.0`, and Java release target 17:

```sh
./build.sh test
./build.sh check
./build.sh build --qa-apk /workspace/control/.tmp/control-discovery-candidate/control-uiqa.apk
```

Final host test output is retained in `build/test.Ry4YP5/command.log` with its
exact argv in `build-command.json`:

- GrantLedgerTest: **40 checks passed** (including restart, revocation, stale and replacement consent).
- CallerPolicyTest: **13 checks passed** (production/instrumentation packages, ambiguous/shared UID, disabled/mismatched installation, wrong/empty pin rejected).
- FixtureProtocolTest: **90 checks passed** (discovery, real list/call envelopes, bounds, metadata, arguments and Unicode).
- Static manifest, description-vector and exact repository AIDL checks passed.

SDK check output is in `build/check.GlM0YN/`; the final signed build also reran
AIDL generation, all Java/helper compilation and AAPT2 resource compilation/linking
after the final grant-restore change. `apksigner verify` and `zipalign -c 4` passed.
The manifest/resource dumps were inspected: test-only/non-debuggable/no-backup;
three exported provider services; private standard-mode consent Activity with
empty affinity; two description resources, including the preserved Unicode and
control-character sample. The check-only build contains a rejecting zero pin and
no APK.

Final artifacts and detailed build evidence are in **`build/build.hQOFLo/`**:

| Artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| `control-mcp-provider-fixture.apk` | 24,984 | `8bbda04b1b4ac1e9616e6ddd11bb43eb6b4839a881abba88bc27374a69126cbc` |
| `fixture-floating-launch.jar` | 2,873 | `7f46fd6b0ab466acbc49b640c4c13291028d9e78337305e6eb0a986bc0f096e6` |
| Input Control QA APK (referenced, not copied) | 34,548,057 | `9beca4817e478905cc541a1e2905eee2cf16d45b8aff810d25f121223067b499` |

Pinned caller certificate SHA-256:
`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
Fixture certificate SHA-256:
`ef8a406980b574b421e237bc0e8cd8a51a3ecaa45216752085cadc22004ec6ae`.
These are distinct. The pin is an input identity, not a claim that a particular
Control version is currently installed or that its production build completed.

`build-receipt.json`, `source-manifest.json`, `build-command.json`, `command.log`,
`qa-signature.txt`, `fixture-signature.txt`, `manifest-tree.txt` and
`resource-table.txt` preserve provenance. The source manifest covers the inputs
present at build time; this validation report was added afterward. Generated
outputs and the development signing key stay ignored and are not committed.
All retained fixture build outputs occupied **932 KiB**, below the 12 MiB estimate.

An initial host-test invocation failed at directory creation when the shared disk
was full; no compile ran then. After root released space, tests passed. The first
artifact attempt rejected SDK 37's newer `V3.0 Signer:` report label; the parser was
corrected to require exactly one verified signer and one unique SHA-256 digest
across supported report labels. Its failure log remains in `build/build.MQIPrO/`.
The final build succeeded without relaxing signer/package admission.

## Limits

No device install, Activity launch/probe, Binder transaction, provider consent,
metadata discovery, route call or revocation test ran on a phone. Host protocol
tests use the installed desktop `org.json` library, not Android's runtime parser.
SDK compilation and signed package inspection do not establish on-device behavior.
The helper is separately built and unqualified; root must review and qualify its
fixed destination and current user-reference fit before any visible window.

Existing Control source at `01719e0` launches both consent paths via the originating
Activity's `startIntentSenderForResult`, with no fill-in intent or NEW_TASK flags.
The fixture adds no NEW_TASK flags to consent and no Control source changes are
needed by this implementation. Actual same-task/freeform inheritance on the target
OEM, foreground/focus protections, negative caller Binder tests, and the README
receipt/route/revocation matrix remain root-owned device validation.
