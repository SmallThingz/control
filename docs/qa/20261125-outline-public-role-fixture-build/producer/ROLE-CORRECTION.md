# Standalone outline fixture: correct the accessibility node receiver

The original40/e8 mounted test queried an internal role child that deliberately has no accessibility node in this standalone fixture. The corrected test queries the public button node. This is a test defect; production40 is unchanged.

Corrected library **c3382c5cb49400093544aa3df84760286e4cb8d6**, tree **0a938e80dd12a8221b70a7ca0c27e87aa66065fc**, is a direct e8 child. Its only changed line is:

```kotlin
val role = checkNotNull(f.button.createAccessibilityNodeInfo())
```

Test SHA256 **201b80745fa20adb149147bf5a80f0c3dbb495817ec396616e5dafa435f0f1fa**, 15,575 bytes. The non-null guard, exact `android.widget.Button` class assertion, recycling and every other test byte are preserved. Erdos independently cleared this exact delta. All782 production paths/bytes remain exact40; runnerdda265, Contract4fa49 and helper3d732 remain unchanged.

The default input policy has no input root, so the button enables standalone accessibility. That snapshot has `originalChildCount=0`: its public host delegate applies the Button role, while the internal RoleView requires a positive child count and returns null. This fixture does not bind source geometry. The receiver change follows that existing production contract without a fallback or weakened assertion.

[receiver-only.diff](receiver-only.diff), [source-freeze.json](source-freeze.json), [source-manifest.json](source-manifest.json) and [input-manifest.json](input-manifest.json) pin the one-line delta and all929 source /931 build inputs. The small source bundle in [build-handoff.json](build-handoff.json) requires exact e8. Preserve the completed e8 build and its audit failure as historical BUILD_ONLY evidence; **do not execute the known defective e8 fixture**.

[API.json](API.json) changes only source commit/tree, the test source descriptor and `outline_test_revision` from the frozen e8 API. All protocol behavior, arguments, geometry, phases, once-only admission and cleanup checks remain unchanged. Actual APK/helper-JAR fields remain pending builder sealing. Averroes remains the sole CM operator.

| Focused verification | Actual result | Limit |
| --- | --- | --- |
| Exact diff | One receiver substitution; every other byte unchanged | Source proof |
| Changed test only Kotlin compile | Exit0 | Reuses hash-verified compile06 runner/production/Activity classes and retained dependencies |
| Emitted bytecode inspection | Public button node invocation1; internal View node invocation0; javap exit0 | No Android node creation or mounted test execution |
| Existing host suites | Not rerun | Prior controls remain bound to their original sources |

The receipt is [verification-01/result.json](verification-01/result.json), SHA `c16fa19bd127ac9f986fe990b843bdaffe72ac78eab613be43957a142462128c`. The verification script and compiler/disassembly logs are retained beside it.

Reverb's `ui-library` message25674 reports the actual original testAPKfe4056 run: four cache methods plus join-shape passed, privateFontAndRtl failed at original line183 with a required-null value. That maps to e8 line182 after the import removal. Its exact raw receipt path was requested and remains a separate evidence join; this archive does not invent a path or independently claim the peer run. Earlier unchanged-body CLEAR established preservation, not runtime correctness. **The corrected five mounted tests have not been run on Android.**
