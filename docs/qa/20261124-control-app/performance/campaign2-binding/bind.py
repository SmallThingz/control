#!/usr/bin/env python3
"""Bind campaign2's existing plan to reviewed artifacts; never run a build/device.

Outputs are exclusive-create, remain pending root start review, and do not change
measurement gates or authorize collection. Inputs and APKs stay in place.
"""
import argparse
import copy
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import secrets

import run_interface

V7_APK_SHA256 = "2176278ef6f70b31a291cde4fc09e2c5439da5aae2b904548be32d6772307796"
V7_SOURCE = "7bab758f27b391598d775cc8bee8c25c12b58bca"
V7_RUNNER_SHA256 = "efa4274b935080281408ee86442eee1e02da8acd8b939a81e79fab9af08ef68f"
V8_RUNNER_SHA256 = "e0f87f2d34b904ed651ff7e610b23601449895fe43841bb5a39e2ed3e0019366"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def read(path):
    def pairs(items):
        result = {}
        for key, value in items:
            require(key not in result, "duplicate JSON key: " + key)
            result[key] = value
        return result
    return json.loads(path.read_text(), object_pairs_hook=pairs)


def located(root, relative):
    require(isinstance(relative, str) and relative, "missing artifact/output path")
    path = Path(relative)
    require(not path.is_absolute() and ".." not in path.parts, "path must be below evidence root")
    current = root
    for part in path.parts:
        current = current / part
        require(not current.is_symlink(), "symlink evidence/output: " + relative)
    return current


def artifact(root, spec):
    require(isinstance(spec, dict), "missing artifact binding")
    expected = spec.get("sha256")
    require(isinstance(expected, str) and re.fullmatch(r"[0-9a-f]{64}", expected),
            "missing/invalid artifact SHA-256: " + str(spec.get("path")))
    path = located(root, spec.get("path"))
    require(path.is_file() and digest(path) == expected, "missing/changed artifact: " + str(path))
    return path


def reference(root, path):
    return {"path": str(path.relative_to(root)), "sha256": digest(path)}


def write(root, directory, name, value):
    path = directory / name
    with path.open("x") as stream:
        stream.write(json.dumps(value, indent=2) + "\n")
    return reference(root, path)


def selection(argv):
    require(argv[:4] == ["am", "instrument", "-w", "-r"], "unexpected instrumentation prefix")
    body = argv[4:-1]
    require(len(body) % 3 == 0, "invalid instrumentation arguments")
    values = {}
    for index in range(0, len(body), 3):
        flag, key, value = body[index:index + 3]
        require(flag == "-e" and key not in values, "duplicate/invalid instrumentation argument")
        values[key] = value
    return values


def bind(root, inputs, output):
    root = root.resolve()
    destination = located(root, output)
    require(not destination.exists(), "output already exists; preserve it and use a new path")
    original = read(artifact(root, inputs["prepared_campaign"]))
    require(original["campaign_id"] == "control-b264-physical-replacement-01"
            and original["attempts"] == [], "expected unstarted replacement-01 preparation")
    declaration = read(artifact(root, original["replacement_declaration"]))
    plan = read(artifact(root, original["planned_invocations"]))
    for key in ("pre_capture_registration", "pre_capture_binding", "predecessor_observed_manifest"):
        artifact(root, original[key])
    require(declaration["protocol"] == original["protocol"], "prepared protocol changed")
    for spec in original["protocol"].values():
        artifact(root, spec)
    for spec in inputs["strict_gate_documents"].values():
        artifact(root, spec)
    predecessor = read(artifact(root, inputs["final_predecessor"]["campaign"]))
    artifact(root, inputs["final_predecessor"]["archive_manifest"])
    require(len(predecessor["attempts"]) == 2 and all(a["failures"] for a in predecessor["attempts"]),
            "expected both failed predecessor attempts, including diagnostic continuation")

    observer = inputs["observer"]
    for key in ("apk", "source_inventory", "build_result", "signer_verification"):
        artifact(root, observer[key])
    inventory = read(artifact(root, observer["source_inventory"]))
    build = read(artifact(root, observer["build_result"]))
    require(inventory["revision"] == observer["source_revision"]
            and build["exit_code"] == 0 and build["source_unchanged"] is True,
            "observer source/build identity mismatch")
    for key, spec in inputs["observer_protocol_sources"].items():
        path = artifact(root, spec)
        require(inventory["files"].get(str(path.relative_to(root))) == spec["sha256"],
                "observer inventory does not bind " + key)
    require(inputs["observer_protocol_sources"]["collector_source"]["sha256"]
            == original["protocol"]["collector_source"]["sha256"], "collector protocol changed")
    window_contract = inputs.get("floating_window_contract", run_interface.WINDOW)
    require(window_contract in (run_interface.WINDOW, run_interface.WINDOW_V8), "unsupported observer window contract")
    generation = "v8" if window_contract == run_interface.WINDOW_V8 else "v7"
    transition = inputs.get("observer_transition")
    if generation == "v8":
        require(isinstance(transition, dict), "v8 requires prospective observer-transition declaration")
        artifact(root, transition["declaration"])
        prior = transition["previous_observer"]
        require(prior["source_revision"] == V7_SOURCE and prior["apk"]["sha256"] == V7_APK_SHA256,
                "v8 transition must retain frozen v7 identity")
        for key in ("apk", "source_inventory", "build_result", "signer_verification"):
            artifact(root, prior[key])
        prior_inventory = read(artifact(root, prior["source_inventory"]))
        runner = "app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPhysicalRunner.java"
        require(prior_inventory["revision"] == V7_SOURCE and prior_inventory["files"][runner] == V7_RUNNER_SHA256,
                "archived v7 runner source mismatch")
        require(V8_RUNNER_SHA256 is not None
                and inputs["observer_protocol_sources"]["physical_runner_source"]["sha256"] == V8_RUNNER_SHA256
                and inventory["files"].get(runner) == V8_RUNNER_SHA256,
                "v8 requires reviewed expanded-profile runner in compiled source inventory")
        require(observer["apk"]["sha256"] != V7_APK_SHA256, "v7 APK cannot be relabeled as v8")

    geometry = inputs["intended_geometry"]
    require(isinstance(geometry, str) and re.fullmatch(r"[1-9][0-9]{0,4}x[1-9][0-9]{0,4}@[0-3]", geometry),
            "fresh observed intended geometry is required")
    artifact(root, inputs["geometry_evidence"])
    launch = inputs["floating_launch"]
    artifact(root, launch["helper"])
    fixture = read(artifact(root, launch["reference"]))
    builds = {}
    for role in ("baseline", "candidate"):
        item = inputs[role]
        for key in ("app", "provenance", "abi_check"):
            artifact(root, item[key])
        for key in ("source_revision", "library_revision"):
            require(isinstance(item[key], str) and re.fullmatch(r"[0-9a-f]{40}", item[key]) is not None,
                    "missing/invalid " + role + " " + key)
        if role == "baseline":
            require(item["app"]["sha256"] == original["builds"][role]["controlqa_app_sha256"]
                    and item["source_revision"] == original["builds"][role]["controlqa_source_revision"]
                    and item["library_revision"] == original["builds"][role]["controlqa_library_revision"],
                    "baseline changed from preregistration")
        abi = read(artifact(root, item["abi_check"]))
        require(abi["app_sha256"] == item["app"]["sha256"]
                and abi["test_sha256"] == observer["apk"]["sha256"] and abi["passed"] is True
                and all(abi[k] == [] for k in ("missing_types", "missing_methods", "missing_fields")),
                role + " requires an exact common-observer ABI check")
        builds[role] = dict(controlqa_app_sha256=item["app"]["sha256"],
                            controlqa_test_sha256=observer["apk"]["sha256"],
                            controlqa_source_revision=item["source_revision"],
                            controlqa_library_revision=item["library_revision"])
    symbols = read(artifact(root, inputs["original_symbol_review"]))
    require(symbols["test_sha256"] == observer["apk"]["sha256"]
            and symbols["baseline_sha256"] == builds["baseline"]["controlqa_app_sha256"]
            and symbols["candidate_sha256"] == builds["candidate"]["controlqa_app_sha256"]
            and symbols["mapping_identity_and_original_member_signatures"] is True,
            "original-symbol review must cover both exact app/observer pairings")

    slots = [("perf-active", pair, role) for pair in range(5)
             for role in (("baseline", "candidate") if pair % 2 == 0 else ("candidate", "baseline"))]
    slots += [("perf-record", 0, "baseline"), ("perf-record", 0, "candidate")]
    require(len(plan["invocations"]) == len(slots), "planned slot count changed")
    updated = copy.deepcopy(plan)
    interfaces, nonces = [], set()
    for sequence, (item, expected) in enumerate(zip(updated["invocations"], slots)):
        require((item["mode"], item["pair_index"], item["role"]) == expected
                and item["planned_sequence"] == sequence and item["executed"] is False,
                "preregistered order/attempt status changed")
        require(not located(root, item["raw_transcript_path"]).exists(), "planned transcript already exists")
        parameters = selection(item["android_shell_argv"])
        role = item["role"]
        require(parameters == {
            "class": "dev.aicore.app.phone.qa.ControlPhysicalPerfTest",
            "controlqa_mode": item["mode"], "controlqa_contract": "control-physical-perf-v1",
            **{k: v for k, v in original["builds"][role].items() if k.startswith("controlqa_")},
            "disableAnalytics": "true",
        }, "original selection differs from frozen plan")
        require(item["android_shell_argv"][-1] ==
                "app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPhysicalRunner",
                "unexpected runner")
        parameters.update(builds[role], controlqa_contract="control-physical-perf-v2", controlqa_geometry=geometry)
        nonce = secrets.token_hex(16)
        require(nonce not in nonces, "fresh nonce collision; no output written")
        nonces.add(nonce)
        interfaces.append(run_interface.make_interface(item, parameters, launch, fixture, nonce, window_contract))
        # An instrumentation-only command is not a runnable external-floating invocation.
        item.pop("android_shell_argv")
        item.pop("android_shell_command", None)
        item["requires_root_wrapper"] = True

    # All validation precedes the first write. Preserve partial output on I/O failure.
    destination.mkdir(parents=True, exist_ok=False)
    recorded = datetime.now(timezone.utc).isoformat()
    frozen = {}
    for category in ("observer_protocol_sources", "strict_gate_documents"):
        frozen[category] = {}
        for index, (key, spec) in enumerate(inputs[category].items()):
            data = artifact(root, spec).read_bytes()
            require(hashlib.sha256(data).hexdigest() == spec["sha256"], "source changed during binding")
            path = destination / f"{category}-{index}-{Path(spec['path']).name}"
            with path.open("xb") as stream:
                stream.write(data)
            frozen[category][key] = {**reference(root, path), "original_path": spec["path"]}
    input_ref = write(root, destination, "binding-input.json", inputs)
    adapter = destination / "run_interface.py"
    with adapter.open("xb") as stream:
        stream.write(Path(run_interface.__file__).read_bytes())
    adapter_ref = reference(root, adapter)
    for item, interface in zip(updated["invocations"], interfaces):
        item["root_wrapper_run"] = write(root, destination, f"run-{item['planned_sequence']:02d}.json", interface)
    updated.update(recorded_utc=recorded, predecessor_plan=original["planned_invocations"],
                   root_wrapper_adapter=adapter_ref,
                   scope="Prospective artifact/geometry rebinding; original slots and IDs retained; not executed.")
    plan_ref = write(root, destination, "planned-invocations-" + generation + ".json", updated)
    for role in builds:
        receipt = dict(schema="control-perf-artifact-binding-v1", role=role, identities=builds[role],
                       app=inputs[role], observer=observer, original_symbol_review=inputs["original_symbol_review"],
                       scope="Artifact hash binding only; root retains signer/source/runtime audit responsibility.")
        builds[role]["receipt"] = write(root, destination, role + "-binding.json", receipt)
    supplement = dict(schema="control-perf-campaign2-binding-v1", recorded_utc=recorded,
                      prepared_campaign=inputs["prepared_campaign"], binding_inputs=input_ref,
                      final_predecessor=inputs["final_predecessor"], protocol=original["protocol"],
                      strict_gate_documents=frozen["strict_gate_documents"],
                      observer_protocol_sources=frozen["observer_protocol_sources"],
                      floating_launch=launch, root_wrapper_adapter=adapter_ref,
                      floating_window_contract=window_contract, observer_transition=transition,
                      unchanged_contract=declaration["unchanged_contract"],
                      changes=["Common observer replaced prospectively with separately source-bound " + generation + ".",
                               "Candidate identity replaced prospectively; baseline unchanged.",
                               "Observer uses perf-v2 selection plus preregistered observed geometry; workload-v3 receipts."],
                      strict_report_limit="Strict recordings adapter supports workload-v2 and workload-v3. Qualification remains insufficient without actual required evidence; no relabeling, loss waiver or whole-app acceptance.",
                      first_frame_proof=False, bound_attempts=0, start_authorized=False,
                      chronology_scope="Prepared files do not attest device history; root records prospective start review.")
    binding_ref = write(root, destination, "binding.json", supplement)
    campaign = copy.deepcopy(original)
    campaign.update(prepared_utc=recorded, evidence_root=str(root), original_preparation=inputs["prepared_campaign"],
                    pre_capture_binding=binding_ref, planned_invocations=plan_ref, builds=builds,
                    intended_geometry=geometry, start_review=None, state="bound_pending_root_start_review",
                    floating_window_contract=window_contract,
                    scope="Campaign2 prospective binding; old failures retained; no qualification or capture authorization.")
    campaign_ref = write(root, destination, "campaign-bound.json", campaign)
    write(root, destination, "files.json", dict(binding=binding_ref, campaign=campaign_ref,
                                               plan=plan_ref, inputs=input_ref))
    return campaign_ref


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--evidence-root", type=Path, required=True)
    parser.add_argument("--inputs", type=Path, required=True)
    parser.add_argument("--output", required=True, help="New relative directory below evidence root")
    args = parser.parse_args()
    try:
        print(json.dumps(bind(args.evidence_root, read(args.inputs), args.output), indent=2))
    except (OSError, ValueError, KeyError, TypeError) as error:
        parser.exit(2, "Binding held: " + str(error) + "\n")


if __name__ == "__main__":
    main()
