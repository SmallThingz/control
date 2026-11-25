#!/usr/bin/env python3
"""Read-only isolation/order checks for the geometry-only descendant of exact f2.

This does not execute Android admission or rerun legacy controls. Behavioral checks
of the new pure policy live in ControlPerfFloatingGuardControls.java.
"""
import hashlib
from pathlib import Path
import subprocess

BASE = "f2d8f4b7cbafbea53068a59754f070d4d6608b6e"
ROOT = Path(__file__).resolve().parents[3]
QA = "app/src/androidTest/java/dev/aicore/app/phone/qa/"


def original(name):
    return subprocess.check_output(["git", "-C", str(ROOT), "show", BASE + ":" + name])


def block(source, marker):
    start = source.index(marker)
    opening = source.index("{", start)
    depth, end = 1, opening + 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


def main():
    protected = {
        "ControlPhysicalPerfTest.java": ("f2b48d1f107b6523aabfaad9096222c96394e732fe09141245fce9803837179a", 43895),
        "ControlPerfMetrics.java": ("1a48573b8f0c51318f9b4f3cceeb53e382780e9c160e81525811232322cc851e", 34296),
    }
    for name in ("ControlPhysicalPerfTest.java", "ControlPerfMetrics.java", "ControlMajorUiFloatingGuard.java",
                 "ControlThemeRecreationGuard.java"):
        data = (ROOT / QA / name).read_bytes()
        assert data == original(QA + name), name
        if name in protected:
            assert (hashlib.sha256(data).hexdigest(), len(data)) == protected[name], name
        print("BYTE-IDENTICAL", name, hashlib.sha256(data).hexdigest(), len(data))
    for name in ("ControlThemeRecreationGuardControls.java", "ControlMajorUiFloatingGuardControls.java"):
        path = "tools/qa/recreation/" + name
        assert (ROOT / path).read_bytes() == original(path), name
        print("BYTE-IDENTICAL old controls", name)

    contract = (ROOT / QA / "ControlPhysicalContract.java").read_text()
    old_contract = original(QA + "ControlPhysicalContract.java").decode()
    marker = "    static boolean isPerfSelection(Bundle arguments)"
    predicate = block(contract, marker)
    addition = ("    /** Routing only; the full verifier must succeed before the additional perf tuple is parsed. */\n"
                + predicate + "\n\n")
    assert contract.replace(addition, "", 1) == old_contract, "only predicate added to contract"
    for fragment in ("PERF_CONTRACT.equals(arguments.getString(\"controlqa_contract\"))",
                     "PerfMode.fromArgument(arguments.getString(\"controlqa_mode\")) != null",
                     "PERF_SELECTION.equals(arguments.getString(\"class\"))"):
        assert fragment in predicate
        assert fragment in block(contract, "    static Bundle verify(")
    assert "require(arguments.keySet().equals(expected)" in contract
    assert 'require(arguments.get(key) instanceof String' in contract
    print("UNCHANGED verifier: whole-class perf selection, exact argument set (extra args rejected), all-string arguments, artifact checks")

    runner = (ROOT / QA / "ControlPhysicalRunner.java").read_text()
    old_runner = original(QA + "ControlPhysicalRunner.java").decode()
    branch_start = runner.index("            } else if (ControlPhysicalContract.isPerfSelection(selection)) {")
    branch_end = runner.index("            } else {", branch_start)
    branch = runner[branch_start:branch_end]
    assert branch.index("ControlPhysicalContract.verify(this, selection)") < branch.index("ControlPerfFloatingGuard.fromVerifiedReceipt(") < branch.index("FloatingReference.parseVerifiedPerf(")
    for fragment in ('identity.getString("qa_mode")', 'identity.getString("qa_contract")',
                     'identity.getString("qa_selection")', 'identity.getString(ControlPhysicalContract.GEOMETRY)'):
        assert fragment in branch
    assert runner.index("if (ControlPhysicalContract.isMajorUiSelection(selection))") < branch_start
    parser = block(runner, "        static FloatingReference parseVerifiedPerf(")
    assert parser.index("try { return parse(raw); }") < parser.index("ControlPerfFloatingGuard.additionalReference(")
    assert "ControlMajorUiFloatingGuard" not in parser and "parseVerifiedMajorUi" not in parser
    assert "raw.length() <= 4096" in parser
    assert "values.put(key, object.get(key))" in parser
    print("SOURCE ORDER: full verify -> verified receipt -> perf parser; legacy parse first; never major fallback")

    constructor = block(runner, "        private FloatingReference(ControlPerfFloatingGuard.Reference reference)")
    assert "windowVersion = reference.version;" in constructor
    normalized = runner[:branch_start] + runner[branch_end:]
    normalized = normalized.replace('identity.putString("physical_window_contract", floating.windowVersion);',
                                    'identity.putString("physical_window_contract", FloatingReference.VERSION);', 1)
    normalized = normalized.replace("        private String windowVersion = VERSION; // Legacy and major UI retain v3; only perf constructor overrides.\n", "", 1)
    new_members = ("        /** Full perf verification precedes this call; never fall back to the major UI parser. */\n"
                   + parser + "\n" + constructor + "\n")
    normalized = normalized.replace(new_members, "", 1)
    assert normalized == old_runner, "no other runner byte changes allowed"
    assert runner.count("windowVersion =") == 2, "default v3 plus only perf constructor override"
    assert runner.count('putString("physical_window_contract",') == 1
    print("BYTE-IDENTICAL after removing four intended additions/replacement: all legacy/major parsers, runtime guards, phases, lifecycle, actions, counters, cleanup, EOF")
    print("PASS focused perf floating source isolation/order checks; no Android/runtime claim")


if __name__ == "__main__":
    main()
