# Bound F1 USB app replacement

Final source `dcb25ba9…` binds actual profile `645afecd…`. Actual offline RD
`prepare(profile)` passes, receipt `4445188a…`; Kant's independent bound-delta
review is clear, receipt `76293beb…`. Root alone makes fresh admission and
operates USB. This preparation lane executed no check/stage/install phase.
No CM operation is implemented or authorized by this packet.

Root subsequently completed the actual replacement; its retained check8/8,
stage8/8 and install7/7 results, original preflight hold and semantic correction
are archived in
[the actual replacement packet](../../docs/qa/20261124-control-app/f1-fa370c-usb-app-update-01/README.md).
The archiver reran no device operation. This is replacement evidence, not UI fit,
private-data preservation or performance acceptance.

The candidate is Control `fa370c215c4c441ea05ada59a601b2ed08c8e484` with library
`a0e6cc74e6a5b16e4a4717e614d08aadab02ba88`, signed QA `e0477f38…`, certificate
`52e99e05…`. The exact signed bytes, audits and new proof descriptors are in
`profile.actual.json`, including hash-verified RD module paths. The earlier
`profile.pending.json` and `app_update.pre-bind.py` remain retained. The final
source changes only the profile-hash constant; all function ASTs are unchanged.

The predecessor remains `f23305fa…`, 34,564,441 bytes, user0 UID11519. Observer
`9b752d1c…`, 832,289 bytes, UID11522, adff/e17 source, physical-runner registration
and USB geometry 1000x1600 / 421dpi / rotation0 / display0 remain unchanged.
The sole install command is normal `pm install -r --user 0` on the candidate's
own staged APK. No observer replacement, fresh-install `-R`, grant, data clear,
task removal, force-stop, app launch, instrumentation, retry or watchdog exists
in this wrapper's reachable operation path.

## Exact reuse boundary

* f6 `usb_stage_install.py`: unchanged transport, shell output draining, private
  staging, APK hashing, immutable receipts and production point samples. Only
  private-module QA/APK/source/library/path/install constants are changed.
* bdd `observer-update.py`: only `execute` is called. Its `observe`,
  `exact_sample` and `comparisons` globals are replaced in a private module.
  Its candidate validator, configurator and CLI are not used. The historical
  observer constants are not used by `execute` after these callback overrides.
* 10197 `run_ime.py`: only `observe` is called, with private `APP` set to the
  predecessor before replacement and candidate after replacement. No `run`,
  instrumentation, armed-launch or helper path is invoked. Its registration
  check names the current PhysicalRunner and has no a78 hash pin.
* 6ef7 reader: unchanged read-only activity/window/input/instrumentation,
  display, keyguard, audio and IME parsers, called by 10197.

The inherited observer engine's success label now describes **app replacement**:
new app hash/bytes with retained UID, unchanged observer full public identity,
device, production public samples, focus, selected IME and external Activity
projection. Actual target tasks/recents/windows/input, services, active
instrumentation, input/recording conflicts or unknown inventories hold admission.
The window is not opened or resized; metadata checks retain display0/421dpi/r0.

## Final binding and root-only usage

Actual new-target receipts `9c378e6b…` / `aaf996a8…` / `ca314ff0…` bind
e047 / fa370c / a0 and unchanged 9b / adff / e17 with eae baseline. Historical
f233 acceptance is untouched. This packet does not accept composite observer06fc.

Root's preferred staged wrapper/profile paths are
`/mnt/downloads/dev/ai/control/.tmp/f1-usb-app-update-20261124/source/app_update.py`
and sibling `profile.actual.json`. Identical earlier parent-directory copies
remain retained; offline validation used those parent copies. Native exchange
verified the later source-directory copies have identical bytes. The parent
directory's `admission.bound-template.json` (`0fb2b8ae…`) remains `allowed:false`
with false checks and empty fresh fields; root supplies actual admission.

Root creates a distinct private 0600 admission file for each phase. It binds
the exact final wrapper/profile, operation, state path, fresh device/boot/
transport, focus, selected IME and external Activity projection. Its permitted
window is at most 120 seconds. This is an admission deadline checked immediately
before mutation service requests, not a test/install compute timeout. A started
operation is drained without a watchdog; expiration after dispatch does not
relabel a completed install. Every durable phase receipt includes the admission.

Run only on the admitted RD host, with final reviewed files:

```text
python3 -B app_update.py check --profile PROFILE --admission CHECK_ADMISSION --state-dir NEW_STATE
python3 -B app_update.py stage --profile PROFILE --admission STAGE_ADMISSION --state-dir SAME_STATE
python3 -B app_update.py install --profile PROFILE --admission INSTALL_ADMISSION --state-dir SAME_STATE
```

All prior phase receipts must be successful and match the exact profile and
device. Each phase reserves immutable records; a duplicate phase is rejected.
Unknown transport, nonzero pm, stderr or failed postchecks remain held with raw
output and root reconciliation required after any attempted mutation. Do not
reuse a failed state directory, delete its receipts, or automatically retry.

## Retained host validation and limits

`host-tests-02.result.json` and `.log` retain **17 passing controls**: pending
bindings; signing/source/certificate and old-proof rejection; module drift;
check/stage versus app replacement; exact `-r`; dynamic predecessor/candidate
identity; unchanged observer; UID/lifecycle/production drift; prior receipts;
last-request expiry and receipt changes; expiration after dispatch; unknown
transport/raw output; stderr and duplicate-install holds. All device boundaries
are synthetic and socket creation is forbidden. The f6/bdd code executes; the
lifecycle reader is mocked to test this wrapper's integration, not rerun its
existing parser suite.

The initial `host-tests-01.log` remains: 15 passed and one fixture assertion
expected a prior private module's exception class. The actual guard rejected
correctly; the corrected fixture and additional production postcheck case are
separate. The original shell did not capture the child test exit independently.

These controls establish no Android install, private-data migration, continuous
production isolation, runtime behavior or speedup. Private app data is not read;
normal replacement requests retention but does not prove semantic preservation.
Original absolute performance failures and all proof limitations remain intact.
