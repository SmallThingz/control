# Historical 107 IME driver guard corrections

The app/observer bindings remain **090166fa… / 1070763… / e17bec6… / bf76b282…**.
This is a local driver correction, not a new app freeze or device qualification.

- Bind the complete armed status bundle's `admitted_existing_ime` to the required
  admission's `selected_ime`. A missing field or A→B change prevents launch, even
  if later independent samples return to A. No device I/O is added while armed.
- Any unknown probe/launch/instrumentation outcome requires root reconciliation,
  including a probe child dispatched before instrumentation was attempted.

The five retained regressions cover a matching IME (one launch), changed IME,
missing IME, interrupted probe wait, and ambiguous probe submission. They invoke
the actual driver's `execute` and pinned `ArmedLaunch` parser with in-memory
processes/files/observations; the preservation comparison is mocked. These tests
do not establish actual Android routing, storage durability or runtime success.
No CM/RD access, app build, real Android command, retry, kill or signal occurred.

| Driver | Result | Evidence |
| --- | --- | --- |
| Original `78c31a7dda108724ad3f8c6fd3bdc655abf2c960` | 1 pass, **4 assertion failures**, 0 errors | [original report](ime-driver-regression-original-v1/report.json), [log](ime-driver-regression-original-v1/unittest.log) |
| Corrected working bytes | **5 passes**, 0 failures/errors | [fixed report](ime-driver-regression-fixed-v1/report.json), [log](ime-driver-regression-fixed-v1/unittest.log) |

The original changed/missing-IME cases incorrectly launched once and returned 0;
the correction blocks launch and returns 1. Both original unknown-probe cases
returned 3 but falsely set reconciliation to false; corrected receipts set it
true without dispatching instrumentation. Original failures are preserved.

SHA-256 bindings:

- Original driver: `56f331f02260a3639c54aaeedf90b88f8fd1966b043f60dba6573281b22d5bda`
- Corrected driver: `885681acfdec4c49657cf5e0d6036e9b03be922326d75468600c3e8e6436e24f`
- Test harness: `7d4ad39028cdd442bf5e37cbb3f399778e64acb97b88a960ee49df285f1c9cb9`
- Original report: `54ad6a567d5af5ba66116ecbdb869a0b0aa628d8a23c64ed7fa89cced3551f7b`
- Fixed report: `f4c61ac9fabbfed0cd89dce7aa8eac95c8e696ceb30fb16246758b74197155b6`

Reproduce from the Control root, using fresh output names (existing attempts are
never overwritten or deleted):

```sh
python3 -B .tmp/control-final-107/test_ime_driver_guards.py --driver-revision 78c31a7dda108724ad3f8c6fd3bdc655abf2c960 --output .tmp/control-final-107/ime-driver-regression-original-v2
python3 -B .tmp/control-final-107/test_ime_driver_guards.py --output .tmp/control-final-107/ime-driver-regression-fixed-v2
```

The first command intentionally exits 1 against the original driver; the second
exits 0 against the corrected bytes. Reports bind driver/harness/helper hashes
and preserve each synthetic transcript, receipt and dispatch sequence. Output
directories are 0700 and files are exclusive0600. Root review and actual runtime
admission remain separate; the prior staged driver hash is not this correction.
