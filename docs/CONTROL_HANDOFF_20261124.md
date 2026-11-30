# control handoff — 24 November 2026

## Active continuation

The user subsequently requested completion and production qualification, not a
handoff-only stop. The authoritative current status and exact evidence links are
in [production qualification](CONTROL_PRODUCTION_QUALIFICATION_20261124.md).
The current Control branch is `codex/resume-control-ui`; the latest candidate,
actual phone results and work ownership are in the
[25 November continuation](CONTROL_HANDOFF_20261125.md). Earlier owner checkpoints
below are historical. Reverb
coordination remains active. Source, test infrastructure and qualification work
continue; the historical completion language below does not qualify a release.

## Cloud resumption (24 November 2026)

The user requested that Control be cloned into the current connected cloud
environment and work resumed here. This supersedes the earlier CM-only source
editing workflow below. CM remains the authorized device QA target, including
QA app transfers and live updates. Control powers the CM connection: account
for the transport interruption before any update and preserve installed data,
credentials and signer identity.

- Control checkout: `/workspace/control`, branch `codex/resume-control-ui`,
  starting at `f84da2f` from `origin/control-next-integrated`.
- Shared UI checkout: `/workspace/kotlin-ui`, branch
  `codex/resume-control-semantic`, starting at `9088fbaf`.
- Both repositories were freshly cloned; no pre-existing local edits were
  replaced. The original owner worktree remains untouched.
- RD `consistent-ui` messages through 21541 retain contract 21245 and publish
  owner checkpoint `5578c7d`. It remains a separate integration target.
- The nullable Android fixture is fixed; Settings focus, selector Help/reason
  and credentials trailing actions are implemented on the isolated library
  branch. All 539 JVM tests and Android test compilation pass.
- A disposable CM private-display rendering/action probe passed. Primary app
  focus was unchanged, but keyboard visibility changed during the interval;
  broader device tests are held pending keyboard isolation qualification.
- Current source, review findings, build receipts and device qualification are
  tracked in [the cloud resumption handoff](CONTROL_CLOUD_RESUME_20261124.md).
  The original receipts below remain historical evidence.

## Checkpoint purpose

The user requested: commit and push current changes, then create a handoff. This is a source checkpoint, not completion of the UI migration or a production-readiness claim. No new application build, install, release, credentials export or device UI operation is part of this checkpoint.

## Workflow and authority

- Edit source on CM (the remote phone), push Git, build on RD under /mnt/downloads/dev/ai, transfer qualified APK to CM, then test on CM.
- CM project root: /data/data/com.termux/files/home/projects.
- Control repository: https://github.com/SmallThingz/control.
- Shared library repository: https://github.com/SmallThingz/kotlin-ui.
- All appearance decisions belong to the shared UI library and its owner. Control should supply semantic data/actions, not colors, spacing, custom knobs or replacement styling. Reverb is the reference.
- Coordinate through RD messaging topic consistent-ui, UUID 1817bc9d-d9e4-43bc-a9bf-e1be3cde30e3. Last owner message read: 21245. Read from the last READ ID, not the last sent ID.
- Owner actor: 6e73fc4519797615a8a989ca96ef7f4cfcafef21ca9b7233f9618ee59a55a69d.
- Shared library owner worktree /home/a/kotlin/reverb/.worktree/anchored-dropdown-20261123 is read-only to this task. Its remote is kotlin-ui despite the directory name.
- Commit author: ItsMeSamey <92444995+ItsMeSamey@users.noreply.github.com>; trailer: Co-authored-by: Codex <codex@openai.com>.
- Preserve secrets, signer and installed app data. Do not commit credentials, APKs, build output or .worktree/. No infrastructure restarts, lock removal, protected PID21768 inspection/signals or replay of uncertain actions.
- Reconcile shared-phone ownership before UI operations. No device claim is held by this checkpoint. No implementation worker is active in this checkpoint turn.
- Use the council review skill again before declaring the resumed work complete. Prior source review is not rendered or device acceptance.

## Source inventory

All hashes below identify source, not release approval. Branches are deliberately separate where integration is unfinished.

### Control

| Branch | Source SHA | State |
|---|---|---|
| control-next-integrated | 8ed3dd16b54de909bd29a1e2b118f59f4fcec431 | Canonical implementation before this handoff documentation commit; pushed. |
| codex/adopt-semantic-header-about | 03c0ff650dd552cfadd3990e9f60e91b3bab61b3 | Pushed; unmerged, not built/device-qualified. |
| chore/native-ui-4651432 | 692e81930153850a434d1f60cd039fae79b4075d | Pushed dependency-pin proposal; NOT build-ready. |
| tooling/ui-ownership-lint | fe8828ee8ef58fe20cbb016ab95e2f4303b2db04 | Pushed and merged into canonical. |
| codex/ui-ownership-historical-baseline | 87bbe0fc4c24aaf75e18ce72109ae178f3fc61f5 | Pushed and merged audit clarification. |

Canonical CM directory: control-next-integrated. Adapter directory: control-semantic-header-about. Dependency-pin directory: control-next-integrated/.worktree/native-ui-4651432. Lint directory: control-ui-ownership-lint.

The header adapter delegates header/About to shared APIs; Browser START, monochrome logo CENTER, Settings END; localized counts and shared pending cue. It preserves Apply/Undo and repository/focus behavior. It requires library requestSettingsFocus() from daf027 below. Its independent adapter reviews were not returned before checkpoint. Do not call the app adapter fully reviewed or merge it without qualification.

The dependency manifest changes only third_party/native-ui/source.json, pins 4651432 with 867 source hashes, SHA256 515cafef63f2ad18f1b2887872950b79d885d0627499c6d7817b50fbe8de6caa. It does not solve API incompatibilities.

Canonical tracked files were clean; the untracked .worktree/ container is intentional and must not be staged.

### Kotlin UI

| Branch | Source SHA | State |
|---|---|---|
| draft/anchored-dropdown-20261123 | b10bd44559f3b0f60a6886e164537362ab829403 | Owner-published base exposing cached ReverbTheme.controls; supersedes original 46514323315d05def8591434d44d0680a1938460. |
| codex/control-semantic-integration-20261123 | 9088fbafbbfef8c13b5800de07294ab1bb056b04 | Pushed aggregate; library compiles, Android test compilation fails. |
| codex/reverb-settings-semantic-controls | afd7d37f2b053ee7af861e446c918723dc23e02e | Pushed; generic painted-surface toggle and enabled forwarding source-reviewed. |
| feat/reverb-scaffold-theme-overloads | 3bd82410e09af0ade0288e2c67a39ecb5b84fd14 | Pushed; typed-theme delegation to existing recipes, source-reviewed. |
| draft/reverb-labeled-selector-20261123 | 3dcea54b3d17eefa58576be97e09ab7c45ce34ee | Pushed; source-reviewed wrapper plus attached state/rebind/close fixture, not device-run. |
| draft/control-shared-identity-20261123 | daf027481a261efdab0214e94d519bdc29961c98 | Pushed; identity/header/About and requestSettingsFocus API. |
| draft/control-reverb-credentials-20261123 | 4cf1c1670e4e6c56ec5f358bbc9935508d8caa0a | WIP checkpoint; synthetic tests and lossless programmatic binding fix, not built; trailing action layout still needs owner-contract alignment. |
| feat/opaque-reverb-theme-bridge | 3b33d652bef48e6fd6fe4ce0edd5a23fa49891b4 | Superseded proposal. DO NOT integrate duplicate getter; use owner b10 + scaffold 3bd instead. |

CM library reference clone: kotlin-ui-reference-4651432.
Relevant worktrees: kotlin-ui-control-identity, kotlin-ui-control-reverb-credentials, kotlin-ui-labeled-selector-20261123, kotlin-ui-scaffold-theme-overloads, kotlin-ui-settings-state-4651432. Aggregate ref is in the shared Git object store; do not assume an old aggregate working directory still exists.

Aggregate 9088 includes owner b10, toggle/enabled, scaffold overload, selector/fixture and identity through 1607e068. It DOES NOT include daf027 requestSettingsFocus or credentials 4cf1.

Credentials change fixes silent truncation of saved values longer than the user-edit limit. Existing bind guard bypasses LengthFilter only for programmatic bind; user edits remain limited. Regression uses synthetic values, checks full value/no echo/focus/range and subsequent insertion limits. Earlier 111af553 commit had the bug; use 4cf1. Provisional stacked action layout is not owner-approved.

Identity wrapper uses existing library appearance and dismiss/focus semantics. Browser glyph is canonical Material Language. Source geometry/glyph/lifecycle reviews passed. Keyboard instrumentation changes touch mode and injects keys: it requires an exclusive foreground/device QA turn, not an unattended private display.

No library PR/main merge or new app adoption is claimed by this checkpoint.

## Exact validation evidence

### Aggregate 9088 build

RD evidence:
 /mnt/downloads/dev/ai/control/.tmp/control-rd-nativeui-9088fb/qualification.DJknQd

- Source: 9088fbafbbfef8c13b5800de07294ab1bb056b04.
- Tree: 2801d7a353fa9e2472390973ef5fcc6a78e9f7bf.
- source-before.sha256 and source-after.sha256 match.
- Production library compilation and debug/release AAR assembly succeeded.
- Debug AAR SHA256: 2757d8835cbde1152db1b5ac59483f11e3dbf98076b1a67c2de1d0ae8373668d.
- Release AAR SHA256: 4720a815fed6f746d555f93913c1b3235cc80ebee13464e4213f68a948c084e6.
- jvm-results: 89 suites, 539 tests, 0 failures, 0 errors, 0 skipped. Count only this directory; recursive counting includes duplicate XML copies.
- Overall Gradle exit 1. Failed task: :compileDebugAndroidTestKotlin.
- File: src/androidTest/java/smallthingz/ui/components/NativeActionSheetHoverIntegrationTest.kt:87:97.
- Error: Only safe (?.) or non-null asserted (!!.) calls are allowed on a nullable receiver of type NativeStandardIconButtonView?.
- terminal.txt records phase=collect, exit=1. Build ended after 6m48s. No live build remains from this receipt.
- No instrumentation execution, app install, pixel, keyboard or TalkBack pass for this aggregate.

Owner also previously reported action-sheet busy-scroll veto fixture failure. Preserve as unresolved unless the owner supplies a later exact passing receipt; fixing the nullable compile error does not establish runtime correctness.

### Ownership lint

- fe882 standalone tests: 14/14 passed.
- Evidence: /mnt/downloads/dev/ai/control/.tmp/control-rd-fe8828/lint.4jxXE6/gradle.log
- Log SHA256: 4718b17a7869ca83c9ca9c9c62712d5704fbe9141c678c7632f27cc7f7d84302.
- Integrated c118 diagnostic: 345 raw errors / 340 distinct ownership findings, 147 warnings. These are migration findings, not a clean app lint pass.
- Evidence: /mnt/downloads/dev/ai/control/.tmp/control-rd-c118a0/integrated-lint.MqiA1r/
- lint-results-debug.xml SHA256: 9fa951678578c5a1962e2a2c367361e9c8b40eaa6fa8a5f5d9e2ada8df8b5639.
- Diagnostic lint-ui-ownership-baseline.candidate.xml SHA256: 33df9585523bbd1e7532a526b26f70ab4bf6e1e33587faa511f4f9e746079aad.
- Canonical baseline remains EMPTY. Do not adopt the candidate to suppress the unfinished migration.
- docs/ui-library-ownership.md explains historical baseline limitations; old Reverb source 283a is not final appearance authority.

## Owner contract received at message 21245

Implement only in isolated owned wrappers, reusing library recipes; do not modify Reverb production hierarchy:

- Labeled selector: settingsSectionTitle + NativeLabeledSegmentedLayout.
- Optional Help: existing ReverbStandardIconButtonView, transparent/borderless canonical Info, localized Help label, current muted glyph/ink indication.
- Visible disabled reason below whole selector: createReverbSupportingParagraph/BODY_SMALL + bindSupportingParagraph, existing outlinedField.supportingPaddingDp (4dp); hide empty; avoid duplicate accessibility speech.
- Joined credentials: appearance.joinedFields.createField/createGroup and NativeLabeledTextField.setTrailingContent.
- COPY: canonical Copy. REROLL: canonical Reset with localized Regenerate. Same transparent standard icon action.
- REVEAL: existing neutralText Show/Hide; no misleading icon. A canonical Visibility glyph may be a separate library addition.
- Preserve action footprints, no extra intercontrol gap, existing trailing-content reflow, no nested cards.
- Read-only text must not disable independently admitted copy/reroll.
- Field-ID/action callbacks only. No secret labels/logs/accessibility announcements. No app-provided styling or View inputs.

This contract is received, not fully implemented in the current selector/credentials proposals.

## Resume order

1. Read current owner messages after 21245 and current Git status; preserve others' edits. Do not restart old agents/jobs.
2. Fix the nullable instrumentation fixture on CM with owner coordination; preserve actual failure evidence.
3. Complete Help/disabled reason and credentials trailing actions under the contract above.
4. Assemble a reviewed aggregate including required daf027 API and corrected credentials. Push, build on RD, and run warranted host/instrumentation checks.
5. Resolve Control compatibility rather than deleting behavior: new draft lacks NativeDialogEdge, NativePermissionDialog(showDragHandle=...), showAtEdge, NativeRequestContent and createNativeDialogDragHandle. Callers include AgentRequestActivity, ControlExports, PhoneIntegrationApproval, PhoneCommandTranscriptView, BrowserView and BrowserPermissionDialog. Preserve consent/origin/focus/lifecycle semantics through shared replacements.
6. Finish rich Chromium selector: icon/name/package/supporting text; zero/one candidate and unavailable/unselected states; fresh admission, chosen-row focus, exactly-once callbacks. Existing DropdownGroup rejects/hides <=1; do not invent fake options.
7. Review/build app header adapter03c against the tested library before merging. Continue migration of browser toolbar/popups/site permissions/tabs/history, onboarding, host theme resources and transcript.
8. Obtain owner commit/push/acceptance and pin the remote version. Do not use local-path dependencies or app-local appearance overrides.
9. Qualify exact installed candidate with safe phone coordination: rendered Reverb parity, font/RTL/responsive, keyboard/TalkBack, loading/error/recovery, settings Apply/Undo, permission and session lifecycle. Reuse current council and retain every unresolved finding.

## Installed-state caution

Last observed production (not re-inspected for this checkpoint):
- package app.smallthingz.control, UID10382, version0.1.0/code36.
- Source f8624c6d63c69a6353680e616764952e4dffee15.
- APK SHA256 c3bf3651366b3e34338917894afec88111561c5bdc7bb4633744d465ae5b6709.
- Signer SHA256 7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea.

No installation during this checkpoint. Old 8cd5e59 UI candidate is held in .tmp/browser-settings-delta-qa/HOLD-8cd5e59.md: do not install it using superseded acceptance. Preserve unknown image receipt ee90a30d031ed5bf02708ed8eda51714 and unexplained private-display focus/IME observations; do not replay or erase them. Branch publication is not an app release.
