#!/usr/bin/env python3
"""Fixed 2fc8 observer profile over immutable f6f85f USB install engine.

No network on import. No UI/instrumentation execution. Root selects each phase.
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
OBSERVER_SHA = "2fc8d4c993514f9ad04879a3e6c22752b85c75997812d1c027c0d99a726ce3a1"
TARGET = "app.smallthingz.control.uiqa.cloud"
TARGET_SHA = "f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e"
TARGET_UID = 11519
RUNNER = "dev.aicore.app.phone.qa.ControlPrivateDisplayRunner"
AUDIT_SHA = "97358ada7fdb739c7de2c258e9f026de4fda8a21c7c642e15e482ee64f852bce"
PROFILE = dict(schema="control-usb-private-observer-profile-v1", engine_sha256=ENGINE_SHA,
               observer_package=OBSERVER, observer_sha256=OBSERVER_SHA, observer_bytes=832289,
               target_package=TARGET, target_sha256=TARGET_SHA, target_uid=TARGET_UID,
               runner=RUNNER, audited_test_only=False, audit_sha256=AUDIT_SHA)


def load_engine(path):
    if not path.is_absolute() or ".." in path.parts or any(p.is_symlink() for p in (path, *path.parents)):
        raise ValueError("absolute_nonsymlink_engine_required")
    with open(path, "rb", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW)) as source:
        before = os.fstat(source.fileno())
        raw = source.read()
        after = os.fstat(source.fileno())
    fields = ("st_dev", "st_ino", "st_mode", "st_size", "st_mtime_ns", "st_ctime_ns")
    if not stat.S_ISREG(before.st_mode) or any(getattr(before, k) != getattr(after, k) for k in fields):
        raise ValueError("engine_changed_or_not_regular")
    if hashlib.sha256(raw).hexdigest() != ENGINE_SHA:
        raise ValueError("frozen_engine_hash_mismatch")
    modules = []
    # Two local namespaces, same verified bytes. Target identity retains the
    # original f233 package allowlist; no global monkeypatch or engine-file edit.
    for name in ("private_observer_engine", "private_observer_target_reader"):
        module = types.ModuleType(name)
        module.__file__ = str(path)
        exec(compile(raw, str(path), "exec"), module.__dict__)
        modules.append(module)
    return modules


def configure(engine, target_reader, state, operation):
    engine.QA, engine.APK_SHA, engine.APK_BYTES = OBSERVER, OBSERVER_SHA, 832289
    engine.HOST_APK = engine.HOST_APK.with_name("control-private-observer-2fc8.apk")
    engine.REMOTE_DIR = "/data/local/tmp/control-usb-private-e4-20261124"
    engine.REMOTE_APK = engine.REMOTE_DIR + "/control-private-observer-2fc8.apk"
    # Actual signed audit + manifest: testOnly is false, so no -t and never -g.
    engine.INSTALL = ["/system/bin/pm", "install", "-R", "--user", "0", engine.REMOTE_APK]
    engine.LIMITS = dict(engine.LIMITS, physical_qualification="pending; no private instrumentation, UI launch or normal-resume acceptance")
    save, load = engine.save, engine.load_private
    sample, compare, mutate = engine.public_sample, engine.unchanged, engine.mutation
    observation_number = 0

    def profiled_save(directory, name, value):
        save(directory, name, dict(value, install_profile=PROFILE))

    def profiled_load(path):
        value, sha = load(path)
        engine.need(value.get("install_profile") == PROFILE, "private_observer_profile_receipt_required")
        return value, sha

    def target_identity(adb, purpose):
        nonlocal observation_number
        observed = target_reader.package_identity(adb, TARGET)
        observation_number += 1
        profiled_save(state, f"{operation}.profile-target-{observation_number:02d}.json",
                      dict(purpose=purpose, observed=observed))
        engine.need(observed["uid"] == TARGET_UID and observed["apk"]["sha256"] == TARGET_SHA
                    and observed["apk"]["bytes"] == 34564441, "installed_f233_uid11519_target_required")
        return observed

    def instrumentation(adb, present):
        raw = engine.checked(adb, ["/system/bin/pm", "list", "instrumentation", TARGET])
        rows = []
        for line in raw.splitlines():
            found = re.fullmatch(r"instrumentation:([A-Za-z0-9_.$]+)/([A-Za-z0-9_.$]+) \(target=([A-Za-z0-9_.$]+)\)", line)
            engine.need(found is not None and found[3] == TARGET, "instrumentation_list_unrecognized")
            if found[1] == OBSERVER:
                rows.append(dict(package=found[1], runner=found[2], target=found[3]))
        expected = [dict(package=OBSERVER, runner=RUNNER, target=TARGET)] if present else []
        profiled_save(state, f"{operation}.profile-instrumentation-{observation_number:02d}.json",
                      dict(observed=rows, expected=expected, matches_expected=rows == expected))
        engine.need(rows == expected, "installed_private_instrumentation_mismatch")
        return rows

    def profiled_sample(adb):
        observed = sample(adb)
        observed["target"] = target_identity(adb, "before_or_after_public_sample")
        present = bool(observed["qa"]["0_installed"])
        observed["private_instrumentation"] = instrumentation(adb, present)
        return observed

    def profiled_compare(before, after):
        return dict(compare(before, after), target_public_identity_equal=before["target"] == after["target"])

    def profiled_mutation(directory, name, adb, argv, *, script=False):
        if name == "install-pm":
            # Exact target is independently rechecked immediately before the
            # unchanged durable-unknown + one-install dispatch implementation.
            target_identity(adb, "immediately_before_observer_install")
        return mutate(directory, name, adb, argv, script=script)

    engine.save, engine.load_private = profiled_save, profiled_load
    engine.public_sample, engine.unchanged, engine.mutation = profiled_sample, profiled_compare, profiled_mutation
    return engine


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("check", "stage", "install"))
    parser.add_argument("--state-dir", type=Path, required=True)
    parser.add_argument("--engine", type=Path, default=Path(__file__).resolve().with_name("usb_stage_install.py"))
    args = parser.parse_args(argv)
    try:
        engine = configure(*load_engine(args.engine), args.state_dir, args.operation)
        if args.operation != "check":
            # Reject another profile BEFORE reserving/writing its state directory.
            engine.private_directory(args.state_dir)
            engine.load_private(args.state_dir / "check.final.json")
        return engine.main([args.operation, "--state-dir", str(args.state_dir)])
    except (Exception, KeyboardInterrupt) as error:
        print(json.dumps(dict(status="held", error_type=type(error).__name__,
                              install_profile=PROFILE, device_execution_by_author=False)))
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
