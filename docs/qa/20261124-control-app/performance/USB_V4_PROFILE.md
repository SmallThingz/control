# Exact USB v4 analyzer extension

This extension admits the separate `external-floating-fresh-v4` profile only at
1000x1600 / 421 dpi / rotation 0 / display 0 and only with signed observer
`a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6`.
The [profile](usb-v4-observer-profile.json) binds observer source
`dd3080a48a7a317eb1b7935ba13021ab46a8fe1a`, observer library e17, its e4/f233 build
target, signed audit `2a981122...`, and accepted two-app identity proof `3746256d...`.
Its SHA256 is `20da871436c9941e5e9d7678c68aa65d065b48481b13908dd6f1e729d9f32f61`.
The source/profile binding is separate from target-app identity: existing
`controlqa_source_revision` / `operator_source_revision` fields still identify
the selected target app. A baseline is not relabeled as e4 or dd3080.

The registry checks exact profile content, including types, then exact a78a
observer identity in runner receipts. It identifies the already reviewed
producer/proof inputs; it does not replay symbol proof or authorize a new target,
device operation or campaign. A different candidate needs its separately approved
manifest, source/provenance and two-app proof. These remain root responsibilities.

## Explicit bound input and one-attempt API

Place the small exact profile JSON below the chosen evidence root. Both the
campaign manifest and floating-review input manifest use this additional field:

```json
"observer_profile": {
  "path": "profiles/usb-v4-observer-profile.json",
  "sha256": "20da871436c9941e5e9d7678c68aa65d065b48481b13908dd6f1e729d9f32f61"
}
```

The path is illustrative; the real file must exist within the evidence root.
The existing regular-file, containment, no-symlink and SHA256 checks apply, with
a 16 KiB profile bound. Missing, altered or wrongly bound profiles are rejected.
USB campaign manifests also declare `floating_window_contract` as
`external-floating-fresh-v4` and `intended_geometry` as `1000x1600@0`.

An individual diagnostic can use the existing strict attempt API without
inventing a complete campaign:

```python
result, blocks = analyze_recordings.inspect_attempt(
    attempt, expected_target_build, evidence_root,
    data_kind="android_capture", intended_geometry="1000x1600@0",
    observer_profile=profile_spec,  # the bound {path, sha256} descriptor above
)
```

The attempt's transcript/retrieval and target-build identity keep their existing
schemas. The returned `observer_profile` records the supplied path/hash plus the
separate observer commit. No profile is inferred from geometry or a matching APK.
The lower-level floating `check(...)` accepts a previously loaded exact profile;
its CLI performs the path/hash binding before passing it to that function.

## Unchanged measurement and historical boundaries

CM v2/v3 tuples and default behavior remain unchanged. All original analyzer
constants and 15 functions, including `planned_slots`, `describe_block`,
`compare_block`, active CPU interpretation, environment/cycle joins and transcript
reading, are AST-identical to base `9228a2921c5cd43f2ab723811c039351dd96f67a`.
Only profile selection/binding and the explicit campaign contract join change.
Identity, loss/drop/error, duplicate ID, deadline, snapshot, cycle, CPU/PSS,
presentation and qualification rules remain intact. No collector, workload,
Android test or product source changes are included.

The original actual diagnostic's strict insufficiency remains separate:
`strict-attempt.json` SHA256
`53eef60794ec0b9b017d1f3e74310857f8e08e50bc2c78e3651ec4b6319f9b74`
reported `unsupported floating window contract`. This work reads no actual RD
capture and performs no retrieval, decode, analysis rerun or device operation.
Any later explicit reanalysis must have a new receipt and preserve the original.

The root-requested full-first USB paired schedule is a separate explicit
registration amendment. This profile change does not alter `planned_slots`,
counterbalancing, slot completeness, duplicate handling or retry substitution.
Diagnostic attempts are not campaign slots. All existing acceptance flags and
missing-coverage disclosures remain unchanged; successful profile admission is
not performance acceptance.

## Focused synthetic validation

[The retained invocation](usb-v4-profile-validation/result.json) records ten
focused tests passing, exit 0, unittest time 2.496 s. Controls cover exact
one-attempt admission, unchanged target-source semantics, coherent wrong tuples,
missing/misbound/wrong-source profiles, wrong observer bytes even when transcript
and build agree, explicit campaign version, all nine loss counters, duplicate
frame IDs, invalid deadlines, callback drops, snapshot/cycle accounting, CPU,
PSS, process identity and sample chronology. Floating-review controls retain
cleanup, duplicate, focus and test-failure rejection. Existing five CM v2/v3
tuples also pass without a USB profile.

Only one synthetic recorder attempt is written per test under the owned `.tmp`
directory. No complete campaign, broad suite, saved Android capture or device was
run. [Gate preservation](usb-v4-profile-validation/gate-preservation.json) records
the unchanged AST checks and verifies profile audit/proof hashes against the
already retained canonical files. All test data remains explicitly synthetic.
