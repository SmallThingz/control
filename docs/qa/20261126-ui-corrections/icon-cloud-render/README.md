# Icon and shared Home cloud renders

The current icon texture update passed isolated Android native-graphics rendering. No concrete icon/header defect was identified in the inspected captures. This is component qualification, not installed-application acceptance.

App source: `73f19a26a73021fbe82a989a889b555634d741b6`. Shared library: `cb8aac89a46c5ae3fe2e76e3e7c376c34f768fb3`. Resources came from the existing signed APK `1ebe16ee1eb935122b8e37055998ab3d0aafb0c53fb0cb49e85596b8464feb50`. No release build, signing, publication or device operation was repeated, and no production code changed during this qualification.

## Executed checks

- `icon-run-01`: one JUnit test passed with 16 PNG captures. API36 adaptive icons at 48/96dp and 160/421dpi retained identical pixels across light/dark. The actual dark plate contains grain; adaptive corners are masked. The packaged monochrome layer rendered, but launcher tint/composition was not exercised.
- `home-run-05`: four JUnit tests passed, covering 16 configurations: light/dark, 160/421dpi, font scales 1/2, and 380×297/380×800dp. The actual shared Home frame/header uses the complete packaged adaptive icon, a centered 48dp action, and the existing circular outline. Interior artwork remains identical when the outline is enabled. Header actions do not overlap. Content and bottom dock retain separate bounds. One labeled About action exposes accessibility click behavior; the artwork is decorative.
- `keyboard-run-02`: one separate compact light-mode fixture passed. With keyboard mode established before window creation, About and Settings accept focus. A DPAD_CENTER press/release invokes the fixture About callback exactly once, in addition to the earlier accessibility click. This does not establish full keyboard traversal, a real About dialog, focus return, or TalkBack behavior.

Robolectric 4.18.1 uses its Android16/API36 instrumented runtime and native Bitmap/Canvas renderer. Binary resources are loaded from the signed APK; shared view code comes from the matching pre-R8 runtime JARs. The minimal harness application does not start Control's Application, PhoneActivity, providers or native services. Body text, count and bottom action are explicitly controlled fixtures. It is not execution of the signed APK's DEX or a hardware/GPU window. `harness-classpath-bindings.json`, `current-ui-classpath.json`, the bootstrap, sources and run receipts record these boundaries.

## Visual evidence

The icon plate stays dark in both themes. The existing pale symbol and blue accent remain unchanged. The reviewed Home captures show a complete round icon, a thin rim, correct centering and no side-action overlap. At double font size in the compact fixture, the body needs scrolling; its final line reaches the content clipping edge above the dock. This is not evidence that all production Home content fits without scrolling, and scroll interaction was not tested.

![Actual adaptive resource, 421dpi](icon-run-01/images/adaptive-dark-dpi421-96dp.png)

![Shared Home fixture, light compact double text](home-run-05/images/day-compact-160dpi-font2-home.png)

![Shared Home fixture, dark compact double text](home-run-05/images/night-compact-160dpi-font2-home.png)

Independent reviews are retained in `icon-visual-review.json`, `home-visual-review.json` and `keyboard-review-addendum.json`. The latter covers Home run05 and explicitly predates keyboard run02; its lack of keyboard qualification is preserved. The later keyboard capture is byte-identical to the unfocused capture: focus ownership and direct key handling passed, but visible focus indication is not qualified. Original image hashes, including captures not copied into Git, are in `capture-inventory.json`. Full cloud outputs remain under `/workspace/.tmp/control-icon-texture-update-20261127/render-qualification/`.

## Retained failures and corrections

The initial Gradle dependency resolver failed with Java `Network is unreachable`. Canonical Maven artifacts were subsequently staged through the working cloud downloader and resolved offline; no network/security settings changed. Native assets were reused from the completed first render within the recorded storage budget.

Home run01 assumed `Control` where the actual app label is lowercase `control`. Run02 searched raw View descriptions instead of merged accessibility nodes. Runs03/04 exposed a fixture viewport error: forcing portrait orientation on a 380×297dp window normalized its display to 297px width, clipping Settings from the semantic viewport. Correcting compact orientation and laying out the actual decor fixed this without changing product code or weakening visibility checks. All failed logs and source snapshots remain retained.

Home run05 did not leave touch mode, so its focus requests returned false. Keyboard run01 confirmed that changing the instrumentation mode after window creation left that attached root in touch mode. Run02 established keyboard mode before creating the window and passed. No production focus flags were changed. Compiler deprecation notes and the prior release's 149 lint warnings remain recorded.

## Still open

The QA9051 session and possible unsaved drafts remain untouched. Permission to close/install, fresh device ownership/inactivity, and the supported active-instrumentation observation contract are still required. This work does not clear those holds.

Installed startup and main flows, authentic loading/empty/error states, ordinary-release update compatibility, OEM masks, themed-launcher tint, older API qualifier bands, hardware rendering, RTL/nonzero-inset Home behavior, whole-app accessibility, live Cloudflare/ChatGPT OAuth, and an equivalent live-preview performance baseline remain unqualified. No production-ready claim follows from these renders.
