# e4 physical IME driver — final local binding

Status: **READY FOR ROOT REVIEW/STAGING; 22/22 focused offline checks pass**.
`run-ime-v8.py` is 21,625 bytes, SHA-256
`aeb6a21f1f27a828650cff3ca6ae710896c15a6c14d3664d2ce74bf47578e32d`.
Its wrapper pin is the actual integrated Planck aa1bb32/root6070b05 digest
`e362e55762d065c4876ad6047c232b71106f2d5b0302753508f1abb71c361694`.
No phone invocation or e4 runtime result is claimed. Root reported the inactive
update submitted at 20:27:17; no result was supplied to this driver task.

Signed QA: `f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e`,
34,564,441 bytes, certificate
`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
Actual local APK hash and the signing/audit receipts agree. Source is
`e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`, library
`e17bec64e38a2d4f1758f993dc1199a57b321a1a`, common-v8 observer
`bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb`.

The new copy changes only app/source/wrapper pins, version descriptions,
fixture/admission schema names (`control-e4-ime-fixture-v1`,
`control-e4-ime-admission-v1`), and the fresh attempt prefix
`final-e4-physical-ime-v8-`. The corrected historical107 driver remains at
SHA `885681acfdec4c49657cf5e0d6036e9b03be922326d75468600c3e8e6436e24f`.
Both selected-IME arming and unknown-probe reconciliation fixes are preserved.

The staged directory remains
`/data/local/tmp/control-qa-active-recovery-20261124`. Root is the sole phone
operator. The prior inventory is the pre-signing checkpoint; its signed-APK and
wrapper prerequisites are now supplied by the actual receipts above. Its task/fixture/
admission requirements remain: root-qualified current normal floating UI and
empty unused editors, no preserved QA tasks before instrumentation, dynamic
package UIDs and installed app/observer hashes, explicitly true admission flags,
fresh geometry/boot/focus/IME evidence, private exclusive evidence, no timeout,
retry or added armed-path guarded I/O. No autofill or task-removal shortcut.

`verify_ime_driver.py` checks the actual
wrapper/candidate/dependency identities, exact permitted changes relative to
historical107, the signed artifact/receipt match, armed identity, CLI guards and
named result parsing. New e4 fixture/admission schemas pass; historical107
schemas/APK and non-approved admission are rejected. CLI help exits0; missing
required flags exits2. A complete named result is accepted by the parser;
wrong method, missing terminal status, duplicate OK and nonzero exit are rejected.
These are synthetic offline parser/schema checks, not a physical JUnit result.
No Android execution, repeat of the earlier five IME mock scenarios, or broad
suite occurred.

The retained command was:

```sh
python3 -B .tmp/control-final-e4/verify_ime_driver.py --wrapper-sha256 e362e55762d065c4876ad6047c232b71106f2d5b0302753508f1abb71c361694 --output .tmp/control-final-e4/ime-driver-verification-v1
```

Verification exited0, **22/22 PASS**. The occupied output directory is exclusive;
use a new owned output name only if a later change warrants another check.
Report: [report.json](ime-driver-verification-v1/report.json), SHA-256
`0cd24e09e70acd355866c10782a3d1cfa69708fdd42d8523a90b622cf496eda5`.
The packet preserves exact help/error stdout/stderr, the command and all checked
input hashes. `ime-driver-verification-v1/SHA256SUMS` seals the local packet.

No production source, historical107 driver, wrapper, APK or phone state changed.
The commit scope is this owned e4 driver/verification/readme and its small
verification packet; root's signing/install/transfer artifacts and concurrent
staged work are excluded.
