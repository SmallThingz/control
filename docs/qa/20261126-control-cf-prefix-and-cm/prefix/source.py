"""Exactly six public steps; no import-time I/O. Root Home review is prerequisite.

No claim/renew/release, screenshot, scroll, editor query, secret read, retry,
parallel input, timeout or process signal. A dispatched child is awaited to exit.
"""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
import time

BASE = Path('/mnt/downloads/control-cf-k1-normal-ui-turn03-20261126-01')
STATE = BASE / 'runtime-03'
CTX = STATE / 'cf76-normal-ui-visible-fields-01'
STEP_FILE = BASE / 'host/run_step.py'
PROFILE_FILE = BASE / 'profile.json'
STEP_SHA = '0fcd91838c5625cacf18cea7762ce0991d1d5136855bad14e5c00dbe78aaa008'
PROFILE_SHA = 'e9f162245abc54953b35666159edd18b5756b98f0c850e7d314f4077f8196301'
APP = 'e583edeea0c311837037567b70dc20cd8c5ec66494939362e8d241181743c3c6'
TEST = '0319c83d8ccfdfb664cfe05e18bbd8131d57791b106bfcdba1f55535b2407066'
STEPS = ('lookup-settings', 'click-settings', 'baseline-apply', 'baseline-undo',
         'lookup-provider', 'click-provider')
IDS = {'Settings': 'a7105f304cb84ad18af1f11c00000001',
       'Cloudflare': 'a7105f304cb84ad18af1f11c00000002',
       'Apply': 'a7105f304cb84ad18af1f11c00000003'}
BOOLS = {'ok', 'found', 'enabled', 'visible', 'actionable', 'issued', 'unknown', 'cleaned'}
RESERVE = 35
# Root-supplied native read binding; this source contains no broker write action.
ROOT_ACTOR = '69fc62e6e3d7abedd59ad63a8b642f478de29447d9931980e756a0ed0257210f'
NATIVE_ARGV = ('/home/a/.local/bin/agent-topics', '--actor', '69fc62e6e3d7abedd59ad63a8b642f478de29447d9931980e756a0ed0257210f')
NATIVE_READ = {'action': 'list', 'after': 'device/phond', 'limit': 1}
NATIVE_TOPIC = 'device/phone'
NATIVE_TOPIC_ID = '4090c7f9-f344-4f05-aa49-c39b10611403'
REASONS = frozenset(('MALFORMED', 'PATH', 'FILE', 'JOURNAL', 'BROKER_BINDING_UNAVAILABLE',
    'BROKER_MALFORMED', 'BROKER_OWNER', 'BROKER_EXPIRY', 'CLOCK', 'RESERVE', 'RESPONSE',
    'UNDO', 'APPLY', 'UNACTIONABLE', 'CHILD_TERMINAL', 'CHILD_RESULT', 'STEP_RECEIPT',
    'TRANSPORT', 'RESPONSE_MISMATCH', 'STEP_PIN', 'PROFILE_PIN', 'PAIR_PIN', 'CONFIG',
    'HOME_REVIEW', 'CONTEXT', 'PREEXISTING'))


class Hold(Exception):
    pass


def need(ok, code):
    if not ok:
        raise Hold(code)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def unique(pairs):
    out = {}
    for k, v in pairs:
        need(k not in out, 'MALFORMED')
        out[k] = v
    return out


def decode(raw):
    need(type(raw) is bytes and 0 < len(raw) <= 16384, 'MALFORMED')
    return json.loads(raw.decode('utf-8'), object_pairs_hook=unique,
                      parse_constant=lambda _: (_ for _ in ()).throw(Hold('MALFORMED')))


def directory(path):
    need(path.is_absolute(), 'PATH')
    for p in (path, *path.parents):
        need(not p.is_symlink(), 'PATH')
    s = path.stat()
    need(stat.S_ISDIR(s.st_mode) and s.st_uid == os.geteuid()
         and stat.S_IMODE(s.st_mode) == 0o700, 'PATH')


def read_bytes(path):
    directory(path.parent)
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW)
    try:
        s = os.fstat(fd)
        need(stat.S_ISREG(s.st_mode) and s.st_uid == os.geteuid()
             and stat.S_IMODE(s.st_mode) == 0o600 and s.st_nlink == 1
             and 0 < s.st_size <= 16384, 'FILE')
        with os.fdopen(fd, 'rb', closefd=False) as f:
            raw = f.read(16385)
        need(len(raw) == s.st_size, 'FILE')
        return raw
    finally:
        os.close(fd)


def context_file_digest(path):
    # Existing context records can exceed response bounds; hash without parsing or exporting them.
    directory(path.parent)
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW)
    try:
        s = os.fstat(fd)
        need(stat.S_ISREG(s.st_mode) and s.st_uid == os.geteuid()
             and stat.S_IMODE(s.st_mode) == 0o600 and s.st_nlink == 1, 'FILE')
        result = hashlib.sha256()
        while True:
            block = os.read(fd, 8192)
            if not block:
                break
            result.update(block)
        return result.hexdigest()
    finally:
        os.close(fd)


def read_json(path):
    return decode(read_bytes(path))


def save(path, value):
    raw = (json.dumps(value, sort_keys=True, separators=(',', ':')) + '\n').encode()
    need(len(raw) <= 16384, 'JOURNAL')
    directory(path.parent)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    try:
        view = memoryview(raw)
        while view:
            n = os.write(fd, view)
            need(n > 0, 'JOURNAL')
            view = view[n:]
        os.fsync(fd)
    finally:
        os.close(fd)
    fd = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def native_broker_read():
    # Always query the actual native broker; never use a cached lease receipt.
    proc = subprocess.Popen(list(NATIVE_ARGV), stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    raw, errors = proc.communicate((json.dumps(NATIVE_READ, separators=(',', ':')) + '\n').encode())
    need(proc.returncode == 0 and errors == b'', 'BROKER_MALFORMED')
    value = decode(raw)
    need(type(value) is dict and set(value) == {'topics', 'next_after', 'default_ttl_seconds'}
         and value['next_after'] == NATIVE_TOPIC, 'BROKER_MALFORMED')
    topics = value['topics']
    need(type(topics) is list and len(topics) == 1 and type(topics[0]) is dict, 'BROKER_MALFORMED')
    topic = topics[0]
    need(topic.get('name') == NATIVE_TOPIC and topic.get('id') == NATIVE_TOPIC_ID
         and type(topic.get('lease_owner')) is str
         and type(topic.get('lease_expires_at')) in (int, float)
         and math.isfinite(topic['lease_expires_at']), 'BROKER_MALFORMED')
    return {'actor': topic['lease_owner'], 'expires_at': topic['lease_expires_at']}


def check_lease(lease, actor, expiry, now):
    need(type(lease) is dict and set(lease) == {'actor', 'expires_at'}, 'BROKER_MALFORMED')
    need(type(lease['actor']) is str and lease['actor'] == actor, 'BROKER_OWNER')
    v = lease['expires_at']
    need(type(v) in (int, float) and math.isfinite(v) and v == expiry, 'BROKER_EXPIRY')
    need(type(now) in (int, float) and math.isfinite(now), 'CLOCK')
    need(v - now >= RESERVE, 'RESERVE')


def response(step, r):
    need(type(r) is dict and BOOLS | {'operation'} <= set(r), 'RESPONSE')
    need(all(type(r[k]) is bool for k in BOOLS), 'RESPONSE')
    click = step.startswith('click-')
    need(r['operation'] == ('click' if click else 'readpublicstate'), 'RESPONSE')
    need(r['ok'] and r['cleaned'] and not r['unknown'] and r['issued'] == click, 'RESPONSE')
    if step == 'baseline-undo':
        need(set(r) == BOOLS | {'operation'} and not any(r[k] for k in
             ('found', 'enabled', 'visible', 'actionable')), 'UNDO')
        return
    target = 'Apply' if step == 'baseline-apply' else 'Cloudflare' if step.endswith('provider') else 'Settings'
    need(set(r) == BOOLS | {'operation', 'id', 'bounds'} and r['found']
         and r['id'] == IDS[target], 'RESPONSE')
    q = r['bounds']
    need(type(q) is list and len(q) == 4 and all(type(x) is int for x in q), 'RESPONSE')
    need(q[0] < q[2] and q[1] < q[3], 'RESPONSE')
    if step == 'baseline-apply':
        need(not r['enabled'] and not r['actionable'], 'APPLY')
    else:
        need(r['enabled'] and r['visible'] and r['actionable']
             and 40 <= q[0] < q[2] <= 1040 and 300 <= q[1] < q[3] <= 1082, 'UNACTIONABLE')


def verify_result(step, ctx_hash, rc, stdout, stderr):
    need(type(rc) is int and rc == 0 and stderr == b'', 'CHILD_TERMINAL')
    output = decode(stdout)
    need(type(output) is dict and set(output) == {'step', 'status', 'response', 'oauth_verified', 'app_control_verified'}
         and output['step'] == step and output['status'] == 'step_complete'
         and output['oauth_verified'] is False and output['app_control_verified'] is False, 'CHILD_RESULT')
    result = read_json(STATE / 'steps' / step / 'result.json')
    need(set(result) == {'step', 'context_sha256', 'accepted', 'post_guard_ok', 'response', 'business_state_verified'}
         and result['step'] == step and result['context_sha256'] == ctx_hash
         and result['accepted'] is True and result['post_guard_ok'] is True
         and result['business_state_verified'] is False, 'STEP_RECEIPT')
    transport = read_json(STATE / 'steps' / step / 'transport.json')
    need(set(transport) == {'receipt', 'result'}, 'TRANSPORT')
    receipt = transport['receipt']
    need(type(receipt) is dict and receipt == read_json(STATE / 'exchanges' / step / 'receipt.json'), 'TRANSPORT')
    need(set(receipt) == {'source', 'terminal', 'dispatched', 'actual_exit_and_socket_eof',
                         'raw_fully_retained', 'accepted', 'retry_allowed'}, 'TRANSPORT')
    need(receipt['source'] == 'cf-normal-ui-private-shell-v2-v1' and receipt['terminal'] == 'accepted'
         and all(receipt[k] is True for k in ('dispatched', 'actual_exit_and_socket_eof', 'raw_fully_retained', 'accepted'))
         and receipt['retry_allowed'] is False, 'TRANSPORT')
    r = output['response']
    need(r == result['response'] == transport['result'] ==
         read_json(STATE / 'exchanges' / step / 'helper.result.json'), 'RESPONSE_MISMATCH')
    response(step, r)
    return {'step': step, 'process_exit': rc, 'accepted': True, 'post_guard_ok': True,
            'actual_exit_and_socket_eof': True, 'raw_fully_retained': True}


def child(step, context, admission):
    env = os.environ.copy()
    env.pop('PYTHONOPTIMIZE', None)
    proc = subprocess.Popen([sys.executable, '-B', str(STEP_FILE), step,
                             json.dumps(context, sort_keys=True, separators=(',', ':')), str(admission)],
                            env=env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    # Deliberately no timeout, process signal, retry, with-Popen cleanup, or run() exception-kill path.
    stdout, stderr = proc.communicate()
    return proc.returncode, stdout, stderr


def pins():
    need(digest(read_bytes(STEP_FILE)) == STEP_SHA, 'STEP_PIN')
    raw = read_bytes(PROFILE_FILE)
    need(digest(raw) == PROFILE_SHA, 'PROFILE_PIN')
    p = decode(raw)
    need(p['app_sha256'] == APP and p['test_sha256'] == TEST, 'PAIR_PIN')


def run(config, broker=native_broker_read, invoke=child, clock=time.time):
    """Callables are focused host-test seams, never CLI-selected runtime adapters."""
    completed = []
    journal = STATE / 'public-prefix'
    created = False
    step = None
    try:
        need(ROOT_ACTOR is not None, 'BROKER_BINDING_UNAVAILABLE')
        need(type(config) is dict and set(config) == {'context', 'actor', 'expires_at', 'home_reviewed', 'home_image_sha256'}, 'CONFIG')
        actor, expiry, context = config['actor'], config['expires_at'], config['context']
        need(type(actor) is str and actor == ROOT_ACTOR, 'BROKER_OWNER')
        need(type(expiry) in (int, float) and math.isfinite(expiry), 'BROKER_EXPIRY')
        need(config['home_reviewed'] is True, 'HOME_REVIEW')
        need(type(context) is dict and set(context) == {'before', 'guard', 'owned'}
             and all(type(v) is str and re.fullmatch('[0-9a-f]{64}', v) for v in context.values()), 'CONTEXT')
        directory(CTX)
        for name, expected in context.items():
            need(context_file_digest(CTX / (name + '.json')) == expected, 'CONTEXT')
        capture = read_json(CTX / 'home-capture.json')
        need(type(config['home_image_sha256']) is str and re.fullmatch('[0-9a-f]{64}', config['home_image_sha256'])
             and capture.get('exit_code') == 0 and capture.get('sha256') == config['home_image_sha256'], 'HOME_REVIEW')
        ctx_hash = digest(json.dumps(context, sort_keys=True, separators=(',', ':')).encode())
        pins()
        for name in ('steps', 'exchanges', 'admissions'):
            directory(STATE / name)
            need(not list((STATE / name).iterdir()), 'PREEXISTING')
        journal.mkdir(mode=0o700, exist_ok=False)
        created = True
        save(journal / 'start.json', {'context_sha256': ctx_hash, 'expected_expiry': expiry,
             'root_home_reviewed': True, 'steps': list(STEPS), 'reserve_seconds': RESERVE})
        for step in STEPS:
            pins()
            for folder in ('steps', 'exchanges', 'admissions'):
                expected = set(completed) if folder != 'admissions' else {x + '.json' for x in completed}
                need({p.name for p in (STATE / folder).iterdir()} == expected, 'PREEXISTING')
            admission = STATE / 'admissions' / (step + '.json')
            lease = broker()
            now = clock()
            check_lease(lease, actor, expiry, now)
            issued_ns = time.time_ns()
            ad = {'schema': 'control-cf-normal-ui-step-v1', 'allowed': True, 'step': step,
                  'profile_sha256': PROFILE_SHA, 'context_sha256': ctx_hash, 'app_sha256': APP,
                  'test_sha256': TEST, 'exclusive_usb_turn': True, 'no_pending_job': True,
                  'public_step_reviewed': True, 'same_owned_draft': True,
                  'issued_host_wall_ns': issued_ns,
                  'not_after_host_wall_ns': min(issued_ns + 120_000_000_000, int((expiry - 30) * 1e9))}
            need(ad['not_after_host_wall_ns'] >= issued_ns, 'RESERVE')
            save(admission, ad)
            save(journal / (step + '.dispatch.json'), {'step': step, 'owner_matches': True,
                 'original_expiry_matches': True, 'remaining_at_read': expiry - now,
                 'dispatch_may_have_occurred': True, 'retry_allowed': False})
            check_lease(lease, actor, expiry, clock())
            rc, stdout, stderr = invoke(step, context, admission)
            result = verify_result(step, ctx_hash, rc, stdout, stderr)
            save(journal / (step + '.result.json'), result)
            completed.append(step)
        terminal = {'status': 'public_prefix_complete', 'completed': completed, 'retry_allowed': False,
                    'post_provider_image_required': True, 'private_editor_queries': False}
    except BaseException as exc:
        terminal = {'status': 'public_prefix_hold', 'completed': completed, 'step': step,
                    'reason': str(exc) if type(exc) is Hold and str(exc) in REASONS else 'UNEXPECTED', 'retry_allowed': False}
    if created:
        try:
            save(journal / 'terminal.json', terminal)
        except BaseException:
            return {'status': 'public_prefix_hold', 'completed': completed, 'step': step,
                    'reason': 'JOURNAL', 'retry_allowed': False}
    return terminal


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser()
    parser.add_argument('config_file')
    args = parser.parse_args()
    try:
        result = run(read_json(Path(args.config_file)))
    except BaseException:
        result = {'status': 'public_prefix_hold', 'reason': 'CONFIG', 'retry_allowed': False}
    print(json.dumps(result, separators=(',', ':')), flush=True)
    return 0 if result['status'] == 'public_prefix_complete' else 1


if __name__ == '__main__':
    raise SystemExit(main())
