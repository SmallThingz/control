# Common observer APK review

One signed physical observer APK may target both baseline and candidate apps.
The same is conditionally true for one **private-runner** APK: its harness also
uses Android/public test APIs, runtime resource-name lookup and an Activity
component string, without importing Control/Reverb implementations or app
`BuildConfig`/`R` constants. Build a separate common APK for each runner selection;
do not treat physical and private APKs as interchangeable. This is artifact
compatibility, not a pass for either workload or device admission policy.

The reviewed v1 baseline physical test (`364e7fa7…`) linked against both baseline
(`eae025ec…`) and the existing candidate (`34dd…`). All **56 target-owned referenced
types** retained their original identities; referenced members resolved in the
original shared jars, whose hashes matched the candidate receipt. These findings
do not qualify the updated harness or Peirce's next candidate. Recompute the set;
56 is an observation, not an allowlist or required count.

## Required evidence

1. Freeze the common harness (baseline build base plus applied update commits,
   all compiled-source hashes, manifest/runner and toolchain). Review **all** test
   sources for application/library implementation references, reflection, app
   constants and compiled app resource IDs. `ACTIVITY` is a string; app labels
   are resolved through the running Activity's Resources. Java cannot inline
   target methods it never references. Kotlin code already embedded in AndroidX
   support jars belongs to those frozen jars, not the differing Reverb pin.
2. Archive both app APKs, their corresponding app R8 mappings/configurations and
   `qa_shared_abi.py generate` input receipts. Confirm both app configurations
   contain the exact generated QA ABI keep surface. Test shrinking applies its
   **build target's** app mapping: a successful link alone cannot rule out an
   obfuscated symbol accidentally resolving to a different original symbol.
3. Run the two linkage checks and original-identity review below for **each final
   common runner APK**. Inherited methods/fields must resolve with complete
   descriptors; matching a bare member name is insufficient. Retained original
   class names + the compiled exact member keeps + resolution in matching original
   jars establish this boundary without relying on coincidentally matching short
   names. Any renamed external type, changed member keep, unmatched jar, new
   implementation import or unresolved reference requires review before reuse.
4. Root validates each actual pairing: package/target, signer, non-debuggable app,
   fresh hashes, strict selection, admission and cleanup. Run the same selected
   workload with the **identical signed observer hash** on A and B. A new shared
   symbol absent from an app's retained ABI requires rebuilding that app; merely
   changing test keep rules cannot restore an absent target implementation.

## Offline commands

Run from the Control repository root. Set the `qa_*` variables to frozen artifact
paths, not whichever outputs happen to remain after a build. The existing
README's `generate` command supplies `inputs.json`; preserve those receipts and
the referenced cached jars. No Gradle/device invocation is needed for this review.

```sh
rg -n '^(import|package) |BuildConfig|\bR\.|Class\.forName|getDeclared|loadClass|dev\.aicore\.app|smallthingz\.' app/src/androidTest
python3 -B scripts/qa_shared_abi.py check \
  --app-apk "$qa_baseline_app" --test-apk "$qa_common_test" \
  --android-jar /workspace/android-toolchain/sdk/platforms/android-37.0/android.jar \
  --output .tmp/common-observer-baseline-link.json
python3 -B scripts/qa_shared_abi.py check \
  --app-apk "$qa_candidate_app" --test-apk "$qa_common_test" \
  --android-jar /workspace/android-toolchain/sdk/platforms/android-37.0/android.jar \
  --output .tmp/common-observer-candidate-link.json
```

Require both exits 0, `passed: true`, and zero missing types/methods/fields. The
following read-only command checks inverse app-class mappings and original
shared-jar member signatures. Mappings may be plain text or gzip. Keep its output
alongside the two linkage receipts; inspect the compiled keep configurations as
specified above (the linkage helper does not certify mapping identity).

```sh
python3 -B - "$qa_common_test" "$qa_baseline_app" "$qa_candidate_app" \
  "$qa_baseline_mapping" "$qa_candidate_mapping" \
  "$qa_baseline_abi_inputs" "$qa_candidate_abi_inputs" <<'PY'
import gzip, json, sys, zipfile
from pathlib import Path
sys.path.insert(0, 'scripts')
import qa_shared_abi as q
test, app_a, app_b, map_a, map_b, input_a, input_b = sys.argv[1:]
t = q.apk(test)
a, b = q.apk(app_a)[0], q.apk(app_b)[0]
refs = {name for value in t[1] for name in q.descriptor_types(value)}
external = refs & (a.keys() | b.keys())
assert external <= a.keys() and external <= b.keys()
assert not any(n.startswith(('Ldev/aicore/', 'Lsmallthingz/')) for n in external)
def inverse(path):
    result = {}
    opener = gzip.open if str(path).endswith('.gz') else open
    with opener(path, 'rt') as stream:
        for line in stream:
            if line.startswith((' ', '#')) or not line.rstrip().endswith(':'):
                continue
            original, renamed = line.rstrip()[:-1].split(' -> ')
            result.setdefault('L' + renamed.replace('.', '/') + ';', set()).add(original)
    return result
ma, mb = inverse(map_a), inverse(map_b)
for name in external:
    expected = {name[1:-1].replace('/', '.')}
    assert ma.get(name) == mb.get(name) == expected, name
ra = json.loads(Path(input_a).read_text())['targets']
rb = json.loads(Path(input_b).read_text())['targets']
needed = {}
for path, digest in ra.items():
    with zipfile.ZipFile(path) as archive:
        entries = set(archive.namelist())
        if not any(n[1:-1] + '.class' in entries for n in external):
            continue
    assert q.sha(path) == digest and digest in rb.values(), path
    candidate_paths = [p for p, h in rb.items() if h == digest]
    assert any(q.sha(p) == digest for p in candidate_paths), path
    needed[path] = digest
originals, _ = q.jar_definitions(needed)
assert external <= originals.keys()
for kind, records in (('methods', t[2]), ('fields', t[3])):
    for owner, name, descriptor in records:
        if owner in external:
            assert q.resolves(originals, owner, (name, descriptor), kind), (owner, name, descriptor)
print(json.dumps(dict(test_sha256=q.sha(test), baseline_sha256=q.sha(app_a),
    candidate_sha256=q.sha(app_b), target_types=sorted(external), shared_jars=needed,
    mapping_identity_and_original_member_signatures=True), indent=2))
PY
```

## Provenance and limits

Keep `operator_library_revision` equal to the **actual app pin for each run**.
Record each app's build commit/hash separately from the common harness build base,
updates, compiled snapshot and signed APK hash. One source label must not imply
both artifacts came from one checkout. The baseline's own native payload remains
part of that app, never substituted from the candidate.

Different Reverb classpaths alone do not invalidate this observer: there is no
implementation import to specialize it against that library. Identical observer
bytes do not freeze target-owned shared-runtime bodies or the Android runtime.
These checks do not prove access/invocation-kind compatibility, reflection,
resource semantics, hidden APIs, actual IME behavior, performance or rendering.
The helper reports its SDK-hidden/VM-metadata exceptions explicitly. Root's
actual functional and A/B performance gates remain necessary for both pairings.
