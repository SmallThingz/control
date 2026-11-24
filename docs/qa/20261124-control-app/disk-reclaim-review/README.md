# Cloud disk reclaim review — no deletion

**Later execution and attribution correction:** the
[original deletion receipt](deletion-receipt.json) records the subsequent
99-file reclaim. Its `authorization` and `active_build_status` fields incorrectly
attribute root-coordinator statements to the direct user. Those two fields are
**superseded** by the explicit
[attribution correction](deletion-receipt-attribution-correction.json): root
authorized the reclaim within the user's existing task scope and reported that
no cloud/RD build was active at authorization time. The original receipt remains
byte-for-byte unchanged, SHA-256
`d8447fb27f83d7d4db5ee27d8f7f6db6a6045588afc82a4256dbf48b6bbd0371`.
No action or payload verification was reexecuted for this correction. The
review-only text below describes the earlier assessment.

Read-only assessment at root **`19f5704480499448bdf982d28c81045e5875b923`**
identifies **99 exact duplicate files**, totaling **209,726,514 logical bytes
(200.01 MiB)** and **209,944,576 allocated bytes (200.22 MiB)**.
**Nothing was deleted; measured reclaimed space is zero.** This is a review
plan, not authorization to execute cleanup or a production acceptance result.

[review.json](review.json) is a byte-identical durable copy of the requested
[`/workspace/control/.tmp/control-disk-reclaim-review.json`](../../../../.tmp/control-disk-reclaim-review.json).
Both are **273,174 bytes**, SHA-256
**`6a193dd520d9e1cfebf8502912b9d5e85f391d810d7b2755c30985a4867b0fa4`**.
Every candidate has an exact path, byte size, allocated blocks, mode, inode,
link count, mtime, content hash and a retained recovery path/hash. APK-entry
recoveries also record the exact entry name, uncompressed size and hash.

## Exact plan

| Generated copies | Files | Logical bytes |
| --- | ---: | ---: |
| Merged JNI libraries | 11 | 59,594,200 |
| Merged native libraries | 11 | 59,594,200 |
| Generated connector libraries | 3 | 47,434,728 |
| Python JNI libraries | 16 | 24,318,944 |
| Merged assets | 33 | 9,214,142 |
| Python assets | 20 | 8,319,630 |
| Generated connector notices | 4 | 418,381 |
| Duplicate v7 observer APK in plugin-candidate-v2 | 1 | 832,289 |
| **Total** | **99** | **209,726,514** |

Keep these recovery anchors:

- `.tmp/control-final-673/control-uiqa.apk`, SHA-256
  `43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628`:
  exact entry recovery for **96 files**.
- `.tmp/control-52e-candidate/control-release.apk`, SHA-256
  `82881e0e894c6f4578f140cee643909063e680ef72df1912a97231ad5a7b3b62`:
  exact entry recovery for the **two 2,075-byte `chaquopy/build.json` copies**.
  This historical payload match does not make those files final-QA build inputs.
- `.tmp/control-common-physical-floating-v7/control-physical-floating-test.apk`,
  SHA-256 `2176278ef6f70b31a291cde4fc09e2c5439da5aae2b904548be32d6772307796`:
  exact whole-file recovery for
  `.tmp/control-plugin-candidate-v2/control-physical-test.apk`.

The v8 observer is also preserved and independently rehashed as
`bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb`.
No RD-only recovery is counted; this assessment made **no RD calls or process
queries** and no phone interaction.

## Exclusions and prior receipts

**13 examined packaging files, totaling 21,524,472 bytes, remain excluded:**
three copies each of `libphone_bridge.so`, `librc_files.so` and `librc_run.so`,
plus four unstripped `libchaquopy_java.so` copies. None matches its named entry
in any of the **41 inspected APK/APK-build files**. The report retains current
hashes and comparisons; identical basenames or lengths are insufficient.

All **14** paths in the prior merged-copy removal receipt now exist again.
Only **11** match their recorded prior hashes and qualify in this plan; the
other **three** are changed native helper payloads. All **15** prior stripped
copies and **45** prior failed-release copies remain absent and contribute
**zero** to this plan. The prior receipts remain unchanged.

All caches, native compiler outputs, source/worktrees, canonical runtime bundles,
original JARs, unique APKs, raw/compressed evidence, mappings, reports and original
failure receipts are preserved. Compressed-assets JAR containers are excluded:
matching a member would not prove recovery of the entire container's bytes.

## Verification and space limits

[verification.json](verification.json) records a separate streaming recheck:
**99/99 recovery mappings pass**, all **41 APK hashes** and scoped ZIP-entry
hashes reproduce, **13/13 unmatched files remain**, group/total arithmetic
matches, recovery anchors are disjoint, and all proposed files have distinct
single-link inodes. Receipt/protection hashes remain unchanged. `app/src/main`
matches frozen **`67361ac238073f0810562f89a7963f65b5189846`**. No app tests,
builds, signing, extraction or runtime operations were performed.

At assessment time, filesystem available space was **79,400,960 bytes
(75.72 MiB)** both before and after reads, before writing this report. The
metadata inventory covers `.tmp` and `app/build`; nested rows overlap and must
not be summed. Allocated size uses `st_blocks * 512`; overlay/lower-layer
behavior, shared extents and open handles were not inspected, so **200.22 MiB
is not a guaranteed increase in `df` free space**.

Any later authorized cleanup must recheck every exact candidate and retained
anchor, stop on a mismatch, establish that the paths are not in use, retain
the anchors, and record a separate action receipt with measured space change.
The JSON contains the exact restoration procedure; no rebuild is required.

The original v8 collector **`passed:false`**, unresolved failures and strict
qualification gates remain unchanged. This storage review adds no application,
IME, performance, recovery or production-readiness pass.
