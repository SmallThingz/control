"""New focused host controls only. Synthetic identities are not capture success.

No mocks/patches of inspectors or metrics: malformed miniature exports exercise
the real retained parser. Complete Android metric fixtures are deliberately absent.
"""
from pathlib import Path
import ast
import copy
import hashlib
import json
import sys

from offline_guard import install

HERE = Path(__file__).resolve().parent
audit_counts = install(HERE)
from routing import Router, LOCK_SHA256

router = Router()
root = HERE / '_control_evidence'
root.mkdir(exist_ok=False)
cases = []


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def write(name, raw):
    p = root / name
    p.parent.mkdir(exist_ok=True, parents=True)
    with p.open('xb') as stream:
        stream.write(raw)
    return dict(path=name, sha256=digest(raw), bytes=len(raw))


def doc(name, value):
    return write(name, (json.dumps(value, separators=(',', ':')) + '\n').encode())


def check(name, condition):
    if not condition:
        raise AssertionError(name)
    cases.append(dict(name=name, status='PASS'))


def text(report):
    return json.dumps(report, sort_keys=True)


profiles, builds = {}, {}
for role, arm in router._lock['arms'].items():
    profiles[role] = write(role + '-profile.json', Path(arm['profile']['path']).read_bytes())
    builds[role] = dict(arm['build'], receipt=write(role + '-seal.json', Path(arm['receipt']['path']).read_bytes()))
protocol = doc('protocol.json', {'synthetic_control_only': True})


def fixture(label, role, *, wrong_test=False, wrong_arm=False, partial=False,
            bad_export=False, recorded_failure=False, mode='perf-active'):
    # Every variant is newly generated; no retained or earlier raw file is rewritten.
    identity = router._lock['arms'][role]['build']
    wire = router._lock['arms']['candidate' if role == 'baseline' else 'baseline']['build'] if wrong_arm else identity
    m = router._candidate
    terminal = dict(qa_phase='perf_capture_finished', qa_mode=mode, perf_mode=mode,
                    qa_contract=m.wide.CONTRACT, qa_selection=m.wide.SELECTION,
                    physical_window_contract=m.wide.VERSION,
                    qa_target_package='app.smallthingz.control.uiqa.cloud',
                    verified_app_sha256=wire['controlqa_app_sha256'],
                    verified_test_sha256='0' * 64 if wrong_test else wire['controlqa_test_sha256'],
                    operator_source_revision=wire['controlqa_source_revision'],
                    operator_library_revision=wire['controlqa_library_revision'],
                    verified_certificate_sha256=m.wide.CERT,
                    perf_workload_version=m.WORKLOAD_V3,
                    perf_workload_complete='false', perf_idle_status='not_scheduled')
    proof = dict(identity, format=m.WORKLOAD_V3, mode=mode, data_kind='synthetic_test',
                 failures=[], workload_complete=False, functional_work_complete=False,
                 recorder_closed=False, tasks_closed=False, navigation_cycles=100,
                 edit_cycles=100, theme_cycles=100, idle_samples=0,
                 idle_scheduled=mode == 'perf-record', idle_requested_ms=600000 if mode == 'perf-record' else 0,
                 idle_status='incomplete' if mode == 'perf-record' else 'not_scheduled',
                 idle_completed=False, physical_display_id=0, environment=[])
    exports = {'workload.json': doc(label + '/workload.json', proof),
               'summary.json': doc(label + '/summary.json', {}),
               'records.jsonl': write(label + '/records.jsonl', b'{}\n')}
    lines = []
    def status(row):
        lines.extend('INSTRUMENTATION_STATUS: ' + k + '=' + str(v) for k, v in row.items())
        lines.append('INSTRUMENTATION_STATUS_CODE: 0')
    for name, spec in exports.items():
        status(dict(qa_phase='perf_file_begin', perf_file=name,
                    perf_raw_sha256=('f' * 64 if bad_export and name == 'workload.json' else spec['sha256']),
                    perf_raw_bytes=spec['bytes'], perf_session='synthetic-routing-only'))
    status(terminal)
    final = dict(terminal, physical_cleanup_complete='true',
                 physical_ime_selection_unchanged='true', physical_owned_activities='1')
    lines.extend('INSTRUMENTATION_RESULT: ' + k + '=' + str(v) for k, v in final.items())
    if recorded_failure:
        lines.append('INSTRUMENTATION_STATUS_CODE: -1')
    if not partial:
        lines.append('OK (2 tests)')
    transcript = write(label + '/transcript.txt', ('\n'.join(lines) + '\n').encode())
    retrieval = doc(label + '/retrieval.json', dict(transport_complete=not partial,
                    capture_receipt=terminal, files=exports))
    return dict(id=label, sequence=0, pair_index=0, role=role, mode=mode,
                transcript=transcript, retrieval=retrieval, failures=[])


def campaign(attempts):
    return dict(schema='control-perf-campaign-v2', data_kind='synthetic_test',
                per_arm_routing_sha256=LOCK_SHA256, observer_profiles=copy.deepcopy(profiles),
                builds=copy.deepcopy(builds), intended_geometry='1000x782@0',
                floating_window_contract=router._candidate.wide.VERSION,
                protocol={'workload_document': protocol, 'collector_source': protocol},
                attempts=copy.deepcopy(attempts))


def inspect(attempt):
    return router.inspect_attempt(attempt, builds[attempt['role']], root,
                                  'synthetic_test', '1000x782@0', profiles)[0]


def rejected(data, expected):
    report = router.analyze(data, root)
    return report['status'] == 'invalid' and expected in text(report)


# Text-exact derivation demonstrates no omitted/replaced original campaign checks.
source = Path(router._lock['modules']['analyze_recordings']['path']).read_text()
node = next(n for n in ast.parse(source).body if isinstance(n, ast.FunctionDef) and n.name == 'analyze_campaign')
expected = ast.get_source_segment(source, node) + '\n'
expected = expected.replace('def analyze_campaign(data, root):', 'def analyze_campaign(data, root, route):', 1)
expected = expected.replace('    try:\n        require(data["schema"]', '    try:\n        route.validate_campaign(data, root)\n        require(data["schema"]', 1)
expected = expected.replace(' = inspect_attempt(attempt,', ' = route.inspect_attempt(attempt,', 1)
expected = expected.replace('data.get("observer_profile"))', 'data.get("observer_profiles"))', 1)
actual = (HERE / 'campaign.py').read_text().partition('from analyze_recordings import *\n\n')[2]
check('campaign_all_original_checks_text_exact_except_four_routing_edits', actual == expected)
a = router._contexts['baseline'].load('analyze_recordings')
b = router._contexts['candidate'].load('analyze_recordings')
check('isolated_modules_and_bound_globals', a is not b and a.wide is not b.wide
      and a.inspect_attempt.__globals__['wide'] is a.wide
      and b.inspect_attempt.__globals__['wide'] is b.wide)
check('strict_inspect_and_metric_bytecode_unchanged_between_contexts', all(
    getattr(a, n).__code__.co_code == getattr(b, n).__code__.co_code
    for n in ('inspect_attempt', 'v3_runner', 'describe_block', 'compare_block', 'active_cpu_cost')))
check('no_global_module_registration', all(n not in sys.modules for n in (
    'analyze_recordings', 'perf_wide_binding', 'fixed_baseline.analyze_recordings')))

aa = fixture('valid-A', 'baseline')
bb = fixture('valid-B', 'candidate')
for attempt in (aa, bb, aa):
    out = inspect(attempt)
    check('valid_identity_routing_' + attempt['id'] + '_' + str(len(cases)),
          out['per_arm_routing']['identity_receipts_valid'] is True
          and out['per_arm_routing']['profile_sha256'] == profiles[attempt['role']]['sha256']
          and out['issues'] and out['qualification'] == 'insufficient')
check('A_B_A_does_not_switch_binder_identities', a.wide.SOURCE.startswith('76d0') and b.wide.SOURCE.startswith('26fb'))

base = campaign([aa, bb])
router.validate_campaign(base, root)
check('both_exact_profile_and_seal_bindings_accepted', True)
v = copy.deepcopy(base);v['observer_profiles']['baseline'] = profiles['candidate']
check('wrong_arm_profile_rejected', rejected(v, 'wrong arm profile/receipt hash'))
v = copy.deepcopy(base);v['builds']['baseline'] = builds['candidate']
check('wrong_arm_build_rejected', rejected(v, 'wrong sealed arm build'))
v = copy.deepcopy(base);v['builds']['baseline']['controlqa_test_sha256'] = '0' * 64
check('wrong_expected_observer_rejected', rejected(v, 'wrong sealed arm build'))
v = copy.deepcopy(base);v['builds']['candidate']['receipt'] = builds['baseline']['receipt']
check('wrong_arm_seal_rejected', rejected(v, 'wrong arm profile/receipt hash'))
v = copy.deepcopy(base);v['observer_profile'] = profiles['candidate']
check('legacy_common_profile_rejected', rejected(v, 'ambiguous legacy'))
v = copy.deepcopy(base);v['observer_profiles']['baseline']['path'] = '../escape.json'
check('profile_path_escape_rejected', rejected(v, 'relative contained evidence path'))
v = copy.deepcopy(base);v['per_arm_routing_sha256'] = '0' * 64
check('wrong_routing_lock_rejected', rejected(v, 'unbound per-arm routing'))
v = copy.deepcopy(base);v['floating_window_contract'] = a.USB_V4
check('legacy_window_route_rejected', rejected(v, 'exact wide contract'))

bad_observer = inspect(fixture('wrong-observer', 'candidate', wrong_test=True))
check('wrong_observer_in_actual_parser_receipts_rejected',
      not bad_observer['per_arm_routing']['identity_receipts_valid']
      and 'terminal/build identity mismatch' in text(bad_observer))
bad_arm = inspect(fixture('wrong-wire-arm', 'baseline', wrong_arm=True))
check('wrong_arm_in_actual_parser_receipts_rejected',
      not bad_arm['per_arm_routing']['identity_receipts_valid']
      and 'terminal/build identity mismatch' in text(bad_arm))
partial = inspect(fixture('partial', 'candidate', partial=True))
check('partial_retrieval_and_final_cleanup_failure_retained',
      'incomplete retrieval' in text(partial) and 'missing final OK' in text(partial))
bad_export = inspect(fixture('wrong-export', 'baseline', bad_export=True))
check('export_integrity_failure_retained', 'retrieval/original-transcript export mismatch' in text(bad_export))

idle_a = fixture('idle-A', 'baseline', mode='perf-record')
idle_b = fixture('idle-B', 'candidate', mode='perf-record')
attempts = []
for sequence, (mode, pair, role) in enumerate(a.planned_slots()):
    original = (aa if role == 'baseline' else bb) if mode == 'perf-active' else (idle_a if role == 'baseline' else idle_b)
    attempt = dict(original, id='slot-' + str(sequence), sequence=sequence, pair_index=pair)
    attempts.append(attempt)
valid_order = campaign(attempts)
report = router.analyze(valid_order, root)
check('valid_global_routing_order_all_twelve_attempts_preserved',
      len(report['attempts']) == 12 and not report['campaign_issues']
      and all(x['per_arm_routing']['identity_receipts_valid'] for x in report['attempts']))
check('identity_valid_synthetic_minis_never_capture_or_acceptance_pass',
      report['status'] == 'insufficient' and report['physical_performance_acceptance'] is False
      and report['whole_app_acceptance'] is False and all(x['issues'] for x in report['attempts']))
v = copy.deepcopy(valid_order);v['attempts'][0]['sequence'], v['attempts'][1]['sequence'] = 1, 0
check('reversed_pair_order_rejected_by_original_campaign', 'cohort order differs' in text(router.analyze(v, root)))
v = copy.deepcopy(valid_order);v['attempts'].pop()
check('missing_slot_retained', 'missing/duplicate slot' in text(router.analyze(v, root)))
v = copy.deepcopy(valid_order);v['attempts'][1]['id'] = v['attempts'][0]['id']
check('duplicate_attempt_rejected', rejected(v, 'duplicate attempt ID'))
v = copy.deepcopy(valid_order);v['attempts'][1]['sequence'] = 0
check('duplicate_sequence_rejected', rejected(v, 'duplicate attempt sequence'))
v = copy.deepcopy(valid_order);v['attempts'][0]['failures'] = ['synthetic original failure']
failure_report = router.analyze(v, root)
check('recorded_failure_never_survivor_pooled', failure_report['status'] == 'fail'
      and 'synthetic original failure' in text(failure_report))
negative = inspect(fixture('negative-wire', 'candidate', recorded_failure=True))
check('negative_wire_failure_retained', bool(negative['failures']))

# These raise audit events only; no network connection/process/device operation is attempted.
for event, args in [('socket.connect', (None, ('invalid', 0))),
                    ('subprocess.Popen', ('forbidden', [], None, None)),
                    ('open', ('/dev/forbidden-control', 'r', 0))]:
    blocked = False
    try:
        sys.audit(event, *args)
    except PermissionError:
        blocked = True
    check('audit_denies_' + event, blocked)

for role, context in router._contexts.items():
    for name, spec in context._specs.items():
        check('source_unchanged_' + role + '_' + name,
              digest(Path(spec['path']).read_bytes()) == spec['sha256'])
result = dict(status='PASS_FOCUSED_SYNTHETIC_ROUTING_CONTROLS', passed=len(cases), cases=cases,
              routing_sha256=LOCK_SHA256, audit=audit_counts,
              limit='Valid routing/identity only; miniature exports deliberately fail capture completeness. No valid full capture or numerical performance qualification was fabricated. All strict inspectors/metric functions ran unchanged; no mocks or monkeypatches.',
              no_network_process_device=True, device_runtime=False, performance_acceptance=False)
with (HERE / 'CONTROLS_RESULT.json').open('x') as stream:
    json.dump(result, stream, indent=2, sort_keys=True);stream.write('\n')
print(json.dumps({'status': result['status'], 'passed': result['passed'], 'audit': audit_counts}))
