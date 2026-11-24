# QA update, recovery and loopback transport qualification

Prepared from Control `2abe698` and its recorded a39 evidence; root's uncommitted
runner/offline-test work is not part of this sidecar. No device commands, builds,
signing, installs or process signals were executed here. Root executes each phase
separately and preserves its own receipts. Production deployment is optional;
qualification does not require interrupting the CM connection.

## Known starting point

- The installed QA application is `app.smallthingz.control.uiqa.cloud`, artifact
  SHA-256 `c7aa1a42b91d02de4afd03102fd1d372ce3ec65ee429cdf8dcb1a5cf8a30b1bc`.
  Its signer is `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
  Re-read installed public metadata; these receipts are not a current-device probe.
- Root reports the normal test stopped before preference Apply. Onboarding was
  persisted; no tunnel credentials were stored. Do not claim saved settings,
  an active service or transport recovery from that failed run.
- a39 signed production artifact `84d84c709c28dc12456e8340779e7e9ba49a9f51f6147def6d20cf7f870e246d`
  was audited but not installed. Its app had 549 JVM passes and QA lint 0 errors /
  151 warnings. Those results do not transfer to the building 52e library/new app.
- Source evidence and public audits are in `../a39-integrated-candidate/`; the
  signed files/maps remain in root's `.tmp/control-a39-candidate` staging area.
  The old baseline still needs its own build. Later baseline harness sync must
  include `15feff4`'s exact `rcUiQaRunner` selection; this sidecar does not sync it.

## What can run now, and the source blocker

Credential-free **QA replacement, UID and persisted-data checks can run now**.
Reinstalling the same audited c7 APK with `-r` exercises the replacement route,
but is not a cross-revision migration result. A later signed 52e app can exercise
that second case while preserving the same QA package, UID and data.
Android documents `pm install -r` as retaining an existing app's data; this plan
checks the actual result separately. [Package-manager reference](https://developer.android.com/tools/adb#pm)

Active credential-free native transport is not currently exposed by normal UI:
`PhoneActivity.start(local=true)` calls `ensureTunnelConfigured` before
`startConfigured`/`startPairing`. `PhoneTunnel.hasConfiguration` requires the
selected ChatGPT or Cloudflare record; there is no local-only provider enum.
`BridgeAvailabilityService.onStartCommand` requires a saved controller and
notification admission, and recovery needs an admitted persistent run grant.
Directly starting the service cannot create that authorization. `PhoneMcpCheck`
is called from an already active `PhoneSession`, not an offline Start route.

This is a **qualification blocker, not a demonstrated app failure**. Do not seed
records, inject an in-memory session, enter fake provider credentials (which would
launch outbound tunnel attempts), or bypass security to manufacture a pass.
The active phases below require a separately admitted QA session using a dedicated
QA provider configuration, or a future reviewed offline fixture contract. Neither
is created here. Missing prerequisites are blocked, not failed recovery.

## Tools and evidence boundaries

`scripts/qa_recovery.py snapshot` is read-only. On Android as root it emits one JSON
object with exact QA/production public APK hashes and UIDs, targeted package PIDs
and process start ticks, QA service flags, and only listening socket UID/inode
metadata for 8765/8766/18765/18766. It hashes QA CE/DE shared preferences and six
known authorization/tunnel records without retaining values. It does not read
production private data, dump UI/logcat, change permissions, or contact production
HTTP. PID 21768 is rejected before any targeted `/proc` read. Unrecognized/missing
metadata fails rather than silently proving absence. No arbitrary package option.
The service reducer requests `dumpsys activity -a services` for the exact QA
package, recognizes the Android `ServiceRecord` dump fields and
rejects an unfamiliar format; OEM compatibility still needs a device receipt.
[Platform field definitions](https://github.com/aosp-mirror/platform_frameworks_base/blob/android16-release/services/core/java/com/android/server/am/ServiceRecord.java),
[detailed service dump selection](https://github.com/aosp-mirror/platform_frameworks_base/blob/android16-release/services/core/java/com/android/server/am/ActiveServices.java)

`compare` runs offline. It requires UID, expected new app hash, observed onboarding
hash, stable QA file hashes, and matching production APK/UID/process/listener
samples. `--active` additionally requires an active-before service/grant sample,
owned QA loopback listeners after recovery and a changed QA process identity.
Only the expected rewritten `control-background-run` record is exempted from
active hash equality. Changed preferences require an explicit semantic migration
review; they are not excused automatically. Point samples cannot prove an
uninterrupted production interval or attribute an unrelated process restart.

`scripts/qa_recovery_mcp.py` is a conditional real protocol client, not a fake
backend. It verifies the expected QA APK and both listener UIDs/loopback addresses,
then reads only the QA-generated local bearer in memory. It sends MCP initialize,
mode, verified Android `cd`, `/system/bin/id -u`, drains the owned process to a
closed empty page, closes that exited handle, and performs create-only `write`
plus `read` with matching digest and QA UID. It leaves one 27-byte synthetic
`qa-recovery-<nonce>.txt` under QA files for reconciliation. It emits no bearer,
context/run keys, request/receipt proofs or child text. No production socket,
proxy, redirect, service enable, permission grant or provider-network call occurs.
It has no overall deadline or CPU cap; root can interrupt an unresolved operation.
Do not replay a lost mutation. Its error receipt retains the nonsecret fixture
basename when known; root may reconcile only that exact owned file.

These helpers do not install APKs or signal processes. They are not watchdogs and
do not create monitors/background jobs. Every invocation is root-operated and
must be drained separately. A loopback MCP pass is not external connector proof.

The first actual snapshot failed before installation: Android `cmd` inherited
Termux Python's `LD_LIBRARY_PATH` and exited 1. A controlled read-only comparison
exited 0 after removing the linker overrides only from the Android child process.
`command()` now strips `LD_LIBRARY_PATH`/`LD_PRELOAD` for those children while
preserving the interpreter's environment. This is a collector repair, not an app
failure or update pass; the original failed snapshot and diagnostic are retained.

## Phase A: data-preserving QA replacement (executable now)

1. Root verifies no other QA batch owns the package. Stage both helpers, audited
   old/new QA APKs and receipts in a new owned directory, mode 0700; use umask 077
   for JSON evidence. Do not copy live production credentials or raw preferences.
   Audit the new APK package, matching QA signer, version, non-debuggable and
   profileable flags, minification/map, native payloads and no bootstrap assets.
   Record its literal SHA-256. No production APK is an input to installation here.
2. Run the snapshot with the known installed hash. Example commands below are for
   root's existing CM root backend; substitute only the staged directory and
   audited hash. The Termux Python interpreter must already exist; install no
   tooling or permissions as part of the test.

```sh
/data/data/com.termux/files/usr/bin/python -B /data/local/tmp/QA_RUN/qa_recovery.py snapshot \
  --expected-qa-sha256 c7aa1a42b91d02de4afd03102fd1d372ce3ec65ee429cdf8dcb1a5cf8a30b1bc \
  > /data/local/tmp/QA_RUN/before.json
```

3. Inspect the reduced receipt. Require QA UID differs from production, QA has no
   active service/listeners for this phase, onboarding is present, and production
   listeners are owned by production. Hashes of any unexpected credential records
   are metadata only; stop and reconcile the precondition without opening values.
4. Root independently verifies the staged APK hash and audited package again, then
   performs exactly one replacement for user 0. No uninstall, clear-data, `-g`, `-d`,
   force-stop or simulated package-replaced broadcast is part of this step.

```sh
/system/bin/pm install -r --user 0 /data/local/tmp/QA_RUN/audited-qa.apk
```

5. Drain the actual install result; preserve nonzero/unknown outcomes. Snapshot
   again with the **new** expected hash before any Activity launch. Then compare:

```sh
/data/data/com.termux/files/usr/bin/python -B /data/local/tmp/QA_RUN/qa_recovery.py snapshot \
  --expected-qa-sha256 NEW_AUDITED_SHA256 > /data/local/tmp/QA_RUN/after-install.json
/data/data/com.termux/files/usr/bin/python -B /data/local/tmp/QA_RUN/qa_recovery.py compare \
  /data/local/tmp/QA_RUN/before.json /data/local/tmp/QA_RUN/after-install.json \
  --expected-after-sha256 NEW_AUDITED_SHA256
```

6. Root uses the reviewed QA-only UI runner or normal QA launcher to verify that
   onboarding remains completed and the expected nonsecret settings remain. The
   old fresh-onboarding smoke is not a valid assertion for this preserved state.
   Capture a separate after-launch snapshot. Do not reset data to make a fresh
   fixture pass. If a new revision intentionally migrates bytes, retain both
   hashes and verify the expected visible semantics separately.

Record same-APK reinstall versus cross-revision update explicitly. Package UID,
file byte equality, successful install and visible persisted state are different
checks. Version/signer incompatibility is a packaging failure; never solve it by
uninstalling, clearing data or installing the production package.

## Phase B: active service update and transport (blocked until admitted)

Use normal focused QA Start with only the Android backend; QA notifications must
already be permitted. Do not enable accessibility, overlay, Termux, root or Shizuku
for QA. Record pre-existing provider configuration admission without exposing it.
The native Android backend executes as QA's own UID and can access only its sandbox.

Take an active-before snapshot and run:

```sh
/data/data/com.termux/files/usr/bin/python -B /data/local/tmp/QA_RUN/qa_recovery_mcp.py \
  --expected-qa-sha256 CURRENT_AUDITED_SHA256
```

Require exec UID and file read/write receipts, not merely an open TCP socket or
HTTP 200. Perform the same single `pm install -r` with the next audited QA app.
Observe recovery without pressing Start, starting the service manually, or sending
a broadcast. Collect each root-chosen observation separately; no retry-until-pass
loop or test-wide timeout is supplied. When settled, `compare --active` must pass
and a **new** authenticated MCP session must repeat the exec/read/write proof.
Old run/context/session keys are not expected to survive a bridge restart.

Source route: the non-exported `BridgeRestartReceiver` receives the actual
`MY_PACKAGE_REPLACED`; `systemResume` consults `BackgroundRunStore.recover`.
`BackgroundRunGrant.admitsRecovery(PACKAGE_REPLACED)` requires the same boot and a
newer package update time, and rejects user-stop/permission-change state. The
saved scope/provider/controller must still match. A repeated install whose
observable package timestamp does not advance cannot qualify that branch.

## Phase C: process interruption and explicit Stop

Only after Phase B's active prerequisites are established, root may interrupt the
exact QA application process once. Use its freshly verified QA UID/PID/start ticks
and a pidfd to avoid PID-reuse targeting. Recheck the public QA APK identity and
that the PID belongs to the exact QA package before sending SIGKILL through the
held pidfd. Reject PID 21768, production UID, missing pidfd support or changed
identity; do not fall back to `killall`, a process-name sweep or an unchecked PID.
This is a manually invoked one-shot action, never a timed watchdog. Preserve the
root command receipt and subsequent exit/recovery observations.

Root can run the following only after a fresh active snapshot and a successful
MCP receipt. Substitute the reviewed staged directory and literal current APK
hash. Stage the reviewed `qa_pidfd.py` beside `qa_recovery.py`; it uses Python's
pidfd APIs when present, otherwise Android's exported libc functions. It never
uses guessed syscall numbers or a numeric-PID signal fallback. This is deliberately
separate from the read-only snapshot helper; do not run it from a timer, loop,
daemon or retry wrapper. Missing usable pidfd support blocks this step. It does
not force-stop the package or revoke its grant.

```sh
cd /data/local/tmp/QA_RUN
/data/data/com.termux/files/usr/bin/python -B - <<'PY'
import json
import os
import signal
import qa_pidfd
from qa_recovery import QA, PRODUCTION, Failure, require, snapshot, package_snapshot, process_identity, owned_pair

try:
    qa_pidfd.require_available()
    state = snapshot("CURRENT_AUDITED_SHA256")
    target = state["qa"]
    require(target["uid"] != state["production"]["uid"], "uid_not_isolated")
    require(state["qa_service"]["foreground"] and owned_pair(state, "qa", {18765, 18766}) and
            "de/no_backup/control-background-run" in state["qa_files"], "qa_not_active")
    require(len(target["processes"]) == 1, "ambiguous_qa_process")
    identity = target["processes"][0]
    require(not identity.get("exited_during_sample"), "qa_process_exited")
    require(process_identity(identity["pid"], target["uid"]) == identity, "qa_identity_changed")
    descriptor = qa_pidfd.pidfd_open(identity["pid"])
    try:
        require(package_snapshot(QA) == target, "qa_package_or_process_changed")
        require(package_snapshot(PRODUCTION) == state["production"], "production_sample_changed")
        require(process_identity(identity["pid"], target["uid"]) == identity, "qa_identity_changed")
        qa_pidfd.pidfd_send_signal(descriptor, signal.SIGKILL)
        print(json.dumps({"qa_signal_submitted": True, "pid": identity["pid"], "uid": target["uid"]}))
    finally:
        os.close(descriptor)
except Exception as error:
    print(json.dumps({"qa_signal_verified": False, "error": str(error) if isinstance(error, Failure) else type(error).__name__}))
    raise SystemExit(1)
PY
```

A submitted signal is not proof of recovery. Compare the before/after snapshots
with `--active` and repeat the MCP probe in a new session, as in Phase B. Preserve
every failed or unknown receipt; do not send a second signal automatically.

The source permits STICKY recovery with the same boot/package update time and a
non-user-stop prior exit. Root must observe a new QA process, foreground service,
owned listeners and fresh authenticated operations before calling it recovered.
An absent restart remains an unresolved device result; the script does not
manufacture it with a service launch. Do not reboot the shared phone for this test.

Then use normal **QA Stop** and verify both QA listeners/service/session retire;
the optional MCP client must refuse its missing prerequisites. A later install
must not resurrect a revoked run. `am force-stop app.smallthingz.control.uiqa.cloud`
is a separate optional negative test, not a simulation of system process death:
source deliberately rejects recovery after user-stop. A fresh normal Start is
required to authorize a new run. Do not issue any corresponding production action.

## Optional existing independent Termux recovery route

An independent route is necessary only if root elects a production self-update.
Source `TermuxWorkspace` starts `com.termux.app.RunCommandService` and sends its
callback to Control's `TermuxWorkspaceResult`; CM `mode=termux` still goes through
Control's MCP/session queue. Neither that backend nor a detached child provides
an independent interactive connection by itself.

No existing independent endpoint was verified by this sidecar. Root may read
only already known Termux service/config metadata: existing service directory
names and supervisor status, a configured service's executable identity, an
existing SSH server's `Port`/`ListenAddress` values, and an already recorded direct
connector route. Do not dump environment files, tokens, private keys, arbitrary
process arguments or home directories; do not scan hosts/ports or start a server.
Confirm an already configured direct connection returns a harmless `id -u`/`pwd`
through that route while production remains running. Establish that its listener,
transport and recovery authority are owned outside Control. Lack of that evidence
does not block QA qualification or require user intervention for production deploy.

If production deployment is later chosen, first retain the exact installed signed
production APK and audited replacement, their signer/version/hash receipts, and
a rollback route on that independent transport. Same-signer `-r` must preserve
data; do not assume a lower version can be installed on a non-debuggable app, or
that old code can read migrated data. No uninstall, private-data rewrite, scripted
automatic rollback or watchdog is proposed. Without a demonstrated compatible
rollback and independent route, leave production unchanged and report readiness
at the QA-update plus production-payload/signer level.

## Offline validation

Run `python3 -B scripts/qa_recovery_test.py` in the cloud checkout. These are
synthetic parser, file-ownership, snapshot-comparison and mocked protocol tests;
they launch no Android command, network connection, compiler or device process.
They do not establish the device dump format, active-session availability, service
recovery, external tunnel connectivity, app migration or production acceptance.

## Source anchors and root evidence checklist

- [Normal Start and provider prerequisite](../../../../app/src/main/java/dev/aicore/app/phone/PhoneActivity.kt):
  `start`, `ensureTunnelConfigured`, `startConfigured`, `startPairing`.
- [Service and package-replaced receiver](../../../../app/src/main/java/dev/aicore/app/phone/BridgeAvailabilityService.kt),
  [recovery grant](../../../../app/src/main/java/dev/aicore/app/phone/BackgroundRunGrant.kt),
  [grant persistence](../../../../app/src/main/java/dev/aicore/app/phone/BackgroundRunStore.kt).
- [Device-protected storage](../../../../app/src/main/java/dev/aicore/app/phone/ControlStorage.kt),
  [controller record encoding](../../../../app/src/main/java/dev/aicore/app/phone/RememberedController.kt),
  [legacy/native lookup precedence](../../../../app/src/main/java/dev/aicore/app/phone/RememberedControllerStore.kt).
- [Native tool contract](../../../../native/bridge/PROTOCOL.md) and
  [actual schemas](../../../../native/bridge/src/tools.rs). The old protocol prose
  still names production ports; the helper intentionally fixes QA port 18766.
- [Termux callback route](../../../../app/src/main/java/dev/aicore/app/phone/TermuxWorkspace.kt).

For each root-run phase, retain helper SHA-256 values, exact app/test source and
signed APK hashes, signer audit, before/after JSON, install/signal result, offline
comparison, relevant UI result and each fresh MCP receipt. State whether it was
a same-APK reinstall or cross-revision update, whether the QA backend was admitted,
and whether a process/service restart was observed. Hashes alone do not qualify
runtime. Production qualification additionally binds the exact production artifact
and original signer audit; this sidecar supplies no production deployment claim.
