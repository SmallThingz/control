# Bounded source basis and runtime unknowns

The actual b13 audit says non-debuggable, shell-profileable, signer52e, exact
APK/source/library; the producer handoff binds mapping0a087. Android documents
`am profile` for shell-profileable applications, including release builds.
[Android profileable documentation](https://developer.android.com/guide/topics/manifest/profileable-element).

Android16 `ActivityManagerShellCommand.runProfile` accepts sampling in
microseconds, streaming, wall-clock/output-version flags and explicit process
with user0. This controller asks for 1000us, wall, format1 and the newly bound
PID. It never uses the experimental low-overhead mode.
[Command source](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/services/core/java/com/android/server/am/ActivityManagerShellCommand.java).

`AppProfiler.profileControlLPf` first stops the existing profiler, then stores
the resolved process name/record and profiler information. `dumpProfileDataLocked`
conditionally prints these with filename/settings; a package filter can hide a
foreign owner. The controller therefore requires complete unfiltered output and
exact source-known fields. The retained profiler FD may be null after dispatch;
ownership instead binds the record/PID/name/private filename/settings.
[AppProfiler source](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/services/core/java/com/android/server/am/AppProfiler.java).

The API provides no atomic compare-and-start or compare-and-stop. A foreign
start between the last observation and dispatch can still race, including on
the same PID. Exclusive root coordination is a prerequisite; this code makes
no race-free ownership claim. Missing/modified OEM dump semantics are not proven
by host fixtures. There is no fallback to package matching or successful shell
exit as ownership evidence.

The process dump ends with `mForceBackgroundCheck` in the inspected Android16
source. `ActivityTaskManagerService.dumpForProcesses` does not emit a second
profiler block. The parser accepts the inspected complete format only.
[AMS](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/services/core/java/com/android/server/am/ActivityManagerService.java),
[ATMS](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/services/core/java/com/android/server/wm/ActivityTaskManagerService.java).

`ActivityThread` handles profiler start asynchronously; shell acknowledgment
does not establish ART startup. Android16 ART's format1 writes the streaming
header directly to the supplied file. The controller requires actual SLOW
magic, streaming wire version1–3, a positive start timestamp and the requested
single-clock record size before inputs. Unsupported bytes hold.
[ActivityThread](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/core/java/android/app/ActivityThread.java),
[ART trace.cc](https://android.googlesource.com/platform/art/+/refs/heads/android16-release/runtime/trace.cc).

Existing Perfetto v49 has an ART streaming importer; its EOF check rejects an
unfinished stream. The future host validation uses that exact installed binary
and preserves its raw result. Successful parsing establishes format completion,
not complete sample coverage, runtime equivalence or performance acceptance.
The importer uses MONOTONIC semantics; no BOOTTIME conversion is guessed.
[v49 ART importer](https://raw.githubusercontent.com/google/perfetto/v49.0/src/trace_processor/importers/art_method/art_method_tokenizer.cc).

Source-reviewed assumptions remain separate from actual observations: OEM AMS
visibility, shell/private-path access, file header and completion, and profile
overhead are pending. No device command, actual ART decoding, download or build
was used to prepare this packet. Nine existing RD files were hashed directly
without imports or execution; host tests used fake transport with sockets
forbidden. Independent exact-source review remains required before root use.
