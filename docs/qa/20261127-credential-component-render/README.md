# Credential component render qualification

The actual public `CredentialFieldGroup` passed four light/dark standard/compact semantic cases. The compact cases also passed a focused rerun with correct attached-parent captures and a clean process exit. App source is `73f19a26a73021fbe82a989a889b555634d741b6`; shared library is `cb8aac89a46c5ae3fe2e76e3e7c376c34f768fb3`.

| Evidence | Configuration | Recorded result | Captures |
| --- | --- | --- | --- |
| [Standard and four-case semantics](run04/render-stdout.txt) | SDK36, 160dpi; standard 380×640/font1; compact 320×240/font2 | Four PASS, [render exit0](run04/render-terminal.json) | Standard focused/unfocused PNGs retained below |
| [Compact parent captures](run06/render-stdout.txt) | Light/dark, 320×240 landscape, font2 | Exactly two PASS, zero ignored; [helper-only compile0](run06/compile-terminal.json), [render0](run06/render-terminal.json) | Six fresh PNGs; bottom views show the owner field and copy icon |

The fixtures assert editable/read-only accessibility behavior, rejected read-only edits, unchanged subtree alpha/enabled state and text colors after window focus loss, and one copy callback for an inert public owner value. The window-unfocused action must not dispatch that callback. Labels, enabled/clickable semantics and actual accessibility action dispatch are checked. Ordinary layout and scrolling remain active.

This is cloud component-only qualification using the actual shared renderer and native software Bitmap/Canvas. Synthetic connector, origin and owner values are inert. It does **not** qualify whole `PhoneActivity`, actual clipboard access, real credentials, device behavior, TalkBack, IME, physical keyboard or GPU/window rendering.

## Images and case receipts

| Case | Focused | Window unfocused | Scrolled bottom | Receipt |
| --- | --- | --- | --- | --- |
| Light standard | [PNG](run04/images/light-standard-font1-focused.png) | [PNG](run04/images/light-standard-font1-window-unfocused.png) | — | [JSON](run04/images/light-standard-font1.json) |
| Dark standard | [PNG](run04/images/dark-standard-font1-focused.png) | [PNG](run04/images/dark-standard-font1-window-unfocused.png) | — | [JSON](run04/images/dark-standard-font1.json) |
| Light compact | [PNG](run06/images/light-compact-font2-focused.png) | [PNG](run06/images/light-compact-font2-window-unfocused.png) | [PNG](run06/images/light-compact-font2-scrolled-bottom.png) | [JSON](run06/images/light-compact-font2.json) |
| Dark compact | [PNG](run06/images/dark-compact-font2-focused.png) | [PNG](run06/images/dark-compact-font2-window-unfocused.png) | [PNG](run06/images/dark-compact-font2-scrolled-bottom.png) | [JSON](run06/images/dark-compact-font2.json) |

The compact capture draws the actual attached `DecorView`, so Android's parent traversal applies the ScrollView offset. There is no manual crop, canvas translation or copied rasterizer. Each compact receipt records the capture root, attachment and scroll offset. Both bottom captures were inspected and show the owner/copy region. Matching focused/unfocused image hashes are observations, not a whole-bitmap equality assertion.

## Provenance and limits

[Descriptors](provenance/descriptors.json), [classpath bindings](provenance/harness-classpath-bindings.json), [compiled-fixture reuse bindings](provenance/compiled-fixture-reuse-bindings.json), and the retained compile/render commands join the evidence to its source and runtime. Run06 reuses the compiled frozen fixture with source SHA256 `6e2972361a6d3857153dd37eaebe8885b49f5f44c6d85c94c6c4ff9462c75b69`. Only the [two-method helper](source/CredentialCompact06Runner.java) was compiled for that run. Its normal JUnit success/failure exit behavior changes process lifecycle, not fixture assertions.

[Limitations and failure receipts](limitations/evidence-summary.json) retain the clock, attachment and wrong-node fixture failures. Four-case semantic PASS remains valid, but the earlier direct-ScrollView compact bottom captures are superseded and excluded. Their original case JSON and image descriptors remain for an accurate audit trail. The separate two-PASS run with [actual exit143](limitations/run05/render-terminal.json) retains its [jstack](limitations/run05/post-pass-jstack.txt) and [owned-stop receipt](limitations/run05/post-pass-owned-stop.json); it is not represented as a clean process exit.

`manifest.json` records every bundled payload's size and SHA256, with original source descriptors for copied evidence. Files are read-only. PNGs are the only binary payloads; APKs, class files, JARs, native libraries and caches are not copied. No tests, builds, signing, device actions or source edits were performed to assemble this bundle.
