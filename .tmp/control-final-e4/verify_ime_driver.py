#!/usr/bin/env python3
"""Offline pin/schema/CLI/result checks only; no Android or workload execution."""
import argparse
import ast
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import types

ROOT = Path(__file__).resolve().parents[2]
HERE = Path(__file__).resolve().parent
OLD_SHA = '885681acfdec4c49657cf5e0d6036e9b03be922326d75468600c3e8e6436e24f'
APP = 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'
SOURCE = 'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIBRARY = 'e17bec64e38a2d4f1758f993dc1199a57b321a1a'
WRAPPER = ROOT/'docs/qa/20261124-control-app/performance/campaign2-binding/root_wrapper.py'
ADAPTER = WRAPPER.with_name('run_interface.py')

def identity(path):
    with path.open('rb') as stream:
        digest = hashlib.file_digest(stream, 'sha256').hexdigest()
    return dict(path=str(path.relative_to(ROOT)), bytes=path.stat().st_size, sha256=digest)

def constants(raw):
    result = {}
    for node in ast.parse(raw).body:
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            try:
                result[node.targets[0].id] = ast.literal_eval(node.value)
            except (ValueError, TypeError):
                pass
    return result

def module(name, raw):
    result = types.ModuleType(name)
    exec(compile(raw, name, 'exec'), result.__dict__)
    return result

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--wrapper-sha256', required=True)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    if not re.fullmatch('[0-9a-f]{64}', args.wrapper_sha256):
        parser.error('full lowercase wrapper SHA-256 required')
    os.umask(0o077)
    args.output.mkdir(mode=0o700)
    report = dict(scope='Offline pin-only equivalence, schema, CLI and result parser checks; no runtime acceptance.',
                  command=[sys.executable, *sys.argv], checks={}, inputs={})
    def check(name, condition):
        report['checks'][name] = bool(condition)
        if not condition:
            raise AssertionError(name)
    def save(name, content):
        with (args.output/name).open('xb') as stream:
            stream.write(content)
    try:
        old = ROOT/'.tmp/control-final-107/run-ime-v8.py'
        driver = HERE/'run-ime-v8.py'
        paths = [old, driver, WRAPPER, ADAPTER, ROOT/'.tmp/onboarding-e17-runtime/run_headless.py',
                 ROOT/'scripts/qa_recovery.py', HERE/'signing-receipt.json', HERE/'app-audit.json',
                 HERE/'control-uiqa.apk', Path(__file__)]
        report['inputs'] = {str(p.relative_to(ROOT)): identity(p) for p in paths}
        check('historical_driver_unchanged', identity(old)['sha256'] == OLD_SHA)
        check('actual_wrapper_digest', identity(WRAPPER)['sha256'] == args.wrapper_sha256)
        expected = old.read_text()
        replacements = [
            ('090/107/e17/common-v8', 'f233/e4/e17/common-v8'),
            ('new090 fit evidence', 'new e4 fit evidence'),
            ('control-107-ime-fixture-v1', 'control-e4-ime-fixture-v1'),
            ('control-107-ime-admission-v1', 'control-e4-ime-admission-v1'),
            ("APP = '090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a'", "APP = '"+APP+"'"),
            ("SOURCE = '10707630765ddbe92544a5a4858d6809295f4015'", "SOURCE = '"+SOURCE+"'"),
            ("WRAPPER_SHA = '3d9d79bfdad22577d50716e648bc742840449b39b971c4028695b306729b6264'", "WRAPPER_SHA = '"+args.wrapper_sha256+"'"),
            ('final-107-physical-ime-v8-', 'final-e4-physical-ime-v8-'),
        ]
        for before, after in replacements:
            expected = expected.replace(before, after)
        raw = driver.read_bytes()
        check('exact_allowed_pin_schema_doc_changes_only', raw == expected.encode())
        compile(raw, str(driver), 'exec')
        m = module('e4_ime_under_review', raw)
        adapter = module('e4_ime_adapter', ADAPTER.read_bytes())
        wrapper_constants = constants(WRAPPER.read_bytes())
        check('wrapper_candidate_matches_signed_e4', wrapper_constants['APP_IDENTITIES']['candidate'] == (APP, SOURCE, LIBRARY))
        check('adapter_and_wrapper_dependencies', identity(ADAPTER)['sha256'] == m.ADAPTER_SHA == wrapper_constants['ADAPTER_SHA']
              and identity(ROOT/'scripts/qa_recovery.py')['sha256'] == wrapper_constants['QA_SHA']
              and identity(ROOT/'.tmp/onboarding-e17-runtime/run_headless.py')['sha256'] == m.IO_SHA
              and wrapper_constants['OBSERVER_SHA'] == m.OBSERVER)
        signing = json.loads((HERE/'signing-receipt.json').read_text())
        audit = json.loads((HERE/'app-audit.json').read_text())
        apk = identity(HERE/'control-uiqa.apk')
        check('signed_artifact_and_source_binding', apk['sha256'] == signing['signed_sha256'] == m.APP == APP
              and apk['bytes'] == signing['signed_bytes'] == 34564441
              and signing['source_revision'] == m.SOURCE == SOURCE
              and signing['library_revision'] == m.LIBRARY == LIBRARY)
        check('signed_package_audit', audit['result'] == 'pass' and len(audit['apks']) == 1
              and audit['apks'][0]['sha256'] == APP and audit['apks'][0]['package'] == m.PACKAGE
              and audit['apks'][0]['certificate_sha256'] == signing['certificate_sha256']
              == '52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654')
        dims = adapter.floating_tuple('1220x1952@0', adapter.WINDOW_V8)
        synthetic = dict(launch_rect=[0, 250, 1220, 2202])
        interface = m.interface(synthetic, dims, 'a'*64, 'b'*32, 'example.ime/.A')
        check('armed_ime_and_e4_identity_binding', interface['armed_status']['admitted_existing_ime'] == 'example.ime/.A'
              and interface['armed_status']['verified_app_sha256'] == APP
              and interface['armed_status']['operator_source_revision'] == SOURCE
              and interface['instrumentation_argv'][-1] == m.RUNNER)
        check('ime_selection_and_no_perf_geometry', interface['parameters']['class'] == m.CLASS
              and interface['parameters']['controlqa_mode'] == 'ime-smoke'
              and 'controlqa_geometry' not in interface['parameters'])
        binding_args = types.SimpleNamespace(geometry='1220x1952@0', fixture_sha256='a'*64,
            attempt_dir=m.BASE/'final-e4-physical-ime-v8-offline-synthetic')
        fixture = dict(schema='control-e4-ime-fixture-v1', app_sha256=APP, source_revision=SOURCE,
            library_revision=LIBRARY, observer_sha256=m.OBSERVER, helper_sha256=m.JAR_SHA,
            **dims, launch_rect=synthetic['launch_rect'], manual_reference_path=str(m.BASE/'synthetic-reference'),
            manual_reference_sha256='c'*64)
        admission = dict(schema='control-e4-ime-admission-v1', authorized=True, manual_fit_verified=True,
            onboarding_complete_verified=True, empty_editors_verified=True,
            attempt_name=binding_args.attempt_dir.name, fixture_sha256='a'*64, app_sha256=APP,
            observer_sha256=m.OBSERVER, boot_id='12345678-1234-1234-1234-123456789abc',
            foreground_component='example/.Activity', selected_ime='example.ime/.A', rotation=0,
            not_before_wall_ms=1, expires_wall_ms=60001)
        check('new_e4_fixture_admission_schema', m.bindings(fixture, admission, binding_args, adapter) == dims)
        for label, changed_fixture, changed_admission in [
            ('historical_fixture_rejected', dict(fixture, schema='control-107-ime-fixture-v1'), admission),
            ('historical_admission_rejected', fixture, dict(admission, schema='control-107-ime-admission-v1')),
            ('unapproved_admission_rejected', fixture, dict(admission, authorized=False)),
            ('historical_apk_rejected', dict(fixture, app_sha256='090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a'), admission),
        ]:
            rejected = False
            try:
                m.bindings(changed_fixture, changed_admission, binding_args, adapter)
            except m.Hold:
                rejected = True
            check(label, rejected)
        def junit(method):
            row = ''.join('INSTRUMENTATION_STATUS: '+k+'='+v+'\n' for k,v in
                          [('class',m.CLASS),('test',method),('current','1'),('numtests','1')])
            return row+'INSTRUMENTATION_STATUS_CODE: 1\n'+row+'INSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n'
        good = junit(m.METHOD)
        check('named_result_accepts_complete_case', m.result_checks(good, 0)['named_junit_pass'])
        check('named_result_rejects_wrong_case', not m.result_checks(junit('wrongCase'), 0)['named_junit_pass'])
        check('named_result_rejects_missing_terminal', not m.result_checks(good.replace('INSTRUMENTATION_CODE: -1\n',''), 0)['named_junit_pass'])
        check('named_result_rejects_duplicate_ok', not m.result_checks(good+'OK (1 test)\n', 0)['named_junit_pass'])
        check('named_result_rejects_nonzero_exit', not m.result_checks(good, 1)['named_junit_pass'])
        report['cli_commands'] = []
        for label, argv, expected_exit in [('help',[sys.executable,'-B',str(driver),'--help'],0),
                                           ('required-args',[sys.executable,'-B',str(driver)],2)]:
            result = subprocess.run(argv, cwd=ROOT, capture_output=True)
            save(label+'.stdout', result.stdout); save(label+'.stderr', result.stderr)
            report['cli_commands'].append(dict(argv=argv, exit_code=result.returncode))
            check('cli_'+label, result.returncode == expected_exit)
        check('historical_driver_still_unchanged', identity(old)['sha256'] == OLD_SHA)
        report['result'] = 'PASS'
    except Exception as error:
        report.update(result='FAIL', error=type(error).__name__+': '+str(error))
    save('report.json', (json.dumps(report, indent=2, sort_keys=True)+'\n').encode())
    print(json.dumps({'result':report['result'],'checks':len(report['checks']),
                      'passed':sum(report['checks'].values()),'report':str(args.output/'report.json')}))
    return 0 if report['result'] == 'PASS' else 1

if __name__ == '__main__':
    raise SystemExit(main())
