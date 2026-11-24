#!/usr/bin/env python3
"""Owned trace lifecycle, used by diagnostic_driver's guarded adapter facade.

No APK/test launch on import or CLI. No PID lookup, signals, pidfd, watchdog,
retry, campaign recording, or file deletion. See PLAN.txt for driver usage.
"""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time
import uuid

PACKAGE = "app.smallthingz.control.uiqa.cloud"
SELECTION = "dev.aicore.app.phone.qa.ControlPhysicalPerfTest"
CONFIG = Path(__file__).with_name("frame-correlation.pbtxt")
PROBE_SHA = "e40f112fc56266f4b5936caa6e8650e78394d00d936ed7e3b0b75bfa6dff284e"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def sha(path):
    digest = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for block in iter(lambda: stream.read(65536), b""):
            digest.update(block)
    return digest.hexdigest()


def check(probe):
    """Offline availability/scope checks; not a device config-parse test."""
    require(sha(probe) == PROBE_SHA, "retained probe hash mismatch")
    available = Path(probe).read_text()
    config = re.sub(r"#[^\n]*", "", CONFIG.read_text())
    names = re.findall(r'name: "([^"]+)"', config)
    categories = re.findall(r'atrace_categories: "([^"]+)"', config)
    require(len(names) == 4 and set(names) == {"android.surfaceflinger.frame",
                          "android.surfaceflinger.frametimeline", "linux.ftrace",
                          "linux.process_stats"}, "source scope")
    for name in names:
        require(re.search(r"(?m)^" + re.escape(name) + r"\s", available), "unprobed source")
    ftrace = next(line for line in available.splitlines() if line.startswith("linux.ftrace "))
    require(categories == ["gfx", "view"] and "gfx,input,view," in ftrace, "unprobed category")
    require(re.findall(r'atrace_apps: "([^"]+)"', config) == [PACKAGE], "app scope")
    require("duration_ms: 15000" in config and "max_file_size_bytes: 16777216" in config,
            "trace bounds changed")
    require("ftrace_events:" not in config, "unprobed scheduler events")
    # Exact owned profile: no scan/polling, disabled on-demand path, or extra
    # process collectors. This checks scope, not device protobuf compatibility.
    for block, expected in (
        ("process_stats_config", "scan_all_processes_on_start:falseproc_stats_poll_ms:0record_process_age:true"),
        ("builtin_data_sources", "snapshot_interval_ms:1000"),
    ):
        bodies = re.findall(r"\b" + block + r"\s*\{([^{}]*)\}", config)
        require(len(bodies) == 1 and re.sub(r"\s+", "", bodies[0]) == expected,
                "unsupported " + block + " scope")
    return {"probe_sha256": PROBE_SHA, "config_sha256": sha(CONFIG),
            "sources": names, "categories": categories, "device_executed": False,
            "process_metadata_scope": "session_ftrace_observed_pids_not_qa_only",
            "global_metadata_private": True, "snapshot_interval_ms": 1000}


class OwnedTrace:
    def __init__(self, output, interface, preflight, *, config_text=None):
        """Construct after root's unchanged guard, BEFORE probe; output is new.

        interface is a fresh, validated diagnostic run_interface binding, never
        a campaign slot. preflight attests the owned QA window and conflict guard;
        it does not require an idle or exclusively used phone.
        Root retains the original guard/probe receipts beside this directory.
        """
        p = interface["parameters"]
        require(interface["planned_attempt_id"].startswith("diagnostic-frame-"), "diagnostic binding required")
        require(p["class"] == SELECTION and p["controlqa_mode"] == "perf-active"
                and p["controlqa_contract"] == "control-physical-perf-v2", "exact existing UI test required")
        require(interface["armed_status"]["qa_target_package"] == PACKAGE, "wrong target")
        require(preflight.get("onboarding_complete") is True
                and preflight.get("owned_qa_window_scope") is True
                and preflight.get("focus_input_conflict_guard_passed") is True,
                "owned-window/conflict admission required")
        for key, length in (("controlqa_app_sha256", 64), ("controlqa_test_sha256", 64),
                            ("controlqa_source_revision", 40), ("controlqa_library_revision", 40)):
            require(re.fullmatch("[0-9a-f]{%d}" % length, p[key]), "full identity required: " + key)
        self.out = Path(output).absolute()
        self.out.mkdir(mode=0o700, parents=False, exist_ok=False)
        self.interface = interface
        self.key = "control-frame-diagnostic-" + uuid.uuid4().hex
        self.started, self.closed = False, False
        self.receipt = {"diagnostic_only": True, "campaign_acceptance": False,
                        "attempt": interface["planned_attempt_id"], "session_key": self.key,
                        "identity": {k: v for k, v in p.items() if k.startswith("controlqa_")},
                        "probe_sha256": PROBE_SHA, "errors": []}
        with (self.out / "capture.pbtxt").open("x") as stream:
            stream.write((CONFIG.read_text() if config_text is None else config_text)
                         + '\nunique_session_name: "' + self.key + '"\n')
        self.receipt["config_sha256"] = sha(self.out / "capture.pbtxt")

    def _command(self, name, argv):
        env = dict(os.environ)
        for key in ("LD_LIBRARY_PATH", "LD_PRELOAD"):
            env.pop(key, None)
        with (self.out / (name + ".log")).open("xb") as log:
            result = subprocess.run(argv, stdout=log, stderr=subprocess.STDOUT, env=env)
        self.receipt[name + "_exit"] = result.returncode
        return result.returncode

    def start(self):
        """Start only the owned trace; never dispatch helper/instrumentation.

        Called after original guard returns, before helper probe. The bound
        adapter retains its original no-I/O freshness check and ArmedLaunch.
        """
        require(not self.started and not self.closed, "capture is one-shot")
        require(os.geteuid() == 0 and Path("/system/bin/perfetto").is_file(), "CM root required")
        self.started = True  # A failed start also consumes this attempt.
        self.receipt.update(start_wall_ns=time.time_ns(), start_monotonic_ns=time.monotonic_ns(),
                            start_boundary="after_original_guard_before_helper_probe")
        # Perfetto resets its umask: reserve ONLY this new output as private.
        with open(self.out / "trace.pftrace", "xb",
                  opener=lambda path, flags: os.open(path, flags | os.O_NOFOLLOW, 0o600)):
            pass
        try:
            code = self._command("start", ["/system/bin/perfetto", "--txt", "-c",
                                str(self.out / "capture.pbtxt"), "-o", str(self.out / "trace.pftrace"),
                                "--detach=" + self.key])
        except Exception as error:
            self.receipt["errors"].append("start exception: " + type(error).__name__)
            raise
        if code != 0:
            self.receipt["errors"].append("trace detach/start failed")
        require(code == 0, "trace detach/start failed; preserve attempt, no UI launch")
        self.receipt["detach_ack_monotonic_ns"] = time.monotonic_ns()
        # Detach success is NOT all-data-sources-ready or first-frame proof.

    def close(self):
        """Root calls in the diagnostic test's finally; busy phone is allowed.

        v49 --is_detached: 0 reattachable, 2 not reattachable, 1 error. This
        temporarily attaches/redetaches only our key; it is not a global query.
        Absence is distinct from status failure, not proof of lossless completion.
        """
        require(not self.closed, "capture already closed")
        self.closed = True
        self.receipt["session_end_state"] = "not_started"
        try:
            if self.started:
                self.receipt["session_end_state"] = "unknown"
                ack = self.receipt.get("detach_ack_monotonic_ns")
                self.receipt["duration_elapsed_after_detach_ack"] = (
                    ack is not None and time.monotonic_ns() - ack >= 15_000_000_000)
                status = self._command("status", ["/system/bin/perfetto", "--is_detached=" + self.key])
                if status == 2:
                    self.receipt["session_end_state"] = "not_reattachable"
                    # Normal after bounded expiry. It does not establish why the
                    # session ended, whether final flush succeeded, or trace validity.
                elif status == 0:
                    code = self._command("stop", ["/system/bin/perfetto", "--attach=" + self.key, "--stop"])
                    self.receipt["stop_confirmed"] = code == 0
                    if code == 0:
                        self.receipt["session_end_state"] = "stopped_owned_session"
                    elif code == 2:
                        # Expiry can race the named status check. v49 OnAttach
                        # reports unavailable as 2, independently of generic errors.
                        self.receipt["session_end_state"] = "not_reattachable_at_stop"
                    else:
                        self.receipt["errors"].append("owned stop failed; status unknown")
                else:
                    self.receipt["errors"].append("named status failed; no stop attempted")
        except Exception as error:
            self.receipt["errors"].append("status/stop exception: " + type(error).__name__)
        self.receipt.update(finished_wall_ns=time.time_ns(),
                            finished_monotonic_ns=time.monotonic_ns(), trace_start_attempted=self.started,
                            trace_detach_acknowledged=self.receipt.get("start_exit") == 0,
                            requires_trace_validation=True)
        self.receipt["files"] = {p.name: {"bytes": p.stat().st_size, "sha256": sha(p)}
                                 for p in self.out.iterdir() if p.is_file()}
        with (self.out / "capture-receipt.json").open("x") as stream:
            json.dump(self.receipt, stream, indent=2)
            stream.write("\n")
        return self.receipt


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description="Offline check only; root imports OwnedTrace for execution.")
    parser.add_argument("--check", type=Path, required=True, help="retained perfetto-query.txt")
    print(json.dumps(check(parser.parse_args().check), indent=2))
