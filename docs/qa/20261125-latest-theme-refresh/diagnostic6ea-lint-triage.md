# Bounded lint triage — Control 6ea / shared UI 0ce

No concrete actionable material production risk was established from these 150 warnings after the targeted source review below. No source change is recommended on this evidence alone. This is a bounded triage result, not a clean lint pass, warning waiver, runtime result, or production-readiness certification. All 150 existing warnings remain.

## Exact inputs and source binding

- Control source: `6ea0f8583da8cd51c85c22ee3eac1df2fb0cb80a`; tree `ac3f79ff82c8dd79d550b4fcbac508bd7ef13221`.
- Shared UI pin: `0ce5fe9788f903463519e1cee60250148282db12`; source manifest SHA256 `9a14c821ff3bfa1a42ae5a099d9df18cc17d09a32b3d571df9a07e56f1558df7`. This audit does not rerun library preparation.
- Root observed HEAD: `51295f395aee0e964cd40ddee30270c34e4e8b3d`, a documentation/evidence successor to 6ea. Reviewed working-tree source bytes were compared with exact 6ea Git blobs; all compared files match. `SOURCE_BINDINGS.json` records 63 report/support path bindings (including the reported resource directory object).
- Supplied diagnostic `final-source-preparation.json` identifies 6ea and library 0ce. Absolute report paths refer to remote build worktrees; they were mapped by repository-relative `app/` suffix, not treated as local paths. The backup warning retains a different build-worktree prefix (`plugin-final-rd`); its current manifest attribute and surrounding policy were corroborated directly. This review does not independently reconstruct lint execution provenance.

| Report | Bytes | SHA256 |
| --- | ---: | --- |
| `lint-results-uiQa.xml` | 162015 | `77429e989d0f0bfe0e898776fd04789442c6693b03d48722ec1afb8a9fc729b0` |
| `lint-results-uiQa.txt` | 61415 | `16e382926838c06da3b878e34df7798e06e49a64cc874f27354879cbeaaa457c` |

Reports are under `/dev/shm/control-latest-theme-build-20261125/diagnostic-evidence/build/lint/`. XML contains 150 Warning issues; TXT ends with `0 errors, 150 warnings`. Those are existing report results, not a new invocation.

## Counts

| Lint category | Count |
| --- | ---: |
| Correctness | 7 |
| Correctness:Messages | 2 |
| Correctness:Chrome OS | 1 |
| Security | 1 |
| Performance | 83 |
| Usability | 6 |
| Productivity | 50 |

| Issue ID | Count |
| --- | ---: |
| PrivateApi | 1 |
| SdCardPath | 2 |
| UnusedAttribute | 2 |
| BatteryLife | 1 |
| GradleDependency | 1 |
| Typos | 2 |
| ChromeOsAbiSupport | 1 |
| DataExtractionRules | 1 |
| Wakelock | 1 |
| ObsoleteSdkInt | 1 |
| StaticFieldLeak | 10 |
| UnusedResources | 71 |
| ViewConstructor | 6 |
| UseKtx | 50 |

## Material-risk source review

Paths below are relative to `/workspace/control` and line references bind to 6ea. No warning was suppressed or marked resolved.

- **Wakelock (1):** `app/src/main/java/dev/aicore/app/phone/BridgeAvailabilityService.kt:283–297` intentionally acquires a session-duration partial lock and returns an `AutoCloseable` release handle. Failed handoff has a `finally` release path. `BackgroundSessionProtection.kt:7–31` owns that handle in an idempotently closable lease, clears the old lease on owner changes, and closes it on `clear()`. Service `refreshProtection()` at 299–319 removes protection when the admitted connected session disappears; `clearProtection()` at 322 and `detachSession()` at 477 lead to cleanup, including from `onDestroy()` at 518. The reported control-flow path does not account for the returned lease's subsequent lifecycle. No lost lock ownership was found in these paths. This is not an energy-use measurement or an exhaustive concurrency proof.
- **StaticFieldLeak (10):** Nine issue instances concern context-bearing singleton/object edges that normalize to application context: `AgentRequests.kt:23`, `mcp/AndroidMcpClient.kt:544–546`, `PhoneSession.kt:69`, `BackgroundDirectRootProtection.kt:17`, `PhoneAppTools.kt:15–16`, and `PhoneTunnel.kt:45–47`. The service's static session/root-protection fields point to those application-scoped owners; object and field reports account for duplicate warnings. The remaining warning, `TermuxWorkspace.kt:96`, does retain a caller context in an active readiness check. Its check has a deadline and timeout callback at 224–226, failure paths terminate the check at 205–222, and `end()`/`cancel()` at 264–277 remove callbacks, cancel the pending reply, and clear `active`. `PhoneActivity.kt:2512` cancels on destruction; service restoration cancellation at `BridgeAvailabilityService.kt:470–474` also cancels its check. This is bounded operation ownership in the inspected paths, not evidence of an abandoned Activity. Other fields/closures were not exhaustively heap-audited.
- **DataExtractionRules (1):** `app/src/main/AndroidManifest.xml:76` already sets `allowBackup="false"` alongside newer extraction rules. `app/src/main/res/xml/data_extraction_rules.xml:4–25` excludes all listed data domains from cloud backup and device transfer. The warning requests an older-API companion attribute; it does not demonstrate that backup is enabled in this manifest. No concrete exposure was established from the warning and current source. OEM transfer behavior was not exercised or certified.
- **PrivateApi (1):** `app/src/main/java/dev/aicore/app/phone/browser/cdp/OwnedCdpShellMain.kt:50–58` uses `ActivityThread.systemMain` inside the privileged child process to obtain its context. The enclosing `try` and exception handling at 78–85 return a bounded unavailable handshake and exit. This remains an intentional platform compatibility dependency; source review cannot prove availability on every Android version. No observed supported-device failure is supplied by this warning, and no new correctness fix follows from it alone.
- **BatteryLife (1):** `app/src/main/java/dev/aicore/app/phone/BatteryOptimizationAccess.kt:16–30` requests a platform exemption only via the supplied launcher and falls back to platform settings. `PhoneActivity.kt:1712–1713` invokes this from its permission-opening action with the existing `canOpenPermissions()` guard. This is not an automatic permission grant or a demonstrated lifecycle fault. The lint message concerns acceptable distribution-policy use cases; this source-only review makes no store-policy determination and does not waive that warning.
- **SdCardPath (2):** `app/src/main/java/dev/aicore/app/phone/TermuxWorkspace.kt:83–92` uses the Termux-owned home path as an external execution/working-directory protocol and recognizes the owner alias as a separate readiness phase. Substitution with Control's own `Context.filesDir` would target a different application's directory. No incorrect Control-private storage access is established by these two warnings. Other Android-user configurations were not exercised.
- **ViewConstructor (6):** Five reported views have explicit programmatic call sites: `PhoneActivity.kt:273,984,2255` for `PhonePermissionScreen`, `PhoneChromiumChoice`, and `PhoneBrowserView`; `browser/PhoneBrowserView.kt:837,1124` for `BrowserTabOverview` and `BrowserSettings`. These callers supply the additional style/callback arguments. `BrowserTabSwipeLayout` has no use found in main source beyond its declaration. No XML resource inflation reference was found for any of the six. Missing tool/inflater constructors therefore do not establish a broken production route in the inspected source.
- **UnusedAttribute (2):** `app/src/uiQa/AndroidManifest.xml:4` is QA-only shell profiling metadata introduced after the minimum API; `app/src/main/res/xml/rc_cross_app_accessibility.xml:5` is the newer `isAccessibilityTool="false"` declaration. Older platforms ignoring these attributes does not by itself demonstrate a failed UI route or a permission bypass. No cross-version runtime claim is made.
- **ChromeOsAbiSupport (1):** `app/build.gradle.kts:172` declares the arm64 native target. This leaves x86_64 ChromeOS unsupported by this configuration; no supplied product requirement or observed failure establishes it as a regression requiring action in this phone-focused triage. No supported-platform expansion is proposed.

## Remaining warning scope

`GradleDependency` concerns `org.json:json:20250517` at `app/build.gradle.kts:315`, a `testImplementation` dependency, and suggests a newer version; it is not a supplied security advisory. `Typos` identifies two localized wording suggestions, not demonstrated layout breakage or a changed action contract. `ObsoleteSdkInt` identifies a redundant resource-directory qualifier. The 71 `UnusedResources` and 50 `UseKtx` issues are resource-cleanup and API-convenience suggestions. Their messages did not identify a concrete material correctness, security, lifecycle, or visible broken-UI defect. No resource deletion, dependency refresh, wording change, or KTX migration is proposed just to reduce the count.

## Limits and actions

Read-only report parsing and targeted current-source inspection only. No test, build, lint rerun, device operation, remote access, main/index/source mutation, or publication occurred. Only this task's RAM report files were written. No private web content was accessed. Runtime launcher diagnostics, visual acceptance, platform compatibility, heap/energy behavior, and complete application correctness remain outside this triage. No new acceptance gate was invented, and existing 150 warnings are neither newly passed nor waived.
