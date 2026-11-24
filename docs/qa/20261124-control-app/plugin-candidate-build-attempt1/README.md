# Plugin candidate build attempt 1: failed, no accepted APK

Root's combined build of source **`01719e025e1c3a6355b0270ce50abb9c65013883`**
**FAILED in 4m 15s**, exit **1**, with `source_unchanged=true`. No new candidate
APK was accepted and no device installation resulted from this attempt.

[The source snapshot](source-before.json.gz) records 543 inputs and selection
`uiQa + release + physical Android test + uiQa lint + release vital lint`,
starting **2026-11-24 16:36:36.013466 UTC**. All 543 hashes independently match
that commit. [The result](build-result.json) records completion at
**16:40:51.638474 UTC**. All 474 inputs from the preceding
[595-test JVM pass](../plugin-candidate-jvm/README.md) match this build snapshot;
that does not turn the failed packaging/compilation into a pass.

## Recorded failures and resource context

[The exact build log](build.log.gz) records two failed tasks:

- `:app:packageUiQa`: `java.nio.file.NoSuchFileException` for
  `app/build/outputs/apk/uiQa/baselineProfiles/0/app-uiQa-unsigned.dm`.
- `:app:compileReleaseKotlin`: compiler `IO_ERROR`, with `Permission denied`
  while writing the generated release `AdbMcpSetupProvider.class`.

The coordinator reports that cloud free space reached **zero** during this
attempt. That is reported operational context; this packet contains no
independent disk measurement or proof of every error's underlying mechanism.
The failure is preserved and is not classified as a passing build or evidence
of a particular production execution bug.

## Bounded cleanup and retained artifacts

[The coordinator's cleanup receipt](failed-release-generated-copy-cleanup.json)
records exactly three generated release copy directories, **45 file entries**,
totaling **200,149,176 bytes**. The count and sum independently reproduce:

```text
app/build/intermediates/merged_jni_libs/release
app/build/intermediates/merged_native_libs/release
app/build/intermediates/stripped_native_libs/release
```

The receipt states that removal followed build exit 1, preserving source,
canonical runtimes, native compiler outputs, the QA variant, test results and
Gradle caches. Its file hashes are the coordinator's captured inventory; archive
work does not rehash already removed copies or perform any deletion.

Separately, [the latest relocation receipt](../discovery-candidate-signing/artifact-relocation-fourth.json)
records **four exact older APKs retained on RD** and verified before their cloud
duplicates were removed. Those artifacts are retained, not lost. No binary is
copied by this archive; mappings/audits and their existing provenance remain
separate from the failed new build.

## Current handoff boundary

At the coordinator's **`7bab758`** handoff, integrated feature code exists but is
not device-verified. The 595-test pass belongs to earlier **`2a4d310`** and
predates native legacy-default changes **`9733543`** and the empty-cursor fix
**`0997ffb`**. Physical harness changes **`d33a909` / `7bab758`** are unbuilt;
they do not establish a fix for the preserved IME failure. Client and
PhoneSession query-budget work and test reruns remain in progress. The
coordinator continues qualification, with performance and active recovery open.

That handoff is historical. The later [physical-v7 observer build](../physical-floating-v7/README.md)
passes on source `7bab758`, with device execution still pending at its handoff.
Client/PhoneSession budget and fixture integrations have advanced, and JVM v2
is starting. Neither later stage changes this failed build result or extends
the earlier 595-test pass to untested source.

[verification.json](verification.json) separates reproduced hashes/counts from
coordinator reports. [manifest.json](manifest.json) binds exact source and
archived bytes; gzip members are lossless. No APK, large compiled output, source
change, Gradle/compiler invocation, phone action or test rerun was made here.
