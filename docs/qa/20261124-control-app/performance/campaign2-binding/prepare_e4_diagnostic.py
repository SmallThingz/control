#!/usr/bin/env python3
"""File-only preparation of one e4/f233 diagnostic; never runs or admits it."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import types

HERE = Path(__file__).resolve().parent
ROOT_SHA = "e362e55762d065c4876ad6047c232b71106f2d5b0302753508f1abb71c361694"
ADAPTER_SHA = "f07dfda6c5a4a8818d23d78dd5f72c4a27df266fef8dfcfcdd7451e4aecdadad"
HELPER_SHA = "3a9b37d638a264ad6885de085af092ab3d44b8a0e8ed72ad1729aa64224a98a7"
NAMESPACE = ".tmp/control-frame-correlation-e4-f233"
ATTEMPT = "diagnostic-frame-e4-f233-01"
PROOF = {
    "identity": {
        "path": ".tmp/control-final-e4/original-symbol-review-v8.json",
        "sha256": "9237d51f4e7c1baceca9a4d18556bac18bd717d91066f48d6efee269db938b81",
    },
    "binder": {
        "path": ".tmp/control-final-e4/original-symbol-review-v8-binder.json",
        "sha256": "9c83102aed341c347d9b85b62700c02859ae87d5a23794a79c4f2895dba46541",
    },
}


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def verified_module(name, expected):
    path = HERE / (name + ".py")
    raw = path.read_bytes()
    if digest(raw) != expected:
        raise ValueError(name + "_hash_mismatch")
    module = types.ModuleType("diagnostic_preparation_" + name)
    module.__file__ = str(path)
    exec(compile(raw, str(path), "exec"), module.__dict__)
    return module


def encode(value):
    return (json.dumps(value, indent=2, allow_nan=False) + "\n").encode()


def prepare(args):
    rw = verified_module("root_wrapper", ROOT_SHA)
    adapter = verified_module("run_interface", ADAPTER_SHA)
    rw.require(re.fullmatch(r"diagnostic-frame-e4-f233-[A-Za-z0-9_-]+", args.attempt_id),
               "separate_e4_diagnostic_id_required")
    # Preparation also runs in the unprivileged cloud checkout. Device ownership
    # checks remain in the unchanged root-only loader; bind the supplied bytes here.
    fixture_raw = rw.no_symlinks(args.fixture).read_bytes()
    rw.require(len(fixture_raw) <= 8 * 1024 * 1024
               and digest(fixture_raw) == args.fixture_sha256, "file_hash_mismatch")
    fixture = rw.strict_json(fixture_raw)
    destination = rw.no_symlinks(args.output_dir)
    rw.require(not destination.exists(), "output_already_exists")
    rw.require(destination.parent.is_dir(), "output_parent_required")
    item = dict(planned_attempt_id=args.attempt_id, planned_sequence=0, pair_index=0,
                mode="perf-active", role="candidate", executed=False,
                requires_root_wrapper=True,
                raw_transcript_path=NAMESPACE + "/raw/" + args.attempt_id + ".txt")
    candidate = rw.APP_IDENTITIES["candidate"]
    parameters = dict(controlqa_mode="perf-active", controlqa_contract="control-physical-perf-v2",
                      controlqa_geometry=args.geometry, controlqa_app_sha256=candidate[0],
                      controlqa_test_sha256=rw.OBSERVER_SHA, controlqa_source_revision=candidate[1],
                      controlqa_library_revision=candidate[2], disableAnalytics="true")
    parameters["class"] = adapter.SELECTION
    launch = dict(reference=dict(path=str(args.fixture), sha256=args.fixture_sha256),
                  helper=dict(path=args.device_helper_path, sha256=HELPER_SHA),
                  device_helper_path=args.device_helper_path)
    interface = adapter.make_interface(item, parameters, launch, fixture, secrets.token_hex(16),
                                       adapter.WINDOW_V8)
    interface_raw = encode(interface)
    interface_sha = digest(interface_raw)
    item["root_wrapper_run"] = dict(path=str(destination / "interface.json"), sha256=interface_sha)
    plan = dict(schema="control-perf-planned-invocations-v1", diagnostic_only=True,
                campaign_acceptance=False, invocations=[item],
                root_wrapper_adapter=dict(path=str(HERE / "run_interface.py"), sha256=ADAPTER_SHA),
                offline_artifact_proof=PROOF)
    plan_raw = encode(plan)
    plan_sha = digest(plan_raw)
    qualification = dict(schema="control-frame-diagnostic-qualification-v1", status="pending",
                         scope="owned_qa_window", app_sha256=candidate[0], source_revision=candidate[1],
                         library_revision=candidate[2], observer_sha256=rw.OBSERVER_SHA,
                         plan_sha256=plan_sha, interface_sha256=interface_sha,
                         fixture_sha256=args.fixture_sha256, geometry=args.geometry,
                         qa_uid=None, boot_id=None,
                         checks={k: dict(passed=None, evidence=dict(path=None, sha256=None))
                                 for k in ("onboarding", "geometry", "ime")})
    admission = dict(schema="control-perf-root-admission-v1", authorized=None,
                     plan_sha256=plan_sha, interface_sha256=interface_sha,
                     adapter_sha256=ADAPTER_SHA, qa_recovery_sha256=rw.QA_SHA,
                     observer_sha256=rw.OBSERVER_SHA, fixture_sha256=args.fixture_sha256,
                     rotation=interface["floating_reference"]["rotation"],
                     boot_id=None, foreground_component=None,
                     not_before_wall_ms=None, expires_wall_ms=None)
    receipt = dict(schema="control-frame-diagnostic-preparation-v1", status="prepared_pending_physical",
                   device_executed=False, campaign_acceptance=False,
                   planned_attempt_id=args.attempt_id, raw_transcript_path=item["raw_transcript_path"],
                   root_wrapper_sha256=ROOT_SHA, adapter_sha256=ADAPTER_SHA,
                   generator_sha256=digest(Path(__file__).read_bytes()),
                   plan_sha256=plan_sha, interface_sha256=interface_sha,
                   fixture_sha256=args.fixture_sha256, geometry=args.geometry,
                   offline_artifact_proof=PROOF)
    files = {"interface.json": interface_raw, "plan.json": plan_raw,
             "qualification.pending.json": encode(qualification),
             "admission.pending.json": encode(admission), "preparation.json": encode(receipt)}
    # No device operations. All validation precedes writes; retain any partial output.
    previous = os.umask(0o077)
    try:
        destination.mkdir(mode=0o700)
        for name, raw in files.items():
            with (destination / name).open("xb") as stream:
                stream.write(raw)
    finally:
        os.umask(previous)
    return receipt


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fixture", type=Path, required=True)
    parser.add_argument("--fixture-sha256", required=True)
    parser.add_argument("--geometry", choices=("1220x1952@0", "1220x1830@1", "1220x1830@3"), required=True)
    parser.add_argument("--device-helper-path", required=True)
    parser.add_argument("--attempt-id", default=ATTEMPT)
    parser.add_argument("--output-dir", type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        receipt = prepare(args)
    except Exception as error:
        parser.exit(1, type(error).__name__ + ": " + str(error) + "\n")
    print(json.dumps(receipt, separators=(",", ":")))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
