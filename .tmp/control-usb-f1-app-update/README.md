# Prospective F1 USB app replacement

Preparation only. `PROFILE_SHA256 = None` blocks every command before engine
loading, state creation or device I/O. Root alone may later make fresh admission
and operate USB. No CM operation is implemented or authorized by this packet.

The candidate is Control `fa370c215c4c441ea05ada59a601b2ed08c8e484` with library
`a0e6cc74e6a5b16e4a4717e614d08aadab02ba88`, signed QA `e0477f38…`, certificate
`52e99e05…`. The exact signed bytes and raw audit paths are in
`profile.pending.json`; its three proof descriptors remain null. Module paths
currently identify reviewed cloud sources and must be explicitly rebound to
hash-equal RD copies in the final profile. This pending profile is not executable.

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

After exact Heisenberg proof exists, retain the pending file, create a separate
actual profile with signed/audit and original-symbol/binder/result descriptors,
and replace the wrapper's single pending profile hash with its reviewed digest.
Re-freeze source and complete independent source/profile review before execution.
Do not relabel the f233 proof as new-target acceptance. The new proof must bind
e047 / fa370c / a0 and the unchanged 9b observer and eae baseline.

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
