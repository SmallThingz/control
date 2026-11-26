Control Settings detail qualification — 2026-11-27

Source `64723c7915d50742a2a7149273dcf00fbfe0da5d` with shared library `0798d2478786deffeffb5fe93e86c88f6d0e6ead` is published on Control’s sole remote `main`. It completed **52 JUnit tests (0 failures/errors/skips), eight generic native component configurations, and four actual Cloudflare-adapter configurations**. Release assembly and signing/audits passed. The signed APK is `01478180e34a0c52b3d095dbd5b0d60935ed909f12886dda18e8d3f783cadd1c` (35,772,755 bytes); see [release evidence](release-evidence.json). It is **not installed**: the available release signer differs from the installed production identity; the prior normal-update rejection is preserved.

The visible change removes fixed OAuth client-ID and unnecessary secret rows while retaining the guide/manual fallback protocol. Settings now run Theme → Browser → Provider, with one Theme/Browser boundary, an intentional 8dp provider gap and no empty status-note space. Credentials have manual/generated/read-only headings with 2dp internal seams, eye/eye-off actions, and read-only explanations. Missing request-channel and overlay permissions use Reverb warning cards outside the toggle group. App-wide notifications remain in the general card; an unrelated background channel no longer suppresses the request-channel card.

Source publication is complete: `source-publication.json` records a normal fast-forward of `refs/heads/main` from `e680e558` to `64723c79`, exact readback and one remote head. This does not imply release completion. Its hash descriptor is in the evidence index.

The [evidence index](evidence-index.json) records exact paths, sizes and SHA256 values for retained receipts and PNGs. Eight selected original PNGs are bundled below; their byte-exact source/copy hashes are in the [image manifest](image-manifest.json). Full sources/logs and unbundled images remain external.

| Qualification | Actual retained result |
| --- | --- |
| Host JUnit, qualification-03 | 52 tests in 5 suites; exit 0; source unchanged |
| Generic render-01 | 7 passes; first light/standard/LTR keyboard-focus assertion failed |
| Keyboard child03 | Failed configuration requalified, exit 0; distinct focused paint and exactly 1 Enter activation |
| Actual Cloudflare child02 | 4 passes: light/dark × LTR/RTL, font scale 2, 320×240dp; 5 fields, 3 groups, all 10 action callbacks per case |
| Release assembly | PASS: continuation02, 2m23s, 102 tasks; signing and actual APK audits pass |

The eight generic configurations are **seven original passes plus one corrected child**, not a silently replaced all-green original run. Standard viewport is 380×640dp/font 1; compact is 320×240dp/font 2 at density 160. The child keyboard correction sets public touch mode before Activity attachment; no production focus workaround was introduced.

Selected durable visuals (original dimensions, synthetic values only):

- Actual Cloudflare adapter: [dark LTR full content](images/actual-cloudflare-dark-font2-ltr-full-content.png), [light LTR full content](images/actual-cloudflare-light-font2-ltr-full-content.png), [light RTL compact bottom](images/actual-cloudflare-light-font2-rtl-compact-bottom.png). Full-content captures extend beyond one screen.
- Keyboard03: [hidden](images/light-standard-font1-ltr-eye-hidden.png), [revealed](images/light-standard-font1-ltr-eye-revealed.png), [eye keyboard focus](images/light-standard-font1-ltr-eye-keyboard-focused.png).
- Actual PhonePermissionCard: [light standard](images/light-standard-font1-ltr-permission-overlay.png), [dark standard](images/dark-standard-font1-ltr-permission-overlay.png). Surrounding selector/toggle labels are fixture placeholders.

Representative external image sets, with exact hashes in the index:

- `render-01/images/*-settings-empty-note.png` and `*-permission-overlay.png`: original completed configurations, spacing and actual permission cards.
- `render-keyboard-03/images/light-standard-font1-ltr-eye-keyboard-focused.png`, `*-eye-hidden.png`, `*-eye-revealed.png`: corrected keyboard and reveal states; child settings/permission images are also indexed.
- `render-actual-connection-02/images/actual-cloudflare-{light,dark}-font2-{ltr,rtl}-{full-content,compact-bottom}.png`: all 8 actual-adapter images, including explicitly identified full-content captures.

Original unsuccessful checks remain indexed: qualification-01 lacked the AGP release-test task before local init; qualification-02 reported unresolved shared declarations in incremental state and was corrected by nonincremental qualification-03; original/child02 keyboard fixtures failed before preattachment setup; actual-connection child01 failed Java compilation on a checked `JSONException` signature before its first runtime. Each correction has a separate terminal/receipt. None erases its failed predecessor. Release 01 is also retained with exit 1, unchanged source/protected inputs and no signing/device execution. The daemon disappeared in `native-ui:lintVitalAnalyzeRelease`; no source/compiler error appears in the tail. Memory pressure is plausible, but cumulative OOM counters lack a per-run baseline, so its exact cause is not proven. The successful continuation used 768 MiB heap/384 MiB metaspace and normal up-to-date reuse, without task exclusions or audit bypass.

This is cloud native software component qualification in an ordinary Activity, **not whole PhoneActivity or installed-device acceptance**. Generic selector/toggle slots are placeholder paragraphs; their rounded-edge clipping cannot establish a product defect or a full Settings visual pass. The actual Cloudflare child uses the real compiled app adapter with synthetic values and callbacks. No live OAuth, clipboard, system permission grant, phone install, IME, physical keyboard, TalkBack or GPU/window result is claimed. The original council review covers render-01. Cicero’s `independent-render-review.json` (2026-11-26, 18:11:40 UTC) additionally records actual visual inspection of all eight Cloudflare-adapter PNGs and three keyboard03 PNGs, including focused/revealed eye and permission-card captures. It finds no blocking visual defect within this bounded scope. The keyboard focus treatment is visible; long values still clip horizontally at 320px/font 2. The keyboard03 light permission capture is grayer than earlier fixtures, so no identical-palette or causal theme claim is made. Its exact receipt descriptor and image coverage are in the index; this is still not whole Settings or device acceptance.

Copying this documentation directory preserves the findings, hashes and eight selected PNGs (1,544,025 bytes total, under the 2 MB cap). Unbundled PNGs and logs remain external; their index entries continue to reference the retained originals. The retained evidence root is `/workspace/.tmp/control-settings-detail-20261127`. Reviewers collected this evidence separately; root integrated the verified documentation after signing completed.

Release01 compiled and optimized the app but its daemon disappeared during library lint. Release02 used a fresh 768 MiB heap/384 MiB metaspace process, reused normal up-to-date task outputs, and completed all remaining checks without task exclusions or new OOM events. The original failure remains in [its receipt](release-process-failure-01.json). All 786 compiled app/shared/resource inputs used by the rendered fixture are byte-identical after the final release build. Parent-access and packaging audits do not establish installed startup, whole-app UI or live OAuth acceptance.
