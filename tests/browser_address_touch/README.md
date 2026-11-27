# Actual Control address touch-selection regression

Optional native host integration test. Keep outside ordinary app unit-test source
sets; this does not add Robolectric, a test framework or new Gradle dependencies.
The Java source is the exact qualified10878-byte source, SHA256:
`7dc60158d5dc28fd72c9e96d423e401b99af744b778d1d1b200f66ef5e052112`.

## Exact selection and observed result

Main class: `BrowserAddressTouchSelectionTest`.
Single argument/JUnit method: `firstTapSelectsAllThenLaterTapPlacesCursor`.

Actual SDK36 native host PASS, one compile and one run, natural exit0. One test
uses a fresh actual Control Browser fixture for each direction at380x480mdpi.
Both LTR and RTL selected the full committed36-character URL on the first finger
tap, collapsed selection at native cursor offset13 on a later distinct tap, and
inserted the sentinel exactly there through the native InputConnection. Text
ownership, input type/IME options and editor focus are retained; no navigation
operation is submitted. Six toolbar PNGs were retained for separate visual review.

Qualification SHA256:
`c22d23d121f8fcd908d6797ecb0a507127dbf8ef502950fc0ff2a84f714809ca`.
The bounded observation receipt SHA256 is
`f69a6b7632fc8e3ea175d4f72d803ae232d25c564a25d7b308512c3d9ef28c18`.
Large logs, class inventories, resource receipts and PNGs remain external.
All six images were independently inspected after the JUnit run. The site icon remains
inside the pill, the selected/cursor/inserted states are visible in both directions,
and the adjacent action glyphs do not overlap. Pixel review and JUnit results
remain separate from physical-device acceptance.

Two earlier attempts failed during preflight before any VM. Root retained both
failures, relocated an exact historical source descriptor and moved a cache to RAM
to preserve the original workspace epoch, then performed the sole compile/run.
These preflight fixes are not product changes or test-assertion relaxations.

## Retained dependencies and execution contract

The default-package fixture reuses existing host classes, compiled alongside or
provided by the exact admitted classpath:

- `PhoneBrowserSnapshotTest` / its `Fixture` from retained Browser05, source SHA256
  `2dbe68663e1fc1f8721608ff29603c12c5e9f063bb24ac425ab6e1f50839e50d`.
- `BrowserPillRegressionTest` from shared `tests/browser_chrome_pill`, qualified
  source03 SHA256 `873f9bba278f972da4de4d3b0bfb7f7f65acb027431e9e780c44086b1a49d4bd`.
- Actual Control/app resource classes, binary resources, manifest/test_config,
  retained adapters, shared runtime, SDK36 instrumented Android, Robolectric4.18.1,
  native graphics assets and existing Kotlin/AndroidX/JUnit dependencies.

Compile only this file using the admitted javac argv (`--release 17`,
`-implicit:none -proc:none -sourcepath ''`) into a fresh classes directory. Put
that directory first on the retained native runtime classpath. Invoke the main
class with the one method argument above through the existing root-owned stage,
serial locks and cumulative epoch; preserve failures without implicit retry.
The retained resource profile used javac384MiB heap/192MiB metaspace and
host768/256, one VM. This document and test do not dispatch or restore anything.

The inherited admission helper requires `control.actualActivity.rootAdmitted`,
`address.test.output`, and `browser.regression.{shared,app}{Jar,Sha256,ClassSha256}`.
Root supplies actual sealed artifact paths and whole-JAR/class-entry hashes,
checks the complete runtime freeze outside the JVM and creates the fresh output.
Class-resource URL/bytes are verified against sealed JAR entries; Robolectric's
instrumented CodeSource.location is not assumed available. See shared
`tests/browser_chrome_pill/README.md` for the full binding contract.

All tested touches use actual attached ViewRootImpl input delivery; no editor
requestFocus, setSelection, selectAll or callback directly creates the expected
result. The existing Browser05 read-only counter observation detects navigation.
The fixture uses the retained no-network ShadowWebView boundary. It does not
qualify PhoneActivity, a real provider/network, physical IME, device behavior,
selection handles or the newer WebView API patch. The actual compiled basis is
historical Control c1/shared201 plus reviewed browser overlay; future builds need
fresh exact binding. Existing tests and the earlier failure artifacts stay intact.
