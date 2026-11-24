# Private observer USB fresh installation: actual host receipts

The actual [check](receipts/check.final.json), [stage](receipts/stage.final.json)
and [install](receipts/install.final.json) receipts record `readonly_compatible`,
`staged` and **`fresh_install_verified`**. Root separately reports each helper
operation terminated with exit **0**. The retained [package-manager result](receipts/install-pm.result.json)
directly records exit **0**, drained output and [Success](receipts/install-pm.stdout),
with empty stderr. The final phase JSON files do not themselves contain the
outer helper exit codes.

Installed observer package `app.smallthingz.control.uiqa.cloud.test` is
**832,289 bytes**, SHA-256
`2fc8d4c993514f9ad04879a3e6c22752b85c75997812d1c027c0d99a726ce3a1`,
user-0 **UID 11522**, as bound by the actual [installed identity](receipts/install.qa-identity.json).
The sole install command is retained in [its pre-dispatch receipt](receipts/install-pm.unknown.json):
`pm install -R --user 0`, with no grants or test-only override.
Earlier unknown-outcome records remain intact alongside their terminal results;
they are not replay instructions.

The installed target stays **f233 / 34,564,441 bytes / UID 11519**. Its independent
[immediate pre-dispatch observation](receipts/install.profile-target-02.json)
matches the before and after observations. The [registered instrumentation](receipts/install.profile-instrumentation-03.json)
matches `dev.aicore.app.phone.qa.ControlPrivateDisplayRunner` and the exact QA
target `app.smallthingz.control.uiqa.cloud`. All three phases report equal device,
target and production public samples. The retained snapshots independently
confirm these comparisons, including production UID **11316** and unchanged APK.
Observer absence is recorded globally and for user 0 before install; it is
installed for user 0 afterward.

The [frozen profile archive](../e4c20fb-usb-private-observer-profile/README.md)
binds wrapper **91e84342...** and engine **f6f85f45...**. Root identifies that
profile as the executed source; phase receipts bind its profile constants and
engine hash, not the wrapper's source bytes. Source remains **e4c20fb / e17bec64**.
That earlier archive's check-pending and stage/install-not-yet-performed text
remains unchanged as historical checkpoint evidence.

This packet contains **41 original host files / 53,542 bytes**, copied only from
the named installation state directory. [Transfer record](host-transfer.json),
[verification](verification.json) and [manifest](manifest.json) bind the exact
copied bytes. All local copies match the hashes computed during the successful
host read. A later optional host recheck failed with `FileNotFoundError`; its
failure is retained, and no second-pass host stability claim is made.

Only scoped package, device and filtered public process/service metadata is
included. Raw global dumps, private UI, hierarchy, screenshots and app data are
absent. Empty primary process/service samples have the collector's completion
boundaries; discarded foreign metadata is not claimed absent. Endpoint equality
does not prove continuous isolation, private-data preservation or migration.

This is installation evidence only. Root's separate closure and normal-resume
run are outside this packet; no runtime, performance, strict-campaign or
production acceptance follows. The archivist performed no phone operation,
source/build change, helper execution or test rerun.
