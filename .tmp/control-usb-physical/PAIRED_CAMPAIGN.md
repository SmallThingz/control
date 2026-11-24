# USB paired campaign preparation

Preparation only. The current f233/a78 diagnostic has positive p95 deadline
overrun in all three active cases and fails the unchanged absolute p95 <= 0
gate. No campaign is authorized. Its original attempt and failures remain
separate; `active-diagnostic-01` is never a campaign slot. Root is investigating
observer query cost separately. This driver does not perform that investigation,
install either app or start a campaign automatically.

`run_paired_campaign.py` is derived from frozen d52. It runs **one** exact
manifest slot per invocation and uses the same f6 transport, 6ef reader, f07
ArmedLaunch, conservative inventories, selected root display checks, focus/IME/
recording/keyguard checks, helper probe and complete stdout/stderr draining.
It keeps unknown-before-request receipts, the final request-boundary freshness
check, same admitted transport/client and one consumed helper launch. No phone
queries are added inside the 15-second armed rendezvous. Its host freshness
checks bind admission, fit, manifest and start authorization; admission expiry
controls dispatch only and never becomes a workload timeout.

## Fixed collection and explicitly registered order

Whole `ControlPhysicalPerfTest`, `control-physical-perf-v2`, ten exact arguments,
`1000x1600@0`, `external-floating-fresh-v4`, rect `[40,300,1040,1900]`, density421,
display0. Both arms use observer a78 and helper8ad. There is no class-method
filter, cycles/duration override, runtime cap, retry, cleanup, trace management,
metrics deduplication or performance verdict in the driver.

| Sequences | Mode | Pair index | Arms |
| --- | --- | --- | --- |
| 0, 1 | perf-record | 0 | A, B |
| 2, 3 | perf-active | 0 | B, A |
| 4, 5 | perf-active | 1 | A, B |
| 6, 7 | perf-active | 2 | B, A |
| 8, 9 | perf-active | 3 | A, B |
| 10, 11 | perf-active | 4 | B, A |

The full preset retains all three 100-cycle cases plus the fixed **600000ms**
idle. Active retains the same three 100-cycle cases with no idle. The driver
does not translate either preset to a duration argument.

The separate `control-usb-full-first-v1` registration has exactly twelve
`{sequence,mode,pair_index,role}` entries, full pair_index0 and active0..4. The
manifest binds registration bytes through `campaign_order_registration` and
binds `observer_profile` plus `floating_window_contract` and `intended_geometry`
for Pascal's explicit analyzer extension. Legacy analyzer order/defaults and
all numerical gates remain unchanged. Registration alone is not authorization.

## Immutable identities and future preparation

A is baseline eae025ec, source058abc651e8f94963518fcfb81737105f26b9cac,
library2ad480784da8e6a7724d1081d09b28a095fd9783. The full identities are in
`paired-campaign-preparation-01/manifest.pending.json`. B initially records
f233/e4/e17 but is **not approved**. Future candidate identity is accepted only
through a newly hash-bound manifest with independently reviewed provenance,
its exact a78 link proof and a new accepted two-app original-symbol/binder proof
that agrees with both apps and the candidate source. Old proof bytes cannot
silently validate a different APK or source label.

Observer a78 and the exact profile20da871 are fixed in this driver. A future
batched-query observer requires a separately reviewed driver/profile revision,
new two-app proof, new manifest and root authorization. A changed observer hash
or one arm's mismatched observer proof fails before observation. A manifest
cannot continue previous slots under another manifest hash.

Candidate/observer source revisions are distinct. The profile records the
observer build's e4/e17 provenance; it does not redefine a future candidate's
source. Remaining five hidden SDK methods and missing original baseline build
configuration remain proof limitations; they are not waived here.

## Root-owned input contract

All manifest descriptors are relative paths below its explicit absolute
`evidence_root`, with exact SHA256. Symlinks/traversal are refused. The manifest
also binds the absolute private `campaign_dir`; changing directories or
manifests is a new registration, not a replay mechanism. That directory is
reserved for the twelve exact `slot-NN-A/B` directories only. Create it once
with mode0700 before root start; private control JSON files require mode0600.

Templates in `paired-campaign-preparation-01` are intentionally held:
both build `approved` values are false, fit and all nonces are null, and start
and admission `allowed` values are false. Root creates new finalized files;
the pending templates and historical attempts stay unchanged. No fit, physical
admission, measured readiness or nonce has been invented in these templates.

The manifest schema is `control-usb-paired-campaign-v1`. Each finalized slot
adds a unique 32-hex `nonce` and exact `attempt_id` to the registered tuple.
Root's separate `control-usb-paired-start-v1` must explicitly allow collection,
bind the exact manifest/driver/directory/order and a readiness-review artifact,
and confirm unchanged gates and reviewed candidate absolute-gate readiness.

Each fresh `control-usb-paired-slot-admission-v1` binds the whole exact slot,
nonce, manifest and start hashes, fit, driver, derived profile and attempt ID.
It carries actual device/transport, focus, selected IME, installed target and
observer UIDs, expiry and the eight d52 fixture/observer/helper checks. The
derived profile hash is SHA256 of
`json.dumps(slot_profile(manifest, slot), sort_keys=True).encode()`.
The installed package metadata must match the admitted UID and app hash; UID
11519 is not hardcoded for execution. Root alone performs installation and
fresh physical admission. `allowed:false` always raises.

Prior directories must be exactly the completed global prefix. Each previous
`slot-review.json` uses `control-usb-paired-slot-review-v1`, allowed true,
`binding=slot_binding(manifest_sha256, slot)`, strict_slot_checks_passed true,
terminal/stdout/stderr hashes and a `strict_analysis` descriptor. The current
admission's `prior_reviews` list binds those exact review files in order. Previous
unknown/error terminals, changed raw bytes, missing or extra directories,
unreviewed predecessors and any replay are held. A failed attempt stays present;
there is no automatic retry, resume, slot substitution or next-slot launch.

**Trust boundary:** provenance, readiness and strict-analysis artifacts are
hash-bound upstream root assertions. The driver validates the exact link and
two-app proof fields, but does not rerun build/signer audits, analyze metrics,
prove independence or establish that root's review conclusions are true. Root
must inspect the retained raw receipts and exact nonce/identity chain before
issuing a slot review. Transport exit0 is not JUnit, metric or campaign success.

Planned command shape, never executed on a device in this preparation:

```sh
python3 -B /absolute/run_paired_campaign.py \
  --engine /absolute/usb-stage-install-f6f85f45.py \
  --reader /absolute/launch-floating-usb-6ef7fbb5.py \
  --adapter /absolute/f07-run_interface.py \
  --manifest /absolute/new-campaign.json --manifest-sha256 <actual-SHA256> \
  --start-authorization /absolute/new-root-start.json \
  --campaign-dir /absolute/new-private-slot-parent \
  --fit /absolute/manifest-bound-fit.json \
  --admission /absolute/new-root-slot-admission.json --slot 0
```

## Retained host validation

`paired-campaign-tests-03` records **23 tests PASS**, 0.600s, subprocess exit0,
with network socket creation forbidden. Tests exercise the real f6 shell parser
and f07 ArmedLaunch over a synthetic transport. Added installed-identity tests
use the existing 6ef parser fixture and check a new admitted UID and wrong arm.
Other controls cover exact order/arguments, rejected mode/nonce/proof/observer
changes, false authorization, no replay, prior failures, final freshness, one
launch and full failure draining. Earlier 18- and 21-control receipts are kept
with their distinct source hashes. No app/Android/JVM suites or device actions.
