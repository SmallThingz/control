#!/usr/bin/env python3
"""Root-operated observer replacement only. Unbound candidate => no device I/O.

Reuses frozen f6 transport, staging, durable receipts and public collectors.
No UI, instrumentation, grant, reset, retry, watchdog or ADB server management.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import types

ENGINE_SHA = "f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6"
OBSERVER = "app.smallthingz.control.uiqa.cloud.test"
OLD_SHA = "2fc8d4c993514f9ad04879a3e6c22752b85c75997812d1c027c0d99a726ce3a1"
OLD_BYTES, OBSERVER_UID = 832289, 11522
OLD_RUNNER = "dev.aicore.app.phone.qa.ControlPrivateDisplayRunner"
CERT = "52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654"
TARGET = "app.smallthingz.control.uiqa.cloud"
TARGET_SHA = "f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e"
TARGET_BYTES, TARGET_UID = 34564441, 11519
OBSERVER_SOURCE = "dd3080a48a7a317eb1b7935ba13021ab46a8fe1a"
TARGET_SOURCE = "e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9"
LIBRARY = "e17bec64e38a2d4f1758f993dc1199a57b321a1a"
# Actual 2fc8 manifest has neither root versionCode nor versionCodeMajor.
# A replacement must have the identical two-field representation, not a guessed value.
OLD_VERSION_ATTRIBUTES = (None, None)
# Actual signed files independently rehashed locally; no CLI pin override.
CANDIDATE = dict(
    apk_sha256="a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6",
    apk_bytes=832289,
    audit_sha256="2a981122915728486a4f47af7acddca74e0e27da72b24efcbeca556b63d2d389",
    manifest_sha256="277e501b9c9e0a80c583d9ce7adbb9fb12a1ea871c0aac7193eac1e972bdbe1b",
    signer_sha256="f3c6f9577e26bfca63f89a11e3fddd051755741c80f558f074ee505f297f8f04",
    runner="dev.aicore.app.phone.qa.ControlPhysicalRunner")


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def verified_bytes(path, expected):
    require(path.is_absolute() and ".." not in path.parts and
            not any(p.is_symlink() for p in (path, *path.parents)), "absolute_nonsymlink_file_required")
    with open(path, "rb", opener=lambda p, flags: os.open(p, flags | os.O_NOFOLLOW)) as src:
        before = os.fstat(src.fileno())
        raw = src.read()
        after = os.fstat(src.fileno())
    fields = ("st_dev", "st_ino", "st_size", "st_mtime_ns", "st_ctime_ns", "st_mode")
    require(stat.S_ISREG(before.st_mode) and all(getattr(before, f) == getattr(after, f) for f in fields),
            "input_changed_or_not_regular")
    require(hashlib.sha256(raw).hexdigest() == expected, "input_hash_mismatch:" + path.name)
    return raw


def candidate(audit_dir):
    c = CANDIDATE
    require(isinstance(c, dict), "actual_signed_candidate_audit_pending")
    for key in ("apk_sha256", "audit_sha256", "manifest_sha256", "signer_sha256"):
        require(isinstance(c.get(key), str) and re.fullmatch(r"[0-9a-f]{64}", c[key]), "candidate_binding_incomplete")
    require(type(c.get("apk_bytes")) is int and c["apk_bytes"] > 0 and c["apk_sha256"] != OLD_SHA,
            "new_candidate_identity_required")
    require(isinstance(c.get("runner"), str) and re.fullmatch(r"[A-Za-z0-9_.$]+", c["runner"]), "candidate_runner_pending")
    audit = json.loads(verified_bytes(audit_dir / "signed-observer-audit.json", c["audit_sha256"]))
    require(audit.get("artifact_audit_pass") is True and audit.get("test_only_flag") is False,
            "passing_non_testonly_audit_required")
    expected = dict(package=OBSERVER, target_package=TARGET, runner=c["runner"], certificate_sha256=CERT,
                    source_commit=OBSERVER_SOURCE, target_source_commit=TARGET_SOURCE,
                    library_commit=LIBRARY, manifest_sha256=c["manifest_sha256"],
                    certificate_verification_sha256=c["signer_sha256"])
    require(all(audit.get(k) == v for k, v in expected.items()), "candidate_audit_identity_mismatch")
    require(audit["signed_apk"]["sha256"] == c["apk_sha256"] and audit["signed_apk"]["bytes"] == c["apk_bytes"]
            and audit["target_apk"]["sha256"] == TARGET_SHA and audit["target_apk"]["unchanged"] is True,
            "candidate_or_target_apk_mismatch")
    manifest = verified_bytes(audit_dir / "manifest.txt", c["manifest_sha256"]).decode("utf-8")
    versions = []
    for field in ("versionCode", "versionCodeMajor"):
        values = re.findall(r"^    A: android:" + field + r"\([^\n]+?\)=(.*)$", manifest, re.M)
        require(len(values) <= 1, "ambiguous_manifest_version")
        versions.append(values[0] if values else None)
    require(tuple(versions) == OLD_VERSION_ATTRIBUTES, "same_version_as_2fc8_required")
    signer = verified_bytes(audit_dir / "signer-verification.txt", audit["certificate_verification_sha256"]).decode("utf-8")
    require("Verifies" in signer.splitlines() and "Number of signers: 1" in signer.splitlines() and
            re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", signer) == [CERT], "same_verified_certificate_required")
    return dict(c)


def engines(path):
    raw = verified_bytes(path, ENGINE_SHA)
    result = []
    for name in ("observer_update_engine", "observer_update_target_reader"):
        module = types.ModuleType(name)
        module.__file__ = str(path)
        exec(compile(raw, str(path), "exec"), module.__dict__)
        result.append(module)
    return result


def configure(engine, c):
    engine.QA, engine.APK_SHA, engine.APK_BYTES = OBSERVER, c["apk_sha256"], c["apk_bytes"]
    name = "control-physical-observer-" + c["apk_sha256"][:12] + ".apk"
    engine.HOST_APK = engine.HOST_APK.with_name(name)
    engine.REMOTE_DIR = "/data/local/tmp/control-usb-physical-observer-" + c["apk_sha256"][:12]
    engine.REMOTE_APK = engine.REMOTE_DIR + "/" + name
    engine.INSTALL = ["/system/bin/pm", "install", "-r", "--user", "0", engine.REMOTE_APK]
    engine.LIMITS = dict(engine.LIMITS, physical_qualification="pending; replacement only, no UI/instrumentation execution")
    profile = dict(schema="control-usb-observer-replacement-v1", engine_sha256=ENGINE_SHA, candidate=c,
                   package=OBSERVER, old_sha256=OLD_SHA, old_bytes=OLD_BYTES, observer_uid=OBSERVER_UID,
                   certificate_sha256=CERT, target_sha256=TARGET_SHA, target_uid=TARGET_UID,
                   observer_source_commit=OBSERVER_SOURCE, target_source_commit=TARGET_SOURCE,
                   library_commit=LIBRARY)
    save = engine.save
    engine.save = lambda state, name, value: save(state, name, dict(value, update_profile=profile))
    return profile


def observe(e, reader, adb, state, name):
    sample = e.public_sample(adb)
    sample["target"] = reader.package_identity(adb, TARGET)
    sample["observer"] = e.package_identity(adb, OBSERVER)
    raw = e.checked(adb, ["/system/bin/pm", "list", "instrumentation", TARGET])
    rows = []
    for line in raw.splitlines():
        m = re.fullmatch(r"instrumentation:([A-Za-z0-9_.$]+)/([A-Za-z0-9_.$]+) \(target=([A-Za-z0-9_.$]+)\)", line)
        e.need(m is not None and m[3] == TARGET, "instrumentation_list_unrecognized")
        if m[1] == OBSERVER:
            rows.append(dict(package=m[1], runner=m[2], target=m[3]))
    sample["observer_instrumentation"] = rows
    e.save(state, name, sample)
    return sample


def exact_sample(e, sample, c, updated):
    target, observer = sample["target"], sample["observer"]
    e.need(target["uid"] == TARGET_UID and target["apk"]["sha256"] == TARGET_SHA and
           target["apk"]["bytes"] == TARGET_BYTES, "target_f233_uid11519_required")
    sha, size, runner = (c["apk_sha256"], c["apk_bytes"], c["runner"]) if updated else (OLD_SHA, OLD_BYTES, OLD_RUNNER)
    e.need(observer["uid"] == OBSERVER_UID and observer["apk"]["sha256"] == sha and observer["apk"]["bytes"] == size,
           "exact_installed_observer_required")
    row = [dict(package=OBSERVER, uid=OBSERVER_UID)]
    e.need(sample["qa"]["global_registry"] == "present" and sample["qa"]["0_installed"] == row and
           sample["qa"]["0_including_retained"] == row, "observer_installed_user0_required")
    e.need(sample["observer_instrumentation"] == [dict(package=OBSERVER, runner=runner, target=TARGET)],
           "observer_runner_target_mismatch")
    e.need(sample["production"]["uid"] == 11316, "production_uid_changed")


def comparisons(e, before, after, updated=False):
    result = dict(e.unchanged(before, after), target_public_identity_equal=before["target"] == after["target"],
                  observer_uid_equal=before["observer"]["uid"] == after["observer"]["uid"])
    if not updated:
        result["predecessor_public_identity_equal"] = before["observer"] == after["observer"]
    return result


def execute(e, reader, c, profile, operation, state, adb_factory=None):
    e.no_symlinks(state)
    compat = stage = None
    bindings = {}
    if operation == "check":
        state.mkdir(mode=0o700, parents=False, exist_ok=False)
    e.private_directory(state)
    # Cross-profile/failed receipts hold before this phase reserves the directory.
    for prior in (("check", "stage") if operation == "install" else ("check",) if operation == "stage" else ()):
        receipt, sha = e.load_private(state / (prior + ".final.json"))
        e.need(receipt.get("update_profile") == profile and receipt.get("status") ==
               {"check": "readonly_compatible", "stage": "staged"}[prior], "matching_successful_prior_phase_required")
        bindings[prior + "_receipt_sha256"] = sha
        if prior == "check": compat = receipt
        else: stage = receipt
    e.save(state, operation + ".start.json", dict(operation=operation, outcome="not_dispatched", retry_allowed=False))
    result = dict(operation=operation, status="held", device_mutation_attempted=False,
                  physical_qualification=False, production_ready=False, limits=e.LIMITS, **bindings)
    adb = before = None
    attempted = False
    error = None
    try:
        with e.host_apk(): pass
        adb = (adb_factory or e.Adb)()
        before = observe(e, reader, adb, state, operation + ".before.json")
        exact_sample(e, before, c, False)
        for prior in (compat, stage):
            if prior:
                e.need(prior["device"] == before["device"], "prior_device_or_boot_changed")
        result["device"] = before["device"]
        if operation == "check":
            result["host_apk_verified"] = dict(path=str(e.HOST_APK), sha256=e.APK_SHA, bytes=e.APK_BYTES)
        elif operation == "stage":
            with e.host_apk() as source:
                attempted = True
                e.mutation(state, "stage-mkdir", adb, ["/system/bin/mkdir", "-m", "700", e.REMOTE_DIR])
                e.need(e.checked(adb, ["/system/bin/stat", "-c", "%F:%u:%a", e.REMOTE_DIR]).strip() ==
                       "directory:2000:700", "new_private_directory_required")
                e.save(state, "stage-send.unknown.json", dict(outcome="unknown", remote=e.REMOTE_APK,
                       sha256=e.APK_SHA, bytes=e.APK_BYTES, retry_allowed=False))
                adb.send(source)
                e.save(state, "stage-send.result.json", dict(outcome="sync_okay", sha256=e.APK_SHA, bytes=e.APK_BYTES))
                e.mutation(state, "stage-chmod", adb, ["/system/bin/chmod", "600", e.REMOTE_APK])
                result["artifact"] = e.remote_artifact(adb)
        else:
            result["artifact"] = e.remote_artifact(adb)
            e.need(stage["artifact"] == result["artifact"], "staged_artifact_changed")
            admission = observe(e, reader, adb, state, "install.admission.json")
            exact_sample(e, admission, c, False)
            e.need(all(comparisons(e, before, admission).values()), "dispatch_public_identity_changed")
            attempted = True
            e.mutation(state, "install-pm", adb, e.INSTALL)
            e.need((state / "install-pm.stdout").read_bytes().strip() == b"Success" and
                   not (state / "install-pm.stderr").read_bytes(), "pm_success_missing_or_stderr")
    except (Exception, KeyboardInterrupt) as caught:
        error = caught
        result["error"] = str(caught) if isinstance(caught, e.Hold) else type(caught).__name__
    finally:
        result["device_mutation_attempted"] = attempted
        if adb is not None and before is not None:
            try:
                after = observe(e, reader, adb, state, operation + ".after.json")
                exact_sample(e, after, c, operation == "install")
                result["checks"] = comparisons(e, before, after, operation == "install")
                if error is None and all(result["checks"].values()):
                    result["status"] = {"check": "readonly_compatible", "stage": "staged", "install": "replacement_verified"}[operation]
            except (Exception, KeyboardInterrupt) as caught:
                result["after_error"] = str(caught) if isinstance(caught, e.Hold) else type(caught).__name__
        result["requires_root_reconciliation"] = attempted and result["status"] == "held"
        e.save(state, operation + ".final.json", result)
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("check", "stage", "install"))
    parser.add_argument("--state-dir", type=Path, required=True)
    parser.add_argument("--engine", type=Path, required=True)
    parser.add_argument("--audit-dir", type=Path, required=True)
    args = parser.parse_args(argv)
    mask = os.umask(0o077)
    try:
        c = candidate(args.audit_dir)  # Pending hold precedes engine load/state/network.
        e, reader = engines(args.engine)
        profile = configure(e, c)
        result = execute(e, reader, c, profile, args.operation, args.state_dir)
    except (Exception, KeyboardInterrupt) as error:
        result = dict(status="held", reason=str(error) if isinstance(error, ValueError) else type(error).__name__,
                      retry_allowed=False, physical_qualification=False, production_ready=False)
    finally:
        os.umask(mask)
    print(json.dumps(result, sort_keys=True))
    return 0 if result["status"] in ("readonly_compatible", "staged", "replacement_verified") else 1


if __name__ == "__main__":
    raise SystemExit(main())
