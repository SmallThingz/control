# Public accessibility role receiver: independent review addendum

**Final static delta CLEAR**, independently bound to library `c3382c5cb49400093544aa3df84760286e4cb8d6`, tree `0a938e80dd12a8221b70a7ca0c27e87aa66065fc`, direct child of `e8d8f6540b4ec9c2f127abcef30ee18a25115161`. No runtime PASS is claimed.

This addendum preserves the [earlier accepted receipt](../review-receipt.txt), SHA256 `f4256af3d78a8300e6be0789b911bed6742df43c3b2224173b722f50c55cec44`, and every earlier archive file unchanged. That review established that the floating-host adaptation preserved the original assertions. It did not establish their runtime validity. New evidence identifies an existing assertion defect in the original test, retained through `e8d8`; the historical CLEAR must not be read as runtime qualification of that receiver.

## Finding and narrow correction

The fixture constructs `NativeMaterialButtonView` with default input policy and never binds source geometry. The default `inputRoot` is null, activating standalone accessibility. In that branch, `MergedRowAccessibility.snapshot` sets the source-semantic `originalChildCount` to zero. The internal `RoleView.createAccessibilityNodeInfo` requires a positive source-semantic count and therefore intentionally returns null. The public button's accessibility delegate applies the `android.widget.Button` role when the count is zero.

The physical button still has two child Views. Its child-count and internal-role-child bounds assertions remain valid and unchanged; that physical hierarchy does not imply that the internal role child exposes an accessibility node in standalone mode.

The only test change is:

```diff
- val role = checkNotNull(f.button.getChildAt(1).createAccessibilityNodeInfo())
+ val role = checkNotNull(f.button.createAccessibilityNodeInfo())
```

The new receiver queries the node this fixture actually exposes. It retains the non-null requirement, exact `android.widget.Button` class assertion, and `finally` recycling. The public method still enforces the production attachment/visibility/presence gates; no fallback or fabricated node is introduced. Every other test byte is unchanged, including all four fontScale1/2 × LTR/RTL fixtures, layout/clipping/input/focus/draw checks, outline checks, and fixture cleanup.

## Independent source binding

| Evidence | Binding |
| --- | --- |
| Historical test / `e8d8` blob | SHA256 `2cdd574a15b5efe6449fb39ef4fba6ee5326b4f1f36533fb9983775a9b66515d`; 15,589 bytes; archived as [../frozen-test.kt](../frozen-test.kt) |
| Corrected test / `c3382c5` blob | SHA256 `201b80745fa20adb149147bf5a80f0c3dbb495817ec396616e5dafa435f0f1fa`; 15,575 bytes; [test-after.kt](test-after.kt) |
| Corrected source-freeze JSON | SHA256 `516e8b108fa1a82bf281218b049bf06dfae69ee546539359604ece64c88e4f54`; [original bytes](corrected-source-freeze.json) |
| Committed `src/main` tree at `40b5`, `e8d8`, and `c3382c5` | Identical Git tree `f506bbfbbccd60f476601e9450d5c0fbbb95a158`; 782 tracked files |
| Independent final review JSON | SHA256 `1fd4c39e845212cc70fbcdeda521ade1eb8006c7bcf6aa3e39f7767adf901ffe`; [original bytes](role-receiver-review-final.json) |

The reviewer verified the commit parent/tree, sole changed test path, committed test blob equality to the previously reviewed candidate, clean corrected worktree, and exact freeze JSON hash. [Sealed binding facts](sealed-binding-facts.json) and the [sealed commit diff](sealed-commit.diff) preserve those checks. The three production files used to prove the accessibility path were independently byte-equal at `40b5`, `e8d8`, and the corrected candidate; see [their hash bindings](reviewed-production-bindings.json) and [line-numbered excerpts](production-path-excerpts.txt).

The original test's failing query is line183; removal of an import in the floating adaptation places the same old query at line182. The correction changes that receiver at line182 only.

## Runtime evidence and limits

The triggering runtime report was peer-reported Reverb `ui-library` topic25674: a CM test APK identified as `fe4056`, using `40b5`, failed `privateFontAndRtlContextsKeepLayoutClippingActionsAndRole` with `Required value was null` at original line183. The retained raw failure artifact had not been received by this reviewer at archive time. This is a reported runtime result, not independently inspected or reproduced runtime evidence. The local production source independently proves the wrong-receiver defect and supports the one-line correction without relying on a runtime PASS.

No phones/devices, RD environment, build, test run, control suite, or rerun were accessed or performed by this review. No production implementation was edited. Source-tree equality is not installed-app, user-production, compiled-artifact, or actual Android-behavior proof. Newton's selected compile/bytecode report is separate; its referenced artifacts are not adopted as independently validated evidence here. Halley's runner/helper review, packaging, APK/operator review, and future Android runtime validation remain separate.

The previous aggregate outline-meter/direct-provider-sampling limitations remain unchanged. Historical original/`e8d8` artifacts remain preserved and are not qualified for execution by this review.

Reviewer: Erdos / `6b066f29-5950-83ec-b69f-15286d0410a9`. Root, Helmholtz, Averroes, and Newton were notified of the concrete defect, exact-file delta CLEAR, and final sealed binding. [SHA256SUMS](SHA256SUMS) binds this addendum and its preserved original review bytes.
