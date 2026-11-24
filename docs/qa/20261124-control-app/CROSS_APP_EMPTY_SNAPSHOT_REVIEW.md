# Empty cross-app snapshot: source-only review

Review date: 2026-11-24. No production defect or runtime cause is established.
This note authorizes no device operation, code change, or protection change.

## Observed boundary and artifact limits

Root reported two successful targeted `ui/snapshot` replies with
`cross_app_snapshot.items=[]` for a focused, visibly rendered QA Home window,
once in landscape and once in portrait. `ui/windows` listed the QA window and
the snapshot reference/proof route was valid. Home had no observed `FLAG_SECURE`.
Correct visible size and focus do not establish accessibility-node availability.

The querying production CM APK is `c3bf3651366b3e34338917894afec88111561c5bdc7bb4633744d465ae5b6709`,
associated by the handoff with Control source
`f8624c6d63c69a6353680e616764952e4dffee15`. The QA target is app `9beca4817e478905cc541a1e2905eee2cf16d45b8aff810d25f121223067b499`,
built from `0948e62a0f6edccc3f3e08d0c52c616c10986b26` with shared library
`b264272fba049b51ff157d997f3599c96a60fcba`. The collector, cross-app models and
service XML were unchanged between the handoff source and the reviewed source.
The reviewed Control revision was `832cdc5d6417e4581d8f4820c589aa1f5f8821ff`.
That source comparison is not verification of the installed APK's behavior or
the OEM framework. No remote node metadata was collected by this review.

## Concrete source-supported hypothesis

Android16's default `ACCESSIBILITY_DATA_SENSITIVE_AUTO` infers sensitivity from
`filterTouchesWhenObscured=true`, and descendants can inherit sensitivity. A
non-accessibility-tool service cannot retrieve sensitive views through the
framework's accessibility interaction controller. See the primary
[View inference implementation](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/java/android/view/View.java#15855)
and [service visibility gate](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/java/android/view/AccessibilityInteractionController.java#175).
These are Android16 AOSP sources, not an OEM runtime trace.

The relevant application and library sources are:

| File / location | Relevant behavior |
| --- | --- |
| [PhoneActivity.kt:777](https://github.com/ItsMeSamey/control/blob/0948e62a0f6edccc3f3e08d0c52c616c10986b26/app/src/main/java/dev/aicore/app/phone/PhoneActivity.kt#L777) | Home action-button construction sets `filterTouchesWhenObscured=true`. |
| [ReverbTopBar.kt:132](https://github.com/SmallThingz/kotlin-ui/blob/b264272fba049b51ff157d997f3599c96a60fcba/src/main/kotlin/smallthingz/ui/reverb/ReverbTopBar.kt#L132) and [line146](https://github.com/SmallThingz/kotlin-ui/blob/b264272fba049b51ff157d997f3599c96a60fcba/src/main/kotlin/smallthingz/ui/reverb/ReverbTopBar.kt#L146) | Product center and header action views enable obscured-touch filtering. |
| [rc_cross_app_accessibility.xml:5](https://github.com/ItsMeSamey/control/blob/f8624c6d63c69a6353680e616764952e4dffee15/app/src/main/res/xml/rc_cross_app_accessibility.xml#L5) | CM declares `android:isAccessibilityTool="false"`. |
| [CrossAppAccessibilityService.kt:138](https://github.com/ItsMeSamey/control/blob/f8624c6d63c69a6353680e616764952e4dffee15/app/src/main/java/dev/aicore/app/phone/crossapp/CrossAppAccessibilityService.kt#L138) | Traverses visible matching-window/package nodes; an encountered sensitive node or incomplete traversal rejects the inspection. A targeted successful traversal may produce zero items. |
| [CrossAppAccessibilityService.kt:399](https://github.com/ItsMeSamey/control/blob/f8624c6d63c69a6353680e616764952e4dffee15/app/src/main/java/dev/aicore/app/phone/crossapp/CrossAppAccessibilityService.kt#L399) | Emits supported actionable nodes only, with label and screen/visible-region bounds checks. Static text alone produces no item. |
| [CrossAppModels.kt:178](https://github.com/ItsMeSamey/control/blob/f8624c6d63c69a6353680e616764952e4dffee15/app/src/main/java/dev/aicore/app/phone/crossapp/CrossAppModels.kt#L178) | Removes ambiguous labels/identities before sharing references. |

This gives a concrete path consistent with the observation: the non-sensitive
window root remains discoverable, the framework withholds sensitive action
nodes, and remaining static text yields no supported action items. The collector
need not encounter a sensitive node itself, so its rejection behavior does not
contradict an empty successful result. This is a hypothesis about this run, not
proof that all its nodes were withheld.

## Other reviewed explanations

There is no intentional QA package-prefix exclusion. `ordinaryPackage()` at
[CrossAppAccessibilityService.kt:456](https://github.com/ItsMeSamey/control/blob/f8624c6d63c69a6353680e616764952e4dffee15/app/src/main/java/dev/aicore/app/phone/crossapp/CrossAppAccessibilityService.kt#L456)
excludes the service's exact own package plus protected package/categories. It
does not exclude every package beginning with `app.smallthingz.control`.

The reviewed shared controls expose nodes for actual Views, including a
non-clickable role child; this is not evidence of an unsupported virtual-node
provider. [MergedRowAccessibility.kt:192](https://github.com/SmallThingz/kotlin-ui/blob/b264272fba049b51ff157d997f3599c96a60fcba/src/main/kotlin/smallthingz/ui/text/view/MergedRowAccessibility.kt#L192)
computes standalone bounds from the visible root-relative rectangle plus root
screen location. No concrete geometry defect was established. Remote visibility,
bounds/visible-region rejection, missing labels/actions and ambiguity remain
distinguishable alternatives if the sensitivity hypothesis is disproved.

## Smallest useful later diagnostic

When root independently authorizes an owned QA observation, read metadata for
the exact Home action controls: `filterTouchesWhenObscured`, effective
`isAccessibilityDataSensitive`, local action-presence and nonempty-bounds
booleans. Correlate those with remote root/child availability for the same window
identity and time. Keep text, descriptions, editor values and node dumps out of
receipts. No click, input or flag mutation is needed for this check.

Locally present sensitive action nodes that are absent remotely would support
this explanation. If the affected action nodes are locally non-sensitive and
available remotely, investigate the collector's visibility, supported-action,
label, bounds and ambiguity rejection counts instead. A passing in-process
instrumentation accessibility action does not test remote service visibility.

Do not set `isAccessibilityTool=true`, clear obscured-touch filtering, force
accessibility sensitivity off, or weaken the collector's protected-node checks
to obtain items. Any future product decision requires separate contract review;
this investigation supplies neither a speculative fix nor a runtime acceptance.
