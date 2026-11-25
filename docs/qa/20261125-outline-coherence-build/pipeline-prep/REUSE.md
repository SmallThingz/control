# Exact c73aef34 / 40b5 producer adaptation

Control `c73aef34ddfb4e1be5cac5e36cd4a0a62b79460f`, parent `7530138778fd37429fe5d9f00834b32426edfd2e`, NativeUI `40b5aaf710af213eee30a5b2da619ee18d1e5da7`. The source-freeze receipt remains owned by Helmholtz at `../source-prep/source-freeze.json`, SHA256 `0643ed06a9ffafcae9f45e5d8150a34a55f42aadc3001847818e85889e8c7841`.

This directory contains adapted existing scripts, exact diffs, and static validation only. Pascal did not execute a producer script, dispatch a build, sign, transfer artifacts, run tests, or access a device. Helmholtz owns setup, dispatch, signing transport and final archival. Root authorized QA/release builds. Deployment remains unauthorized.

## Locations and sequence

`R=/mnt/downloads/dev/ai/control/.worktree/outline-coherence-qa-rd`

`Q=R/.tmp/qa-build-outline-coherence-20261125`

`E=R/.tmp/release-build-outline-coherence-20261125`

Seed: `/mnt/downloads/dev/ai/control/.worktree/srgb-channel-qa-rd`. Its completed canonical outputs remain untouched. New private Gradle home: `R/.tmp/gradle-home`; NativeUI checkout: `R/.tmp/gradle-home/caches/rc-kotlin-ui/40b5aaf710af213eee30a5b2da619ee18d1e5da7`; redirected NativeUI build: `R/build/native-ui/40b5aaf710af213eee30a5b2da619ee18d1e5da7`. Native Cargo output defaults to the new `R/app/build/native/phone-bridge`; do not share or symlink a live target.

Stage `run-build.py`, `capture-build.py`, `pack-transfer.py` in Q, with the owner-generated `source-freeze.json`, `source-import-receipt.json`, `setup-receipt.json`, `seed-output-inventory.json`, `library-import-receipt.json`, `cache-copy-receipt.json`. Save the actual initial session ID in `Q/dispatch.json` before capture; do not reuse an old session receipt. Create the unique release E directory before invoking its driver; the driver creates its child directories exclusively.

Run `run-build.py` once under the owned resource claim. It verifies exact pin929/old928, source/parent and old artifacts, then runs the same57 targeted app JVM tests, followed by the same five QA tasks: lintUiQa, generateUiQaLintReportModel, generateUiQaAndroidTestLintModel, compileUiQaAndroidTestJavaWithJavac, assembleUiQa. Instrumentation opt-in and physical runner remain explicit. Candidate test classes are not a rebuilt selected observer. No mounted-library fixture task or library host-test rerun exists.

After successful terminal/source checks: `capture-build.py`, then `pack-transfer.py`. The compiled-delta comparison enumerates all actual old/new class bytes, allowing only the two top-level owners from the changed source file (`NativeMaterialButtonView` and `NativeMaterialButtonStyle`) and their nested/file-facade families. It does not assume class counts or one changed class. Any other changed family holds for investigation. The old7e fixture reference is explicitly historical, with `library_fixture_built_in_this_run=false` and `retained_library_test_is_historical_only=true`.

After immutable QA capture: `run-release.py`, then `sign-release.py`. They preserve QA maps/models/JARs and old releases, run ordinary lintRelease/assembleRelease, and use the existing `scripts/sign-preview.py` expected7ec flow. No key export. No time/resource caps or new build implementation.

`finalize-handoff-v2.py` seals both completed signed artifacts after the signed QA and public signing records are returned to `Q/artifacts/control-uiqa-signed.apk` and `Q/signing/`. It needs `signing-receipt.json`, `app-audit.json`, `signer-verification.txt` there; keep the other signing logs/exits/request/zipalign receipts for archival. It generates manifest/payload/map-ID/native-preservation/lint-comparison receipts and `Q/completed-handoff.json`. The finalizer requires completed release signing; consumers can receive actual QA metadata earlier from QA signing/capture receipts without claiming finalization.

## Toolchain, signing and transport

JDK `/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2`; SDK `/home/a/.android/sdk` with37.0.0 tools/platform37.0; NDK29.0.14206865; Gradle9.8.2; RD Rust1.99.1. Exact inherited hashes are checked from seed `Q/toolchains.json`. Canonical runtime directories remain `/mnt/downloads/dev/ai/control/.tmp/control-rd-834ad/build.XBw2BS/{openai,cloudflare}`; their payload hashes are verified from seed provenance. Do not substitute the cloud Rust compiler for RD cached artifacts.

`sign_qa.py` is the unchanged approved52e signing/audit flow with only new identity/stage literals. Its stage is `/dev/shm/control-outline-coherence-signing-20261125/.tmp`. Place the actual newly hashed `control-uiqa-unsigned.apk` and the provided identical `audit-tools/{release-audit.py,release_payload.py}` there. Invoke with actual `--unsigned-sha256` and `--unsigned-bytes`; never old753 values. Cloud SDK/JDK remain `/workspace/android-toolchain/{sdk,jdk}`; it uses the existing local QA signer, no private material transfer. Returned signed QA must be rehashed on RD before finalization. Expected certificates: QA52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654; release7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea.

Native exchange `rd_to_workspace` direct-to-RAM download has not been verified by Pascal in this resumed session; do not infer support from an attachment URL. Proven753 fallback: bounded524288-byte base64 reads, exclusive indexed part files and one whole-file hash/size-checked assembly. Retained assembler: `/dev/shm/control-srgb-channel-signing-pascal-v1/.tmp/assemble_transfer.py`; it resolves its own directory and reads a fresh `transfer-spec.json`. This fallback is a transport option, not a request to duplicate an in-flight transfer. Prefer the currently verified native exchange if the owner has established its exact output contract.

## Fresh model paths and coordination

APP models: `R/app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel/`. Candidate test models: `R/app/build/intermediates/android_test_lint_model/uiQa/generateUiQaAndroidTestLintModel/`. Mapping/config: `R/app/build/outputs/mapping/uiQa/`. Raw packet: `Q/packet`; manifest `Q/packet/transfer-manifest.json`; snapshot `Q/packet/snapshot.json`; actual resolved JAR proof `Q/packet/resolved-model/final-shared-jar-proof.json`; retained current NativeUI JAR `Q/runtime-jars/native-ui-release-runtime.jar`. Source-before/after and completed QA association are captured freshly, never relabeled753 results.

Coordination uses `/home/a/.local/bin/agent-topics --actor <your-agent-UUID>`, JSON stdin, topic `resource/android-build` (and `ui-library` for source/fixture owners). Announce actual session/stage, not only planned work. Root UUID and Newton's full UUID are unknown to Pascal; do not guess. Helmholtz is sole new build owner; Pascal is only this script-adaptation sidecar. Prior753 jobs are terminal, but that is not a fresh capacity/claim assertion.
