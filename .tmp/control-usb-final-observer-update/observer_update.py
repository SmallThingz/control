#!/usr/bin/env python3
"""Root-operated 9b to 06 observer replacement on unchanged signed bd555.

Private modules reuse the f6 transport, bdd phase engine, and 10197 inactivity
reader. Never launch, stop, clear, grant, retry, or replace the bd555 app.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import time
import types

PROFILE_SHA256 = '1c426a280a99d64f29f3db03663cd9b4d5b1989dec82512c700a73a004063c4c'  # Exact actual signed/audit and distinct fresh proof binding.
SOURCE = "3d8c0c57e83ab33636f6cac4164e55d814f6aa90"
LIBRARY = "e17bec64e38a2d4f1758f993dc1199a57b321a1a"
BUILD_TARGET_SOURCE = "e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9"
BUILD_TARGET_SHA = "f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e"
QA = "app.smallthingz.control.uiqa.cloud"
OBSERVER_PACKAGE = QA + ".test"
OLD = "9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f"
OLD_BYTES, OBSERVER_UID = 832289, 11522
NEW = "06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c"
NEW_BYTES = 836385
TARGET = "903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f"
TARGET_SOURCE = "bd555487b3c746c65006b606fe1dab2ac7197977"
TARGET_LIBRARY = "a0e6cc74e6a5b16e4a4717e614d08aadab02ba88"
TARGET_BYTES, TARGET_UID = 34568537, 11519
RUNNER = "dev.aicore.app.phone.qa.ControlPhysicalRunner"
BASELINE = "eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79"
CERT = "52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654"
MODULES = {
    "engine": "f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6",
    "updater": "bdd16867b46461355e5f3d4fd5c348b1226f49cf022a5d7ecab02b56521ce655",
    "lifecycle": "10197bb97a55c608bade4c76a2e4e6e39998065ab9ad2c99f58a47192160ac90",
    "reader": "6ef7fbb57aef5e5f12dca093005f137ab4c248c79f94f6c5227021c8c8e1dc71",
}
GEOMETRY = dict(content_width_px=1000, content_height_px=1600,
                density_dpi=421, rotation=0, display_id=0)
SCHEMA = "control-usb-composite-observer-final-replacement-v1"


def need(ok, reason):
    if not ok:
        raise ValueError(reason)


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def strict_json(raw):
    def pairs(items):
        result = {}
        for key, value in items:
            need(key not in result, "duplicate_json_key")
            result[key] = value
        return result
    def constant(_):
        raise ValueError("nonfinite_json")
    return json.loads(raw, object_pairs_hook=pairs, parse_constant=constant)


def absolute(path):
    need(path.is_absolute() and ".." not in path.parts and
         not any(p.is_symlink() for p in (path, *path.parents)), "absolute_nonsymlink_path")
    return path


def verified(path, expected):
    absolute(path)
    need(isinstance(expected, str) and re.fullmatch("[0-9a-f]{64}", expected), "bound_hash_required")
    with open(path, "rb", opener=lambda p, flags: os.open(p, flags | os.O_NOFOLLOW)) as src:
        before = os.fstat(src.fileno())
        raw = src.read()
        after = os.fstat(src.fileno())
    fields = ("st_dev", "st_ino", "st_size", "st_mtime_ns", "st_ctime_ns", "st_mode")
    need(stat.S_ISREG(before.st_mode) and
         all(getattr(before, f) == getattr(after, f) for f in fields), "unstable_or_nonregular_input")
    need(sha(raw) == expected, "input_hash_mismatch:" + path.name)
    return raw


def document(descriptor):
    need(isinstance(descriptor, dict) and set(descriptor) == {"path", "sha256"}, "receipt_descriptor")
    return strict_json(verified(Path(descriptor["path"]), descriptor["sha256"]))


def module(path, expected):
    raw = verified(path, expected)
    result = types.ModuleType("composite_observer_owned_" + path.stem)
    result.__file__ = str(path)
    exec(compile(raw, str(path), "exec"), result.__dict__)
    return result


def prepare(path):
    need(isinstance(PROFILE_SHA256, str) and re.fullmatch("[0-9a-f]{64}", PROFILE_SHA256),
         "actual_signed_profile_and_new_observer_proof_pending")
    p = strict_json(verified(path, PROFILE_SHA256))
    expected = dict(schema=SCHEMA, observer_source_commit=SOURCE, observer_library_commit=LIBRARY,
                    observer_build_target_source_commit=BUILD_TARGET_SOURCE,
                    observer_build_target_sha256=BUILD_TARGET_SHA, predecessor_sha256=OLD,
                    target_sha256=TARGET, target_source_commit=TARGET_SOURCE,
                    target_library_commit=TARGET_LIBRARY)
    need(isinstance(p, dict) and set(p) == set(expected) | {"geometry", "candidate", "modules", "receipts"},
         "profile_fields")
    need(all(p.get(k) == v for k, v in expected.items()), "profile_identity")
    need(p["geometry"] == GEOMETRY and all(type(v) is int for v in p["geometry"].values()), "geometry_changed")
    c = p["candidate"]
    need(isinstance(c, dict) and set(c) == {"apk_sha256", "apk_bytes", "host_apk", "runner"}, "candidate_fields")
    need(c["apk_sha256"] == NEW and type(c["apk_bytes"]) is int and c["apk_bytes"] == NEW_BYTES
         and c["runner"] == RUNNER, "exact_06_observer_required")
    absolute(Path(c["host_apk"]))
    need(set(p["modules"]) == set(MODULES), "module_fields")
    for key, expected_sha in MODULES.items():
        desc = p["modules"][key]
        need(set(desc) == {"path", "sha256"} and desc["sha256"] == expected_sha, "module_identity")
        verified(Path(desc["path"]), expected_sha)
    need(set(p["receipts"]) == {"observer_audit", "manifest", "signer", "original_symbols", "binder", "proof_result"},
         "receipt_fields")
    receipts = {k: document(v) for k, v in p["receipts"].items() if k not in ("manifest", "signer")}
    for key, name in (("observer_audit", "signed-observer-audit.json"), ("manifest", "manifest.txt"),
                      ("signer", "signer-verification.txt")):
        desc = p["receipts"][key]
        need(set(desc) == {"path", "sha256"} and Path(desc["path"]).name == name, "audit_filename")
        verified(Path(desc["path"]), desc["sha256"])
    audit_dir = Path(p["receipts"]["observer_audit"]["path"]).parent
    need(all(Path(p["receipts"][k]["path"]).parent == audit_dir for k in ("manifest", "signer")), "audit_directory")
    # Audit the observer against its actual e4/f233 build inputs, never runtime-target relabeling.
    u = module(Path(p["modules"]["updater"]["path"]), MODULES["updater"])
    need(u.TARGET_SHA == BUILD_TARGET_SHA and u.TARGET_SOURCE == BUILD_TARGET_SOURCE
         and u.LIBRARY == LIBRARY and u.OBSERVER == OBSERVER_PACKAGE, "validator_build_provenance")
    u.OLD_SHA, u.OLD_BYTES, u.OLD_RUNNER, u.OBSERVER_SOURCE = OLD, OLD_BYTES, RUNNER, SOURCE
    u.CANDIDATE = dict(apk_sha256=NEW, apk_bytes=NEW_BYTES, runner=RUNNER,
        audit_sha256=p["receipts"]["observer_audit"]["sha256"],
        manifest_sha256=p["receipts"]["manifest"]["sha256"], signer_sha256=p["receipts"]["signer"]["sha256"])
    u.candidate(audit_dir)
    audit = receipts["observer_audit"]
    need(audit.get("geometry") == GEOMETRY and all(type(v) is int for v in audit["geometry"].values())
         and audit.get("debuggable") is False and audit.get("shell_profileable") is False
         and audit.get("zipalign_16k_pass") is True, "observer_release_flags_or_geometry")
    for key in ("original_symbols", "binder", "proof_result"):
        proof = receipts[key]
        need(proof.get("library_commit") == TARGET_LIBRARY
             and proof.get("observer_source_commit") == SOURCE and proof.get("observer_library_commit") == LIBRARY
             and proof["observer"]["sha256"] == NEW and proof["observer"]["bytes"] == NEW_BYTES
             and proof["apps"]["candidate"]["sha256"] == TARGET and proof["apps"]["candidate"]["bytes"] == TARGET_BYTES
             and proof["apps"]["baseline"]["sha256"] == BASELINE, "exact_two_app_identities")
        if key == "proof_result":
            need(proof.get("status") == "ACCEPTED_OFFLINE_TWO_APP_OBSERVER_IDENTITY"
                 and proof.get("target_source_commit") == TARGET_SOURCE, "proof_provenance")
        else:
            need(proof.get("status") == "accepted_offline_artifact_identity"
                 and proof.get("offline_artifact_identity_accepted") is True
                 and proof.get("source_commit") == TARGET_SOURCE, "new_observer_two_app_proof_required")
    binder = receipts["binder"]
    need(binder.get("mapping_identity_and_original_member_signatures") is True
         and binder.get("test_sha256") == NEW and binder.get("candidate_sha256") == TARGET
         and binder.get("baseline_sha256") == BASELINE, "new_observer_binder_required")
    return p


def configure(p, e, u, lifecycle, reader, fresh):
    c = p["candidate"]
    e.QA, e.APK_SHA, e.APK_BYTES, e.SOURCE, e.LIBRARY = OBSERVER_PACKAGE, c["apk_sha256"], c["apk_bytes"], SOURCE, LIBRARY
    e.HOST_APK = Path(c["host_apk"])
    e.REMOTE_DIR = "/data/local/tmp/control-usb-final-composite-observer-" + c["apk_sha256"][:16]
    e.REMOTE_APK = e.REMOTE_DIR + "/control-usb-observer.apk"
    e.INSTALL = ["/system/bin/pm", "install", "-r", "--user", "0", e.REMOTE_APK]
    e.LIMITS = dict(e.LIMITS, physical_qualification="replacement only; no UI, migration or performance acceptance")
    profile = dict(p, binding_sha256=PROFILE_SHA256, wrapper_sha256=sha(Path(__file__).read_bytes()))
    save = e.save
    e.save = lambda state, name, value: save(state, name, dict(value, update_profile=profile))

    def observe(engine, _reader, adb, state, name):
        # 10197 is only a read-only lifecycle reader here. Its APP always stays the exact signed bd555 target.
        lifecycle.APP = TARGET
        saved_qa = engine.QA
        try:
            engine.QA = QA  # f6 package_identity admits only its current exact QA role.
            result = lifecycle.observe(engine, reader, adb.selected)
        finally:
            engine.QA = saved_qa
        sample = dict(result, **result["public"])
        sample["target_inventory"] = sample["qa"]
        sample["qa"] = engine.qa_inventory(adb)  # Observer user0/global registry, not target.
        saved_production = engine.PRODUCTION
        try:
            engine.PRODUCTION = OBSERVER_PACKAGE
            services, _ = engine.filtered_dump(adb,
                ["/system/bin/dumpsys", "activity", "services", OBSERVER_PACKAGE], "services")
            engine.need(not engine.service_sample(services), "observer_services_active")
        finally:
            engine.PRODUCTION = saved_production
        e.save(state, name, sample)
        return sample

    def exact_sample(engine, sample, _candidate, updated):
        target, observer = sample["target"], sample["observer"]
        e.need(target["uid"] == TARGET_UID and target["apk"]["sha256"] == TARGET
               and target["apk"]["bytes"] == TARGET_BYTES, "exact_final_target_uid11519_required")
        expected_sha, size = (NEW, NEW_BYTES) if updated else (OLD, OLD_BYTES)
        e.need(observer["uid"] == OBSERVER_UID and observer["apk"]["sha256"] == expected_sha
               and observer["apk"]["bytes"] == size, "exact_observer_uid11522_required")
        for key, package, uid in (("qa", OBSERVER_PACKAGE, OBSERVER_UID), ("target_inventory", QA, TARGET_UID)):
            row = [dict(package=package, uid=uid)]
            e.need(sample[key]["global_registry"] == "present" and sample[key]["0_installed"] == row
                   and sample[key]["0_including_retained"] == row, "exact_user0_installed_required:" + key)
        e.need(sample["production"]["uid"] == 11316, "production_uid_changed")

    def comparisons(engine, before, after, updated=False):
        checks = dict(e.unchanged(before, after), target_public_identity_equal=before["target"] == after["target"],
                      observer_uid_equal=before["observer"]["uid"] == after["observer"]["uid"])
        checks.update({k + "_equal": before[k] == after[k] for k in ("focus", "ime", "external_activity_sha256")})
        if not updated:
            checks["predecessor_public_identity_equal"] = before["observer"] == after["observer"]
        return checks

    u.observe, u.exact_sample, u.comparisons = observe, exact_sample, comparisons
    request = e.request
    guarded = {"shell,v2,raw:" + e.shlex.join(argv) for argv in
               (e.INSTALL, ["/system/bin/mkdir", "-m", "700", e.REMOTE_DIR],
                ["/system/bin/chmod", "600", e.REMOTE_APK])}

    def guarded_request(sock, service):
        if service in guarded or service == "sync:":
            fresh()  # Last host admission check at the actual ADB service request.
        return request(sock, service)
    e.request = guarded_request
    return profile


def run(args):
    p = prepare(args.profile)  # Pending => no engine import, directory, or device I/O.
    loaded = {k: module(Path(v["path"]), MODULES[k]) for k, v in p["modules"].items()}
    e, u, lifecycle, reader = (loaded[k] for k in ("engine", "updater", "lifecycle", "reader"))
    _admission, admission_sha = e.load_private(args.admission)
    admission = strict_json(verified(args.admission, admission_sha))
    own_sha = sha(Path(__file__).read_bytes())
    need(admission.get("schema") == "control-usb-composite-observer-final-admission-v1" and admission.get("allowed") is True,
         "root_admission_required")
    need(admission.get("operation") == args.operation and admission.get("state_dir") == str(args.state_dir)
         and admission.get("profile_sha256") == PROFILE_SHA256 and admission.get("wrapper_sha256") == own_sha,
         "admission_binding")
    need(admission.get("checks") == dict(exact_signed_observer_audit_and_final_two_app_proof_reviewed=True,
         f1_with_9b_measurement_complete=True,
         inactive_usb_app_and_observer=True, no_conflicting_input_recording_or_instrumentation=True,
         production_and_external_state_reviewed=True)
         and all(v is True for v in admission["checks"].values()), "root_checks_required")
    issued, expires = admission.get("issued_host_wall_ns"), admission.get("not_after_host_wall_ns")
    need(type(issued) is int and type(expires) is int and 0 < expires - issued <= 120_000_000_000,
         "bounded_admission_window")

    def fresh():
        now = time.time_ns()
        need(issued <= now < expires, "admission_expired_or_future")
        need(e.load_private(args.admission)[1] == admission_sha, "admission_changed")
        verified(Path(__file__), own_sha)
        verified(args.profile, PROFILE_SHA256)
        for key, desc in p["modules"].items():
            verified(Path(desc["path"]), MODULES[key])
        for desc in p["receipts"].values():
            verified(Path(desc["path"]), desc["sha256"])

    fresh()
    profile = configure(p, e, u, lifecycle, reader, fresh)
    save = e.save
    e.save = lambda state, name, value: save(state, name, dict(value,
        root_admission=admission, root_admission_sha256=admission_sha))
    observe = u.observe
    def admitted_observe(engine, target_reader, adb, state, name):
        sample = observe(engine, target_reader, adb, state, name)
        e.need(sample["device"] == admission["device"] and sample["focus"] == admission["focus"]
               and sample["ime"] == admission["selected_ime"]
               and sample["external_activity_sha256"] == admission["external_activity_sha256"],
               "fresh_admitted_environment_changed")
        if not name.endswith(".after.json"):
            fresh()
        return sample
    u.observe = admitted_observe
    # Phase engine owns exclusive one-shot receipts and keeps uncertain outcomes.
    result = u.execute(e, reader, p["candidate"], profile, args.operation, args.state_dir)
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("check", "stage", "install"))
    for name in ("profile", "admission", "state-dir"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args(argv)
    mask = os.umask(0o077)
    try:
        result = run(args)
    except (Exception, KeyboardInterrupt) as error:
        result = dict(status="held", reason=str(error), retry_allowed=False,
                      physical_qualification=False, production_ready=False)
    finally:
        os.umask(mask)
    print(json.dumps(result, sort_keys=True))
    return 0 if result["status"] in ("readonly_compatible", "staged", "replacement_verified") else 1


if __name__ == "__main__":
    raise SystemExit(main())
