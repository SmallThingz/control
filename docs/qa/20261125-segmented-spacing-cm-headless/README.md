# Segmented-spacing CM headless evidence

The retained actual run passed **exactly two**
`NativeSegmentedSpacingIntegrationTest` methods in **0.582s**, with paired
named statuses, `OK (2 tests)`, terminal instrumentation code `-1`, command
exit0 and empty stderr. The 1561B raw stdout SHA256 is
`784cbfedc3c043fd9270ea0512bcc36f10695cce5a69ffecb549025fed316417`.
This archive was assembled from existing host files; no run was repeated.

Actual build source is Control `01be3f8e1f87b9a7668b64a2ab84df34ff406583`,
library `d3aced695a49d193f32edfb9abb21236c5147bfc`. The tree-equivalent
published344a commit is not substituted as build provenance.
The native test APK is `95724a2dab228af444f08f47d24592dd14f8b4a8eab25a212abe5ca09c38409a`,
16076509B, with actual self-target package
`app.smallthingz.control.nativeui.tests` and AndroidJUnitRunner. Its debug
certificate8f5a is distinct from the QA app's52e certificate. Installed test
UID10743 and the APK/runner identity match all three retained samples.

The methods exercise real unattached View measurement for Provider and Theme,
including compact widths, font scaling, RTL, text insets and placement. They
do **not** qualify physical rendered pixels, normal UI input, provider consent
or performance. Kotlin source036ab660 is retained exactly; the Android run is
separate from earlier compilation-only evidence.

Raw [stdout](native-test-actual/stdout.txt),
[exit receipt](native-test-actual/exit.json),
[request](native-test-actual/request.json) and
[summary](native-test-actual/summary.json) remain unchanged. The summary records
matching public QA(b13), production and listener point samples, with no
continuous-isolation or causal claim. Root additionally reported all five
size/density/font/focus/boot endpoint comparisons matching and the
fresh-install12 checks passing. Those outer raw records are not in this packet;
this archive does not promote the report into an independently read raw check.
The later QA3c16 replacement and visible fit are a separate operation.

## Source and focused host review

The final headless driver is b60cd233, derived from5fd with the exact two
`Class#method` selector, self-target package and01be3/d3 source bindings.
Fourteen original functions were AST-identical before the focused parser fix;
the two other initial changes were the attempt prefix and class selector.
[Review closure](review/review-final.json) binds all final source hashes.

Original ef52's parser accepted a synthetic premature terminal. Its source,
negative transcript and **34PASS/1FAIL** result are preserved. Only the parser
changed in96f25: **8 focused controls passed**, including premature/trailing/
duplicate-terminal cases. b60 changes only the stale usage example afterward;
all functions remain identical. No broad suite was repeated.

Fresh-only installer d162 passed18 fake `run()` controls, including late
collision, unknown once, no overwrite and preservation-false holds. Its
buffered subprocess transport finding was fixed only in `Runtime.command`,
producing f78. **5 fake-Popen controls passed**, proving the selected command
function retains partial streams/unknown outcomes without kill/replay and
refuses existing output. Exact source, logs, fake output and original findings
are retained. No host subprocess or phone action was executed by these tests.

Host controls retain their original absolute source paths and hash assertions;
do not rerun them against later mutable operational files or silently replace
their expected hashes. Frozen reviewed versions are in `source/`.

The five producer files in [artifact-binding.json](source/artifact-binding.json)
were independently hash/size checked, including the existing RAM APK; manifest
and signer logs were read without re-running signing. The producer's full
compact archive is commit `5abdc2f7c81e46b38dca12484ef11e2c4e594192`,
`docs/qa/20261125-segmented-spacing-build`. No APK, class tree, image, private UI,
credential or device-side file was copied into this archive.

[Manifest](manifest.json) records exact original/stored hashes and paths.
Operational source/live files remain untouched. Copy, JSON and Python-AST
validation ran; no tests, instrumentation, install or device capture were rerun.
