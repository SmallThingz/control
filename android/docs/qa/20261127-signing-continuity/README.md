# Signing continuity restored

The intended release key from DC home `.gradle` has certificate `3866bc43d3dd58bc0cfa9c716a93aaa6f34abdfaa7315a3b924079397d1decfe`. It is identical to the previously imported cloud key. The installed app used `7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea`.

The original key was found in DC's **dc-box** container, under `/home/a/.local/share/rc/signing`; it was absent at that path on **main**. It was not lost. The matching key was verified, transferred with authenticated encryption into private cloud storage, and left unchanged on DC. Only the temporary encrypted transfer file/directory and cloud transport private key were removed. No application signing key was generated.

Android's supported key rotation authorizes the intended `.gradle` key with the recovered original key. The embedded lineage has installed-data capability, no rollback capability, original signing for API28–32 and new signing for API33+. Actual apksigner verification passed at APIs28,32,33,36. All APK payload entries equal the already-qualified a02 build; no rebuild or app-test rerun occurred.

The original release audit rejected multiple certificate digests across valid v3.0/v3.1 profiles. That failure is preserved. The auditor now accepts an explicitly specified previous certificate only when actual verification, exact SDK profiles and embedded ordered lineage establish the rotation. Default single-certificate behavior remains unchanged. Sixteen focused tests plus twelve related regression tests passed; the actual rotated release audit passed.

One normal `pm install -r --user 0` was submitted. The PM client receipt timed out during Control's replacement. No retry occurred. A new read verified the exact installed SHA `da773e123cd099a5b5a012a2630359857e1fffe1971348de9636a98fb861506e`, 35,780,947 bytes, retained UID10382, first-install timestamp, CE inode565950 and DE inode1160055. PackageManager records the old-to-new signing history. CM reconnected and executed commands through its authenticated root backend. There was no uninstall, data reset, manual data copy, permission grant, UI input or signature bypass.

Built app/native source remains `a02f62e21132c87c972e9cd089e8e00f9475df09`, shared UI `8c1a9127b2c6f2cccf8a47e67dbd99fbc7f51921`. Current source changes only improve the host audit and preserve public evidence; they are not a new app build. Historical 81 app/shared/framework/native passes remain qualification for that payload, not a rerun or whole-app runtime acceptance.

Future release signing must preserve this lineage and both existing private keys (the latter are never in Git). Use the original signer for pre33 platforms, the intended release signer for33+, and `--lineage`/`--rotation-min-sdk-version 33`. The committed lineage is public signing history, not private key material. Audit with both `--expected-certificate` and `--expected-previous-certificate`.

Installed data-directory identity and recovered CM authentication demonstrate continuity, not byte-for-byte verification of every app record or unsaved UI state. Foreground UI/theme/OAuth/performance acceptance remains separate. Background memory observations are recorded in the adjacent addendum when available.

## Actual background memory sample

After the in-place update, Android reported 40,303 KiB PSS (39.36 MiB), zero graphics PSS, zero Activities/Views and 4,695 KiB malloced bitmap allocations while CM/root remained ready. The before sample was 141,625 KiB PSS and 12,788 KiB graphics with one retained Activity. These have different process/UI histories; this is not a controlled percentage-improvement claim. No force-GC, force-stop, UI interaction or process tuning was used. Retained raw samples and limitations are in `memory-observation.json`.
