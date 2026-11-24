# Fresh e4 QA on a distinct USB device — normal UI source route

Reviewed app `e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`, library
`e17bec64e38a2d4f1758f993dc1199a57b321a1a`. This is source-derived preparation,
not a USB installation, phone observation or runtime pass. Boole's source-clear
review of the separate CM one-tap helper and CM's current hidden/HOLD state are
archived in `peer-review-current-eligibility.json`; the original helper is unchanged.

## Device and app boundary

Root alone operates the explicitly selected USB device. Establish its distinct
serial/transport, Android user, exact installed QA APK and signer, dynamic UID,
and fresh Activity/task/window geometry there. Do not reuse CM task8831,
Activity167045163, PID17791, UID10716, tap779/385, screenshot, nonce history,
phone staging paths or admission. `settings-click-guard.py` is CM-specific and
is not a USB driver. CM stays hidden and untouched.

Expected artifact: `app.smallthingz.control.uiqa.cloud`, launcher label **Control QA**,
Activity `dev.aicore.app.phone.PhoneActivity`, version36; signed APK SHA256
`f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e`,
34,564,441 bytes; signer SHA256
`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
The existing audit says non-debuggable, non-testOnly, profileable, no bootstrap
credential assets. uiQa explicitly disables private bootstrap. This note does
not perform or authorize replacement/uninstall/data clearing of another install.
A genuinely fresh app-data state, with no restored/imported configuration, is
required to call the following a fresh-onboarding observation; do not seed it.

## Normal supported sequence

1. Open the installed **Control QA** launcher entry normally on USB. A fresh
   Activity with no saved Settings route and no completion preference selects
   **Permissions**, not Home. If it starts elsewhere, record the actual state
   and investigate freshness; do not write preferences to force this route.
2. On Android33+, the first eligible focused/foreground onboarding may display
   the platform notification permission prompt. Root resolves the actual OS
   prompt normally (grant or denial); no shell grant or automatic answer.
   Continue is disabled while that request is outstanding. The first-attempt
   bit is written by the app, preventing an automatic repeated prompt.
3. Inspect **Permissions**: Notifications, Accessibility, Battery optimization
   exemption, followed by **Continue** in a separate stationary footer. Rows
   show actual Allowed / Off / Unavailable state. The page scrolls when needed;
   the e17 Continue surface wraps its intrinsic size. Verify readable/unclipped
   rows and reachable footer on USB's actual geometry; no CM fit is inherited.
   Optional row actions use normal Android notification settings/request,
   Accessibility settings, and battery-exemption request/settings. No permission
   is a prerequisite for reaching Settings; do not enable one merely to bypass
   onboarding. Broader session/accessibility qualification is separate.
4. With QA foreground, focused, visible and unobscured, and no pending notification
   request, tap **Continue**. Source routes to **Connection setup**. It does not
   require all three permission states to be Allowed and does not yet persist
   onboarding completion. Do not weaken focus, obscured-touch or security guards.
5. Initial **Connection setup** shows the Provider selector (**ChatGPT** default,
   **Cloudflare** alternative), provider guide, empty **Tunnel ID** / **Runtime key**
   editors for ChatGPT, Browser selector (**Built-in** default / Chromium subject
   to actual access), and **Set up later**. The header has **Back to control** and
   **Apply changes** (disabled with no draft); Undo appears only for a pending
   draft. Theme/Permissions, Agent notifications and advanced sections are hidden
   on this first setup route. Layout may require a normal scroll to Set up later.
6. Leave defaults and all editors untouched; tap **Set up later** once normally.
   This calls the ordinary Settings back path, shows **Home**, and the app itself
   persists onboarding completion on first-setup -> Home. No credentials, provider
   connection, token generation, Apply, import or preference write is needed.
   If a draft was accidentally changed, Back has a discard-confirmation behavior;
   inspect that actual UI rather than replaying a blind tap.
7. Inspect Home, then use its visible **Settings** gear normally at USB-grounded
   geometry/semantics. Full **Settings** now replaces Connection setup: theme
   (System default), Permissions with management actions, Provider and its empty
   ChatGPT editors, Browser, Agent notifications, Integrations and export/import
   controls. Guide and Set up later are hidden. Request notifications defaults
   off; its overlay preference defaults on but is disabled while requests are off.
   Integration contents and permission states depend on this device. The legacy
   controller connection section is hidden (`externalBridge=false`). Scroll
   normally to inspect sections; entering Settings resets scroll to the top.

Do not enter/reveal/copy/generate credentials or enable a session for this initial
UI check. Empty editors remain empty. Credential entry/reveal can legitimately
activate FLAG_SECURE; preserve it, and do not infer screenshot eligibility from
this source review. The supported no-credential path above never requires
altering window security, using an internal intent, injecting onboarding state,
autofilling fields or enabling root/Shizuku/accessibility/overlay access.

## Minimum separate USB evidence and unresolved prerequisites

Retain USB identity/install provenance and fresh UI evidence for Permissions
(after any OS prompt), Connection setup, Home, and full Settings, with each
operator action/result and actual task, UID, focus, frame, rotation/density and
occlusion state. Record actual permission choices without secret values. Keep
captures private and retain any failure. Public production/QA samples, if required
by the coordinated qualification run, belong to that USB device and remain point
samples; CM samples do not transfer. No whole-phone-idle prerequisite is added.
USB ownership/serial, installed identity, freshness, prompt outcome, visual fit,
Settings visibility and empty-editor state remain unobserved by this sidecar.
Onboarding/navigation evidence does not qualify IME, full integrations, active
recovery, performance or production readiness. No tests were newly run here.

## Exact source references

All paths below are relative to Control, except `NativeUI:` paths, and all line
numbers bind the commits above; `source-bindings.json` seals 23 read source blobs
and verifies the five NativeUI blobs against Control's dependency manifest.

- `app/src/main/java/dev/aicore/app/phone/PhoneActivity.kt:168,249,334,467,502`:
  initial route, first-setup detection, normal skip/back and persisted completion.
- Same file `:1587,1600,1605,1627,2312`: focus/request gates and normal OS flow;
  `PhonePermissions.kt:33,54`: exact permission rows and independent Continue gate.
- `BridgeAvailabilityService.kt:588,594` and `BatteryOptimizationAccess.kt:17`:
  notification status/one-time request and normal battery intents.
- `PhoneActivity.kt:930,952,1122,1255,1302,1506,1677,1728,1825,1851`:
  Settings readiness, initial forms/actions, gear, section visibility/security.
- `PhoneTunnel.kt:45,53`, `PhoneSettingsConnectionSections.kt:29`,
  `ControlImport.kt:188`, `PhoneStyle.kt:98`, `AgentRequestSettings.kt:10`:
  no bootstrap, provider/field/browser/theme/request defaults.
- `app/build.gradle.kts:190`, `app/src/main/AndroidManifest.xml:74`,
  `app/src/uiQa/AndroidManifest.xml:3`: QA identity, supported launcher, backup policy.
- `app/src/main/res/values/strings.xml` and `strings_control_connection_setup.xml`:
  labels quoted above. OS permission dialog wording is device-specific.
- NativeUI: `src/main/kotlin/smallthingz/ui/reverb/ReverbPermissionOnboarding.kt:137`,
  `onboarding/ReverbOnboardingScreenLayout.kt:35`, `ReverbInformationContent.kt:114`,
  `ReverbInformationInput.kt:7`, `ReverbControlScreenSections.kt:46`: wrapped footer,
  scroll/page measurement, visibility/focus/input admission and Settings composition.
