# Common-v8 proof for 1070763 / e17bec6

**Accepted offline artifact identity for signed090, 2026-11-24.** The completed
replay covers candidate
`090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a`,
the unchanged baseline and common-v8 observer. The actual completed-build,
source, mapping/configuration and model/JAR packet is retained. See the
[replay result](replay-090166fa/result.json),
[accepted receipt](replay-090166fa/attempt/final-v8/accepted.json) and
[binder-compatible receipt](replay-090166fa/attempt/final-v8/binder-compatible.json).
This accepts symbol/declaration identity only; physical UI/IME, workload,
performance, recovery and production acceptance remain outside this proof.

The [independent review v1](INDEPENDENT_REVIEW_090166FA_V1.md) records exact
receipt hashes, verified scope, retained limitations and root's later actor-unknown
onboarding-preference observation. No binding02 or capture is authorized here.

The hard binding is Control `10707630765ddbe92544a5a4858d6809295f4015`, NativeUI
`e17bec64e38a2d4f1758f993dc1199a57b321a1a`, source-pin SHA-256
`c3592ad24bb6254470bec30307c339e4717ab0173b237a1e77198a7b5f1115ba`, observer
`bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb` and baseline
`eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79`.

The initialized namespace is:

`/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/common-v8-1070763-proof`

The durable preparer, input template, historical procedure lock and tests are
in this directory. `prepare.py --initialize` creates that namespace exclusively;
an existing namespace is an error. It copies only small proof code and metadata.
`--bind PACKET.json` requires actual inputs, rehashes them and creates a fresh
`attempt-<full-new-APK-SHA>` below it. Neither operation runs a proof or build.
No APK/JAR/model archive is copied, extracted, linked or deleted. Each future
attempt preserves its failures; a same-SHA retry needs a separately reviewed
new attempt path, not an overwrite or cleanup.

## Packet handoff to Pascal and root

The full collection request remains
[`new-candidate-common-v8-replay-requirements.md`](../new-candidate-common-v8-replay-requirements.md).
The exact new input template is
`/workspace/control/docs/qa/20261124-control-app/common-v8-1070763-proof/packet-template.json`.
Its `actual: null` is intentional. The separate actual090 manifest is retained at
[normalization/packet.json](replay-090166fa/normalization/packet.json).
Keep the original template and raw captures unchanged; dummy hashes and synthetic
successful packets cannot substitute for actual evidence.

`actual` must contain:

- `signed_apk`: `{path, sha256, bytes}` for the real signed APK already retained
  locally, distinct from the unsigned Gradle output. No second APK copy needed.
- `evidence_directory`: the local directory holding the exact packet members.
- `files`: an exact mapping from the following relative names to
  `{path, sha256, bytes}`. The absolute path must equal `evidence_directory/name`.

Required names are `mapping.txt.gz`, `configuration.txt.gz`, `source-hashes.json`,
`source-before.json`, `provenance.json`, `snapshot.json`, `source.json`,
`signing.json`, `resolved-model/final-shared-jar-proof.json`,
`resolved-model/transfer-receipt.json`, and all four XML names under
`resolved-model/`: `module.xml`, `uiQa.xml`, `uiQa-artifact-libraries.xml`,
`uiQa-artifact-dependencies.xml`.

These names define the **normalized adapter contract**. The actual090 replay
retains Pascal's original filenames/schema separately from its labeled metadata
adapters, with hashes of their raw sources. Preserve that distinction. Do not
invent successful exit, signing, source stability or JAR capture fields to
satisfy the contract.

The metadata contract is deliberately explicit:

- `provenance.json`: `commit`, `library_commit`, `source_worktree`,
  `rd_evidence_packet`, `build_finished: true`, integer `build_exit_code: 0`,
  nonempty `build_arguments`, `source_hash_receipt_sha256` (after inventory),
  `source_before_sha256`. Both source inventories are nonempty relative-path to
  SHA maps, equal, with the exact native-ui pin and source keep hash included.
- `source.json`: exact frozen source-pin bytes, including `base_commit=e17…`.
- `snapshot.json`: exact `source_commit`, `source_worktree` and
  `manifest` entries for both mapping/config gzip files. Each entry has
  `original_path`, `original_sha256`, `original_bytes`, `sha256`, `bytes`,
  `source_unchanged_after_copy: true`. Originals must be the new worktree's
  `app/build/outputs/mapping/uiQa/{mapping,configuration}.txt`.
- `signing.json`: `signed_apk_sha256`, `verified: true` and public
  `certificate_sha256`, derived from actual signer verification evidence.
  Input checking binds this receipt; it does not independently verify a signer
  or qualify installation. Root retains those gates and the signed/unsigned
  payload-pairing review.
- The shared-JAR capture retains the historical `final-shared-jar-proof.json`
  schema with the **new** source/worktree/model identities, observed actual RD
  SHA values, sizes, model/JAR stability and runtime-root/type membership.
  The four XML and proof hashes come from this new packet, never old constants.
  The full runtime inventory, including NativeUI, remains required by the
  collection request. The existing acceptance gate compares the eight shared
  originals against actual resolved package roots; it does not infer all runtime
  JAR identities from those eight matches.

The checker verifies regular files, rejects symlink paths, checks size/hash and
stat stability, compares raw/compressed mapping/config identities, rejects old
439/baseline/observer as the candidate, and requires mapping compiler R8 9.5.28.
A changed compiler requires a new typed-reader/writer qualification. Metadata
validation is not source-to-binary attestation; raw completed-build and source
inventory review remain necessary before using adapters for acceptance.

## Audited replay procedure

`procedure-lock.json` pins the historical sources and receipts. Initialization
and binding rehash them. Generic `review.py`, typed inverse review, Java reader,
negative controls and omission proof are copied byte-for-byte. The dependency
adapter replaces old fixed XML/proof digests with verified actual input digests
and binds the new worktree. The assembler imports the new validated source/APK
constants; its substantive checks are unchanged. The binder adapter accepts an
explicit **newly produced** accepted-receipt SHA, checks its new candidate, and
does not require or write an old root copy.

The observer's retained v8 export is reused by hash, not regenerated or relabeled
as a new export. Its source `app_artifact=439…` provenance remains historical.
The v7 candidate ABI archive remains only a matching-original-JAR comparison
inventory; the new actual RD model/dependency capture is mandatory. Fresh base
review recomputes both APK pairings and validates the retained class/model
archives, JAR bytes, keep surface and compiled candidate configuration.

The sequence below documents the procedure executed for actual090; retained
per-stage exit receipts are under `replay-090166fa/attempt/`. It is not a request
to rerun or overwrite that attempt. Any separately authorized future replay
uses its own reviewed packet and fresh `A` path printed by `--bind`, never the
old common-v7 review directory. All temporary/helper outputs remain there.

```sh
python3 -B prepare.py --check-inputs /absolute/path/to/completed-packet.json
python3 -B prepare.py --bind /absolute/path/to/completed-packet.json
# In the fresh attempt directory A, in this order:
python3 -B "$A/prepare_final_dependencies.py"
python3 -B "$A/review.py" --bindings "$A/bindings.json" --output "$A/final-v8"
python3 -B "$A/typed/typed_review.py" --base-review "$A/final-v8/review.json" --bindings "$A/bindings.json" --output "$A/typed/final-v8"
python3 -B "$A/typed/run_controls.py" --output "$A/typed/final-v8/controls"
python3 -B "$A/typed/omission_structure.py" --typed-review "$A/typed/final-v8/typed-review.json.gz" --output "$A/typed/final-v8/combined-identity.json"
python3 -B "$A/assemble_acceptance.py" --base-review "$A/final-v8/review.json" --typed-directory "$A/typed/final-v8" --observer-sha256 bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb --dependencies "$A/final-dependencies.json" --output "$A/final-v8/accepted.json"
# Only after actual assembler success, hash that new accepted.json and pass it:
python3 -B "$A/make_binder_adapter.py" --accepted-sha256 ACTUAL_NEW_ACCEPTED_RECEIPT_SHA
```

This is an inspected sequence, not a shell launcher that silently continues
after failures. Base/typed exit 2 can represent a retained gap; inspect receipts
and preserve it. Other failures stop. The assembler must still reject every
blocker except its explicitly retained baseline configuration gap. Actual090
typed review compiled its small Java reader. The original preparation compiled
none. The old writer control remains hash-bound and rechecked, not presented as
a new execution. Normalization attempt1 failed on the compressed-log filename;
that failure and the base/typed exit2 stages remain retained alongside the later
combined proof and accepted result.

The historical baseline has **67 reference records: 52 methods and 15 fields**.
Future counts are computed, not seeded from that result. No fallback is identity
proof. All source/reflection/constants, access/invocation-kind, five hidden SDK
methods, signer/admission, runtime, UI, recovery and performance gates remain.
`final_campaign_acceptance` stays false. The old439 focus review stays bound to
67361ac / b264; no historical proof or original failure was overwritten.

## Validation boundary

The preparation tests exercise stale/missing identity, changed bytes/size/inode,
symlinks, raw/compressed binding, wrong checkout, unfinished/failed build,
changed source inventory, wrong source pin/signing association, existing-output
refusal and exact historical code gates. Fixtures are labeled synthetic and
produce no candidate result. See `validation.json` for the actual test count,
script hashes, pending-template exit and preserved historical hashes. That
preparation performed no app, Gradle, native or Java helper build, CM/RD operation
or process scan. The later actual090 replay's separate actions and limits are
recorded in `replay-090166fa/result.json`; its offline acceptance does not promote
the preparation tests or any runtime observation into performance acceptance.
