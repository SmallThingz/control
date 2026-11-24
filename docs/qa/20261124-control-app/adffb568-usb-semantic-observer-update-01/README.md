# USB semantic observer replacement — actual attempt 01

Root replaced observer **a78a1dfa… → 9b752d1c…**, both 832289 bytes, using one
normal `pm install -r --user 0`. The retained PM result is exit 0, output drained,
`Success\n`, empty stderr. The final receipt says `replacement_verified`; all
four install comparisons are true. Observer UID **11522** remained unchanged;
target **f23305fa… / UID11519** and production public samples matched at the
recorded endpoints. This is replacement evidence, not runtime qualification or
private-data preservation evidence.

The observer source is **adffb568dc02518e9e5538bf7fd04a9063756d4e**; the target
source remains **e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9**, library
**e17bec64e38a2d4f1758f993dc1199a57b321a1a**. These revisions are distinct.

- [Public receipt](public-receipt.json) and [all 28 exact host receipt bindings](receipt-sources.json).
- [Read-only check](receipts/check.final.json): `readonly_compatible`, five comparisons true.
- [Staging](receipts/stage.final.json): `staged`, five comparisons true.
- [Replacement](receipts/install.final.json): four comparisons true; SHA256 `7c0cc7430bbc3dc3d3003b71f8478dd7cfa9d7f666d70afb26c2938148963119`.
- [PM terminal](receipts/install-pm.result.json), [stdout](receipts/install-pm.stdout), [stderr](receipts/install-pm.stderr), and [unknown-before-dispatch receipt](receipts/install-pm.unknown.json).
- [Root's pre-install inactivity receipt](receipts/root-preinstall-inactivity.json), retained verbatim.
- [Actual wrapper](bindings/observer_update.py), SHA256 `274d4330cb309376cdb0e24ec7e256d13a3de0ffacedf91408e76566d2b05b49`; [bound profile](bindings/profile.actual.json), SHA256 `f29d3da4b488a53a356811247bd2c25e6198e74ba84022e688140831753508ae`; [local source bindings](local-binding-sources.json).
- [Prior offline two-app proof](../common-v8-usb-adffb568-proof/README.md) and [subsequent diagnostic](../adffb568-usb-active-lookup-diagnostic-01/README.md).

Canonical host directory:
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/semantic-observer-update-01`.
The [original inventory](source-inventory.json) is unchanged. The APK is not
copied into this packet. The actual wrapper/profile are identified here; this
archive does not transfer an earlier unbound source review to different bytes.

Phase JSON statuses and the PM terminal are directly retained. Separate outer
check/stage/install process exit codes are not inferred from those statuses.
Production observations are shell-readable point samples, not continuous
isolation or kernel process-birth proof. Private app data was inaccessible and
is not asserted preserved. Root alone performed device actions; this archive
performed no device, build, test or install rerun.

[Manifest](manifest.json) binds every packet file except itself and the
validation receipt. [Validation](validation.json) records archive consistency
only, using the sibling [verifier](../adffb568-usb-active-lookup-diagnostic-01/verify_archive.py).
