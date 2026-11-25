# Control UI refresh — 25 November 2026

Implementation is integrated and pushed as `c435074ab39edebadae1b0f5c0b095fee9384813` on `codex/resume-control-ui`, following the user's new UI request. The combined build, 108 selected JVM tests, Android test compilation and lint have passed. Signing and physical runtime validation remain pending. This work supersedes the previous UI candidate for visual acceptance; earlier runtime results remain historical evidence, not validation of these changes.

## Required behavior

- Consume the latest published shared UI baseline and retain its fixes while adding the shared components needed here.
- Transition between Home, Settings, onboarding and Browser, and between nested browser screens. Respect disabled system animations and clean up interrupted transitions.
- Show the launcher artwork on Home at a readable size.
- Make Start and New tab prominent bottom-attached actions with rounded top corners, safe system-bar handling and no content overlap.
- Give the browser a distinct address field, top-aligned page previews and an anchored tab-close action.
- Group missing permissions into a compact notice above page content, with direct actions and no granted-permission checklist.
- Align headings with component edges, pad selector labels and show installed-app icons in integration rows.
- Apply Light, Dark and System appearance consistently, including recreation and auxiliary screens.
- Explain Cloudflare setup and how to connect the public MCP endpoint in the client.

## Ownership and verification

Root integrates app changes and serializes commits. Parallel workers own shared-library integration, browser UI, permission notices, integration rows/spacing, Cloudflare guidance, theme behavior, shared frame/action/motion components, regression/build work, route review and CM QA. CM is operated only by Averroes after fresh device handoff; root does not issue competing CM actions.

The intended visual QA viewport is the user's wide floating window: 1560×1220 logical pixels at the existing 0.7 scale (about 538×421 dp at 464 dpi). Preserve any newer user adjustment. Verify the short-height layout as well as narrow layouts, long text, keyboard visibility, navigation and theme restoration.

No production-readiness claim is made by this document. Candidate hashes, validation results and remaining limitations will be recorded after integration and testing. Existing sealed outline fixtures and partial exports are preserved; this UI work does not rebuild or reseal those artifacts.

## Integrated source

Shared UI is pinned to `8cd954dfe5c7c102f0dc70a5eb3faaee3a78c172`, published on `codex/control-ui-library-integration-20261125`. It descends from the latest published/Reverb-consumed baseline `fbb3445f89dc0881351ef43771f833c2c8a12624`. The fresh preparation fetch and all 1,022 manifest input hashes passed.

App changes include integration icons (`62e0df51`), explicit theme resolution (`f5671453`), browser transitions/insets (`6d4c4291`), localized Cloudflare/plugin guidance (`89fa7564`), permission notice binding (`268529c0`), Home/frame integration (`d9741ca9`), request-overlay entry (`4e5d8fb3`) and the final library pin (`c435074a`).

The permission component's total height is bounded, including its outer insets; expanded text and actions scroll together. Home uses the launcher resource without a tint. Primary docks preserve button semantics, provide at least the shared 64dp action height when space permits, and carry the bottom safe inset separately from the action. Route motion does not capture the previous page's pixels; cancelled or disabled animations settle the view.

Theme choice remains a settings draft until Apply. Focused theme resolver tests passed (four cases); permission state/height checks passed (eight existing plus three new cases); the browser controls harness and locale checks passed in their implementation lanes. These checks do not replace the combined Android build or physical visual verification.

Cloudflare instructions distinguish the connector token from Control's client bearer token. They explain the documented authentication compatibility limit for adding the current bearer-only endpoint directly to ChatGPT, and link the current plugin connection instructions. See [Cloudflare setup](cloudflare-setup.md).

Initial build dispatch: isolated RD worktree `/mnt/downloads/dev/ai/control/.worktree/major-ui-qa-rd-20261125`, evidence `.tmp/qa-build-major-ui-20261125`, session `281474976710659`. Staging completed successfully and verified the app source, private cache preparation and all pinned library inputs. This dispatch is not a successful build result.

Initial JVM result: 108 tests passed with zero failures, errors or skips. Coverage includes PhoneTheme (4), Appearance (2), BrowserAddress (15), TabOverview (4), TabSwipe (8), PermissionPrompt (6), Fullscreen (4), ContentSettings (4), BrowserPreferences (4), and the retained Settings suite (57). The producer reports 48 tasks, 34 executed and 14 cached; the same build session continued into the Android compile/lint/package leg.

Combined Android leg completed successfully: full library/app compilation, explicit Android-test Java compilation, both lint models, `lintUiQa` and QA assembly. Lint reports 150 warnings and no errors. The unsigned QA APK is 34,594,774 bytes, SHA256 `7ebdf822217f9573f48f79c49e6ba913e0b29db4e0f750f26c2f66f141806f1f`. This unsigned artifact is not the deployment seal. The new physical regression source is separate and was not part of this initial build.
