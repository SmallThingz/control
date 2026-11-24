# Root-only active recovery plan — 2026-11-24

Originally prepared read-only at `/workspace/control`, HEAD `19f5704480499448bdf982d28c81045e5875b923`,
against historical app source `67361ac238073f0810562f89a7963f65b5189846`.
The next prospective candidate is Control `10707630765ddbe92544a5a4858d6809295f4015`
with library `e17bec64e38a2d4f1758f993dc1199a57b321a1a`. Root verified its signed
QA APK at `.tmp/control-final-107/control-uiqa.apk`: **34,564,441 bytes**, SHA-256
`090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a`.
Its staged phone basename is `control-final-107-uiqa.apk` under the base below.
This is an unexecuted operational plan, not active recovery or production acceptance.
This plan update performs no phone/RD interaction, credentials read, source edits,
builds, cache deletion, or new worktree creation. All commands below are for root's
later, exclusive CM session; execute each phase separately, never as a blind batch.
Completed signing and inactive installation do not establish active recovery.
Preserve existing directories, receipts and private issuance state; no reset.

## Critical root update — 18:18 UTC, supersedes installed-state assumptions

Root reports QA absent even with package-list `-u`, and its CE directory absent.
Test UID 10710, fixture UID 10714 and production UID 10382 remain present. Root
reports no root uninstall; cause is UNKNOWN. These are root-reported observations,
not a fresh probe by this plan's author. Preserve the disappearance as a separate
unresolved event; earlier inactive-update receipts remain historical evidence.

Old QA UID 10709 is no longer an installed-package authority. Root's then-authorized
fresh install of exact final439 and normal UI onboarding belong to that historical
attempt. Such a reinstall is a FIRST INSTALL for continuity purposes, not a
data-preserving update: do not claim preserved UID, preferences, onboarding,
credentials or grants. Resolve the new QA UID from exact package metadata after
installation, and re-resolve it on every snapshot. Even numeric UID reuse would
not establish continuity. Never adopt test/fixture UIDs or use historical PIDs.

## Evidence and unresolved prerequisites

- Final439's previous installation was superseded by the absence above. For the
  next run, root must first bind and audit the signed 107/e17 candidate, install
  and complete normal onboarding as needed, then capture its current baseline.
  Old52 can then be staged while inactive using `-r`, checking continuity ONLY
  against that baseline. The retained old52 and historical439 audited APKs are
  version 36 / `0.1.0-uiqa.cloud`,
  certificate `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`,
  non-debuggable, non-test-only, shell-profileable, with no bootstrap credentials.
  Root separately audited the signed090 APK with the same signer/version and
  packaging requirements; receipts are `.tmp/control-final-107/signing-receipt.json`
  and `app-audit.json` (audit exit0). Reverify the staged bytes before use.
  Equal versions/signers do NOT
  establish old-code compatibility with newer data.
  If restoration or normal old52 semantics fail, stop: no `-d`, uninstall, reset,
  preference rewrite, or relabeling a same-APK reinstall as old52→candidate.
- `.tmp/control-qa-provider-issued-receipt.json` records one HTTP-200 allocation at
  14:48:28 UTC, `issued_unverified`, connection/recovery false, no external ingress.
  Retain this already-issued token's receipt and private files as historical
  evidence; their location/current validity are not established by this review.
  Do not reset, overwrite, discard or reuse that record as a new issuance claim.
  A new token for the prospective recovery run requires a SEPARATE genuine normal
  issuance by root AFTER performance work, with its own private directory/receipts.
  Root verifies that new issuance privately and enters it only through the normal
  masked QA Settings editor. Do not print it, place it in arguments/environment/
  receipts/screenshots, or read production credentials. Keep that same newly
  admitted token throughout upgrade/process recovery; do not issue replacements
  to hide expiry, failed recovery or an unknown allocation outcome.
- Root must release the QA measurement/observer window, verify exact package
  identity, and qualify current floating geometry/focus before UI entry. The
  separate portrait/IME hold and v8 `primary_samples_equal=false` remain unresolved;
  no forced rotation, stale rotation-one binder, or instrumentation substitution.
  No observer install/instrumentation is needed for this recovery plan.
- Normal QA UI: Settings → Notifications (only this package, if needed) → Provider
  Cloudflare → masked connector token → Apply changes → Home → Android only →
  Start. Keep Termux/root/Shizuku, accessibility, overlays and integrations off.
  Resolve current nodes; resource strings are not stable view IDs. Normal Start
  must establish saved local controller, persistent grant, foreground service,
  QA listeners, authenticated operations and edge readiness. No storage seeding,
  direct service start, injected session, fake token or simulated broadcast.
- Existing Termux Python and usable pidfd support on CM are prerequisites, not
  verified here. Missing support, changed identities, unknown/failed operations,
  or unavailable private token block the relevant phase. Do not sweep processes,
  inspect environment files, scan ports/hosts, or query/inspect/signal RD PID 21768.

## Exact retained inputs and signed candidate

Use the EXISTING established CM base
`/data/local/tmp/control-qa-active-recovery-20261124`, with a dedicated new recovery
subattempt directory under it, e.g. `recovery-subattempt-01`, for new receipts.
Do not recreate, clear or rename the base or existing attempts. Root verifies base
ownership/mode/non-symlink status and uses the established artifact-transfer route;
do not create another transfer tunnel. Reuse already-staged exact bytes where
verified; never overwrite historical inputs/receipts. Stage only needed APKs/helpers,
not private issuance files. Verify bytes again on CM before use. The established
`/data/local/tmp` path is intentional; no new `/tmp` workspace or bulk copy is needed.
The older retained hashes below were recorded by the earlier review, not rehashed
by this update. The signed090 row was added from root's verified
signing, transfer and inactive-update evidence; fresh admission remains required.

| Local input | CM basename | Bytes | SHA-256 |
| --- | --- | ---: | --- |
| `.tmp/control-52e-candidate/control-uiqa.apk` | `old52-uiqa.apk` | 34548057 | `34dd5021e819eacdceee5deafc0ba760018063d9764b266a09fbc77b938c53f8` |
| `.tmp/control-final-673/control-uiqa.apk` (historical only) | established `control-final-673-uiqa.apk` (historical only) | 34564441 | `43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628` |
| `.tmp/control-final-107/control-uiqa.apk` | `control-final-107-uiqa.apk` | 34564441 | `090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a` |
| `scripts/qa_recovery.py` | `qa_recovery.py` | — | `8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2` |
| `scripts/qa_recovery_mcp.py` | `qa_recovery_mcp.py` | — | `4563b022aca5530b4dd76eb19d1117af11a081215f23ac81ed3848173f8887b8` |
| `scripts/qa_recovery_edge.py` | `qa_recovery_edge.py` | — | `8edc14858a0e26e55bd1ce5fb9230288c9429d4741a6f99f8645496159cb9228` |
| `scripts/qa_pidfd.py` | `qa_pidfd.py` | — | `e6c70553c0603a498eac8ad29a12de4663612902a1daa904fe3b0a367a90861e` |

Observer reference only: `.tmp/control-common-physical-floating-v8/control-physical-floating-test.apk`,
832289 bytes, `bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb`.
Old52 is the 52e-integrated app (runtime-equivalent `29f581c`, build `f446ea5`),
not `.tmp/qa-52e-evidence/qa-52e.apk` (library component evidence).

Supporting receipt hashes:

| Path | SHA-256 |
| --- | --- |
| `.tmp/control-52e-candidate/app-audit.json` | `6df1b44c694d92abef1a2b028fb7b0dbd046ce87d5a8b12b6323c65397c878cb` |
| `.tmp/control-final-673/app-audit.json` | `702969b51d7c583511027580ddd98075dd0464955425b34519e1e1c2cd171865` |
| `.tmp/control-final-673/signing-receipt.json` | `538b404856ed5a7b51ea52d2c71548441eb316cb918929bdfb884b203ad87635` |
| `.tmp/control-qa-provider-issued-receipt.json` | `3faa01f084e0c4649f4f413901e3433c2b23030ef5c092499bf07fc9a44af10a` |
| `.tmp/provision-control-qa-quick-tunnel-ui.md` | `1dd4d3118ac3419a02f62389a8e4ad6cbbd7c4c0075846082587c40107f11e47` |
| `docs/qa/20261124-control-app/recovery/README.md` | `b313b0a896178220dbbdaea519af20874ad1ae388f906535167eb88d82098a10` |

## Root command definitions (only after staging and admission)

Keep interpreter linker environment intact; Android subprocesses strip only
`LD_LIBRARY_PATH`/`LD_PRELOAD`. Preserve every JSON and exit status; do not overwrite
attempt directories or automatically retry any command. Root must drain each
invocation. No command here should run on RD/cloud against live processes.

```sh
S=/data/local/tmp/control-qa-active-recovery-20261124
E="$S/recovery-subattempt-01"
PY=/data/data/com.termux/files/usr/bin/python
OLD=34dd5021e819eacdceee5deafc0ba760018063d9764b266a09fbc77b938c53f8
QA_RECOVERY_CANDIDATE_SHA256=090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a
QA_RECOVERY_CANDIDATE_APK="$S/control-final-107-uiqa.apk"
FINAL="$QA_RECOVERY_CANDIDATE_SHA256"
FINAL_APK="$QA_RECOVERY_CANDIDATE_APK"
case "$FINAL" in ''|*[!0-9a-f]*) exit 1 ;; esac
[ "${#FINAL}" -eq 64 ] || exit 1
case "$FINAL_APK" in "$S/"*.apk) ;; *) exit 1 ;; esac
umask 077
set -C
cd "$S" || exit 1
mkdir -m 700 "$E" || exit 1
record() {
  label=$1; shift
  "$@" > "$E/$label.json"
  result=$?
  printf '%s\n' "$result" > "$E/$label.exit"
  return "$result"
}
snap() { "$PY" -B "$S/qa_recovery.py" snapshot --expected-qa-sha256 "$1"; }
mcp() { "$PY" -B "$S/qa_recovery_mcp.py" --expected-qa-sha256 "$1"; }
edge() { "$PY" -B "$S/qa_recovery_edge.py" --expected-qa-sha256 "$1"; }
compare() {
  "$PY" -B "$S/qa_recovery.py" compare "$E/$1.json" "$E/$2.json" \
    --expected-after-sha256 "$3" ${4:+--active}
}
stamp() {
  "$PY" -B - <<'PY'
import json,re
import qa_recovery as q
v=re.findall(r'^\s*lastUpdateTime=(.+)$',q.command('/system/bin/dumpsys','package',q.QA),re.M)
q.require(len(v)==1,'package_update_time_unresolved')
print(json.dumps({'lastUpdateTime':v[0].strip()}))
PY
}
replace() {
  "$PY" -B - "$1" "$2" "$3" "$E/fresh-final.json" <<'PY'
import json,os,subprocess,sys
from pathlib import Path
import qa_recovery as q
current,path,expected,baseline=sys.argv[1:]
admitted=json.loads(Path(baseline).read_text())['qa']
now=q.package_snapshot(q.QA)
q.require(now['apk_sha256']==current,'qa_apk_hash_mismatch')
q.require(now['uid']==admitted['uid'],'fresh_baseline_uid_changed')
q.require(q.digest_file(path)['sha256']==expected,'staged_apk_hash_mismatch')
argv=['/system/bin/pm','install','-r','--user','0',path]
env=dict(os.environ);env.pop('LD_LIBRARY_PATH',None);env.pop('LD_PRELOAD',None)
p=subprocess.run(argv,env=env,text=True,capture_output=True)
print(json.dumps({'argv':argv,'expected_sha256':expected,'exit_code':p.returncode,
                  'stdout':p.stdout,'stderr':p.stderr}))
raise SystemExit(0 if p.returncode==0 and p.stdout.strip()=='Success' else 1)
PY
}
```

`compare`'s fourth argument must be absent for inactive or exactly `active` below.
Before importing staged helpers, root verifies all four helper hashes, directory
ownership/mode, old52's exact hash and the new candidate's independently audited
hash/path using the existing trusted transfer
verifier. Failed/unknown install output is retained even if its post-snapshot later
finds the intended APK; do not repeat an ambiguous install.
`FINAL` means the root-bound prospective 107/e17 artifact, never historical439.
Do not fill a missing binding from old records. The dedicated subattempt name must
be unused; if occupied, retain it and select a different new recovery subattempt
name under the SAME established base. Do not delete/reset it to make `mkdir` pass.

## 0 — root's next candidate admission and new baseline

Historical439's preserved phone input was
`/data/local/tmp/control-qa-active-recovery-20261124/control-final-673-uiqa.apk`,
SHA-256 `43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628`.
Retain that exact record/artifact; it is not the prospective upgrade target.
After freshly verifying the audited signed090 staged bytes and bindings above,
root consumes its existing installation receipt if one
already exists. Only if an installation is still required, root verifies the
current package state and staged bytes and performs its separately owned normal
installation once:

```sh
/system/bin/pm install -r --user 0 "$FINAL_APK"
```

Use root's Android shell with no inherited Termux linker overrides. Retain the
pre-install exact-package presence/absence evidence, command, exit/stdout/stderr,
and post-install public package/hash/UID receipt. If root has already completed this,
consume its receipt; do NOT issue a duplicate install. Unknown outcomes require
read-only reconciliation. Do not use `replace` here: its existing-package guard
deliberately fails on absence. An absent-package installation cannot count as an
update. Do not run `compare` against the old UID10709
receipts or treat the new CE files as preserved data.

Root next performs normal package-locked onboarding, with fresh floating/focus
admission, retaining completed onboarding/nonsecret settings as the NEW baseline.
Fresh QA permissions and controller/provider admission cannot be inherited from
the vanished installation. Keep the service inactive until A's normal Start.
After staging/definitions, `record fresh-final snap "$FINAL"` must establish the
exact newly audited 107/e17 APK, dynamically resolved QA UID distinct from production, owned
CE/DE directories, observed onboarding, and no QA service/listeners. No literal
QA UID is an input to any command here. Missing fresh baseline blocks A–D.

## A — stage and admit old52 on the new installation

1. `record restore-before snap "$FINAL"`. Require no QA service/listeners or other
   batch/task ownership; production process/listener observations must be present.
   If active, normal QA Stop first and record that separate transition. Do not
   reuse `.tmp/control-final-673/install-inactive.py`: it hardcodes old9bec, not old52.
2. `record restore-install replace "$FINAL" "$S/old52-uiqa.apk" "$OLD"`
3. `record restore-after snap "$OLD"`
4. `record restore-compare compare restore-before restore-after "$OLD"`
   Require all 12 inactive checks, `same_apk_reinstall=false`; verify this new
   installation's onboarding/settings through normal QA UI before entering the
   dedicated token. This backward-code setup is not the forward-upgrade result
   and cannot restore the lost installation's history or credentials.
5. Follow the admitted UI path above and normal Start. Then, one command at a time:

```sh
record upgrade-before snap "$OLD"
record upgrade-before-time stamp
record upgrade-before-mcp mcp "$OLD"
record upgrade-before-edge edge "$OLD"
record upgrade-before-close snap "$OLD"
```

Require exact old hash, isolated QA UID, one live QA process, foreground/start
requested service, grant record, both QA-owned IPv4-loopback listeners, unchanged
production samples, MCP exit 0 with exec UID/read/write verified, and edge exit 0
with HTTP 200 / positive readyConnections. Review all changes across the bracket;
do not assume an open socket or a token being saved establishes admission.

## B — prospective old52→107/e17 candidate active upgrade

```sh
record upgrade-install replace "$OLD" "$FINAL_APK" "$FINAL"
record upgrade-after snap "$FINAL"
record upgrade-after-time stamp
record upgrade-compare compare upgrade-before-close upgrade-after "$FINAL" active
record upgrade-after-mcp mcp "$FINAL"
record upgrade-after-edge edge "$FINAL"
record upgrade-after-close snap "$FINAL"
record upgrade-close-compare compare upgrade-before-close upgrade-after-close "$FINAL" active
```

Observe natural recovery; no Start/service launch/broadcast between installation
and recovery proof. Take root-chosen additional observations under NEW names if
needed, retaining early failures; no retry-until-pass loop or test-wide timeout.
Require all 15 active checks, different APKs, changed live QA process identity,
same boot/newly admitted UID, strict stable-file equality (only the DE background-run record is
exempt), and each authenticated/edge receipt. Require parsed `lastUpdateTime`
strictly advances, not merely differs; collector snapshots do not record it.
Unrecognized timestamp format blocks that gate. Source recovery uses same boot,
newer package update time, matching scope/provider/controller, and no user-stop
or permission-change exit. Normal UI must separately verify persisted semantics.

## C — exactly one SIGKILL through a held pidfd

Only after B passes and fresh candidate MCP/edge admission, run this once, from S.
It captures a fresh baseline, rejects ambiguity/protected PID through the helpers,
opens one fd, rechecks package/UID/start ticks and production samples, and signals
only that held descriptor. No numeric-PID fallback, timer, sweep or retry.

```sh
record kill-admission-mcp mcp "$FINAL"
record kill-admission-edge edge "$FINAL"
"$PY" -B - "$E" "$FINAL" <<'PY' > "$E/kill-signal.json"
import json,os,select,signal,sys
from pathlib import Path
import qa_pidfd as p
import qa_recovery as q
submitted=False
receipt={'qa_signal_submitted':False,'signal':'SIGKILL','through_held_pidfd':True}
try:
    p.require_available()
    state=q.snapshot(sys.argv[2])
    target=state['qa']
    baseline=json.loads((Path(sys.argv[1])/'fresh-final.json').read_text())
    admitted=json.loads((Path(sys.argv[1])/'upgrade-after-close.json').read_text())
    q.require(target['uid']==baseline['qa']['uid'],'fresh_baseline_uid_changed')
    q.require(target==admitted['qa'],'qa_identity_changed_since_admission')
    q.require(state['production']==admitted['production'],'production_sample_changed')
    q.require(target['uid']!=state['production']['uid'],'uid_not_isolated')
    q.require(state['qa_service']['foreground'] and q.owned_pair(state,'qa',{18765,18766})
        and 'de/no_backup/control-background-run' in state['qa_files'],'qa_not_active')
    q.require(len(target['processes'])==1,'ambiguous_qa_process')
    identity=target['processes'][0]
    q.require(not identity.get('exited_during_sample'),'qa_process_exited')
    q.require(q.process_identity(identity['pid'],target['uid'])==identity,'qa_identity_changed')
    with (Path(sys.argv[1])/'kill-before.json').open('x') as f:
        json.dump(state,f,sort_keys=True)
    fd=p.pidfd_open(identity['pid'])
    try:
        q.require(q.package_snapshot(q.QA)==target,'qa_package_or_process_changed')
        q.require(q.package_snapshot(q.PRODUCTION)==state['production'],'production_sample_changed')
        q.require(q.process_identity(identity['pid'],target['uid'])==identity,'qa_identity_changed')
        p.pidfd_send_signal(fd,signal.SIGKILL)
        submitted=True
        receipt.update(qa_signal_submitted=True,pid=identity['pid'],
                       start_ticks=identity['start_ticks'],uid=target['uid'])
        receipt['exit_observed_immediately']=bool(select.select([fd],[],[],0)[0])
    finally:
        os.close(fd)
except Exception as error:
    receipt.update(error=str(error) if isinstance(error,q.Failure) else type(error).__name__)
print(json.dumps(receipt,sort_keys=True))
raise SystemExit(0 if submitted and 'error' not in receipt else 1)
PY
result=$?
printf '%s\n' "$result" > "$E/kill-signal.exit"
```

An immediate exit sample can be false; it is not an immediate-cleanup pass. A lost
receipt leaves signal outcome unknown: never send another signal automatically.
Observe natural sticky recovery without Start, then separately:

```sh
record kill-after snap "$FINAL"
record kill-compare compare kill-before kill-after "$FINAL" active
record kill-after-mcp mcp "$FINAL"
record kill-after-edge edge "$FINAL"
record kill-after-close snap "$FINAL"
record kill-close-compare compare kill-before kill-after-close "$FINAL" active
```

Require all active gates, old identity absent/new identity present, fresh successful
MCP exec/read/write and edge proof. `same_apk_reinstall=true` here only means equal
APK hashes in the comparator; no install occurred in C. `qa_signal_submitted`
alone does not establish process exit or recovery. Record absence of restart as
unresolved; do not force-stop, reboot or repair admission to manufacture a pass.

## D — normal Stop, retirement and no resurrection

Root selects normal **QA Stop** in the exact QA UI (no force-stop substitute).
Capture `record stop-after snap "$FINAL"`, then
`record stop-mcp-refusal mcp "$FINAL"`. Require service absent (including foreground
and startRequested false), no QA listener rows, UI session retired, and precisely
exit 1 / `blocked_no_owned_qa_listeners` from MCP. Any other error is not this gate.
Production APK/UID/version/process/listener point samples must equal C's endpoint.

Do not apply the active comparator to active→Stop: it must reject a stopped
service. Source Stop may persist the two-byte format-4 tombstone `04 00`:
SHA-256 `c0ba8a33ac67f44abff5984dfbb6f56c46b880ac2b86e1f23e7fa9c402c53ae7`.
Grant-file presence alone is therefore not a surviving grant. Require that exact
tombstone hash/size/QA owner, or record absence; fallback revocation preferences
need separate semantic proof, not an automatic exception. Retain the full changed
file-name/hash list across Stop; unexplained preference changes remain open.

As a separate negative case after successful Stop, reinstall the identical final
APK once and observe without Start:

```sh
record stopped-install replace "$FINAL" "$FINAL_APK" "$FINAL"
record stopped-after snap "$FINAL"
record stopped-compare compare stop-after stopped-after "$FINAL"
record stopped-mcp-refusal mcp "$FINAL"
```

Require all 12 inactive checks, `same_apk_reinstall=true`, service/listeners still
absent, and the exact MCP prerequisite refusal again. Do not claim this is another
cross-revision update. Retain each exact `qa-recovery-<nonce>.txt` synthetic file
and digest as evidence (27 bytes each); reconcile only those named files if a
mutation response was lost. No broad file/cache cleanup, data clear, credential
rotation or permission change is proposed during recovery. Leave the admitted
107/e17 candidate installed and stopped; historical439 is not substituted.

## Guard review and validation limits

Snapshot probes only exact QA/production public package/process metadata and
four listener ports, hashes QA files without emitting values, and rejects PID
21768 before targeted reads. Production private files/HTTP are never addressed.
MCP reads only QA-owned mode-0600 non-symlink local-controller records in memory;
external bridge records are refused. It fixes loopback 18766, rejects redirects,
drains/closes its owned exec handle, uses create-only synthetic writes and never
replays a lost mutation. It polls receipts without an overall deadline: root must
drain or preserve an unresolved interruption. It does not continuously revalidate
listener ownership, hence the required before/after snapshots and exclusive QA
window. Those are point samples, not proof of uninterrupted production isolation.

Edge probe follows only the exact QA main process's bounded descendant chain,
verifies UID/start/parent/executable and socket ownership, and brackets one
loopback `/ready` request. It does read the verified connector's cmdline in memory
to locate metrics, but emits no raw cmdline/body and reads no environment. The
per-thread children interface can omit a connector: absence blocks, never warrants
a broad scan. Edge readiness and authenticated local MCP are separate gates;
neither proves external ingress. No public URL is probed by this plan.

Historical host validation of the earlier plan: **31 selected tests passed, 0 failures/errors/skips**:
16 recovery parser/comparison/mock-protocol cases, 12 mocked pidfd cases, and three
pure edge cases (metrics arguments, response validation, exception redaction).
The edge cases bypassed their filesystem-only setUp; filesystem fixture tests
were deliberately not run, respecting this task's one-file write scope. All four
helper ASTs parse. No actual socket, process signal, device call or compiler ran.
The preserved full 19-test edge run remains historical evidence, not a new run.

After the 18:18 root update, the then-current seven shell blocks passed `bash -n` and all three
embedded Python blocks passed AST parsing. Seventeen additional in-memory checks
passed: 13 signal-path cases and four replacement-path cases, including a changed
fresh-baseline UID, changed admitted process, protected PID, identity/package/
production changes, unavailable pidfd, signal failure and post-signal error.
Mocks used a newly resolved synthetic UID 10999; no command block contains the
old UID10709. Successful signaling called SIGKILL once through fd 41; no rejection
case signaled, and post-signal failure retained `qa_signal_submitted=true`.
These were mock validations of those earlier exact snippets, not CM execution
evidence or a rerun against the signed090 parameterization.

Historical path-only correction: all seven shell blocks pass `bash -n`, and all
three embedded Python blocks pass AST parsing. Static checks confirm the existing
base/dedicated subattempt path, required candidate hash/path bindings, exact old52
hash, and absence of historical439's hash/basename from executable blocks. No plan
command, helper, device operation or historical artifact audit was executed again.

In that earlier review, the local audits were inspected and the actual APK bytes rehashed; signing and
packaging audits were not rerun. Original native failure, private-v4 failure,
empty-history failure, physical-v6 failure, v8 primary mismatch, and the earlier
inactive collector failure remain unchanged and cannot be overridden by this plan.
The helper intentionally always reports `runtime_recovery_established=false`:
root must make a separate combined verdict from exact upgrade, signal, UI, MCP,
edge and Stop receipts. Preserve every failed attempt and all strict gates.
