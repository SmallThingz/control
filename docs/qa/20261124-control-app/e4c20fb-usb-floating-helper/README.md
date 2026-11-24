# USB floating helper: completed build and staging only

The separate **shell-UID-2000** helper was built successfully and root staged the
exact JAR on USB. The stage checkpoint explicitly says
**`helper_staged_not_executed`**, **`root_used:false`**, **`ui_actions:false`**.
No reflection probe, helper launch, physical first-layout, IME, performance or
production acceptance is established by this packet. Later device evidence must
be recorded separately; this is not an assertion of the current phone state.

| Identity | Value |
| --- | --- |
| Class | `ControlFloatingLaunch` |
| Exact [source](helper/ControlFloatingLaunch.java) | **2,920 bytes**, SHA-256 `c6ed2277e20aca6118a68e4be7b09e9f6b44311e10d456ad174fa4357d2ffb70` |
| Built and staged JAR | **2,880 bytes**, SHA-256 `8ad24562bf0d4c66a221744b9f6670f56003989783ff20ec0bc580cf32401284` |
| DEX inside the JAR | **4,252 bytes**, SHA-256 `d81d47a5f03472f6d3102f735c960b696438dd6f1bb85808b5859d6591406059` |
| Actual RD JAR | `/mnt/downloads/dev/ai/control/.tmp/control-usb-floating-launch/build-c6ed-v1/control-floating-launch-usb.jar` |
| Actual phone destination | `/data/local/tmp/control-usb-physical-e4-20261124/control-floating-launch-usb.jar` |
| Required helper UID and rectangle | **2000**, exact **[40,300]-[1040,1900]**, 1000x1600 screen pixels |
| Unchanged installed target | QA **f23305fa… / 34,564,441 bytes / UID11519**, e4/e17 source |

## Narrow source change and review

[Diff](helper/source.diff) preserves the original six-argument interface,
`probe|launch nonce left top right bottom`, class name, JSON receipt schema,
single start call, exact QA component, user/display 0, freeform mode 5 and
`NEW_TASK|MULTIPLE_TASK`. The only functional changes are UID **0 → 2000** and
the exact USB rectangle guard. `ActivityOptions` receives bounds before the
start request; the helper never resizes an existing task. Density 421, rotation 0
and the v4 observer contract belong to the separate host/observer admission.

[Original source](helper/ControlFloatingLaunch.root-original.java.txt), SHA-256
`c1efaef052212668de4ddba8e752a08dc978a0b22e40f554545fb492a9b14ef6`, is retained.
The original root helper source and v2 JAR
`3a9b37d638a264ad6885de085af092ab3d44b8a0e8ed72ad1729aa64224a98a7` were unchanged;
that historical JAR is not replaced or relabeled by this build.

Kant's [independent review](helper/review-kant.json), SHA-256
`e4516728badabce779e3a211ff4949a31ab1d45c26df55600fa82a486ba87d40`, is
**clear for exact c6 source only**. Its [19 offline source checks](helper/kant-source-review-v1/source-checks.json)
pass, including four negative mutations; report SHA-256
`d73078ab0627088b49d60ac832b79858a587a3b8a6c73c61e9dbd3f5a0c70132`.
[Harness](helper/kant-source-review-v1/check_sources.py),
[primary excerpts](helper/kant-source-review-v1/primary-source-extracts.json),
[same-tag alias receipt](helper/kant-source-review-v1/activity-options-alias-fetch.json)
and [reference hashes/URLs](helper/references/fetch.json) are retained unchanged.
The recorded canonical-URL HTTP503 and subsequent same-tag retrieval remain
distinct. Full Android source bodies stay local; the retained harness requires
those hash-matched bodies before any separately authorized future rerun.

The review binds normal shell package/UID attribution, the Android 16 AMS path
and all twelve reflected parameter types. It does not establish OEM grants,
hidden-API access or applied geometry. Its earlier artifact/direct-delivery
pending fields and separate older driver-review notes remain historical; this
archive neither rewrites them nor clears the mutable USB IME driver. No source
checks were rerun for this archive.

## Actual standalone build

[Build receipt](build/build-result.json), **8,238 bytes**, SHA-256
`4848bcc6ddba97cb40dc97a7aee54e264800c46fba17dadaf78ceb4fc27c43c1`, records
**21:52:09-21:52:14 UTC**, terminal session **281474976710669**, **exit 0**.
javac, D8, JAR packaging and javap all exit **0**, with empty stderr. The build
used existing JDK 21, Java release 17, SDK/build-tools 37 and D8 minimum API 36.
Only this standalone helper was compiled: no app/observer build or test run.

The [exact build driver](build/run-build-c6ed-v1.py), command/tool/input hashes,
all twelve stdout/stderr files under `build/logs/`, and
[completed handoff](build/completed-handoff.json) are retained. The JAR contains
only `classes.dex` and its JAR manifest/directory entries. Build-time inspection
checked DEX/header/class identity and unchanged c6 input; javap shows the UID
and rectangle guards before options/start. None of these checks runs the helper.

The handoff gives absolute RD/cloud receipt paths. The initial delegation to
Pascal was explicitly superseded; this helper owner built it separately while
Pascal continued the observer build. The short build claim was released, and
exact paths/hashes were sent directly to dependent peers. No duplicate build
was performed by this archive.

## Actual root staging

The [reduced final receipt](stage/final.json) binds the same JAR and reports all
three comparisons **true**: device identity, production public samples and
target identity. Original unreduced final receipt: **707 bytes**, SHA-256
`1c0fde01f6611f1bc49795dea2959b5172f33b2762f4e966ae26a7de0dd8ddcf`.
[Coordinator observations](operator-observations.json) separately retain root's
**21:54 UTC**, overall driver **terminal exit 0**, independent JAR rehash and
single-SEND report. The exported records contain the following actual outcomes:

| Operation | Retained outcome |
| --- | --- |
| [Create directory](stage/mkdir.unknown.json) | `mkdir -m 700` for the new exact phone namespace; [known exit 0](stage/mkdir.result.json), drained empty stdout/stderr. |
| [SEND](stage/send.unknown.json) | Exact 2,880-byte/hash-bound JAR; [sync acknowledgement](stage/send.result.json) is `sync_okay`. |
| [Set file mode](stage/chmod.unknown.json) | `chmod 600` for the exact JAR; [known exit 0](stage/chmod.result.json), drained empty stdout/stderr. |

Each pre-submission **unknown** record remains beside its distinct known reply;
no unknown record is rewritten into success and no retry is implied. The
command receipts establish the requested mode operations; no separate post-stat
file-ownership/mode dump was supplied in this public packet.

[Before](stage/before-public.json) and [after](stage/after-public.json) public
observations retain collection boundaries, counts and limits. Their production
identity and process/service samples compare equal; **both process and service
arrays are empty**. Recognized completion boundaries are retained, but equality
does not establish production liveness, kernel process birth, listeners or
continuous isolation. No private app-data preservation/migration is claimed.

The [target before](stage/before-target.json) and [target after](stage/after-target.json)
records are equal and bind installed **f233 / UID11519**. Both original records
are **311 bytes**, SHA-256
`e97823922b5c8422a5e5d5148b7a455f63762c95646705d22266310b2355b584`.
This is the actual staging comparison, separate from historical installation
or normal-resume passes.

## Archive verification and limits

[Verification](verification.json) records **19/19 new receipt-consistency checks**,
distinct from Kant's retained 19 source checks. [Manifest](manifest.json) binds
all public file bytes/hashes and their source provenance. Device/transport
identifiers and randomized installed APK paths are replaced with canonical or
UTF-8 path hashes; source receipt hashes retain the unreduced bindings. No raw
unrelated dumps, credentials, operator token, screenshot, APK, JAR, DEX or class
binary is copied into Git. The actual JAR remains at the RD and phone paths above.
The lossless `source.diff` retains its required single-space blank-context line;
generic trailing-whitespace checks flag that patch-data line. It is not trimmed.

No new phone interaction, probe, staging repeat, build repeat or test execution
was performed for archival. Root owns all subsequent physical admission and
execution. Qualification documents and the held handoff/route drafts are not
modified by this packet.
