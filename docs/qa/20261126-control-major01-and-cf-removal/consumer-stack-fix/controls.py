"""Focused new offline consumer controls. No old suites or runtime actions.

Only the actual case is real evidence. Mutations exist in memory with explicitly
synthetic matching channel receipts; they are rejection controls, never captures.
"""
import ast
import builtins
import copy
import hashlib
import json
import os
from pathlib import Path
import sys
from types import ModuleType

HERE = Path(__file__).resolve().parent
INPUTS_SHA = 'c2d51640e9201f517f70d7c7df1e627fdcec435b4bd3ab8b63b84416f5551fda'


def audit(event, args):
    if event.startswith(('socket.', 'subprocess.', 'ctypes.', 'pty.')) or event in (
            'os.system', 'os.fork', 'os.forkpty', 'os.posix_spawn', 'os.exec'):
        raise PermissionError('offline control forbids process/network')
    if event == 'open' and isinstance(args[0], (str, bytes, os.PathLike)):
        path = Path(os.fsdecode(args[0])).resolve()
        if path == Path('/dev') or Path('/dev') in path.parents:
            raise PermissionError('offline control forbids device')
        mode, flags = args[1:3]
        writing = (isinstance(mode, str) and any(c in mode for c in 'wax+')) or (
            isinstance(flags, int) and flags & (os.O_WRONLY | os.O_RDWR | os.O_CREAT | os.O_TRUNC))
        if writing and not path.is_relative_to(HERE):
            raise PermissionError('control output must be new child evidence')


sys.addaudithook(audit)


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def descriptor(p):
    raw = p.read_bytes()
    return dict(path=str(p), bytes=len(raw), sha256=sha(raw))


def save(name, obj):
    with (HERE / name).open('x') as stream:
        json.dump(obj, stream, indent=2, sort_keys=True);stream.write('\n')
    return descriptor(HERE / name)


lock_raw = (HERE / 'INPUTS.json').read_bytes()
assert sha(lock_raw) == INPUTS_SHA
lock = json.loads(lock_raw)
raws = {}
for name, spec in lock.items():
    p = Path(spec['path']);raws[name] = p.read_bytes()
    assert len(raws[name]) == spec['bytes'] and sha(raws[name]) == spec['sha256']


def load(name, raw, dependencies=None):
    dependencies = dependencies or {}
    def importer(name, globals=None, locals=None, fromlist=(), level=0):
        if name in dependencies:
            return dependencies[name]
        if level or name not in {'base64', 'hashlib', 'json', 'os', 'pathlib', 're'}:
            raise ImportError(name)
        return builtins.__import__(name, globals, locals, fromlist, level)
    module = ModuleType(name)
    module.__builtins__ = dict(vars(builtins), __import__=importer)
    exec(compile(raw, name, 'exec'), module.__dict__)
    return module


parent_artwork = load('parent_artwork', raws['parent_artwork'])
child_artwork = load('child_artwork', raws['child_artwork'])
parent = load('parent_evaluator', raws['parent_evaluator'], {'artwork_export': parent_artwork})
child = load('child_evaluator', raws['child_evaluator'], {'artwork_export': child_artwork})
stdout = raws['actual_raw'];stderr = raws['actual_stderr']
terminal = json.loads(raws['actual_terminal']);binding = json.loads(raws['actual_binding'])
cases = []


def check(name, condition, **detail):
    if not condition:
        raise AssertionError(name)
    cases.append(dict(name=name, status='PASS', **detail))


def reject(name, data, reason):
    try:
        child.frames(data)
    except child.Hold as error:
        check(name, str(error) == reason, reason=str(error), synthetic_raw_sha256=sha(data))
    else:
        raise AssertionError(name + ': incorrectly accepted')


def synthetic_terminal(data):
    # In-memory fixture only; never overwrites the real terminal receipt.
    value = copy.deepcopy(terminal)
    for suffix in ('bytes', 'delivered_bytes'):
        value['stdout_' + suffix] = len(data)
    for suffix in ('sha256', 'delivered_sha256'):
        value['stdout_' + suffix] = sha(data)
    return value


def failed_evaluation(name, data, reason, negative=None):
    result = child.evaluate(data, stderr, synthetic_terminal(data), binding)
    check(name, result['passed'] is False and reason in result['reason']
          and (negative is None or negative in result['negative_phases']),
          reason=result['reason'], negative_phases=result['negative_phases'])
    return result


# Preserve the full source/API outside frames, including all artwork oracle code.
old = raws['parent_evaluator'].decode();new = raws['child_evaluator'].decode()
old_tree, new_tree = ast.parse(old), ast.parse(new)
old_frame = next(n for n in old_tree.body if isinstance(n, ast.FunctionDef) and n.name == 'frames')
new_frame = next(n for n in new_tree.body if isinstance(n, ast.FunctionDef) and n.name == 'frames')
check('only_frames_source_span_changes', old.replace(ast.get_source_segment(old, old_frame), '<FRAMES>') ==
      new.replace(ast.get_source_segment(new, new_frame), '<FRAMES>'))
check('frames_signature_and_return_API_unchanged', ast.dump(old_frame.args) == ast.dump(new_frame.args))
check('artwork_export_all_bytes_unchanged', raws['parent_artwork'] == raws['child_artwork'])
check('actual_stdout_exact_expected', len(stdout) == 1126520 and sha(stdout) ==
      'b819b1070a7030c9c9f7961729c4ecb357b7f33ff04d755a464346a225c2b305')

try:
    parent.frames(stdout)
except parent.Hold as error:
    check('parent_fails_actual_selected_JUnit_multiline_stack', str(error) == 'unframed_or_nonstream_continuation')
else:
    raise AssertionError('parent unexpectedly accepted actual raw')
parent_result = parent.evaluate(stdout, stderr, terminal, binding)
check('parent_actual_artwork_unavailable_campaign_failed', parent_result['passed'] is False
      and parent_result['artwork']['transport_valid'] is False
      and parent_result['artwork']['reason'] == 'unframed_or_nonstream_continuation')
parsed = child.frames(stdout)
junit = [(row, code) for kind, row, code in parsed if kind == 'status' and 'qa_phase' not in row]
check('fixed_actual_selected_JUnit_failure_preserved', len(junit) == 2 and [code for row, code in junit] == ['1', '-2'])
lines = stdout.decode().splitlines()
stack_value = lines[6482].partition('stack=')[2] + '\n' + '\n'.join(lines[6483:6560])
check('actual_stack_value_preserved_verbatim', junit[1][0]['stack'] == stack_value)
actual_result = child.evaluate(stdout, stderr, terminal, binding)
check('fixed_actual_campaign_still_FAIL_negative_restoration', actual_result['passed'] is False
      and actual_result['reason'] == 'negative_phase_anywhere'
      and actual_result['negative_phases'] == ['major_ui_theme_restoration_required'])
check('fixed_actual_transport_available_without_campaign_PASS', actual_result['artwork']['transport_valid'] is True
      and actual_result['artwork']['transfer_complete'] is True
      and actual_result['artwork']['campaign_acceptance'] is False
      and actual_result['artwork']['pixel_oracle_pass'] is False)
transport = child_artwork.inspect(stdout, stderr, terminal, binding, child)
existing = json.loads(raws['existing_extraction'])
expected = {(f['observation'], f['name']): f for f in existing['files']}
count = payload = 0
for obs in transport['observations']:
    for name, raw in obs['files'].items():
        spec = expected[(obs['index'], name)]
        assert raw == Path(spec['path']).read_bytes()
        assert len(raw) == spec['bytes'] and sha(raw) == spec['sha256']
        count += 1;payload += len(raw)
check('all_twenty_original_payloads_exact_existing_extraction', count == 20 and payload == 464220,
      payload_files=count, payload_bytes=payload)


def ordinary(stack='java.lang.AssertionError: fixture\n\tat example.Fixture.run(Fixture.java:1)\nCaused by: java.lang.IllegalStateException: fixture\n\t... 1 more',
             code='-2', changed=None, extra=''):
    values = dict(class_=child.CLASS, current='1', id='AndroidJUnitRunner', numtests='1', stack=stack, test=child.METHOD)
    values.update(changed or {})
    body = ''.join('INSTRUMENTATION_STATUS: ' + ('class' if k == 'class_' else k) + '=' + v + '\n'
                   for k, v in values.items()) + extra
    return (body + 'INSTRUMENTATION_STATUS_CODE: ' + code + '\n'
            + 'INSTRUMENTATION_RESULT: stream=\nFAILURES!!!\nTests run: 1,  Failures: 1\n'
            + 'INSTRUMENTATION_CODE: -1\n').encode()


small = ordinary()
check('bounded_selected_failure_fixture_accepted_as_failure_record', child.frames(small)[0][2] == '-2')
for key, value in [('class_', 'wrong.Class'), ('test', 'wrongMethod'), ('id', 'WrongRunner'),
                   ('current', '2'), ('numtests', '2')]:
    reject('wrong_junit_' + key, ordinary(changed={key: value}), 'stack_requires_selected_junit_failure')
for code in ('0', '1'):
    reject('stack_not_allowed_for_success_or_start_' + code, ordinary(code=code), 'stack_requires_selected_junit_failure')
for field in ('qa_phase', 'physical_cleanup_complete', 'artwork_file', 'restoration_required', 'unexpected'):
    reject('mixed_or_unknown_field_after_stack_' + field,
           ordinary(extra='INSTRUMENTATION_STATUS: ' + field + '=x\n'), 'stack_requires_selected_junit_failure')
reject('protocol_field_before_stack', b'INSTRUMENTATION_STATUS: qa_phase=major_ui_theme_restoration_required\n' + small,
       'stack_outside_ordinary_junit')
reject('stack_in_final_result', b'INSTRUMENTATION_RESULT: stack=java.lang.AssertionError: x\n\tat x.y(z:1)\nINSTRUMENTATION_CODE: -1\n',
       'stack_outside_ordinary_junit')
reject('duplicate_stack_key', ordinary(extra='INSTRUMENTATION_STATUS: stack=x\n'), 'duplicate_or_bad_field')
reject('duplicate_test_key', ordinary(extra='INSTRUMENTATION_STATUS: test=x\n'), 'duplicate_or_bad_field')
reject('bad_field_name', ordinary(extra='INSTRUMENTATION_STATUS: bad-key=x\n'), 'duplicate_or_bad_field')
reject('unknown_instrumentation_prefix', ordinary(stack='java.lang.AssertionError: x\nINSTRUMENTATION_UNKNOWN: x'),
       'unframed_or_nonstream_continuation')
reject('arbitrary_text_is_not_a_stack_continuation', ordinary(stack='java.lang.AssertionError: x\nnot a stack line'),
       'unexpected_junit_stack_continuation')
reject('arbitrary_nonstream_continuation_still_rejected', b'INSTRUMENTATION_STATUS: class=x\nunframed\n',
       'unframed_or_nonstream_continuation')
reject('mixed_status_result_bundle', ordinary(extra='INSTRUMENTATION_RESULT: stream=x\n'), 'mixed_bundle')
reject('missing_final_newline', small[:-1], 'partial_stdout')
reject('missing_terminal', small.rsplit(b'INSTRUMENTATION_CODE:', 1)[0], 'incomplete_stream')
reject('empty_stack', ordinary(stack=''), 'empty_junit_stack')
reject('stack_byte_bound', ordinary(stack='x' * 65537), 'junit_stack_bound')
reject('stack_line_bound', ordinary(stack='java.lang.AssertionError: x' + '\n\tat x.y(z:1)' * 512), 'junit_stack_bound')

late = stdout + b'INSTRUMENTATION_STATUS: qa_phase=physical_theme_recreation_failed\n'
reject('late_negative_cannot_be_framed_as_success', late, 'data_after_terminal')
failed_evaluation('late_negative_retained_even_when_framing_rejected', late, 'artwork_transport:data_after_terminal',
                  'physical_theme_recreation_failed')
mixed = stdout.replace(b'INSTRUMENTATION_STATUS: stack=',
                       b'INSTRUMENTATION_STATUS: qa_phase=physical_startup_failed\nINSTRUMENTATION_STATUS: stack=', 1)
failed_evaluation('mixed_negative_retained_on_stack_rejection', mixed, 'stack_outside_ordinary_junit', 'physical_startup_failed')
failed_evaluation('synthetic_JUnit_failure_never_campaign_pass', small, 'artwork_transport:')

for field, value in [('stdout_eof_observed', False), ('stderr_eof_observed', False),
                     ('stdout_lost_bytes', 1), ('stderr_lost_bytes', 1),
                     ('stdout_sha256', '0' * 64), ('stdout_bytes', len(stdout) - 1), ('signal', 9)]:
    bad_terminal = dict(terminal, **{field: value})
    result = child.evaluate(stdout, stderr, bad_terminal, binding)
    check('original_transport_guard_' + field, result['passed'] is False and result['artwork']['transport_valid'] is False)
altered = stdout.replace(b'artwork_chunk_index=1\n', b'artwork_chunk_index=9\n', 1)
failed_evaluation('chunk_order_still_rejected', altered, 'chunk_order')
needle = b'INSTRUMENTATION_STATUS: artwork_base64='
offset = stdout.index(needle) + len(needle)
altered = stdout[:offset] + (b'A' if stdout[offset:offset+1] != b'A' else b'B') + stdout[offset+1:]
failed_evaluation('chunk_payload_hash_still_rejected', altered, 'file_length_or_digest')

for name, spec in lock.items():
    check('immutable_input_' + name, descriptor(Path(spec['path'])) == spec)
actual_record = save('ACTUAL_RESULT.json', {
    'schema': 'control-major-consumer-stack-actual-result-v1', 'raw': lock['actual_raw'],
    'terminal': lock['actual_terminal'], 'binding': lock['actual_binding'],
    'parent_evaluation': parent_result, 'child_evaluation': actual_result,
    'junit': {'start_code': '1', 'failure_code': '-2', 'tests': 1, 'failures': 1,
              'stack_sha256': sha(junit[1][0]['stack'].encode()),
              'final_summary': 'Tests run: 1,  Failures: 1'},
    'existing_extraction': lock['existing_extraction'],
    'exact_original_payload_files_compared': count, 'payload_bytes': payload,
    'artwork_output_directories': existing['output_directories'],
    'campaign_acceptance': False, 'runtime_acceptance': False,
    'note': 'No sanitization or stream rewrite. Parent and child evaluated exact raw bytes. Existing original payload files reused without image editing or re-export.'})
result = dict(status='PASS_FOCUSED_PARENT_FAILING_CHILD_DIAGNOSTIC_CONTROLS',
              passed=len(cases), cases=cases, actual_result=actual_record,
              inputs_sha256=INPUTS_SHA, no_old_suites=True, no_device_RD_build_network_process=True,
              synthetic_controls='In-memory malformed/bounded streams with explicitly synthetic channel receipts only; no rewritten actual evidence.',
              campaign_acceptance=False, actual_JUnit_failure_retained=True)
save('CONTROLS_RESULT.json', result)
print(json.dumps({'status': result['status'], 'passed': len(cases), 'actual_campaign_passed': actual_result['passed'],
                  'actual_diagnostic_files': count, 'actual_reason': actual_result['reason']}))
