# Control MCP QA provider fixture

A small, separately installed **test-only** APK for the current
[Android MCP Binder profile](../../../docs/ANDROID_MCP.md) and
[plugin discovery contract](../../../docs/ANDROID_MCP_PLUGIN_DISCOVERY.md).
Aquinas authored the original partial provider, consent ledger, UI and AIDL
fixture. This implementation preserves that work, consolidates its four metadata
samples into the requested three, and adds signer pinning, build tooling,
floating launch and regression checks. It is not a production integration.

The frozen root-only [provider phase client and guide](https://github.com/SmallThingz/control/tree/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/scripts/qa/mcp-provider-fixture)
and its [recovery/pidfd helpers and operator tests](https://github.com/SmallThingz/control/tree/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/scripts)
were retired from the working tree. That client pinned one historical provider
APK and exact Python dependency bytes; it was not a portable fixture runner.
The provider APK sources, build/check tooling, and caller-policy, grant-ledger
and protocol tests below remain.

Retirement removes 17 recovery/MCP, 19 edge-probe and 12 pidfd operator tests;
it is not a new passing result. App background-grant/controller-admission tests
and native local-child, phone-run, file and request-enable tests remain. Those
exercise product behavior, not this retired client's Android replacement checks,
QA private-record snapshots, connector socket/readiness probe or libc pidfd shim.
No equivalent end-to-end recovery or pidfd qualification is claimed.

The provider client's actual-app acceptance requirements are retained in
[MANUAL_ACCEPTANCE.md](MANUAL_ACCEPTANCE.md): discovery/schema compatibility,
all three description variants, one provider consent dialog, real status/echo calls,
cancellation and provider decline, revocation and receipt semantics. They remain unverified manual
requirements; retirement and host tests do not count as passing device evidence.

## Scope and identity

Package: `app.smallthingz.control.qa.mcpprovider`. All three exported services
use the existing `app.smallthingz.mcp.android.BIND_PROVIDER_V1` action and exact
copied oneway AIDL. Use the full provider ID returned by discovery.

| Service suffix | Manifest description | Fixture variant |
| --- | --- | --- |
| `.PlainProvider` | Normal short description | `plain` |
| `.MissingDescriptionProvider` | No description resource; expected empty string | `missing` |
| `.LongDescriptionProvider` | Whitespace, controls, both bidi ranges, multibyte and supplementary Unicode, over 512 UTF-8 bytes | `long` |

Control must obtain these descriptions through `ServiceInfo.descriptionRes` and
`PackageManager.getText`, normalize them and cap at 512 UTF-8 bytes. The fixture
provides the raw metadata; it does not pre-normalize it. The static checks only
validate the source vectors. Root must verify actual packaged resource decoding
and Control's runtime output.

Each Binder operation captures its calling UID before clearing identity, then
requires exactly the installed `app.smallthingz.control.uiqa.cloud` package,
a dedicated non-shared UID, enabled application, and one current signer matching
the build's SHA-256 certificate pin. Production Control, the instrumentation
package, other packages and unpinned QA signers are denied with null payloads.
A verified signed QA APK supplies the pin; there is no wildcard/default signer
and no grant shortcut. The fixture needs neither network nor device permissions.
Its one declared permission hides overlays while its controls are visible.

Approval grants exactly `fixture_status` and `fixture_echo` to the resolved
package/UID/first-install-time/current signer identity, independently per service.
Every RPC checks that grant before parsing or dispatch. `fixture_status` reports
synthetic variant, generation and call count; `fixture_echo` accepts only one
`text` argument of at most 128 UTF-8 bytes and returns it unchanged. Other tool
names and extra tool arguments fail. Discovery/list replies use protocol
`2026-07-28`, `resultType: complete`, `ttlMs: 0`, and `cacheScope: private`.
Requests are limited to 8,192 UTF-8 bytes and nesting depth 16, below the transport
ceiling. Text with unpaired surrogates is rejected. No tool accesses real data.

Approved grant revisions and revocation watermarks persist per authenticated
caller installation and service. The same caller retains an unrevoked grant
after a provider process restart. Pending tokens expire on restart. Revocation
and caller identity changes invalidate pending consent, and replacement consent
cancels the old PendingIntent. Denied and unavailable modes, generations and
counters also persist. Pending tokens, request bodies and echo values stay out
of storage and logs. Only a provider consent decision grants access.

## Standalone build

No Gradle, dependency download, full app build, device install or phone operation
is invoked. Defaults use the installed `/workspace/android-toolchain/jdk`, SDK
`/workspace/android-toolchain/sdk`, platform `android-37`, build-tools `37.0.0`.
`FIXTURE_JDK` / `FIXTURE_SDK` may select other existing installations with that
SDK layout. Java is compiled with `--release 17`; the APK supports API 31+ and
targets 37. The root-operated launcher targets the already qualified API 36
helper style and still requires its own on-device qualification.

From this directory:

```sh
./build.sh test
./build.sh check
./build.sh build --qa-apk /absolute/path/to/reviewed-signed-Control-uiQa.apk
```

`test` compiles and runs the pure JVM grant, caller policy and protocol tests.
It uses an existing `org.json` JAR (override with `FIXTURE_JSON_JAR`); Android's
own JSON parser and Binder are not exercised by these host tests. `check`
compares the bundled AIDL byte-for-byte to the repository interface, runs the
SDK AIDL generator, compiles all provider/UI/helper Java against SDK 37 and
compiles resources. It uses a rejecting all-zero pin and produces no APK.

Build tooling requires installed Node.js 18+ (built-ins only) and the existing
JDK; no Python or package installation is used. `CheckFixture.java` preserves
the former Python manifest, raw-description and exact-AIDL assertions using
the JDK XML parser. `test` also runs the Node build-record utility tests. Those
utilities can be tested independently without a build:

```sh
node --test tests/build-support.test.mjs
```

`build` verifies the input APK's signature, exact QA package name and single
signer, then embeds that signer digest. It generates AIDL, compiles Java and
resources, links the manifest, dexes provider classes, aligns and signs a separate
APK, verifies its signature/alignment, and builds a separate launcher JAR.
The helper is excluded from the APK. The fixed manifest is `testOnly=true`,
`debuggable=false`, `allowBackup=false`; it has no launcher entry. Root must use
the approved test-install route later and verify the caller pin against the
selected Control QA APK. A changed Control signer requires a fixture rebuild.

A local development-only key is generated once as `build/fixture-test-signing.jks`
(alias `fixture`, password `android`); it never signs Control. Keep it for fixture
updates during the same QA run. A new key requires root to reconcile any existing
fixture install. No private key is committed or copied into the APK.

Each invocation owns a unique ignored `build/` subdirectory and records its exact
argv in Bash-escaped `build-command.txt` and the command log. A build retains the signed APK, launcher JAR, QA and fixture
certificate reports, decoded manifest/resource table, source digest manifest and
`build-receipt.tsv` with input/output SHA-256 and sizes. `source-manifest.tsv`
lists relative source paths, sizes and SHA-256, excluding `build/`. TSV cells
escape backslashes, tabs, carriage returns and newlines as `\\`, `\t`, `\r`,
and `\n`; receipt scalar rows leave the size/hash columns empty. No JSON record
files are generated. JSON remains the existing Java/MCP wire protocol.
Temporary build files also stay
inside that directory; nothing uses `/tmp`. Budget **12 MiB** total fixture output
including intermediate copies; no SDK/JDK/JAR dependency is copied. Coordinate
with root before an artifact build on the shared small disk. Only root owns the
production build, installs and device qualification.

## Floating UI and consent

`FixtureFloatingLaunch.java` is a distinct fixed-component helper derived from
[`ControlFloatingLaunch.java`](../ControlFloatingLaunch.java); that original is
unchanged. Its sole target is this fixture's `FixtureActivity`, user 0, display 0,
freeform mode 5. It uses public `ActivityOptions.setLaunchBounds` plus the same
hidden qualified mode/Binder route, root-only caller check, nonce and
`NEW_TASK|MULTIPLE_TASK`. Accepted dimensions remain width 1220 and height 1952
or 1830. Root must bind a rectangle to the user's current wider/shorter reference,
rotation, density and physical fit before launch. There is no fullscreen fallback,
resize, task reuse, retry or phone action in the build script.

After reviewing the source/artifact, root stages and verifies the helper by the
existing approved transfer route. In an approved root device shell, the shape is:

```sh
env -u LD_LIBRARY_PATH -u LD_PRELOAD CLASSPATH="$QA_FIXTURE_DEVICE_JAR" \
  /system/bin/app_process /system/bin FixtureFloatingLaunch probe \
  "$QA_NONCE" "$QA_LEFT" "$QA_TOP" "$QA_RIGHT" "$QA_BOTTOM"
```

Only after retaining a successful probe and reviewing the before-task inventory,
root may invoke the same command once with `launch` instead of `probe`. Bind the
actual artifact hash, argv, result, new task/component/nonce, AM/WM/Input state and
visual reference. A successful probe is not a launch/fit qualification. Verify
first-layout floating bounds and readable plain controls before interacting.
The main Activity requires the shell/root `DUMP` permission and has no public
launcher entry; both Activities finish if they are not in multiwindow mode or
are moved out of it. Multiwindow admission alone does not prove freeform mode,
correct dimensions or visual fit; those remain root's device checks.

The private `.ConsentActivity` is reached only through a provider-created explicit
immutable, one-shot PendingIntent with an in-memory identity/generation-bound
nonce. It uses standard launch mode, empty task affinity, no task reparenting and
**no `NEW_TASK` flag**. At root source `01719e0`, both
`PhoneIntegrationApproval.kt` and `PhoneMcpProviderSettings.kt` already use
`activity.startIntentSenderForResult(..., null, 0, 0, 0)`. The fixture therefore
uses the originating Control floating task; no Control behavior/guard changes
are proposed. Root must verify its actual task ID and window mode on the target
OEM. If that route fails, stop and report it; do not add a fullscreen escape.

Consent displays the exact QA package, pinned certificate, service and two scopes.
It requires a focused unobscured button action. Denial/back never grants access.
The fixture dashboard exposes only revoke/allow-new-consent, deny and unavailable
controls, plus counters. There is no dashboard allow/grant button.

## Root-owned device matrix (not host evidence)

| Step | Expected observation |
| --- | --- |
| Install the test-only fixture, leave all services locally disabled in Control | Three inactive metadata-only rows; plain/missing/long normalized descriptions; no route/tools and no fixture binds to fetch metadata |
| `mcp_get` with `mode: inactive, show_tools: true` | Rejected before provider work |
| `apps/request_enable` for one returned provider ID | Exactly one provider consent dialog in the same floating Control task; no redundant Control approval |
| Cancel before claim or deny provider consent | No new local opt-in/route; provider remains inactive |
| Allow the two provider tools | Control rechecks access and installation before enable succeeds |
| Active discovery without tools, then with `show_tools: true` | Current route; tools omitted first and exactly the two fixture tools nested on the second request |
| `apps/call` with the returned provider, current route and `fixture_echo`/`{text: "QA 多言語 😀"}` | Read-only echoed content and successful structured result; check the job's `mcp_result.status` and `value.isError` |
| Dashboard revoke / deny / unavailable | Provider moves to inactive metadata-only; an old route does not authorize another call; no tool counter increment |
| Allow-new-consent then request enable again | New explicit provider consent; old pending token cannot grant; refresh the current route |
| Control Settings OFF | Local routes retire immediately. The provider grant is also withdrawn, with its durable watermark and `getAccess` denial checked before and after provider restart. Local route failure alone is insufficient. |
| Fresh Control re-enable | Provider consent and current grant verification run again. A delayed older OFF cannot revoke the new grant. |
| Provider process restart with the same caller installation | Existing unrevoked grant survives; pending consent expires |
| Provider uninstall and reinstall, or caller installation/signer change | Fresh provider consent required |
| Direct production/test-package/unpinned Binder caller | DENIED with null payloads, no consent and no tool invocation |
| Revoke while consent is open, replay/replacement pending intent | Stale decision cannot restore a grant |

Explicit-mode `mcp_get` and apps operations return queued job receipts, not final
catalogs/results. Read each operation's own receipt to terminal status. Preserve
proofs privately; never put them in committed reports. Use only `apps/call` with
returned provider ID and route, and never treat inactive metadata as authorization.
No phone/runtime case above is established by compiling this fixture.
