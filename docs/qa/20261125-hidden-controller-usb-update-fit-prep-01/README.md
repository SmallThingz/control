# Hidden-controller USB update and fit preparation

Preparation-only archive for the b4 candidate, created on the independent
host-only branch after `ce2a9e6`. The preceding 3c16 actual archive is unchanged.
The retained Python files are source evidence, not instructions to dispatch or
replay device operations.

| Binding | Exact value |
| --- | --- |
| Candidate APK | `1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8` (34,552,153 bytes) |
| Actual source | `b4d1fae436b01b18ee74a29929b34837977dbbaa` |
| Library | `d3aced695a49d193f32edfb9abb21236c5147bfc` |
| Predecessor APK | `3c16ae6ce82fdf32f9edabd7109ec595a19b82168e43e563530c1dae3ca2baaa` |
| Preparation tar | `ad7d107fe353d5ffe673dfc9e7a8e3eb8bd77cc24eeaece15bfeddace4abdc73` (81,920 bytes) |

Sources were copied byte-for-byte from
`/dev/shm/control-usb-hidden-controller-update-fit-prep-20261125-01`.
The matching `.tar` was hashed and its nine regular-file members compared with
those sources; the duplicate tar is not archived. All eight inputs in
[source-binding-checks.json](source-binding-checks.json) match their recorded
sizes and hashes. The ninth member is that binding receipt itself.

[host-readiness.json](host-readiness.json) was copied byte-for-byte from the
same packet name under RD `/mnt/downloads/`. Its SHA-256 is
`402a8bfe423078eb8787946a188f260610a21618207899ff4a251ad1a08d99f6`.
It records host preparation passed, network disabled, eight manifest inputs
verified and `phone_actions=false`. This lane verified the saved receipt and
its candidate/source/library bindings; it did not re-read the APK or rerun
preparation, signing, build or device work.

[integrity.json](integrity.json) records static comparisons against the
retained 3c16 sources: all 11 app-update, 7 driver and 11 Settings-helper
function ASTs are unchanged. Full ASTs match after normalizing only the named
changed constants. The Settings APP pin matches candidate `1037856f...`, and
its DRIVER pin matches `e7881b95656ccf28182e8485052d1b92840b7d86abfa8c023aab2a603b9de09d`.
Root wrapper pins and JSON/Python syntax also pass host checks. The prepared
geometry is 1000x1600 at 421 dpi, rotation 0, display 0; this is not a completed
fit observation.

Root separately reported observe/check/stage/install terminal exit codes 0,
with 8 check, 8 stage and 7 install checks true. That report is attributed to
the user handoff in the integrity record; actual runtime receipts are not
included or independently revalidated here. Fresh normal fit was dispatching
at that handoff. No completed fit, visual review or closure is claimed.
Finished runtime evidence will belong in a separate actual archive after
closure, when supplied.

All original producer, preparation and source-binding flags remain unchanged,
including false device, runtime and production acceptance flags. No APKs,
private preflight, screenshots, full device dumps or full100 evidence are
copied. This lane made no device/ADB/UI/process-control calls, builds, reruns,
protected-PID queries or broad process scans, and introduced no runtime or
deadline caps. Existing source admission guards are preserved as evidence.
Only this new documentation directory is changed; the shared RD checkout,
main and other worktrees are untouched.

[manifest.json](manifest.json) hashes every archive payload file except itself.
The ten exact source copies total 62,870 bytes; those comprise the nine packet
members plus the separate RD readiness receipt.
