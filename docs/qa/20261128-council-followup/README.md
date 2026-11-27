# Council follow-up — 28 November 2026

The installed app is source `139ad206814ddbbf68b160ccb6454da620b0a514`, using shared library `a7a746365a64c86733062ce59218cd3c56e9619b`. A later documentation commit does not change that APK source identity.

This review round fixed three concrete issues:

- Download, export and settings serial workers now release their threads after 15 seconds idle. Active work and FIFO ordering remain intact; later work starts a fresh thread.
- Revealed ChatGPT connection ID/key fields now expose the existing copy action, with sensitive clipboard marking and transient feedback. Hidden, empty, unfocused and wrong-provider actions remain rejected.
- Browser permission feedback no longer calls cancellation an explicit Android denial. The default string and 19 translations changed; permission decisions did not.

Nine parallel council seats and independent cross-reviews were used with inherited agent models. This is not a claim that the skill's default model mix was used. Source review and fixture results do not establish whole-app acceptance.

## Executed checks

- Seven credential-presentation JVM tests passed with the fresh compile.
- Three actual-PhoneActivity host cases passed: Setup Later/footer retirement and keyboard navigation; exact sensitive copy with feedback; rejected copy states and recovery. Only synthetic strings and a memory clipboard were used.
- The three actual compiled worker fields passed active/FIFO, 15-second idle retirement and new-thread restart checks. The retained parent fails the idle/restart oracle. No real download/export/settings transaction or device PSS measurement was performed.
- Release assembly and lint passed: zero errors, **153 warnings retained**. Actual R8 ran. Signed artifact/payload/native/mapping checks passed. All actual app direct superclass/interface edges had zero missing or inaccessible parents. This does not prove runtime member access or platform behavior.
- The signed APK SHA-256 is `f6ec4622d9edd3576b5284de8dcce59e3a4057120e126f9d55a0763759e7c673`, 35,842,443 bytes. The phone update completed and read back that exact hash. UID, public grants, data directory, first-install time and the foreground draft window were unchanged. No UI input, grants, data reset or private app-data read occurred. The uploaded APK was removed from DC.

Fixtures and compact receipts are included here. Their absolute dependency/command paths describe the retained cloud run, not a standalone portable runner. `copy-provenance.json` records byte-identical copies. Raw private device context remains local; `install-summary.json` contains the public result and its source hash. The signing-time release receipt remains an immutable pre-install snapshot; this additive install result supersedes only its installation status.

## Preserved failures and limits

The worker's first candidate attempt failed during native font extraction because shared memory was full, before owner assertions. The empty terminal and recovered failure receipt remain preserved; the succeeding attempt reused exact existing native assets. The install's first read-only preflight failed because an OEM dumpsys subset omitted current focus; the full command supplied the same required field before a single actual installation. Neither failure was erased or reported as a product pass.

A separate shared-library enabled-only tab update dropped its accessible origin label. The candidate now retains it; the original label oracle fails on the parent and the corrected host case passes on the child. A fixture initially assumed a disabled View action must return false; Android can report handled without invoking the disabled callback. The corrected fixture still requires disabled semantics, zero callback dispatch and successful re-enabled selection. This fix is **not in the installed APK**. Its exact patch and receipts were handed to the existing library publisher; custody acknowledgment was pending when this document was written. Current Control always enables these entries, so no current-app failure is claimed.

Still unverified: physical browser camera/microphone/file/passkey/DRM flows, phone RAM savings, and complete physical UI acceptance. The shared phone was in another owner's draft-preservation continuation (topic 40919); no lease expiry was treated as permission to interrupt it. Previous floating launch limitations remain, and fullscreen authorization is not assumed. Passed host checks must not be relabeled as device results.
