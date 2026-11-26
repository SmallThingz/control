# Control UI requirements

These are the user's explicit requirements. They override earlier layout choices and synthetic tests that encoded those choices. Reverb is the reference for shared components, colors, materials and dialogs; it is not a reason to turn browser-specific chrome into a generic application toolbar.

- Ask for permissions during onboarding, with the individual permission requests directly visible. Denial or skipping a permission must not prevent continuing onboarding.
- After onboarding, show missing permissions only in Settings. Never show permission notices on Home.
- Each missing permission has its own adjoining block. All blocks are directly visible in the normal page flow and scroll away with Settings. No pinned summary, Review/Hide expander, or nested permission scroll area.
- Use the current shared Reverb theme and foreground texture throughout. Do not independently change contrast or colors to “fix” visibility without asking the user; inspect Reverb's decisions first.
- Theme selection previews immediately, including shared colors and night resources, with Undo returning to the committed appearance. Apply persists the choice through the normal transaction. This supersedes the old Apply-only/no-preview behavior. Preserve unrelated drafts, live session ownership and normal failure/restoration handling; do not mistake source or test updates for real preview verification.
- Browser toolbar controls are borderless and visually joined. The address field must look and behave like a browser address bar. Do not substitute boxed generic application buttons.
- Browser three-dot menus and all click-open dialogs use Reverb's actual menu/dialog colors, backgrounds, grouping and shared components.
- Tab titles have useful width, without excessive name padding. Close controls have compact visual spacing while retaining an accessible target. Previews appear in the intended card viewport.
- Swiping a tab dismisses it completely beyond the viewport, not halfway across the screen. Tabs can be reordered; preserve active-tab identity, close/undo and page state.
- Home Start and New Tab remain bottom-attached actions with left/right padding aligned with the rest of the UI.
- Home and launcher use the same complete icon artwork. Home's icon is larger, centered, round, with the thin shared button outline. Its background remains dark in both themes, with existing dark-mode icon colors.
- The icon background uses Reverb's shared brand plate texture. This requirement concerns the icon only; the application background already matches and must not be restyled for this change.
- Integration rows show the app icon and prefer the description; use the package name when no description is available. The summary is at most four lines, and long hold opens full details. Do not append both description and package as a crowded summary.
- Target access must be granted and verified before the integration is shown ON. Pending consent, denial and cancellation must not look enabled. A verified but uncommitted choice clearly says Pending Apply; existing grants still require verification.
- Remove persistent status slots from Home, Settings and browser chrome, including hidden placeholders or reserved space. Browser action feedback expires; genuine page/renderer failures retain readable recovery inside scrollable page content, and HTTP error responses keep their useful content. Use contextual transient Reverb feedback for requested outcomes and errors, without losing necessary decision or recovery information. Unavailable Chromium selection gives transient toast-style feedback, not a persistent status row.
- Otherwise available controls must not dim merely because window focus is lost. Keep action-time foreground/focus admission, busy/lifetime restrictions and privacy protections.
- Copy actions give truthful transient, accessible success or failure feedback. Report success only after the copy succeeds; never include copied private values in feedback. Preserve masking, sensitive clipboard metadata and secure-window behavior.
- Verify actual screens and interactions on the updated app. Compilation, source reviews and mock controls do not prove runtime UI correctness.
- Use independent council reviews against these requirements, retain concrete dissent, and do not declare the whole application complete while UI, OAuth, or performance verification remains unfinished.

Development, compilation, staging and evidence stay in the cloud environment. DC/RD is not a development workspace. Worker coordination stays out of the user's chat. The Control remote has only `main`; no force pushes or new remote work branches.
