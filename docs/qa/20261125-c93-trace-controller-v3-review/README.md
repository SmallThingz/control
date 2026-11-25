# C93 trace controller V3: two-delta review

**Both reported V2 findings are addressed by the inspected V3 source delta.**
This conclusion is limited to those two changes; it is not execution, runtime,
trace-quality, or performance acceptance.

| V2 finding | V3 change confirmed |
| --- | --- |
| Successful startup without `ready.json` skipped owner-absence checking | For a terminal/drained exit0 startup without ready, restore parses exactly one positive PID from retained `start.stdout` and requires that exact `/proc/PID/stat` to return exit1 with the missing-file diagnostic before restoration. Unknown startup terminal state still blocks. The existing zero-session guard remains. |
| Export could precede global restoration | Export now requires the terminal restoration-command record and at least one actual `restore-check*/result.json` with `restoration_confirmed=true`. It records the selected confirmation path and SHA256 before exporting. Existing owned-process-absence/zero-session export checks remain. |

Reviewed exact V3: **14,499 bytes**, SHA256
`316dc888b603d6df1976a5abdb8b17725b837ec5e863f9327fd2f79dad5691fe`.
Cloud and RD hashes matched.

Cloud source: `/workspace/control/.tmp/c93-normal-trace-control-v3.py`.

RD source:
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/c93-normal-trace-control-v3.py`.

[pins.json](pins.json) records the V2/V3 identities and review scope.
[v2-v3.patch](v2-v3.patch) preserves the inspected source delta.
Root reports V1/V2 unused and retained, and V3 not executed at this review.
Numeric TERM remains non-atomic despite the final birth reread; that acknowledged
limitation is unchanged.

No target module import, controller execution, device/ADB/socket call, test,
expanded review, or framework change was performed. Root sources and the
fit/update packet were not edited.
