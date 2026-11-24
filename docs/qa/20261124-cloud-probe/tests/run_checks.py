#!/usr/bin/env python3
"""Local compilation and regressions only. Never builds an APK or connects to a device."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jdk", type=Path, default=Path("/workspace/android-toolchain/jdk"))
    parser.add_argument("--android-jar", type=Path,
                        default=Path("/workspace/android-toolchain/sdk/platforms/android-37.0/android.jar"))
    parser.add_argument("--gradle-cache", type=Path, default=Path.home() / ".gradle/caches")
    args = parser.parse_args()
    jars = [args.android_jar]
    for artifact in ("runner-1.7.0", "monitor-1.8.0", "junit-1.3.0"):
        matches = sorted(args.gradle_cache.glob(f"*/transforms/*/transformed/{artifact}/jars/classes.jar"))
        if not matches:
            parser.error(f"Missing cached {artifact}; this script does not download dependencies")
        jars.append(matches[0])
    matches = sorted(args.gradle_cache.glob("modules-2/files-2.1/junit/junit/4.13.2/*/junit-4.13.2.jar"))
    if not matches:
        parser.error("Missing cached JUnit 4.13.2")
    jars.append(matches[0])
    # Resolve optional annotation metadata too, so javac doesn't report missing enum classes.
    for artifact in ("androidx.annotation/annotation-jvm/1.9.1/*/annotation-jvm-1.9.1.jar",
                     "org.jetbrains.kotlin/kotlin-stdlib/2.4.21/*/kotlin-stdlib-2.4.21.jar"):
        matches = sorted(args.gradle_cache.glob("modules-2/files-2.1/" + artifact))
        if matches:
            jars.append(matches[0])
    if not all(path.is_file() for path in jars):
        parser.error("Android/test API jar unavailable")
    # All generated files stay inside the bounded harness directory and are deleted afterward.
    with tempfile.TemporaryDirectory(prefix=".host-check-", dir=ROOT) as temp:
        sources = sorted((ROOT / "src").rglob("*.java")) + sorted((ROOT / "tests").glob("*Test.java"))
        subprocess.run([str(args.jdk / "bin/javac"), "--release", "17", "-proc:none",
                        "-classpath", os.pathsep.join(map(str, jars)), "-d", temp,
                        *map(str, sources)], check=True)
        for name in ("AdmissionRecordTest", "QaTestSelectionTest"):
            subprocess.run([str(args.jdk / "bin/java"), "-cp", temp,
                            "smallthingz.ui.cloudqa." + name], check=True)
    suite = unittest.defaultTestLoader.discover(str(ROOT / "tests"), pattern="test_*.py")
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    return 0 if result.wasSuccessful() else 1


if __name__ == "__main__":
    sys.exit(main())
