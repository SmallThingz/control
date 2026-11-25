# Mounted Android outline semantics review

**Final static result: CLEAR; no blockers in the assigned semantics lane.** This archive preserves the accepted review receipt and its original evidence bytes. Archiving did not rerun tests, repeat the source review, change implementation, or inspect a device/RD environment.

Reviewer: Erdos / agent `6b066f29-5950-83ec-b69f-15286d0410a9`.

## Exact reviewed source

| Binding | Value |
| --- | --- |
| Baseline library commit / direct parent | `40b5aaf710af213eee30a5b2da619ee18d1e5da7` |
| Frozen library commit | `407908b086c27481bb450b0013787035001e5367` |
| Frozen library tree | `bf491fb2635760a0ed45fcb2828f51ee97d813c4` |
| Original Android test | SHA256 `c8d6e0483cac452b6a4266ccd27d7c3790a6ed05b4520fa2007f7c150ce2fd80`; 14,495 bytes |
| Frozen Android test | SHA256 `2cdd574a15b5efe6449fb39ef4fba6ee5326b4f1f36533fb9983775a9b66515d`; 15,589 bytes |
| Unchanged five-method/core-helper region | SHA256 `f236a552b5656a43be45e5132e2233e43cc544473d6f583ce4683b805ab277b9`; 11,779 bytes |
| Production `NativeMaterialButtonView.kt` source | SHA256 `fab0ce61e97f3be95abfabf543db7a8400b1b58749daa92cb7a65c99b8bdacac`; 21,049 bytes |
| Implementation-owner source-freeze JSON | SHA256 `2472514e5bc7d70176232d8419a69677d8e90311096e5653167ad6ff6e43fba0` |

The accepted [original receipt](review-receipt.txt) has SHA256 `f4256af3d78a8300e6be0789b911bed6742df43c3b2224173b722f50c55cec44`. Its bytes are unchanged. [Frozen source metadata](frozen-source-freeze.json) binds the other two Android test files and owner-supplied compile/control artifacts; those compile/control results were not independently revalidated in this lane.

## Proof summary

- All five test bodies and the `QueryMeter`, `QueryDensity`, and `Fixture` core helpers are byte-identical to the baseline. No original assertion was removed, weakened, masked, or replaced. The frozen test is byte-identical to the once-reviewed draft; [draft-to-freeze.diff](draft-to-freeze.diff) is empty.
- Four single-fixture methods plus four font-scale/direction combinations allocate eight separate fixtures. Private density160 and fontScale1/2 configuration, main-thread setup/assertions/cleanup, idle wait, attachment checks, explicit layout, input/focus/accessibility/clipping, and software-draw assertions remain intact. Close plus child removal precedes fixture completion. No introduced fixture-state leak or success-producing exception suppression was identified.
- Both outline targets retain the original callback calibration, geometry/density, custom/null provider, ABA, and failed-setter checks. The review found no adaptation regression in that coverage.
- At the frozen-source check, all 782 `src/main` filesystem files matched baseline bytes, with the exact file set and no extras/missing files. The frozen commit changed exactly three `src/androidTest` files. The [per-file manifest](frozen-production-byte-check.tsv) records the independent source-byte comparison.

## Limits and separate work

This is a static source-semantics review. Production equality means source bytes relative to `40b5`; it is not proof of user production, installed-app, whole-runtime, device, or compiled-artifact equality. No build, Android test run, device call, RD access, or implementation edit was performed by this review. The five Android methods remain **COMPILED NOT_RUN** per the supplied build result; future mounted Android runtime validation remains pending.

`QueryMeter` aggregates owned-provider calls without recording their target. `assertOutline` directly samples a new outline and then repairs the sampled layout key. These unchanged checks do not independently inspect Android's retained per-target outlines or exclude a wrong-target callback with the same total count. The separately supplied 15-case/70-assertion actual-delivery host evidence was not rerun or revalidated here. No hardware-render, pixel-equivalence, frame-timing, or display-fit claim is made.

Halley's runner/helper permission, lifecycle/protocol, operator, and controls review remains separate. The later build-only production-runtime pointer is outside this archive's evidence and conclusions.

## Preserved evidence

- [Original accepted receipt](review-receipt.txt), [detailed final review](review-final.json), and [frozen verification facts](frozen-review-facts.json).
- Original [baseline](original-test.kt), [provisional](provisional-test.kt), and [frozen](frozen-test.kt) test bytes; [baseline-to-freeze diff](baseline-to-freeze.diff); empty [draft-to-freeze diff](draft-to-freeze.diff).
- Original [production-source comparison](frozen-production-byte-check.tsv) and [source-freeze metadata](frozen-source-freeze.json).
- [SHA256SUMS](SHA256SUMS) binds every archived evidence file and this summary. Referenced external compile/control artifacts were not copied or adopted as independent proof.
