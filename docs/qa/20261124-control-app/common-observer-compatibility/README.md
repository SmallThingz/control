# Common observer: final static artifact review

Private v4 and the unchanged physical v3 observer are statically approved for
the two exact app artifacts below. Full SHA-256 values, source provenance and
receipt hashes are in [manifest.json](manifest.json).

| Artifact | SHA-256 prefix | App source / harness source | Library / observer build base |
| --- | --- | --- | --- |
| Baseline QA app | `eae025ec3b49` | `058abc651e8f` | library `2ad480784da8` |
| B264 QA app | `81b4d8f879c1` | `4eb949cbccfe` | library `b264272fba04` |
| Common private v4 | `cb2aa0ed8935` | harness `202e6ec268e5` | build base `202e6ec268e5` |
| Common physical v3 | `360d221fed55` | harness `3a937f877848` | build base `897b0bca204d` |

All four app/observer pairings have zero duplicate definitions and zero missing
types, methods or fields. The original identities of 56 target-owned types,
52 referenced methods and 15 fields match the retained shared ABI, with six
matching original dependency-jar hashes. Both observer generations use the
unchanged generated 75-type keep contract. The candidate's compiled R8 keep
block was checked against those exact rules.

Both observers relocate the 31 formerly colliding root-package helpers into
`dev.aicore.app.phone.qa.obfuscated`. Private v4 retains 28 additional helpers in
test-owned packages; physical v3 retains 26. No default-package test definitions
or app/test collisions remain in these artifacts. **Common v2 remains rejected**
for its 31 collisions; later passes do not qualify that old APK.

The private selector correction does not enter the physical workload's dependency
path. Physical v3 remains the byte-identical observer for both performance runs;
its source provenance is not relabeled as private v4 or the candidate app source.
Each run must retain its actual app hash/library pin and its separate observer
hash/source inventory.

## Receipts and scope

Nine deterministic gzip files preserve the original JSON receipts byte for byte:
three original-symbol reviews, four linkage checks, and two generated-ABI input
inventories. The manifest binds both compressed and uncompressed hashes. No APK,
compiled-class archive or live `app/build` dependency is duplicated here. The
physical baseline review also records a historical 52e pairing; the separate
physical B264 review is authoritative for the current candidate.

The [review method and commands](../performance/COMMON_OBSERVER.md) explain the
mapping, original-jar signature and compiled-keep checks. SDK-hidden delegation
methods and VM metadata exceptions remain explicit in the linkage receipts.
These proofs do not establish runtime body equivalence, reflection/access
compatibility, actual IME behavior, rendering or performance. Device results
and whole-task acceptance belong to root's separate qualification evidence.

Verify this packet without builds or devices, from repository root:

```sh
python3 -B - <<'PY'
from pathlib import Path
import gzip, hashlib, json
p = Path('docs/qa/20261124-control-app/common-observer-compatibility')
for name, record in json.loads((p / 'manifest.json').read_text())['files'].items():
    packed = (p / name).read_bytes()
    assert hashlib.sha256(packed).hexdigest() == record['archive_sha256']
    assert hashlib.sha256(gzip.decompress(packed)).hexdigest() == record['uncompressed_sha256']
print('All nine archived receipts match their recorded hashes.')
PY
```
