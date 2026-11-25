# Actual USB app and observer replacement — 2026-11-25

Root completed two normal same-key QA replacements. The retained phase records
say `replacement_verified`; each PM terminal is exit **0**, `known_exit`, with
output drained, exact `Success\n` stdout and empty stderr. The final post-install
samples completed at **00:47:06.823 UTC** (app) and **00:47:28.153 UTC** (observer).
These timestamps describe the samples, not PM execution duration.

| Step | Replaced artifact | Preserved artifact | Check / stage / install comparisons |
| --- | --- | --- | --- |
| App first | e0477f38… → **903efdfc…**, 34,568,537 bytes; UID11519 | Observer 9b752d1c…, UID11522 | **8/8, 8/8, 7/7**, all true |
| Observer second | 9b752d1c… → **06fcdc34…**, 836,385 bytes; UID11522 | App 903efdfc…, UID11519 | **8/8, 8/8, 7/7**, all true |

Final app SHA256:
`903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f`.
Final observer SHA256:
`06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c`.

The target is **bd555487 / a0e6cc74**. The observer is **3d8c0c57 / e17bec64**;
its original build target remains **e4c20fbc / f23305fa**, distinct from the new
runtime target. The app step binds fresh **9b/new-target/baseline** proof; the
observer step separately binds **06/new-target/baseline** proof. Full identities,
audit/proof pins and exact module hashes are in [source bindings](source-bindings.json).

The [public receipt](public-receipt.json) is an explicit projection of the
original host records, not a verbatim copy of private samples. It records all
six phase statuses/comparison maps, raw-origin hashes, both package transitions,
admission/source/profile bindings and PM terminals. Independent archival
comparisons confirmed unchanged production public samples (UID11316), device
identity, focus, selected IME and external Activity fingerprints at the sampled
endpoints, including continuity between the two replacements.

Root reports no UI input or QA launch and preservation of Reverb task37175.
Separate outer phase process exit codes are also root-reported; they are not
inferred from the phase JSON statuses. The PM exit/drain results are directly
present in the selected host records. Public endpoint equality does not prove
continuous isolation, process-birth continuity or preservation of private app data.

- [All 76 original file hashes and sizes](receipt-sources.json), including full
  samples, admissions, frozen root helpers and unknown-before-dispatch records.
- Exact raw PM streams: [app stdout](receipts/app/install-pm.stdout),
  [app stderr](receipts/app/install-pm.stderr),
  [observer stdout](receipts/observer/install-pm.stdout),
  [observer stderr](receipts/observer/install-pm.stderr).
- [367 passing archival consistency checks](validation.json) and the
  [read-only projection source](collect.py). These are archival checks, not a
  rerun of an installer, host test suite, proof or device qualification.
- [Manifest](manifest.json) binds every archived file except itself.

Canonical private host root:
`/mnt/downloads/dev/ai/control/.tmp/root-final-usb-update-20261125`.
Only its four named operation/update directories and eight named source/binding
files were read. Full private samples, device identifiers, admissions and root
operator helper contents remain on RD. All 76 originals were rehashed unchanged
at the end of collection; no RD files were written. The original unknown-before
records remain preserved alongside their known terminal results.

Actual app wrapper/profile: **747f6068… / 6aeede36…**; observer wrapper/profile:
**2bc08523… / 1c426a28…**. Root phase helpers are **8ff9c503… / 6713c9f8…**.
The separately prepared app-only alternative was not used in these receipts.

Both phases retain `physical_qualification=false` and `production_ready=false`.
This packet makes no observer-runtime, visual-fit, lifecycle, performance or
campaign acceptance claim. Root owns subsequent fresh fit and full-workload
qualification. The main qualification document is unchanged by this archive.
