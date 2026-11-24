"""Versioned common-observer root wrapper. Construction performs no device action.

Only root calls run_slot on the device, supplying preflight and dispatch checks.
There is no install, task cleanup, input, retry, resume or fallback here.
"""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

SCHEMA = "control-perf-floating-run-v1"
WINDOW = "external-floating-fresh-v2"
WINDOW_V8 = "external-floating-fresh-v3"
PACKAGE = "app.smallthingz.control.uiqa.cloud"
SELECTION = "dev.aicore.app.phone.qa.ControlPhysicalPerfTest"
RUNNER = PACKAGE + ".test/dev.aicore.app.phone.qa.ControlPhysicalRunner"


def require(value, message):
    if not value:
        raise ValueError(message)


def sha(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def strict_json(value):
    def pairs(items):
        result = {}
        for key, item in items:
            require(key not in result, "duplicate JSON key")
            result[key] = item
        return result
    return json.loads(value, object_pairs_hook=pairs)


def floating_tuple(geometry, window_contract=WINDOW):
    profiles = {WINDOW: ("1220x1952@0", "1220x1830@3"),
                WINDOW_V8: ("1220x1952@0", "1220x1830@1", "1220x1830@3")}
    require(window_contract in profiles and geometry in profiles[window_contract],
            "unsupported floating geometry for " + str(window_contract))
    width, height, rotation = map(int, re.split("[x@]", geometry))
    return dict(content_width_px=width, content_height_px=height, density_dpi=464, rotation=rotation, display_id=0)


def make_interface(item, parameters, launch, fixture, nonce, window_contract=WINDOW):
    """Use existing fixture fields; no observed origin or reference is invented."""
    require(isinstance(nonce, str) and re.fullmatch(r"[0-9a-f]{32}", nonce), "invalid fresh nonce")
    dimensions = floating_tuple(parameters["controlqa_geometry"], window_contract)
    require(all(type(fixture.get(k)) is int and fixture[k] == v for k, v in dimensions.items()),
            "floating fixture/declared geometry mismatch")
    rect = fixture.get("launch_rect")
    require(isinstance(rect, list) and len(rect) == 4 and all(type(v) is int and 0 <= v <= 2**31-1 for v in rect)
            and rect[2]-rect[0] == dimensions["content_width_px"]
            and rect[3]-rect[1] == dimensions["content_height_px"], "invalid prebound logical launch rectangle")
    require(fixture.get("helper_sha256") == launch["helper"]["sha256"], "fixture/helper hash mismatch")
    device_jar = launch["device_helper_path"]
    require(isinstance(device_jar, str) and device_jar.startswith("/") and ".." not in Path(device_jar).parts
            and not any(ord(c) < 32 for c in device_jar), "exact staged device helper path required")
    reference = dict(version=window_contract, nonce=nonce, reference_sha256=launch["reference"]["sha256"], **dimensions)
    parameters = dict(parameters, controlqa_floating=json.dumps(reference, separators=(",", ":")))
    require(set(parameters) == {"class", "controlqa_mode", "controlqa_contract", "controlqa_geometry",
                               "controlqa_app_sha256", "controlqa_test_sha256", "controlqa_source_revision",
                               "controlqa_library_revision", "disableAnalytics", "controlqa_floating"},
            "exact physical performance arguments required")
    require(parameters["class"] == SELECTION and parameters["controlqa_contract"] == "control-physical-perf-v2"
            and parameters["controlqa_mode"] == item["mode"] and item["mode"] in ("perf-active", "perf-record")
            and parameters["disableAnalytics"] == "true", "wrong physical performance selection")
    for key, size in (("controlqa_app_sha256", 64), ("controlqa_test_sha256", 64),
                      ("controlqa_source_revision", 40), ("controlqa_library_revision", 40)):
        require(isinstance(parameters[key], str) and re.fullmatch(r"[0-9a-f]{%d}" % size, parameters[key]),
                "invalid run identity: " + key)
    argv = ["/system/bin/am", "instrument", "-w", "-r", "--user", "0"]
    for key, value in parameters.items():
        argv.extend(["-e", key, value])
    argv.append(RUNNER)
    helper = ["/system/bin/app_process", "/system/bin", "ControlFloatingLaunch"]
    expected = dict(qa_phase="physical_float_launch_armed", qa_mode=parameters["controlqa_mode"],
                    qa_selection=SELECTION, qa_contract=parameters["controlqa_contract"], qa_target_package=PACKAGE,
                    controlqa_geometry=parameters["controlqa_geometry"], physical_window_contract=window_contract,
                    physical_launch_scope="external_new_task_fresh_instrumentation_process",
                    physical_floating_reference=parameters["controlqa_floating"])
    for argument, receipt in (("controlqa_app_sha256", "verified_app_sha256"),
                              ("controlqa_test_sha256", "verified_test_sha256"),
                              ("controlqa_source_revision", "operator_source_revision"),
                              ("controlqa_library_revision", "operator_library_revision")):
        expected[receipt] = parameters[argument]
    return dict(schema=SCHEMA, requires_root_wrapper=True,
                **{k: item[k] for k in ("planned_attempt_id", "planned_sequence", "mode", "pair_index", "role", "raw_transcript_path")},
                parameters=parameters, floating_reference=reference, floating_launch=launch,
                fixture=fixture, instrumentation_argv=argv,
                environment=dict(unset=["LD_LIBRARY_PATH", "LD_PRELOAD"], set={"CLASSPATH": device_jar}),
                probe_argv=helper+["probe", nonce, *map(str, rect)],
                launch_argv=helper+["launch", nonce, *map(str, rect)], armed_status=expected,
                scope="One fresh root-operated invocation. Guard/hash/probe precede instrumentation; one launch after matching complete armed status. No acceptance claim.")


class ArmedLaunch:
    """Consume complete status bundles. Any failure poisons this one-shot dispatcher."""
    def __init__(self, interface):
        self.interface = interface
        self.row = {}
        self.consumed = False
        self.failed = False

    def feed(self, line, launch):
        require(not self.failed, "dispatcher failed; retry/resume forbidden")
        try:
            require(len(line) <= 131072, "oversized status line")
            if line.startswith("INSTRUMENTATION_STATUS: "):
                key, separator, value = line[len("INSTRUMENTATION_STATUS: "):].rstrip("\r\n").partition("=")
                require(separator and key not in self.row, "malformed/duplicate status key")
                self.row[key] = value
            elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
                row, self.row = self.row, {}
                code = line.partition(":")[2].strip()
                require(re.fullmatch(r"-?[0-9]+", code), "malformed status code")
                require(int(code) >= 0, "failed instrumentation status")
                if row.get("qa_phase") == "physical_float_launch_armed":
                    require(code == "0" and not self.consumed, "nonzero/duplicate launch arming")
                    for key, expected in self.interface["armed_status"].items():
                        if key == "physical_floating_reference":
                            require(json.dumps(strict_json(row.get(key, "null")), sort_keys=True) ==
                                    json.dumps(self.interface["floating_reference"], sort_keys=True),
                                    "armed floating reference/nonce mismatch")
                        else:
                            require(row.get(key) == expected, "armed identity mismatch: " + key)
                    self.consumed = True  # Helper/transport failure must never permit another launch.
                    launch(self.interface["launch_argv"])
        except Exception:
            self.failed = True
            raise

    def finish(self):
        require(not self.row and not self.failed and self.consumed, "incomplete/failed/unarmed invocation")


def run_slot(interface, output_parent, guard, *, dispatch_freshness):
    """Root's existing wrapper supplies guard(interface), raising on failed preflight.

    The wrapper owns artifact/install, admission, before/after observations and
    subsequent transcript transfer to raw_transcript_path. This function returns
    orchestration receipts only, never a workload/performance verdict.
    dispatch_freshness(preflight) must raise on stale admission, using only the
    saved guard evidence and clocks; it must perform no I/O or renewed admission.
    """
    require(os.geteuid() == 0, "root UID 0 required")
    require(callable(guard), "existing root preflight guard required")
    require(callable(dispatch_freshness), "root dispatch freshness check required")
    require(interface.get("schema") == SCHEMA and interface.get("requires_root_wrapper") is True, "wrong run interface")
    expected = make_interface(interface, interface["parameters"], interface["floating_launch"],
                              interface["fixture"], interface["floating_reference"]["nonce"],
                              interface["floating_reference"]["version"])
    require(interface == expected, "run interface commands/identity changed")
    attempt = interface["planned_attempt_id"]
    require(isinstance(attempt, str) and re.fullmatch(r"[A-Za-z0-9_-]+", attempt), "invalid attempt directory")
    out = Path(output_parent) / attempt
    out.mkdir(mode=0o700, parents=False, exist_ok=False)  # No replay into an existing attempt, even if it failed.
    def save(name, value):
        with (out/name).open("x") as stream:
            json.dump(value, stream, indent=2); stream.write("\n")
    save("run-interface.json", interface)
    errors, code = [], None
    dispatcher, process = None, None
    drained, raw_closed, retention_failed, bytes_at_risk = False, False, False, 0
    env = dict(os.environ)
    for key in interface["environment"]["unset"]:
        env.pop(key, None)
    env.update(interface["environment"]["set"])
    def helper(argv, name):
        result = subprocess.run(argv, env=env, text=True, capture_output=True)
        receipt = dict(argv=argv, exit_code=result.returncode, stdout=result.stdout, stderr=result.stderr)
        save(name, receipt)
        require(result.returncode == 0, "helper process failed")
        data = strict_json(result.stdout)
        require(data.get("nonce") == interface["floating_reference"]["nonce"] and data.get("uid") == 0
                and data.get("mode") == argv[3] and data.get("display") == 0 and data.get("windowing_mode") == 5
                and data.get("bounds") == " ".join(argv[-4:]), "helper receipt identity/rectangle mismatch")
        require(data.get("launched") is False if argv[3] == "probe" else data.get("start_result") == 0,
                "helper probe/start result failed")
    try:
        preflight = guard(interface)
        save("preflight.json", preflight)
        require(isinstance(preflight, dict) and preflight, "root guard must return its successful preflight evidence")
        require(sha(interface["floating_launch"]["device_helper_path"]) == interface["floating_launch"]["helper"]["sha256"],
                "staged helper hash mismatch")
        helper(interface["probe_argv"], "probe.json")
        dispatcher = ArmedLaunch(interface)
        with (out/"stdout.txt").open("x") as raw:
            dispatch_freshness(preflight)
            process = subprocess.Popen(interface["instrumentation_argv"], env=env, stdout=subprocess.PIPE,
                                       stderr=subprocess.STDOUT, text=True, bufsize=1)
            for line in process.stdout:
                if not retention_failed:
                    try:
                        raw.write(line); raw.flush()
                    except Exception as error:
                        errors.append("transcript retention: " + type(error).__name__ + ": " + str(error))
                        retention_failed = True
                        dispatcher.failed = True  # Never launch without retained arming evidence.
                if retention_failed:
                    bytes_at_risk += len(line.encode("utf-8"))
                if not dispatcher.failed:
                    try:
                        dispatcher.feed(line, lambda argv: helper(argv, "launch.json"))
                    except Exception as error:
                        errors.append(type(error).__name__ + ": " + str(error))
            drained = True
            code = process.wait()
        raw_closed = True
        dispatcher.finish()
        require(code == 0, "instrumentation process failed")
    except Exception as error:
        errors.append(type(error).__name__ + ": " + str(error))
    finally:
        # A read failure may leave a live child whose pipe cannot safely be drained.
        # Do not wait on a possibly full pipe, kill it, or pretend it reached EOF.
        if process is not None and code is None:
            try:
                code = process.poll()
            except Exception as error:
                errors.append("terminal status: " + type(error).__name__ + ": " + str(error))
    receipt = dict(instrumentation_exit_code=code,
                   launch_dispatch_consumed=bool(dispatcher and dispatcher.consumed), errors=errors,
                   terminal_status="not_started" if process is None else "known_exit" if code is not None else "unknown",
                   requires_root_reconciliation=process is not None and (code is None or bool(errors)),
                   transcript_complete=drained and raw_closed and not retention_failed,
                   unread_output_possible=process is not None and not drained,
                   transcript_retention_failed=retention_failed, retention_bytes_at_risk=bytes_at_risk,
                   raw_transcript_path=interface["raw_transcript_path"], physical_performance_acceptance=False,
                   scope="Orchestration only; retain/analyze complete JUnit, runner, workload and recorder evidence.")
    try:
        if (out/"stdout.txt").exists():
            receipt.update(raw_sha256=sha(out/"stdout.txt"), raw_bytes=(out/"stdout.txt").stat().st_size)
    except Exception as error:
        errors.append("partial transcript hash: " + type(error).__name__ + ": " + str(error))
        receipt["requires_root_reconciliation"] = process is not None
    try:
        receipt["receipt_persisted"] = True
        save("orchestration.json", receipt)
    except Exception as error:
        receipt["receipt_persisted"] = False
        errors.append("receipt retention: " + type(error).__name__ + ": " + str(error))
        receipt["requires_root_reconciliation"] = process is not None
    return receipt
