# CM floating-window preference and observed reference

Use a **wider, shorter floating Control window** so Home and Settings remain
readable. Preserve the user's newer position, dimensions and scale: the reference
below is a starting preference, not a command to restore old coordinates. Keep
the current owned task when adjusting its normal window bounds. A launch request
alone does not establish the resulting size; if HyperOS chooses different bounds,
use normal window controls or a scoped normal same-task resize and inspect the
actual result. Do not relaunch merely to retry ignored launch bounds, alter global
display settings, or change other apps' windows.

## Observed wide/short Home reference — 25 November 2026

Averroes, the sole CM operator, viewed the PNG after the successful normal resize
of task8866. The existing Activity, window and PID were preserved. Home's Settings
action, selected Android mode and Start control were fully visible and unobscured.
This is Home fit evidence; it does not assert a completed Settings/provider flow.

| Property | Observed value |
| --- | --- |
| Display | 0, 1220 × 2712 physical pixels, rotation0, identity display transform |
| Density | 464 dpi |
| Logical task bounds | [64,350,1624,1570], size 1560 × 1220 |
| Physical/input frame | [64,350,1156,1204], size 1092 × 854 |
| Freeform scale | 0.7 on both axes |
| QA identity | 903efdfc… / bd555487 / a0e6, UID10716 |
| Historical owner association | task8866; Activity65308754; window1774870; PID11380 |

The observed operation was `am task resize 8866 64 350 1624 1570`, exit0,
with twelve reported preservation checks passing and an empty closed EOF after
2266 output bytes. It did not relaunch the app or change global settings. These
identifiers record that observation; they are not reusable future task identities.

The 0.7 freeform scale is separate from the identity Display0 transform. Logical
task coordinates are not physical tap coordinates. For later input, use the
current visible frame and current display mapping, and respect current focus and
obscuration. A previous screenshot or this reference does not authorize a future
tap. Fresh user adjustments take precedence without resetting them to this tuple.

## Evidence and retained limits

The PNG remains private at
`/data/local/.tmp/control-cm-provider-e4-20261124/cm-qa903-owned8866-resize-02`;
its SHA256 is
`f85ba11e4115e632f2579c38877825b82d191004a309da54ee045ad399f4f2da`
(1,153,644 bytes). Averroes viewed it; Halley derived this guidance from that
operator handoff and the locally retained operator status, without another
device call or image collection. Exact descriptors and provenance are in
[the reference record](cm-wide-short-reference-20261125.json).

Resize01's 62-character pin transcription failure occurred before dispatch and
remains a failure. Resize02 corrected that pin alone and produced the reported
successful operation. The earlier direct07 missing8831 and requested-versus-actual
geometry failures remain failed; do not reopen missing8831 or closed8851. No
performance, provider, recovery or production acceptance follows from this fit.

This committed repository guidance supersedes earlier portrait or rotated
dimensions as the preferred starting shape. Historical observations remain valid
as history. It does not claim that the CM plugin's separate stored guide was
updated; no CM tool call was made to produce this record.
