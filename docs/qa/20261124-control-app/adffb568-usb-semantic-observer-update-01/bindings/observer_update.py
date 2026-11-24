#!/usr/bin/env python3
"""Exact adff observer update over installed a78; root alone may operate a device.

The source-reviewed bdd updater and f6 transport remain byte-unchanged. No CLI
artifact overrides: PROFILE_SHA256 stays None until actual signed/proof receipts
are reviewed. Pending binding holds before loading the updater or touching state.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import types

UPDATER_SHA = "bdd16867b46461355e5f3d4fd5c348b1226f49cf022a5d7ecab02b56521ce655"
PROFILE_SHA256 = "f29d3da4b488a53a356811247bd2c25e6198e74ba84022e688140831753508ae"
SOURCE = "adffb568dc02518e9e5538bf7fd04a9063756d4e"
PERF_SOURCE_SHA = "3d46e187977a15039999dec942a086839ec2e47f38a74f42687a6a216ffd3524"
PREDECESSOR = "a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6"
BASELINE = "eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79"
RUNNER = "dev.aicore.app.phone.qa.ControlPhysicalRunner"
SCHEMA = "control-usb-batched-observer-update-binding-v1"
GEOMETRY = dict(content_width_px=1000, content_height_px=1600,
                density_dpi=421, rotation=0, display_id=0)


def need(ok, reason):
    if not ok:
        raise ValueError(reason)


def strict_json(raw):
    def pairs(items):
        result = {}
        for key, value in items:
            need(key not in result, "duplicate_json_key")
            result[key] = value
        return result
    def constant(_value):
        raise ValueError("nonfinite_json")
    return json.loads(raw, object_pairs_hook=pairs, parse_constant=constant)


def absolute(path):
    need(path.is_absolute() and ".." not in path.parts
         and not any(p.is_symlink() for p in (path, *path.parents)),
         "absolute_nonsymlink_path_required")
    return path


def updater(path):
    raw = absolute(path).read_bytes()
    need(hashlib.sha256(raw).hexdigest() == UPDATER_SHA, "updater_source_hash")
    module = types.ModuleType("batch_observer_update_owned")
    module.__file__ = str(path)
    exec(compile(raw, str(path), "exec"), module.__dict__)
    return module


def bound_document(u, descriptor):
    need(isinstance(descriptor, dict) and set(descriptor) == {"path", "sha256"},
         "proof_descriptor")
    need(isinstance(descriptor["sha256"], str)
         and re.fullmatch("[0-9a-f]{64}", descriptor["sha256"]), "proof_hash")
    return strict_json(u.verified_bytes(Path(descriptor["path"]), descriptor["sha256"]))


def prepare(updater_path, profile_path, audit_dir):
    need(isinstance(PROFILE_SHA256, str) and re.fullmatch("[0-9a-f]{64}", PROFILE_SHA256),
         "actual_signed_profile_and_proof_pending")
    u = updater(updater_path)
    binding = strict_json(u.verified_bytes(profile_path, PROFILE_SHA256))
    need(isinstance(binding, dict) and set(binding) == {
        "schema", "observer_source_commit", "reviewed_perf_source_sha256",
        "predecessor_sha256", "target_sha256", "target_source_commit",
        "library_commit", "host_apk", "candidate", "proofs"}, "binding_fields")
    expected = dict(schema=SCHEMA, observer_source_commit=SOURCE,
                    reviewed_perf_source_sha256=PERF_SOURCE_SHA,
                    predecessor_sha256=PREDECESSOR, target_sha256=u.TARGET_SHA,
                    target_source_commit=u.TARGET_SOURCE, library_commit=u.LIBRARY)
    need(all(binding.get(k) == v for k, v in expected.items()), "binding_identity")
    c = binding["candidate"]
    need(isinstance(c, dict) and set(c) == {
        "apk_sha256", "apk_bytes", "audit_sha256", "manifest_sha256",
        "signer_sha256", "runner"} and c["runner"] == RUNNER, "exact_candidate_required")
    host_apk = absolute(Path(binding["host_apk"]))
    # These are private module constants, not edits to the old updater or engine.
    u.OLD_SHA, u.OLD_BYTES, u.OLD_RUNNER = PREDECESSOR, 832289, RUNNER
    u.OBSERVER_SOURCE, u.CANDIDATE = SOURCE, dict(c)
    c = u.candidate(audit_dir)
    audit = strict_json(u.verified_bytes(audit_dir / "signed-observer-audit.json", c["audit_sha256"]))
    need(json.dumps(audit.get("geometry"), sort_keys=True, allow_nan=False)
         == json.dumps(GEOMETRY, sort_keys=True), "exact_physical_geometry")
    need(audit.get("debuggable") is False and audit.get("shell_profileable") is False
         and audit.get("zipalign_16k_pass") is True, "audited_release_flags")
    need(isinstance(binding["proofs"], dict)
         and set(binding["proofs"]) == {"original_symbols", "binder"}, "two_app_proofs_required")
    for key, descriptor in binding["proofs"].items():
        proof = bound_document(u, descriptor)
        need(proof.get("status") == "accepted_offline_artifact_identity"
             and proof.get("offline_artifact_identity_accepted") is True
             and proof["source_commit"] == u.TARGET_SOURCE
             and proof["observer"]["sha256"] == c["apk_sha256"]
             and proof["apps"]["candidate"]["sha256"] == u.TARGET_SHA
             and proof["apps"]["baseline"]["sha256"] == BASELINE, "exact_two_app_proof")
        if key == "binder":
            need(proof.get("mapping_identity_and_original_member_signatures") is True
                 and proof["test_sha256"] == c["apk_sha256"]
                 and proof["candidate_sha256"] == u.TARGET_SHA
                 and proof["baseline_sha256"] == BASELINE, "exact_binder_proof")
    return u, c, binding, host_apk


def configure(u, engine, c, binding, host_apk):
    profile = u.configure(engine, c)
    engine.HOST_APK = host_apk
    # configure's save closure retains this same dictionary, binding every phase.
    profile.update(schema="control-usb-batched-observer-replacement-v1",
                   binding_sha256=PROFILE_SHA256, updater_sha256=UPDATER_SHA,
                   wrapper_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
                   reviewed_perf_source_sha256=PERF_SOURCE_SHA,
                   predecessor_runner=RUNNER, host_apk=str(host_apk),
                   proof_receipts=binding["proofs"])
    return profile


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("check", "stage", "install"))
    for name in ("updater", "engine", "profile", "audit-dir", "state-dir"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args(argv)
    mask = os.umask(0o077)
    try:
        u, c, binding, host_apk = prepare(args.updater, args.profile, args.audit_dir)
        e, reader = u.engines(args.engine)
        profile = configure(u, e, c, binding, host_apk)
        result = u.execute(e, reader, c, profile, args.operation, args.state_dir)
    except (Exception, KeyboardInterrupt) as error:
        result = dict(status="held", reason=str(error) if isinstance(error, ValueError)
                      else type(error).__name__, retry_allowed=False,
                      physical_qualification=False, production_ready=False)
    finally:
        os.umask(mask)
    print(json.dumps(result, sort_keys=True))
    return 0 if result["status"] in ("readonly_compatible", "staged", "replacement_verified") else 1


if __name__ == "__main__":
    raise SystemExit(main())
