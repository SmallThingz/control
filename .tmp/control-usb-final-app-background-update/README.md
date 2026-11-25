Exact app-only background replacement: installed F1 e047/UID11519 to signed
QA 903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f,
34,568,537 bytes, source bd555487 / library a0e6. Installed observer9b/UID11522
is preserved unused. This installation does not qualify its compatibility or
runtime behavior. Root explicitly authorized this metadata-only lane; the
earlier proof-gated draft remains separately retained.

Frozen wrapper SHA256:
1f5ae0ebb5c2539677936c6dcd3db63b67e8c60cfd14d528e90b68d4a9605fde

Frozen profile SHA256:
342417c7b7c8f4c98a7968d3ca8fa4b301743bbbc3251d5e54373cd770ce5374

Actual signed APK, signing receipt ab9b7376 and app audit081e064c were hashed
and passed prepare with sockets forbidden. Fourteen selected controls passed
in 0.646s using real frozen phase code and mocked device boundaries. The test
result's `actual_profile_used=true` records that the actual profile existed and
was captured; the phase fixtures still use synthetic signed/audit metadata.
The separate `bound-prepare.json` verifies the actual metadata. Neither result
is an installation, phone, runtime or performance result.

Root operation paths after host transfer verification:

    H=/mnt/downloads/dev/ai/control/.tmp/final-usb-app-background-update-20261125
    python3 -B "$H/app_update.py" check --profile "$H/profile.actual.json" --admission "$H/check-admission.json" --state-dir "$H/app-update-01"
    python3 -B "$H/app_update.py" stage --profile "$H/profile.actual.json" --admission "$H/stage-admission.json" --state-dir "$H/app-update-01"
    python3 -B "$H/app_update.py" install --profile "$H/profile.actual.json" --admission "$H/install-admission.json" --state-dir "$H/app-update-01"

These commands are for root's separate fresh per-phase admissions. No active
admissions have been created. `admission.pending.json` remains allowed:false;
root supplies the actual current device/focus/IME/external identities, exact
operation/state path and bounded dispatch freshness. The parent and newly
created state must be private. Prior successful check/stage receipts are
required and bound to the same source/profile/device. Unknown outcomes retain
their original receipts and cannot be replayed.

Only ordinary app `pm install -r --user 0` is dispatched. No observer install,
launch, instrumentation, reset, stop, grants or retry is present. Production
and external public state checks, exact UIDs, input/recording/instrumentation
inactivity checks and post-install reconciliation remain unchanged. The next
06 observer replacement separately requires its exact new-target proof and
fresh root admission. Combined-candidate measurement has no causal F1 claim.
