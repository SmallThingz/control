# Candidate USB perf-active diagnostic preparation

Separate candidate driver `run_active_diagnostic.py`, derived from frozen IME
driver **10197bb…**. The IME source, profile, test file and prior receipts remain
unchanged. Root operates the phone; this preparation performs no install, launch,
trace, staging or device call. Actual IME work takes priority.

The fixed selection is the **whole ControlPhysicalPerfTest class (two JUnit
methods)**, mode `perf-active`, contract `control-physical-perf-v2`, geometry
`1000x1600@0`. The unchanged observer workload performs **100 navigation + 100
edit/Undo + 100 theme-draft/Undo cycles**, with its existing synchronization and
metrics gates. The host supplies no duration/cycle overrides or method filters.
Active mode is the existing preset without the ten-minute idle case; this driver
does not shorten any active case or change snapshot accounting.

Exact inputs: QA f23305fa… / target source e4c20fbc… / library e17bec64…,
observer **a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6**,
helper **8ad24562bf0d4c66a221744b9f6670f56003989783ff20ec0bc580cf32401284**,
class `ControlFloatingLaunch`, device JAR
`/data/local/tmp/control-usb-physical-e4-20261124/control-floating-launch-usb.jar`.
V4 binds **1000x1600 / 421 dpi / rotation0 / display0**, rectangle
**[40,300,1040,1900]**. The new observer's own dd3080… source provenance is separate
from the target source revision transmitted to the existing contract.

`active-diagnostic-profile-a78-8ad.json` uses schema
`control-usb-physical-active-diagnostic-profile-v1`. Its fixed purpose is
`candidate-usb-perf-active-diagnostic`, mode `perf-active`. Profile fields are exact;
wrong modes, artifacts, method/argument injection and campaign slot fields reject.
There is no baseline choice or automatic second invocation.

`active-diagnostic-admission.pending.json` uses the distinct
`control-usb-physical-active-diagnostic-admission-v1` schema and same purpose/mode.
It is **held (`allowed:false`)** with unobserved runtime facts null. It cannot
authorize execution. Root must create a new private, fresh, actual admission and
fit receipt after its fixture and observation checks. An IME or campaign admission
cannot be reused. The original admission deadline controls dispatch freshness;
it is not a test execution deadline and is never automatically renewed.

Planned invocation, root only after actual admission (not executed here):

```sh
python3 -B /absolute/run_active_diagnostic.py \
  --engine /absolute/usb-stage-install-f6f85f45.py \
  --reader /absolute/launch-floating-usb-6ef7fbb5.py \
  --adapter /absolute/f07-run_interface.py \
  --profile /absolute/active-diagnostic-profile-a78-8ad.json \
  --profile-sha256 <exact-profile-SHA256> \
  --fit /absolute/root-actual-fit.json \
  --admission /absolute/root-new-diagnostic-admission.json \
  --attempt-dir /absolute/RD-private/new-active-diagnostic-01
```

The f6/6ef/f07 pins and transport protections are unchanged: exact existing USB
serial/port/transport instance, strict reader `usb:3-2` normalization, same dispatch
client, no rebind/server start; conservative inventories, selected root rotation
and density, focus/IME/recording/keyguard checks; installed identities and helper
probe; unknown-before-request, final request-boundary freshness, one complete
matching armed bundle and one helper launch. Geometry is checked in both the
argument set and armed status. No broad observation work is inserted into the
15-second creation rendezvous. After sampling is a point observation or retained
`after-held.json`, never automatic restoration or cleanup.

All instrumentation stdout/stderr remains raw and is drained through shell exit
and EOF, including failure paths. Duplicate/invalid-looking frame records are
retained, with no metrics parsing, deduplication or acceptance verdict. A host
exit0 records completed transport/dispatch handling, not JUnit/metrics success or
performance qualification. Root separately reviews both JUnit outcomes, unchanged
metrics assertions, full exports and external preservation. Original failures stay.

Capture is separately owned by Boole's `.tmp/control-usb-frame-diagnostic/PLAN.md`.
This driver does **not** start/stop or read traces. A historical 15-second trace
started before the driver's preflight may expire before useful work. Root must
bind the capture boundary/config after actual capability/permission review using
retained timing; no armed-window I/O, silent extension or retry is introduced here.
Neither trace timing nor these diagnostics consume a campaign slot or qualify
CPU/PSS comparisons. Five hidden SDK methods and the baseline configuration gap
remain limits of the separately accepted a78 symbol proof, not waived runtime gates.

`test_run_active_diagnostic.py` reuses the hash-pinned host transport harness and
real f07 ArmedLaunch. **16 controls pass** on the candidate, with network creation
forbidden. They cover exact ten arguments/geometry, wrong mode/schema/artifact/arg,
raw duplicate retention, one launch, helper failure/drain/no replay, reconnect and
dispatch expiry. No IME suite, Android test or app JVM suite was rerun.
`active-diagnostic-tests-01.log` and `.result.json` retain the actual host result;
`active-diagnostic-validation.json` binds files and the unchanged source guards.
