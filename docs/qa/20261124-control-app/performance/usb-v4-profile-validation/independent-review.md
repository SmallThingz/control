# USB v4 analyzer and separate schedule: independent source review

## Profile-only patch: CLEAR

Commit 19c9ca43449233bd70f0f43b301c5589364ca438.
Reviewed patch SHA256 ba36592b8417b252bceeb2e46a8734c2979f2ccda429db40db440c80805ff8a1
(22,947 bytes). Exact source hashes independently matched:

| File | SHA256 |
| --- | --- |
| analyze_recordings.py | 50eeafa21f13d55cbf0795f64a662895c6e88a42da9c8eeb4dc872135ae7648b |
| check_floating_runner.py | a5dc7a8632a701a75c715e9d7086b9ec2e27a5da4847f3e986afb21a461df282 |
| floating_profiles.py | 85943a1ff0d86ffa5d5e110e9179cdacfee653892bcb4e941b8a6dd97d988768 |
| usb-v4-observer-profile.json | 20da871436c9941e5e9d7678c68aa65d065b48481b13908dd6f1e729d9f32f61 |
| test_usb_v4_profile.py | 48e3a11da46aec65344b36bb4853700611033679975a6b4891716a512eaa9bc2 |

No concrete source blocker found. The v4 entrypoints require a contained,
hash-bound, canonical exact observer profile; receipts must report a78. The exact
1000x1600/421/r0/d0 tuple is separate from unchanged CM v2/v3 tuples. Observer
dd308, its build-target e4/e17 and each actual target's existing identity semantics
remain distinct. Missing, coherently altered, or mismatched profile/observer
inputs fail admission. No collector fields or metric interpretation changed.

Independent static AST comparison against 9228a29 found only v3_runner,
inspect_attempt and analyze_campaign changed. Retained owner evidence reports
10 focused tests PASS in 2.496s, subprocess exit0; tests were read, not rerun.
Metric, duplicate, loss, deadline, snapshot, CPU/PSS and cycle gates remain intact.
The original strict53eef unsupported-profile result is preserved.

## Separate schedule amendment: CLEAR

The source review is separate from the profile verdict. Reviewed schedule patch
SHA256 aea79cf3a0adf721ea5ea05c0eb602f08426871fc383e81af4d439afd96fcab5
(15,167 bytes), subsequently reported committed as 70c298f.

| File | SHA256 |
| --- | --- |
| analyze_recordings.py | 8b5d1b5526003b27f0ce197f54ac78dd7bc4227ffaed122af11f99b4b001218f |
| usb_campaign_order.py | 7b4be89b1cbd2c4d142b5b00e1e227b978290f43e0e431d2448685113f865f8f |
| usb-full-first-order-registration.json | 7efdbfb0a19b2b146365bb4da868be3e12332d22c72b5334faf8f8f9062a6506 |
| test_usb_campaign_order.py | 517bfe3e0540e7bd1037c00f6bb2f3e581e0527d386546a8545eadb19b9ecdcb |

No concrete source blocker found. Explicit control-usb-full-first-v1 selection,
exact canonical hash-bound registration and the approved USB observer profile are
required. The global sequence is full 0A1B, active 2B3A4A5B6B7A8A9B10B11A.
The exact global sequence and each cohort's order are checked without reranking,
relabelling or automatic retry substitution. Global-order failures propagate to
both cohorts, and original failures survive invalid registration.

Independent AST comparison against19c9 found only analyze_campaign changed and
registered_slots added; planned_slots and all measurement/comparison functions
remain unchanged. Retained six focused schedule tests PASS in 0.011s, subprocess
exit0, were read without rerun. The mocked attempt reader tests scheduling only
and cannot establish metric acceptance. Legacy order remains the default.

## Scope

Read-only source/hash/evidence review in the producer's owned worktree.
No app changes, device work, new tests, decoder run or actual campaign analysis.
The reviewer delegated root's separately authorized one strict19c9 reanalysis to
Pascal to avoid duplicate execution. Neither clear authorizes a campaign with the
known failing candidate or accepts runtime/performance/registration chronology.
