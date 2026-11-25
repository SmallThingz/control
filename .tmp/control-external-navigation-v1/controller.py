#!/usr/bin/env python3
"""One normal-input navigation arm. No launch, instrumentation, repair or retry."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import time
import types

SCHEMA = 'control-external-navigation-ledger-v1'
QA = 'app.smallthingz.control.uiqa.cloud'
COMPONENT = QA + '/dev.aicore.app.phone.PhoneActivity'
ARMS = {
    'baseline': ('eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79', '058abc651e8f94963518fcfb81737105f26b9cac', '2ad480784da8e6a7724d1081d09b28a095fd9783'),
    'candidate': ('903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f', 'bd555487b3c746c65006b606fe1dab2ac7197977', 'a0e6cc74e6a5b16e4a4717e614d08aadab02ba88'),
}
RECT = [40, 300, 1040, 1900]
WORKLOAD = dict(cycles=100, transitions=200, return_settle_ms=250)
ENGINE_SHA = 'f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6'
READER_SHA = '6ef7fbb57aef5e5f12dca093005f137ab4c248c79f94f6c5227021c8c8e1dc71'


class Hold(Exception):
    pass


def need(ok, code):
    if not ok:
        raise Hold(code)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def encode(value):
    return (json.dumps(value, sort_keys=True, separators=(',', ':'), allow_nan=False) + '\n').encode()


def strict_json(raw):
    def pairs(values):
        out = {}
        for k, v in values:
            need(k not in out, 'duplicate_json_key')
            out[k] = v
        return out
    def constant(_):
        raise Hold('nonfinite_json')
    return json.loads(raw, object_pairs_hook=pairs, parse_constant=constant)


def integer(value, minimum=0):
    return type(value) is int and value >= minimum


def sha(value):
    return isinstance(value, str) and re.fullmatch('[0-9a-f]{64}', value) is not None


def identifier(value):
    return isinstance(value, str) and re.fullmatch('[A-Za-z0-9][A-Za-z0-9_-]{0,79}', value) is not None


def directory(path):
    path = Path(path)
    need(path.is_absolute() and '..' not in path.parts, 'absolute_path_required')
    fd = os.open('/', os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        for part in path.parts[1:]:
            new = os.open(part, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=fd)
            os.close(fd)
            fd = new
        return fd
    except BaseException:
        os.close(fd)
        raise


def private_input(path, expected, code=False):
    path = Path(path)
    need(sha(expected), 'input_hash_required')
    parent = directory(path.parent)
    try:
        ps = os.fstat(parent)
        need(ps.st_uid == os.geteuid() and (stat.S_IMODE(ps.st_mode) & 0o022) == 0, 'input_parent_owner')
        if not code:
            need(stat.S_IMODE(ps.st_mode) == 0o700, 'private_input_parent')
        fd = os.open(path.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=parent)
        with os.fdopen(fd, 'rb') as stream:
            before = os.fstat(stream.fileno())
            need(stat.S_ISREG(before.st_mode) and before.st_uid == os.geteuid() and before.st_nlink == 1, 'input_regular_owner')
            mode = stat.S_IMODE(before.st_mode)
            need(mode & 0o022 == 0 and (code or mode in (0o400, 0o600)), 'input_mode')
            raw = stream.read()
            after = os.fstat(stream.fileno())
            fields = ('st_dev','st_ino','st_mode','st_uid','st_nlink','st_size','st_mtime_ns','st_ctime_ns')
            need(all(getattr(before, k) == getattr(after, k) for k in fields), 'input_changed')
    finally:
        os.close(parent)
    need(digest(raw) == expected, 'input_hash_mismatch')
    return raw


def module(path, expected):
    raw = private_input(path, expected, code=True)
    mod = types.ModuleType(Path(path).stem)
    mod.__file__ = str(path)
    exec(compile(raw, str(path), 'exec'), mod.__dict__)
    return mod


def validate_profile(p):
    need(type(p) is dict and set(p) == {'schema','attempt_id','pair_id','arm','identity','transport','caller','geometry','policy','visual','qualification_receipt_sha256'}, 'profile_fields')
    need(p['schema'] == 'control-external-navigation-profile-v1', 'profile_schema')
    need(identifier(p['attempt_id']) and identifier(p['pair_id']) and p['arm'] in ARMS, 'profile_selection')
    i = p['identity']
    need(type(i) is dict and set(i) == {'package','apk_sha256','source_revision','library_revision','boot_id','uid','pid','process_start_ticks','clock_ticks_per_second','process_start_boottime_ns','task','activity','window','component'}, 'identity_fields')
    need(tuple(i[k] for k in ('apk_sha256','source_revision','library_revision')) == ARMS[p['arm']], 'exact_arm_required')
    need(i['package'] == QA and i['component'] == COMPONENT, 'exact_package')
    need(isinstance(i['boot_id'], str) and re.fullmatch('[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}', i['boot_id']), 'boot_id')
    need(all(integer(i[k], 1) for k in ('uid','pid','process_start_ticks','clock_ticks_per_second','task')) and i['uid'] >= 10000, 'identity_integer')
    need(all(isinstance(i[k], str) and re.fullmatch('[0-9a-f]+', i[k]) for k in ('activity','window')), 'window_tokens')
    birth = {'lower_ns': i['process_start_ticks'] * 10**9 // i['clock_ticks_per_second'], 'upper_ns': ((i['process_start_ticks'] + 1) * 10**9 + i['clock_ticks_per_second'] - 1) // i['clock_ticks_per_second']}
    need(type(i['process_start_boottime_ns']) is dict and all(type(v) is int for v in i['process_start_boottime_ns'].values()) and i['process_start_boottime_ns'] == birth, 'birth_tick_interval')
    t = p['transport']
    need(type(t) is dict and set(t) == {'serial','usb','transport_id'} and t['serial'] == 'MZONCYTO5DW8Y9S8' and t['usb'] == '3-2' and integer(t['transport_id'], 1), 'transport_binding')
    c = p['caller']
    need(type(c) is dict and set(c) == {'host_uid','device_uid','user','sdk','selinux_context'}, 'caller_fields')
    need(all(type(c[k]) is int for k in ('host_uid','device_uid','user','sdk')) and c['host_uid'] == os.geteuid() and (c['device_uid'],c['user'],c['sdk']) == (2000,0,36), 'caller_identity')
    need(isinstance(c['selinux_context'], str) and re.fullmatch('u:r:[a-z0-9_]+:s0', c['selinux_context']), 'caller_context')
    g = p['geometry']
    need(type(g) is dict and set(g) == {'rect','density_dpi','rotation','display_id','screenshot_size'}, 'geometry_fields')
    need(g['rect'] == RECT and all(type(x) is int for x in g['rect']) and all(type(g[k]) is int for k in ('density_dpi','rotation','display_id')) and (g['density_dpi'],g['rotation'],g['display_id']) == (421,0,0), 'exact_geometry')
    need(type(g['screenshot_size']) is list and len(g['screenshot_size']) == 2 and all(integer(x, 1) for x in g['screenshot_size']) and g['screenshot_size'][0] >= RECT[2] and g['screenshot_size'][1] >= RECT[3], 'screenshot_dimensions')
    policy = p['policy']
    need(type(policy) is dict and set(policy) == {'dispatch_max_age_ms','visual_policy','input_method','retry_allowed'}, 'policy_fields')
    need(integer(policy['dispatch_max_age_ms'], 1) and policy['dispatch_max_age_ms'] <= 60000 and policy['visual_policy'] == 'exact_rgb_full_content' and policy['input_method'] == 'shell_input_display0_tap' and policy['retry_allowed'] is False, 'policy_values')
    need(sha(p['qualification_receipt_sha256']), 'normal_fit_receipt_required')
    v = p['visual']
    need(type(v) is dict and set(v) == {'home','settings'}, 'visual_states')
    for state in ('home','settings'):
        row = v[state]
        need(type(row) is dict and set(row) == {'reference_path','reference_sha256','tap'}, 'visual_fields')
        need(isinstance(row['reference_path'], str) and Path(row['reference_path']).is_absolute() and sha(row['reference_sha256']), 'visual_reference')
        xy = row['tap']
        need(type(xy) is list and len(xy) == 2 and all(type(x) is int for x in xy) and RECT[0] < xy[0] < RECT[2] and RECT[1] < xy[1] < RECT[3], 'tap_inside_owned_content')
    need(v['home']['reference_sha256'] != v['settings']['reference_sha256'], 'distinct_visual_states')


def validate_admission(a, p, profile_sha):
    need(type(a) is dict and set(a) == {'schema','authorized','attempt_id','profile_sha256','issued_wall_ms','start_expires_wall_ms','normal_fixture_qualified','capability_checked','capture_ready_sha256'}, 'admission_fields')
    need(a['schema'] == 'control-external-navigation-admission-v1' and a['authorized'] is True and a['attempt_id'] == p['attempt_id'] and a['profile_sha256'] == profile_sha, 'admission_binding')
    need(a['normal_fixture_qualified'] is True and a['capability_checked'] is True and sha(a['capture_ready_sha256']), 'physical_prerequisites')
    need(integer(a['issued_wall_ms']) and integer(a['start_expires_wall_ms']) and 0 < a['start_expires_wall_ms'] - a['issued_wall_ms'] <= 60000, 'start_admission_interval')


def validate_capture(c, p, profile_sha):
    need(type(c) is dict and set(c) == {'schema','ready','capture_id','profile_sha256','boot_id','clock_id','config_sha256','max_file_size_bytes','buffer_bytes','max_duration_ms'}, 'capture_fields')
    need(c['schema'] == 'control-external-navigation-capture-ready-v2' and c['ready'] is True and identifier(c['capture_id']) and c['profile_sha256'] == profile_sha and c['boot_id'] == p['identity']['boot_id'], 'capture_binding')
    need(type(c['clock_id']) is int and c['clock_id'] == 6 and sha(c['config_sha256']) and c['max_file_size_bytes'] is None and integer(c['buffer_bytes'], 1) and c['max_duration_ms'] is None, 'fullspan_capture_required')


class Store:
    def __init__(self, path):
        self.path = Path(path)
        need('.tmp' in self.path.parts and 'tmp' not in self.path.parts and identifier(self.path.name), 'owned_attempt_path')
        parent = directory(self.path.parent)
        try:
            s = os.fstat(parent)
            need(s.st_uid == os.geteuid() and stat.S_IMODE(s.st_mode) == 0o700, 'private_attempt_parent')
            os.mkdir(self.path.name, 0o700, dir_fd=parent)
            os.fsync(parent)
            self.fd = os.open(self.path.name, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=parent)
        finally:
            os.close(parent)
        self.ledger = self.output('ledger.jsonl')
        self.rows = 0

    def output(self, name):
        need(re.fullmatch('[A-Za-z0-9_.-]+', name) is not None, 'artifact_name')
        fd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600, dir_fd=self.fd)
        os.fsync(self.fd)
        return os.fdopen(fd, 'wb', buffering=0)

    def save(self, name, value):
        raw = value if isinstance(value, bytes) else encode(value)
        with self.output(name) as f:
            f.write(raw)
            os.fsync(f.fileno())
        return dict(path=name, sha256=digest(raw), bytes=len(raw))

    def row(self, event, tid, status, bounds, evidence=(), **detail):
        value = dict(seq=self.rows, event=event, transition_id=tid, cycle=None if tid is None else tid // 2,
                     direction=None if tid is None else ('home_to_settings' if tid % 2 == 0 else 'settings_to_home'),
                     status=status, boottime=bounds, host_monotonic_ns=time.monotonic_ns(), evidence=list(evidence), detail=detail)
        self.ledger.write(encode(value))
        os.fsync(self.ledger.fileno())
        self.rows += 1

    def ledger_hash(self):
        return digest((self.path / 'ledger.jsonl').read_bytes())

    def close(self):
        self.ledger.close()
        os.close(self.fd)


def interval(before, after):
    need(type(before) is dict and type(after) is dict and all(type(v) is int and v >= 0 for row in (before,after) for v in row.values()) and set(before) == set(after) == {'lower_ns','upper_ns'}, 'clock_shape')
    need(before['lower_ns'] <= before['upper_ns'] and after['lower_ns'] <= after['upper_ns'] and before['lower_ns'] <= after['upper_ns'], 'clock_reversed')
    return dict(lower_ns=before['lower_ns'], upper_ns=after['upper_ns'])


def run_arm(p, admission, capture, pins, store, backend, clock=time):
    manifest = dict(schema=SCHEMA, **{k: p[k] for k in ('attempt_id','pair_id','arm','identity','transport','caller','geometry','policy','visual')}, workload=WORKLOAD,
                    controller_sha256=pins['controller'], profile_sha256=pins['profile'], admission_sha256=pins['admission'], performance_acceptance=False)
    manifest_ref = store.save('manifest.json', manifest)
    store.save('profile.json', p); store.save('admission.json', admission); store.save('capture-ready.json', capture)
    acked = completed = 0
    unknown = False
    errors = []
    tid = None
    boundary = None
    started = False
    in_input = False
    start_wall = clock.time_ns() // 1000000
    start_mono = clock.monotonic_ns()

    def start_fresh():
        now = clock.time_ns() // 1000000
        elapsed = (clock.monotonic_ns() - start_mono) // 1000000
        need(admission['issued_wall_ms'] <= start_wall <= now <= admission['start_expires_wall_ms'] and 0 <= elapsed <= admission['start_expires_wall_ms'] - start_wall, 'start_admission_expired')

    try:
        start_fresh()
        backend.initialize()
        boundary = backend.sample_clock()
        store.row('block_start', None, 'ok', boundary, backend.take_evidence())
        started = True
        for tid in range(200):
            state, destination = ('home','settings') if tid % 2 == 0 else ('settings','home')
            before = backend.sample_clock()
            backend.prepare_input(tid, p['visual'][state]['tap'])
            # Durable intent precedes every possible input, including its final guard.
            store.row('dispatch', tid, 'unknown', None, backend.take_evidence(), argv=['/system/bin/input','-d','0','tap',*map(str,p['visual'][state]['tap'])], submission='may_not_have_started')
            age_start = clock.monotonic_ns()
            backend.guard()
            after_guard = backend.sample_clock()
            store.row('guard', tid, 'ok', interval(before, after_guard), backend.take_evidence(), stage='before')
            backend.visual(state)
            visual_before_end = backend.sample_clock()
            store.row('visual', tid, 'ok', interval(after_guard, visual_before_end), backend.take_evidence(), state=state, matched=True, stage='before')

            def fresh():
                age = clock.monotonic_ns() - age_start
                need(0 <= age <= p['policy']['dispatch_max_age_ms'] * 1000000, 'dispatch_guard_stale')
                if tid == 0:
                    start_fresh()

            fresh()
            in_input = True
            response = backend.input(fresh)
            # Even a nonzero acknowledged command is retained, never retried.
            code = response['exit_code']
            need(type(code) is int and response['drained'] is True, 'input_terminal_unknown')
            in_input = False
            acked += 1
            ok = code == 0 and response['stderr_bytes'] == 0 and response['stdout_bytes'] == 0
            try:
                after_input = backend.sample_clock()
            except BaseException:
                store.row('ack', tid, 'ok' if ok else 'held', None, backend.take_evidence(), exit_code=code, drained=True)
                raise
            store.row('ack', tid, 'ok' if ok else 'held', interval(before, after_input), backend.take_evidence(), exit_code=code, drained=True)
            need(ok, 'input_failed_or_stderr')
            post = backend.sample_clock()
            backend.guard()
            post_guard = backend.sample_clock()
            store.row('guard', tid, 'ok', interval(post, post_guard), backend.take_evidence(), stage='after')
            visual_start = backend.sample_clock()
            backend.visual(destination)
            visual_end = backend.sample_clock()
            store.row('visual', tid, 'ok', interval(visual_start, visual_end), backend.take_evidence(), state=destination, matched=True, stage='after')
            if tid % 2:
                settle_start = backend.sample_clock()
                mono = clock.monotonic_ns()
                clock.sleep(0.250)
                elapsed = clock.monotonic_ns() - mono
                need(elapsed >= 250000000, 'return_settle_short')
                settle_end = backend.sample_clock()
                store.row('settle', tid, 'ok', interval(settle_start, settle_end), backend.take_evidence(), requested_ms=250, elapsed_host_ns=elapsed)
            completed += 1
        backend.guard()
        end = backend.sample_clock()
        store.row('block_end', None, 'ok', end, backend.take_evidence(), transitions_completed=completed, whole_block_boottime=interval(boundary,end))
    except BaseException as error:
        unknown = (in_input and bool(getattr(backend, 'input_submission_possible', True))) or bool(getattr(backend, 'unknown_command', False))
        reason = str(error) if isinstance(error, Hold) else type(error).__name__
        errors.append(reason)
        store.row('failure', tid, 'unknown' if unknown else 'held', None, backend.take_evidence(), reason=reason)
        # No new device read after an uncertain input/transport result.
        if started:
            store.row('block_end', None, 'unknown' if unknown else 'held', None, (), transitions_completed=completed, end_clock_unknown=True)
    result = dict(schema='control-external-navigation-result-v1', attempt_id=p['attempt_id'], manifest_sha256=manifest_ref['sha256'], ledger_sha256=store.ledger_hash(), ledger_rows=store.rows,
                  transitions_acked=acked, transitions_completed=completed, status='unknown' if unknown else 'held' if errors else 'complete', errors=errors,
                  unknown_outcome=unknown, performance_acceptance=False, retry_allowed=False)
    store.save('result.json', result)
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=('check','run'))
    for name in ('profile','admission','capture-ready','backend','engine','reader'):
        parser.add_argument('--'+name, type=Path, required=True)
    for name in ('profile','admission','controller','backend'):
        parser.add_argument('--'+name+'-sha256', required=True)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args(argv)
    os.umask(0o077)
    need(digest(Path(__file__).read_bytes()) == args.controller_sha256, 'controller_hash')
    p = strict_json(private_input(args.profile,args.profile_sha256)); validate_profile(p)
    a = strict_json(private_input(args.admission,args.admission_sha256)); validate_admission(a,p,args.profile_sha256)
    c = strict_json(private_input(args.capture_ready,a['capture_ready_sha256'])); validate_capture(c,p,args.profile_sha256)
    for path, pin in ((args.backend,args.backend_sha256),(args.engine,ENGINE_SHA),(args.reader,READER_SHA)):
        private_input(path,pin,code=True)
    b = module(args.backend,args.backend_sha256)
    m = module(args.reader,READER_SHA)
    if args.operation == 'check':
        b.host_references(p,m)
        print(json.dumps(dict(status='host_inputs_valid_only', device_actions=False, performance_acceptance=False)))
        return 0
    need(args.output is not None and args.output.name == p['attempt_id'], 'output_attempt_binding')
    store = Store(args.output)
    try:
        # Backend import is inert; initialize() is the only network entry.
        backend = b.USB(p, store, module(args.engine,ENGINE_SHA), m, Hold)
        result = run_arm(p,a,c,dict(controller=args.controller_sha256,profile=args.profile_sha256,admission=args.admission_sha256),store,backend)
        print(json.dumps(result,sort_keys=True))
        return 0 if result['status'] == 'complete' else 3 if result['unknown_outcome'] else 2
    finally:
        store.close()


if __name__ == '__main__':
    raise SystemExit(main())
