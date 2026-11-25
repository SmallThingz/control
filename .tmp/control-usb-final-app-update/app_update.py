#!/usr/bin/env python3
"""Root-operated F1 to bd555 APP replacement, preserving installed 9b.
Pending profile binding prohibits all I/O. Combined-candidate preparation only.

Private modules reuse the f6 transport, bdd phase engine, and 10197 inactivity
reader. Never launch, stop, clear, grant, retry, or replace the observer.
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

PROFILE_SHA256 = '6aeede362dd4ff7d6882d6238d179377fdbbf1d6377ca391ecd2c30571b71b36'  # Exact actual signed/audit and distinct fresh proof binding.
SOURCE = "bd555487b3c746c65006b606fe1dab2ac7197977"
LIBRARY = "a0e6cc74e6a5b16e4a4717e614d08aadab02ba88"
QA = "app.smallthingz.control.uiqa.cloud"
OLD = "e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53"
OLD_BYTES, UID = 34564441, 11519
OBSERVER = "9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f"
OBSERVER_SOURCE = "adffb568dc02518e9e5538bf7fd04a9063756d4e"
OBSERVER_LIBRARY = "e17bec64e38a2d4f1758f993dc1199a57b321a1a"
OBSERVER_BYTES, OBSERVER_UID = 832289, 11522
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
SCHEMA = "control-usb-final-app-replacement-v1"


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
    result = types.ModuleType("f1_owned_" + path.stem)
    result.__file__ = str(path)
    exec(compile(raw, str(path), "exec"), result.__dict__)
    return result


def prepare(path):
    need(isinstance(PROFILE_SHA256, str) and re.fullmatch("[0-9a-f]{64}", PROFILE_SHA256),
         "actual_signed_profile_and_new_target_proof_pending")
    p = strict_json(verified(path, PROFILE_SHA256))
    need(set(p) == {"schema", "source_commit", "library_commit", "predecessor_sha256",
                   "observer_sha256", "observer_source_commit", "observer_library_commit",
                   "geometry", "candidate", "modules", "receipts"}, "profile_fields")
    expected = dict(schema=SCHEMA, source_commit=SOURCE, library_commit=LIBRARY,
                    predecessor_sha256=OLD, observer_sha256=OBSERVER,
                    observer_source_commit=OBSERVER_SOURCE, observer_library_commit=OBSERVER_LIBRARY)
    need(all(p.get(k) == v for k, v in expected.items()), "profile_identity")
    need(p["geometry"] == GEOMETRY and all(type(v) is int for v in p["geometry"].values()), "geometry_changed")
    c = p["candidate"]
    need(isinstance(c, dict) and set(c) == {"apk_sha256", "apk_bytes", "host_apk"}, "candidate_pending")
    need(isinstance(c["apk_sha256"], str) and re.fullmatch("[0-9a-f]{64}", c["apk_sha256"])
         and c["apk_sha256"] not in (OLD, OBSERVER, BASELINE)
         and type(c["apk_bytes"]) is int and c["apk_bytes"] > 0, "new_candidate_required")
    absolute(Path(c["host_apk"]))
    need(set(p["modules"]) == set(MODULES), "module_fields")
    for key, expected_sha in MODULES.items():
        desc = p["modules"][key]
        need(set(desc) == {"path", "sha256"} and desc["sha256"] == expected_sha, "module_identity")
        verified(Path(desc["path"]), expected_sha)
    need(set(p["receipts"]) == {"signing", "app_audit", "original_symbols", "binder", "proof_result"}, "receipt_fields")
    receipts = {k: document(v) for k, v in p["receipts"].items()}
    signing = receipts["signing"]
    fields = dict(source_revision=SOURCE, library_revision=LIBRARY,
                  signed_sha256=c["apk_sha256"], signed_bytes=c["apk_bytes"], certificate_sha256=CERT)
    need(all(signing.get(k) == v for k, v in fields.items())
         and signing.get("unsigned_payload_entries_unchanged") is True
         and signing.get("zipalign_16k_pass") is True, "signed_candidate_identity")
    need(isinstance(signing.get("unsigned_sha256"), str)
         and re.fullmatch("[0-9a-f]{64}", signing["unsigned_sha256"]), "raw_identity_required")
    audit = receipts["app_audit"]
    need(audit.get("result") == "pass" and audit.get("mode") == "preview"
         and len(audit.get("apks", [])) == 1, "app_audit_pass_required")
    app = audit["apks"][0]
    fields = dict(sha256=c["apk_sha256"], bytes=c["apk_bytes"], package=QA,
                  certificate_sha256=CERT, version_code=36, version_name="0.1.0-uiqa.cloud")
    need(all(app.get(k) == v for k, v in fields.items()) and app.get("debuggable") is False
         and app.get("test_only") is False and app.get("shell_profileable") is True
         and app.get("bootstrap_credential_assets") == [], "app_packaging_or_certificate")
    for key in ("original_symbols", "binder"):
        proof = receipts[key]
        need(proof.get("status") == "accepted_offline_artifact_identity"
             and proof.get("offline_artifact_identity_accepted") is True
             and proof.get("source_commit") == SOURCE and proof["observer"]["sha256"] == OBSERVER
             and proof["apps"]["candidate"]["sha256"] == c["apk_sha256"]
             and proof["apps"]["baseline"]["sha256"] == BASELINE, "new_target_two_app_proof_required")
    binder = receipts["binder"]
    need(binder.get("mapping_identity_and_original_member_signatures") is True
         and binder.get("test_sha256") == OBSERVER and binder.get("candidate_sha256") == c["apk_sha256"]
         and binder.get("baseline_sha256") == BASELINE, "new_target_binder_required")
    proof = receipts["proof_result"]
    need(proof.get("status") == "ACCEPTED_OFFLINE_TWO_APP_OBSERVER_IDENTITY"
         and proof.get("target_source_commit") == SOURCE and proof.get("library_commit") == LIBRARY
         and proof.get("observer_source_commit") == OBSERVER_SOURCE
         and proof["observer"]["sha256"] == OBSERVER
         and proof["apps"]["candidate"]["sha256"] == c["apk_sha256"]
         and proof["apps"]["baseline"]["sha256"] == BASELINE, "proof_provenance")
    return p


def configure(p, e, u, lifecycle, reader, fresh):
    c = p["candidate"]
    e.QA, e.APK_SHA, e.APK_BYTES, e.SOURCE, e.LIBRARY = QA, c["apk_sha256"], c["apk_bytes"], SOURCE, LIBRARY
    e.HOST_APK = Path(c["host_apk"])
    e.REMOTE_DIR = "/data/local/tmp/control-usb-final-app-" + c["apk_sha256"][:16]
    e.REMOTE_APK = e.REMOTE_DIR + "/control-uiqa.apk"
    e.INSTALL = ["/system/bin/pm", "install", "-r", "--user", "0", e.REMOTE_APK]
    e.LIMITS = dict(e.LIMITS, physical_qualification="replacement only; no UI, migration or performance acceptance")
    profile = dict(p, binding_sha256=PROFILE_SHA256, wrapper_sha256=sha(Path(__file__).read_bytes()))
    save = e.save
    e.save = lambda state, name, value: save(state, name, dict(value, update_profile=profile))

    def observe(engine, _reader, adb, state, name):
        # Reuse ONLY the pinned reader, never its instrumentation/launch driver.
        lifecycle.APP = c["apk_sha256"] if name == "install.after.json" else OLD
        result = lifecycle.observe(engine, reader, adb.selected)
        sample = dict(result, **result["public"])
        e.save(state, name, sample)
        return sample

    def exact_sample(engine, sample, _candidate, updated):
        target, observer = sample["target"], sample["observer"]
        expected_sha, size = (c["apk_sha256"], c["apk_bytes"]) if updated else (OLD, OLD_BYTES)
        e.need(target["uid"] == UID and target["apk"]["sha256"] == expected_sha
               and target["apk"]["bytes"] == size, "exact_app_uid11519_required")
        e.need(observer["uid"] == OBSERVER_UID and observer["apk"]["sha256"] == OBSERVER
               and observer["apk"]["bytes"] == OBSERVER_BYTES, "observer_9b_uid11522_required")
        row = [dict(package=QA, uid=UID)]
        e.need(sample["qa"]["global_registry"] == "present" and sample["qa"]["0_installed"] == row
               and sample["qa"]["0_including_retained"] == row, "app_user0_installed_required")
        e.need(sample["production"]["uid"] == 11316, "production_uid_changed")

    def comparisons(engine, before, after, updated=False):
        checks = dict(e.unchanged(before, after), observer_public_identity_equal=before["observer"] == after["observer"],
                      app_uid_equal=before["target"]["uid"] == after["target"]["uid"])
        checks.update({k + "_equal": before[k] == after[k] for k in ("focus", "ime", "external_activity_sha256")})
        if not updated:
            checks["predecessor_public_identity_equal"] = before["target"] == after["target"]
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
    need(admission.get("schema") == "control-usb-final-app-admission-v1" and admission.get("allowed") is True,
         "root_admission_required")
    need(admission.get("operation") == args.operation and admission.get("state_dir") == str(args.state_dir)
         and admission.get("profile_sha256") == PROFILE_SHA256 and admission.get("wrapper_sha256") == own_sha,
         "admission_binding")
    need(admission.get("checks") == dict(exact_signed_audit_and_new_target_proof_reviewed=True,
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
