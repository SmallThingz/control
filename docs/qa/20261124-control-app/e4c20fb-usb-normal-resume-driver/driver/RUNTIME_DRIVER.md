# One USB normal-resume: host preparation only

`run_normal_resume.py` imports only verified f6 engine bytes, uses its existing
127.0.0.1:5037 / MZONCYTO5DW8Y9S8 / USB3-2 transport and `Adb.shell(..., sinks=...)`.
It neither invokes an ADB CLI nor starts a server. Python 3.11+ is required.
No phone/build execution has been performed by this preparation.

Accepted observer **2fc8d4c993514f9ad04879a3e6c22752b85c75997812d1c027c0d99a726ce3a1**
is bound in all actual arguments; QA **f23305fa…**, app **e4c20fbc…**, library
**e17bec64…** are fixed. Observer installation and actual fixture remain root-owned.
The retained older pending templates remain historical and are not runnable inputs.

## Read-only schema and root command

This command only prints the exact argv, engine hash and a held admission template;
it does not import the engine, connect, create an attempt or inspect a device:

```sh
python3 -B /absolute/copied/run_normal_resume.py --describe
```

The saved `runtime-description.pending.json` is this output, with `allowed:false`.
Root creates a **new** private JSON admission from its `admission` object after
actual installation, normal notification choice, onboarding, Home/Settings and
exact owned-task closure. Input receipts must be owned regular files, mode0600,
absolute non-symlink paths. The parent of the new attempt directory must exist.
The attempt itself must not exist. Use the RD private staging namespace, e.g.
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/normal-resume-01`.
These are planned arguments, not an executed command:

```sh
python3 -B /absolute/copied/run_normal_resume.py \
  --engine /absolute/existing/usb_stage_install.py \
  --attempt-dir /absolute/RD-private/normal-resume-01 \
  --admission /absolute/RD-private/root-normal-resume-01.json \
  --closed-task-receipt /absolute/RD-private/root-task37023-closed.json
```

Admission schema is `control-usb-normal-resume-dispatch-v1`. Root supplies actual
`attempt_id` equal to the directory basename, a root-selected absolute host-wall
`not_after_host_wall_ns`, dynamic installed `qa_uid`, exact device/boot/transport
identity, the **raw input file SHA256** of its closed-task receipt, and every
listed check as JSON `true`. No fixed lifetime/tolerance or execution timeout is
invented. `allowed` must be literal `true`; strings, false, null and integers fail.
`driver_sha256` binds the reviewed driver; its code pins engine/profile/argv.
The close receipt is root's own nonempty JSON, hash-bound and retained; the driver
does not infer physical closure from its contents. Root's explicit gates assert
the actual UI/ownership facts. Byte-identical input files are required through
dispatch. The copies are decoded JSON records; `plan.json` preserves the original
input byte hashes. Keep the original input files alongside them.

The driver reads only device identity and installed QA metadata/hash before
instrumentation. It verifies actual target UID/hash against admission; the runner
itself independently verifies installed target/test hashes and certificate before
display allocation. Root separately admits the installed private registration,
observer identity, permissions and fixture. There is no fresh-smoke prerequisite
or blanket phone-idle requirement. A remaining disposable QA process is allowed
after root's actual owned-window closure and unchanged provenance/external state.

The whole `ControlNormalAppResumeTest` class is selected, with exactly eight
arguments, `normal-resume`, `control-normal-app-v1`, `disableAnalytics=true` and
the private runner. No method filter, cap, retry, no-restart, geometry override,
install, grant, cleanup, input, orientation or repair action is added.

Before dispatch the attempt is exclusively created mode0700 and input/plan
receipts saved. `instrument.unknown.json` is fsynced before any instrumentation
request. Separate binary stdout/stderr sinks are drained through the f6 shell-v2
exit packet **and EOF**, without output/elapsed-time limits. Partial outputs are
retained and fsynced on exceptions. Known replies get a separate terminal receipt;
the unknown record is never rewritten. Reusing any attempt directory fails.

One narrow request wrapper in the isolated imported module rechecks unchanged
admission/close hashes and expiry **after** f6's final inventory/transport selection,
immediately before its instrumentation service request. The engine file, socket
protocol, identity checks and binary parser remain unchanged. No further device
probe occurs between that gate and the service request. This is a point admission,
not continuous external-state monitoring or an atomic transaction with the phone.

Shell exit0 is only a collected result, never a test/pass claim. Root must review
the complete one-test JUnit outcome, all normal-resume phases, runner ownership,
`owned_display_released=true`, and external primary focus/IME/production cleanup
observations. Interrupted/unknown/failed outcomes remain retained with no retry.
No physical fit, IME, performance, CM recovery or production acceptance follows.

## Exact normal shell removal route for root task37023

Android16 AOSP supports the device argv:

```text
/system/bin/am stack remove 37023
```

`ActivityManagerShellCommand.runStack` dispatches `remove` to `runRootTaskRemove`;
that method parses one integer and invokes **IActivityTaskManager.removeTask**.
There is **no `--user` argument** in this path and `am task remove` is unsupported.
`ActivityTaskManagerService.removeTask` checks **android.permission.REMOVE_TASKS**
(not MANAGE_ACTIVITY_TASKS); the AOSP Shell manifest requests REMOVE_TASKS.
No root or new permission grant is part of this route. OEM shell permission and
runtime behavior remain unverified by this source-only review.

Root must freshly prove 37023 is the same uniquely owned QA user0 freeform root,
same installation/UID/Activity provenance, with no foreign child task/activity,
QA service/connection requiring preservation, or unplanned external change.
For a leaf task, the service removes that task from recents with killProcess=true;
for a non-leaf root, it visits all leaf tasks. Cleanup removes activities, notifies
associated service cleanup, and may kill eligible associated QA processes.
It is not a promise to preserve a QA process or merely hide a window. Do not apply
the command to another app/task, broaden it to a package force-stop, or use grants.

The shell discards removeTask's boolean result, so even a missing task can produce
exit0. Root must retain a pre-dispatch unknown record and raw reply, then observe
actual exact-task/window absence and unchanged external provenance. Absence,
ambiguity, ownership change, service activity or a permission failure holds the
operation; no automatic retry or substitute command. The runtime driver above
does not execute removal. CM task8831 is a separate handset and outside scope.

Primary sources, with excerpts and full-source hashes retained in
`android16-task-removal-source.json`:

- [Android16 shell parser](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/am/ActivityManagerShellCommand.java#3492)
- [Task service permission and dispatch](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/wm/ActivityTaskManagerService.java#2157)
- [Leaf removal and service/process consequences](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/wm/ActivityTaskSupervisor.java#1732)
- [Shell permission declaration](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/packages/Shell/AndroidManifest.xml#146)
