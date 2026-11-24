#!/usr/bin/env python3
"""Offline Kotlin/JUnit qualification: exact consent helper, five tests, one negative case.

Uses cached toolchain artifacts only. No Gradle/download, Android/device action,
CPU limit, process timeout, retry or cleanup. Every output is exclusive0600;
rerunning in an already populated directory intentionally fails.
"""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time

ROOT = Path(__file__).resolve().parents[2]
OUT = Path(__file__).resolve().parent
SOURCE_COMMIT = '43c036389a82d353507c0217a3513a6ea2e6a9fc'
HELPER = 'app/src/main/java/dev/aicore/app/phone/PhoneProviderConsentRequestCodes.kt'
TEST = 'app/src/test/java/dev/aicore/app/phone/PhoneProviderConsentRequestCodesTest.kt'
EXPECTED = {HELPER: '7e337852147e0e981e4fd4fc2f42ef2aac226d7e259063c074b9db832fe8803a',
            TEST: 'c80ddcc7924e1f990dbd14b30ed158058baacf2401e4ceabfc341915b572d897'}
CACHE = Path('/home/agent/.gradle/caches/modules-2/files-2.1')
JAVA = Path('/workspace/android-toolchain/jdk/bin/java')
METHOD = 'settingsLaunch9217PassesTheApprovalFirstResultGate'
SUITE = 'dev.aicore.app.phone.PhoneProviderConsentRequestCodesTest'


def sha(data):
    return hashlib.sha256(data).hexdigest()


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def create(path):
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    return os.fdopen(descriptor, 'wb')


def save(name, value):
    data = value if isinstance(value, bytes) else (json.dumps(value, indent=2, sort_keys=True) + '\n').encode()
    with create(OUT / name) as stream:
        stream.write(data); stream.flush(); os.fsync(stream.fileno())


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT)


def jar(group, artifact, version):
    matches = list((CACHE / group / artifact / version).rglob(artifact + '-' + version + '.jar'))
    assert len(matches) == 1, 'exact existing cached artifact required: ' + artifact
    return matches[0]


def main():
    os.umask(0o077)
    scratch = OUT / 'scratch'
    scratch.mkdir(mode=0o700, exist_ok=False)
    records, inputs, toolchain = [], {}, {}
    result = dict(schema='control-consent-codes-host-junit-v1', source_commit=SOURCE_COMMIT,
        scope='Pure helper and its actual five JUnit tests; one original-range negative case. No Android owner compilation or runtime.',
        gradle_invocations=0, dependency_downloads=0, cm_rd_actions=0, cpu_limits=0,
        process_timeouts=0, retries=0, ime_tests_run=0, commands=records)
    try:
        result['working_head_at_start'] = git('rev-parse', 'HEAD').decode().strip()
        for relative, expected in EXPECTED.items():
            raw = (ROOT / relative).read_bytes()
            assert sha(raw) == expected and raw == git('show', SOURCE_COMMIT + ':' + relative), 'reviewed source changed'
            save(Path(relative).name, raw)
            inputs[relative] = dict(sha256=expected, bytes=len(raw), snapshot=Path(relative).name)
        result['inputs'] = inputs
        recipe = ROOT / '.worktree/mcp-posttools-installation/.tmp/discovery-host-empty/run.py'
        result['reference_recipe'] = dict(path=str(recipe), sha256=digest(recipe),
            adaptation='Existing artifacts and compiler flags reused; original process timeout and heap option omitted.')
        stdlib = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.21')
        annotations = jar('org.jetbrains', 'annotations', '23.0.0')
        junit = jar('junit', 'junit', '4.13.2')
        hamcrest = jar('org.hamcrest', 'hamcrest-core', '1.3')
        compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.21'), stdlib, annotations,
            jar('org.jetbrains.kotlin', 'kotlin-reflect', '1.6.10'),
            jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.21'),
            jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm', '1.8.0')]
        classpath = [stdlib, annotations, junit, hamcrest]
        for path in dict.fromkeys([JAVA, *compiler, *classpath]):
            toolchain[str(path)] = dict(sha256=digest(path), bytes=path.stat().st_size)
        result['toolchain'] = toolchain
        environment = dict(os.environ, TMPDIR=str(scratch), TMP=str(scratch), TEMP=str(scratch))
        removed = ('JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'JAVA_OPTS', 'CLASSPATH')
        for key in removed:
            environment.pop(key, None)
        result['child_environment'] = dict(unset=list(removed), set={k: environment[k] for k in ('TMPDIR', 'TMP', 'TEMP')})
        java = [str(JAVA), '-Djava.io.tmpdir=' + str(scratch)]

        def run(name, command, expected_exit=0):
            command_record = dict(name=name, argv=command, cwd=str(ROOT), expected_exit=expected_exit,
                                  started_wall_ns=time.time_ns())
            save(name + '.command.json', command_record)
            with create(OUT / (name + '.stdout.log')) as stdout, create(OUT / (name + '.stderr.log')) as stderr:
                process = subprocess.Popen(command, cwd=ROOT, env=environment, stdout=stdout, stderr=stderr)
                code = process.wait()
                stdout.flush(); stderr.flush(); os.fsync(stdout.fileno()); os.fsync(stderr.fileno())
            receipt = dict(command_record, exit_code=code, finished_wall_ns=time.time_ns(),
                stdout_sha256=digest(OUT / (name + '.stdout.log')), stderr_sha256=digest(OUT / (name + '.stderr.log')))
            records.append(receipt)
            save(name + '.result.json', receipt)
            print(json.dumps(dict(phase=name, exit_code=code, expected_exit=expected_exit)), flush=True)
            assert code == expected_exit, 'unexpected command outcome: ' + name
            return (OUT / (name + '.stdout.log')).read_text() + (OUT / (name + '.stderr.log')).read_text()

        run('java-version', java + ['-version'])

        def compile_sources(name, paths):
            classes = OUT / name
            classes.mkdir(mode=0o700, exist_ok=False)
            run(name, java + ['-cp', ':'.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', ':'.join(map(str, classpath)),
                '-d', str(classes), *map(str, paths)])
            return [classes, *classpath]

        helper, test = OUT / Path(HELPER).name, OUT / Path(TEST).name
        positive = compile_sources('positive-classes', [helper, test])
        positive_log = run('positive-tests', java + ['-cp', ':'.join(map(str, positive)), 'org.junit.runner.JUnitCore', SUITE])
        assert re.search(r'^OK \(5 tests\)$', positive_log, re.M), 'five actual JUnit successes required'
        result['positive'] = dict(tests_run=5, failures=0, errors=0, exit_code=0, actual_junit=True)

        # No pure helper existed before P3. Reconstruct ONLY the original allocator
        # partition in a receipt copy, using the original two owners' Git constants.
        original = {}
        for name in ('PhoneMcpProviderSettings.kt', 'PhoneIntegrationApproval.kt'):
            path = str(Path(HELPER).parent / name)
            raw = git('show', SOURCE_COMMIT + '^:' + path)
            constants = {k: int(v, 16) for k, v in re.findall(
                rb'const val (CONSENT_REQUEST_(?:PREFIX|MASK)) = (0x[0-9a-f]+)', raw)}
            original[name] = dict(path=path, sha256=sha(raw), constants={k.decode(): v for k, v in constants.items()})
        settings, approval = (original[k]['constants'] for k in ('PhoneMcpProviderSettings.kt', 'PhoneIntegrationApproval.kt'))
        assert settings == {'CONSENT_REQUEST_PREFIX': 0x4000, 'CONSENT_REQUEST_MASK': 0x3fff}
        assert approval == {'CONSENT_REQUEST_PREFIX': 0x6400, 'CONSENT_REQUEST_MASK': 0x03ff}
        original_9217 = settings['CONSENT_REQUEST_PREFIX'] | (9216 & settings['CONSENT_REQUEST_MASK'])
        assert original_9217 == 0x6400
        negative_source = helper.read_text()
        assert negative_source.count('private const val SETTINGS_PREFIX = 0x8000') == 1
        negative_source = negative_source.replace('private const val SETTINGS_PREFIX = 0x8000', 'private const val SETTINGS_PREFIX = 0x4000')
        save('OriginalRangeRequestCodes.kt', negative_source.encode())
        proof = '''import dev.aicore.app.phone.PhoneProviderConsentRequestCodes
import dev.aicore.app.phone.PhoneProviderConsentRequestCodesTest
import org.junit.internal.TextListener
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import kotlin.system.exitProcess

fun main() {
    val code = PhoneProviderConsentRequestCodes.settings(9_216)
    println("ORIGINAL_COLLISION code=" + code + " approvalOwns=" + PhoneProviderConsentRequestCodes.isApproval(code))
    val core = JUnitCore()
    core.addListener(TextListener(System.out))
    val result = core.run(Request.method(PhoneProviderConsentRequestCodesTest::class.java,
        "settingsLaunch9217PassesTheApprovalFirstResultGate"))
    println("NEGATIVE_COUNTS tests=" + result.runCount + " failures=" + result.failureCount + " ignored=" + result.ignoreCount)
    exitProcess(if (result.wasSuccessful()) 0 else 1)
}
'''
        save('OriginalCollisionCase.kt', proof.encode())
        result['negative_control'] = dict(baseline_revision=git('rev-parse', SOURCE_COMMIT + '^').decode().strip(),
            original_owner_bindings=original, original_launch_9217=original_9217,
            reconstructed_helper_sha256=sha(negative_source.encode()), exact_test_sha256=EXPECTED[TEST],
            method=METHOD, scope='One selected actual JUnit case against a helper copy restoring the original prefix; not an original APK build.')
        negative = compile_sources('negative-classes', [OUT / 'OriginalRangeRequestCodes.kt', test, OUT / 'OriginalCollisionCase.kt'])
        negative_log = run('negative-case', java + ['-cp', ':'.join(map(str, negative)), 'OriginalCollisionCaseKt'], expected_exit=1)
        assert 'ORIGINAL_COLLISION code=25600 approvalOwns=true' in negative_log
        assert 'NEGATIVE_COUNTS tests=1 failures=1 ignored=0' in negative_log
        assert 'expected:<41984> but was:<25600>' in negative_log
        result['negative_control'].update(tests_run=1, failures=1, ignored=0, exit_code=1, expected_failure_observed=True)
        result['source_unchanged_after'] = {p: digest(ROOT / p) == h for p, h in EXPECTED.items()}
        assert all(result['source_unchanged_after'].values()), 'working source changed during validation'
        result['qualified'] = True
    except BaseException as error:
        result.update(qualified=False, error_type=type(error).__name__)
        raise
    finally:
        result['harness_sha256'] = digest(Path(__file__))
        result['artifacts'] = {str(p.relative_to(OUT)): dict(bytes=p.stat().st_size, sha256=digest(p))
            for p in sorted(OUT.rglob('*')) if p.is_file() and p.name != 'results.json'}
        save('results.json', result)
    print(json.dumps(dict(qualified=result['qualified'], positive=result['positive'],
                         negative_expected_failure=result['negative_control']['expected_failure_observed'])), flush=True)


if __name__ == '__main__':
    main()
