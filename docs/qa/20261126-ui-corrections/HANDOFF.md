# Control UI corrections — 26 November 2026

## Latest successor — shared library and icon texture

Application source `73f19a26a73021fbe82a989a889b555634d741b6` updates the library to published main `cb8aac89a46c5ae3fe2e76e3e7c376c34f768fb3`; all 1,214 pinned input hashes match. Both adaptive launcher variants now use the library’s `reverb_brand_plate`. Home continues to display that same complete launcher drawable with its circular shared outline. The plate remains dark in every theme qualifier. Control’s symbol colors, monochrome artwork, and application/page background are unchanged.

Cloud application/shared-library/Android-test compilation passed in 4m54. Ordinary release lint and assembly passed in 8m14, with zero lint errors and 149 warnings. The unchanged native tree and all forty native inputs were verified before reusing the previously compiled native binaries; no native rebuild was claimed. Existing shared plate exporter checks and four exporter tests passed. Actual unsigned and signed APK inspection confirmed both adaptive background references, the dark plate color, repeat/unfiltered grain settings, and exact 64×64 grain pixels against the shared source.

The existing release key signed the new ordinary APK. Actual unsigned/signed parent, mapping, manifest, payload, certificate and alignment audits passed. Signed APK SHA-256: `1ebe16ee1eb935122b8e37055998ab3d0aafb0c53fb0cb49e85596b8464feb50`, 35,760,467 bytes. Delivery: `/workspace/control-delivery/Control-73f19a26-release.zip`, containing the APK, compressed mapping and public manifest; its separate receipt binds the verified archive. Evidence is under `/workspace/.tmp/control-icon-texture-update-20261127/`.

This successor has not been installed or visually tested on the phone. The existing QA session was not closed. The older QA/test/performance APKs below remain tied to `860b5a6a`; they are retained evidence, not current-library runtime qualification. All work for this update remained in the cloud environment.

An additive [cloud-render qualification](icon-cloud-render/README.md) now covers the exact signed resources and matching shared Home components: adaptive/plate/monochrome resource renders, 16 Home configurations, and a separate compact keyboard activation fixture passed. Actual PNGs, source/runtime bindings, failures and independent visual reviews are retained. No concrete icon/header defect was identified. This uses Android native software graphics in Robolectric, not installed APK execution; the body is a controlled fixture. The existing release and its historical `runtime_visual_checked=false` record remain unchanged. Physical-device/main-flow, OAuth and performance acceptance remain open.

## Retained previous source and delivery

The compiled application source is `860b5a6ab83867a1cdf7da413b3659d6ba49287a`, tree `1a6345b1885da4a360ab99af60a8d64edc516764`. The pinned shared UI library is `a0a12a5a72ec26c8a6f27c2fc40fe2650ccd9e36`; all 1,189 pinned inputs were verified. A later documentation-only commit does not change this APK source identity.

Control changes were pushed by normal fast-forward to `main`; the remote branch inventory contained only `main`. Development, compilation, signing and evidence storage for this continuation ran in the cloud environment, with no DC/RD calls.

The signed ordinary release and compressed R8 map are packaged in `/workspace/control-delivery/Control-860b5a6a-release.zip`, with a public manifest and separate archive receipt. The ordinary package is `app.smallthingz.control`, version 36 / 0.1.0, arm64-v8a, non-debuggable, non-test-only, without instrumentation. Its existing release signing key was used; no key was created or replaced. Compatibility with the currently installed ordinary app has not been established.

| Artifact | SHA-256 | Bytes |
| --- | --- | ---: |
| Ordinary release APK | `14887a5f0a4ea8324af1add4124ceb7951fbaea8187ea0804594b623147e89b2` | 36428171 |
| QA app APK | `e9a1fdc996a27d3d9a98ff8cbef39c59f271a737dcf01fd1635702324474945c` | 36592408 |
| QA test APK | `9bb5801693532ffa7ff99d222866af77c0c1d18779438d51f2146070792a92c5` | 1053473 |

## Implemented and reviewed

- Reverb theme/material/component migration and matching Home/launcher artwork, with the Home icon centered, round, bordered, and dark in either theme.
- Immediate window-local LIGHT/DARK/SYSTEM preview; Undo restores the committed appearance, and Apply persists it while preserving application state.
- Individual permission requests during onboarding, with denial/skip allowing continuation. Remaining requests appear only in Settings, in normal scrolling content; Home and pinned Review summaries are removed.
- Persistent Home, Settings and browser status slots removed; transient feedback and scrollable page recovery replace them. Copy outcomes and unavailable Chromium access receive feedback. Losing focus does not dim otherwise available fields; action/privacy guards remain.
- Integration icons, description-preferred summaries, four-line truncation, long-press details, bounded descriptions, and target-grant checks before enabling. Verified uncommitted changes remain pending Apply.
- Browser toolbar/menu/tab presentation, title/close spacing, swipe/reordering, and padded bottom actions updated. Prepared browser-operation feedback is retained through completion.
- Cloudflare credential/metadata settings and OAuth discovery/client identification paths are present. Trusted-client OAuth error redirects preserve state and issuer only after client and callback validation.

These are implementation and source-review results, not claims that every route has passed visual or device testing.

## Actual verification

- Application, shared library, Android test Kotlin/Java and lint model compilation passed.
- Fresh precise QA ABI rules matched the committed rules: `3684b3481a8030a34db110df91f8f67d9dfa644aa14fe89e02fd434bd9f695fc` (32,018 bytes).
- Thirty OAuth host tests and seventeen separate client-metadata/recovery tests passed (47 distinct tests). The latter cover expiry/refetch, failed refresh, concurrency, timeout-lock recovery, metadata validation and network-free request construction using the retained current-source test binary. They do not prove live DNS/TLS or ChatGPT connectivity. Actual Android arm64 native compilation passed; both APK builds used the new native outputs.
- QA assembly passed in 11m39; ordinary release assembly passed in 5m13. Lint reported zero errors and 149 warnings, which remain recorded.
- Actual signed QA app/test symbol and direct-parent access audits passed. Ordinary unsigned/signed parent, manifest, payload, certificate, mapping and 16 KiB packaging checks passed.
- Independent artifact reviewers verified the signed APK identities and the new native provenance. Static audits do not prove startup, member/reflection behavior or runtime class-loader behavior.
- A separate 13-source live-preview performance observer compiled in cloud RAM; all 29 classes designated unchanged, including metrics, matched their reference bytes. Signed observer `17caea635aace6409927bc5a6a873bfa75709f9430cf747d27a39e5ed9cf3289` (812,160 bytes) passed fresh static pair checks against both the retained baseline and this candidate. Its source freeze is `64cab1a7140f324e01f632a98ce0c39d121c9141033981292ff3118a7535ce4e`, distinct from the full QA test APK. The first post-sign check expected the obsolete method name; that failure is preserved, and a source/DEX-bound continuation validated `retainedPhysicalAppWorkloadLiveV4` without rebuilding or re-signing. This is observer artifact readiness, not performance acceptance. Its cloud delivery archive is `/workspace/control-delivery/Control-860b5a6a-perf-observer.zip`.
- Earlier packaging-helper failures were retained and corrected without rebuilding the APKs or weakening checks. Earlier source/build/artifact evidence remains intact.

## Remaining work — not complete

1. The fresh read-only phone observation found an existing hidden QA session. It was preserved. User permission to close it is pending because closing it could discard unsaved settings. No app was installed, launched or manipulated during this continuation.
2. After permission and fresh ownership/inactivity checks, install the exact signed QA app and verify startup plus the requested wide floating-window presentation. Review Home, Settings, onboarding where legitimately available, dialogs, integrations, browser routes, tab actions, live theme/Undo, copy feedback and focus changes using actual images and outcomes.
3. CM instrumentation additionally needs the supported active-instrumentation observation contract; a USB reader or static review is not a substitute. No Android test method is marked run.
4. Runtime performance measurements and acceptance remain open. No performance threshold was waived. The retained older baseline defers theme rendering until Apply, whereas this candidate previews Select/Undo immediately. The same action counts therefore compare interaction cost across a feature change, not equivalent rendered work. A claim of equivalent rendered-work performance needs a separately evidenced live-preview baseline; the candidate must not silently serve as its own baseline.
5. Exercise Android through the temporary Cloudflare connection and a temporary ChatGPT plugin, including discovery, consent, callbacks and credential UI. Host OAuth tests and source review do not establish this end-to-end flow. Do not store credentials in public evidence.
6. Verify ordinary-release update compatibility against the installed application before installing the release APK. Do not reset or uninstall to bypass a signing mismatch.

The application is not yet claimed production-ready. Continue from the existing artifacts; do not rerun successful builds merely to resume.
