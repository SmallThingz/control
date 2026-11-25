"""Root-only ordinary-input trace control; each phase dispatches once.

No duration/file limit, retry, app-state seeding, or global display change.
Run only after actual shared-phone admission. Receipts survive every phase.
"""
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import sys
import time

os.umask(0o077)
B = Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
ROOT = B / 'srgb753-pascal-normal-trace-01'
ENGINE = B / 'usb-stage-install-f6f85f45.py'
assert hashlib.sha256(ENGINE.read_bytes()).hexdigest() == 'f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6'
spec = importlib.util.spec_from_file_location('engine', ENGINE)
e = importlib.util.module_from_spec(spec)
spec.loader.exec_module(e)
phase = sys.argv[1]
assert phase in ('enable-stage', 'ready', 'start', 'process-before', 'process-after', 'stop', 'restore', 'restore-check', 'export')
suffix = sys.argv[2] if len(sys.argv) > 2 else ''
assert not suffix or (phase in ('ready', 'restore-check') and re.fullmatch(r'-[1-9][0-9]*', suffix))
o = ROOT / (phase + suffix)
o.mkdir(parents=True, exist_ok=False)

def save(name, value):
    (o / name).write_text(json.dumps(value, indent=2) + '\n')

def run(label, argv, allowed=(0,), read_output=True, stdout_name=None):
    save(label + '.dispatch.json', dict(argv=argv, outcome='unknown', time_ns=time.time_ns()))
    paths = {'stdout': o / (stdout_name or label + '.stdout'), 'stderr': o / (label + '.stderr')}
    hashes = {k: hashlib.sha256() for k in paths}
    counts = {k: 0 for k in paths}
    receipt = dict(argv=argv, exit_code=None, terminal=False, drained=False)
    def sink(key, file):
        def write(chunk):
            file.write(chunk); hashes[key].update(chunk); counts[key] += len(chunk)
        return write
    try:
        with paths['stdout'].open('xb') as out, paths['stderr'].open('xb') as err:
            r = a.shell(argv, sinks=(sink('stdout', out), sink('stderr', err)))
            out.flush(); err.flush(); os.fsync(out.fileno()); os.fsync(err.fileno())
        receipt.update(exit_code=r['exit_code'], terminal=True, drained=True)
    except BaseException as exc:
        receipt['exception'] = repr(exc)
        raise
    finally:
        receipt['time_ns'] = time.time_ns()
        for k in paths:
            receipt[k] = dict(path=str(paths[k]), bytes=counts[k], sha256=hashes[k].hexdigest())
        save(label + '.json', receipt)
    assert r['exit_code'] in allowed, receipt
    return dict(exit_code=r['exit_code'], receipt=receipt,
                **{k: paths[k].read_bytes() if read_output else None for k in paths})

def prop(label, key, wanted):
    r = run(label, ['/system/bin/getprop', key])
    assert r['stdout'] == (wanted + '\n').encode() and not r['stderr']

def readiness(label):
    states = {}
    for key in ('persist.traced.enable', 'init.svc.traced', 'init.svc.traced_probes', 'init.svc.traced_relay'):
        r = run(label + '-' + key, ['/system/bin/getprop', key])
        assert not r['stderr']
        states[key] = r['stdout'].decode().strip()
    ready = states == {'persist.traced.enable': '1', 'init.svc.traced': 'running',
                       'init.svc.traced_probes': 'running', 'init.svc.traced_relay': 'stopped'}
    if ready:
        r = run(label + '-query', ['/system/bin/perfetto', '--query'])
        ready = all(x in r['stdout'] for x in (b'Tracing sessions: 0 (started: 0)',
                     b'android.surfaceflinger.frametimeline', b'linux.ftrace', b'linux.process_stats'))
    return dict(ready=ready, states=states)

def process(label, pid, uid, birth=None, cmd_hash=None):
    r = run(label + '-stat', ['/system/bin/cat', f'/proc/{pid}/stat'])
    raw = r['stdout'].decode()
    assert raw.startswith(str(pid) + ' (')
    ticks = int(raw[raw.rfind(')') + 2:].split()[19])
    if birth is not None:
        assert ticks == birth
    r = run(label + '-status', ['/system/bin/cat', f'/proc/{pid}/status'])
    assert re.search(rb'^Uid:\s+' + str(uid).encode() + rb'\s+' + str(uid).encode() + rb'\s+' + str(uid).encode() + rb'\s+' + str(uid).encode() + rb'$', r['stdout'], re.M)
    r = run(label + '-cmdline', ['/system/bin/cat', f'/proc/{pid}/cmdline'])
    digest = hashlib.sha256(r['stdout']).hexdigest()
    if cmd_hash is not None:
        assert digest == cmd_hash
    return dict(pid=pid, uid=uid, start_ticks=ticks, cmdline_sha256=digest, argv=[v.decode() for v in r['stdout'].split(b'\0') if v])

a = e.Adb()
identity = e.identity(a)
assert identity['boot_id'] == '0fb741cc-14ad-4b55-983b-835b55278692'
assert identity['shell_uid'] == '2000' and identity['sdk'] == '36'
save('identity.json', identity)
config_path = '/data/misc/perfetto-configs/control-normal-nav-srgb753-pascal-20261125-01.pbtxt'
staged_config_path = '/data/local/tmp/control-normal-nav-srgb753-pascal-20261125-01.pbtxt'
trace_path = '/data/misc/perfetto-traces/control-normal-nav-srgb753-pascal-20261125-01.pftrace'

if phase == 'enable-stage':
    prop('original-property', 'persist.traced.enable', 'false')
    for key in ('init.svc.traced', 'init.svc.traced_probes', 'init.svc.traced_relay'):
        prop('original-' + key, key, 'stopped')
    save('baseline.json', dict(identity=identity, original_property='false', original_services='stopped'))
    for label, path in (('stage-absent', staged_config_path), ('config-absent', config_path), ('trace-absent', trace_path)):
        r = run(label, ['/system/bin/test', '-e', path], (1,))
        assert not r['stdout'] and not r['stderr']
    source = Path('/mnt/downloads/control-usb-753-ordinary-prep-20261125-01/base-navigation.pbtxt')
    raw = source.read_bytes()
    assert hashlib.sha256(raw).hexdigest() == '477c21f0911a54aee1548f357b0789830b37729d6495a2b93aa5a83ce7ac29d0'
    raw = raw.replace(b'Current903', b'Candidatesrgb753-pascal').replace(b'control-usb903-navigation-diagnostic-01', b'control-usbsrgb753-pascal-navigation-diagnostic-01')
    local = o / 'config.pbtxt'
    local.write_bytes(raw)
    e.REMOTE_APK, e.APK_SHA, e.APK_BYTES = staged_config_path, hashlib.sha256(raw).hexdigest(), len(raw)
    save('config-send.dispatch.json', dict(path=staged_config_path, sha256=e.APK_SHA, bytes=e.APK_BYTES, outcome='unknown'))
    with local.open('rb') as f:
        a.send(f)
    save('config-send.json', dict(outcome='sync_okay', path=staged_config_path, sha256=e.APK_SHA, bytes=e.APK_BYTES))
    run('config-copy', ['/system/bin/cp', staged_config_path, config_path])
    r = run('config-sha', ['/system/bin/sha256sum', config_path])
    assert r['stdout'].decode().strip() == e.APK_SHA + '  ' + config_path
    save('config.json', dict(config_path=config_path, trace_path=trace_path, sha256=e.APK_SHA, bytes=e.APK_BYTES, original_property='false'))
    run('enable', ['/system/bin/setprop', 'persist.traced.enable', '1'])
    prop('enabled-property', 'persist.traced.enable', '1')
    save('result.json', dict(enabled=True, staged=True, readiness_pending=True, no_capture_started=True, original_property='false'))
elif phase == 'ready':
    stage = json.loads((ROOT / 'enable-stage/result.json').read_text())
    assert stage['enabled'] and stage['staged']
    result = readiness('readiness')
    save('result.json', result)
    if result['ready']:
        with (ROOT / 'readiness.json').open('x') as f:
            json.dump(dict(receipt=str(o / 'result.json'), **result), f, indent=2)
elif phase == 'start':
    accepted = json.loads((ROOT / 'readiness.json').read_text())
    assert accepted['ready'] and json.loads(Path(accepted['receipt']).read_text()) == {'ready': True, 'states': accepted['states']}
    config = json.loads((ROOT / 'enable-stage/config.json').read_text())
    r = run('config-sha', ['/system/bin/sha256sum', config_path])
    assert r['stdout'].decode().strip() == config['sha256'] + '  ' + config_path
    fresh = readiness('fresh-readiness'); save('fresh-readiness.json', fresh)
    assert fresh['ready']
    run('trace-absent', ['/system/bin/test', '-e', trace_path], (1,))
    r = run('start', ['/system/bin/perfetto', '--background-wait', '--txt', '-c', config_path, '-o', trace_path])
    assert re.fullmatch(rb'\s*[1-9][0-9]*\s*', r['stdout'])
    owner = process('owner', int(r['stdout']), 2000)
    assert config_path in owner['argv'] and trace_path in owner['argv']
    save('ready.json', dict(identity=identity, owner=owner, config=config, source_start_acknowledged=True, capture_active=True, performance_acceptance=False))
elif phase in ('process-before', 'process-after'):
    result = {}
    for label, name, uid in (('app', 'app.smallthingz.control.uiqa.cloud', 11519), ('surfaceflinger', 'surfaceflinger', 1000)):
        r = run(label + '-pidof', ['/system/bin/pidof', name])
        assert re.fullmatch(rb'\s*[1-9][0-9]*\s*', r['stdout'])
        result[label] = process(label, int(r['stdout']), uid)
    r = run('clock-ticks', ['/system/bin/getconf', 'CLK_TCK'])
    assert r['stdout'] == b'100\n'
    if phase == 'process-after':
        before = json.loads((ROOT / 'process-before/processes.json').read_text())
        assert result == before['processes']
    save('processes.json', dict(identity=identity, clock_ticks=100, processes=result))
elif phase == 'stop':
    ready = json.loads((ROOT / 'start/ready.json').read_text())
    owner = ready['owner']
    process('pre-stop', owner['pid'], 2000, owner['start_ticks'], owner['cmdline_sha256'])
    r = run('last-birth-check', ['/system/bin/cat', f"/proc/{owner['pid']}/stat"])
    raw = r['stdout'].decode()
    assert int(raw[raw.rfind(')') + 2:].split()[19]) == owner['start_ticks']
    run('term', ['/system/bin/kill', '-TERM', str(owner['pid'])])
    index = 0
    while True:
        r = run(f'exit-stat-{index}', ['/system/bin/cat', f"/proc/{owner['pid']}/stat"], (0, 1))
        if r['exit_code'] == 1:
            assert b'No such file or directory' in r['stderr']
            break
        raw = r['stdout'].decode()
        assert int(raw[raw.rfind(')') + 2:].split()[19]) == owner['start_ticks']
        index += 1
        time.sleep(.25)
    r = run('query-after-stop', ['/system/bin/perfetto', '--query'])
    assert b'Tracing sessions: 0 (started: 0)' in r['stdout']
    save('result.json', dict(owned_capture_pid=owner['pid'], owned_capture_process_end='absent', capture_sessions_remaining=0))
elif phase == 'restore':
    baseline = json.loads((ROOT / 'enable-stage/baseline.json').read_text())
    assert baseline['identity'] == identity and baseline['original_property'] == 'false'
    start_dispatch = ROOT / 'start/start.dispatch.json'
    ready_path = ROOT / 'start/ready.json'
    if start_dispatch.exists():
        terminal = json.loads((ROOT / 'start/start.json').read_text())
        assert terminal['terminal'] and terminal['drained'], 'unknown startup requires separate reconciliation'
        if terminal['exit_code'] == 0 and not ready_path.exists():
            acknowledged = (ROOT / 'start/start.stdout').read_bytes()
            assert re.fullmatch(rb'\s*[1-9][0-9]*\s*', acknowledged), 'successful startup lacks a reconciled PID'
            r = run('unbound-start-owner-absent', ['/system/bin/cat', f'/proc/{int(acknowledged)}/stat'], (1,))
            assert b'No such file or directory' in r['stderr']
    owner = None
    if ready_path.exists():
        owner = json.loads(ready_path.read_text())['owner']
        r = run('capture-absent', ['/system/bin/cat', f"/proc/{owner['pid']}/stat"], (1,))
        assert b'No such file or directory' in r['stderr']
    prop('before-restoration', 'persist.traced.enable', '1')
    r = run('query-before-restoration', ['/system/bin/perfetto', '--query'])
    assert b'Tracing sessions: 0 (started: 0)' in r['stdout']
    run('stop-services', ['/system/bin/setprop', 'persist.traced.enable', '0'])
    run('restore-property', ['/system/bin/setprop', 'persist.traced.enable', 'false'])
    save('result.json', dict(original_property='false', restoration_commands_terminal=True, service_settlement_pending=True,
                            owned_capture_pid=owner['pid'] if owner else None,
                            owned_capture_process_end='absent' if owner else 'no acknowledged capture', capture_sessions_remaining=0))
elif phase == 'restore-check':
    result = {}
    for key in ('persist.traced.enable', 'init.svc.traced', 'init.svc.traced_probes', 'init.svc.traced_relay'):
        r = run('restored-' + key, ['/system/bin/getprop', key])
        assert not r['stderr']; result[key] = r['stdout'].decode().strip()
    confirmed = result == {'persist.traced.enable': 'false', 'init.svc.traced': 'stopped',
                           'init.svc.traced_probes': 'stopped', 'init.svc.traced_relay': 'stopped'}
    save('result.json', dict(states=result, restoration_confirmed=confirmed))
elif phase == 'export':
    restoration = json.loads((ROOT / 'restore/result.json').read_text())
    assert restoration['restoration_commands_terminal']
    confirmations = [p for p in ROOT.glob('restore-check*/result.json')
                     if json.loads(p.read_text()).get('restoration_confirmed') is True]
    assert confirmations, 'confirmed restoration required before export'
    confirmation = max(confirmations, key=lambda p: p.stat().st_mtime_ns)
    save('restoration-binding.json', dict(path=str(confirmation), sha256=hashlib.sha256(confirmation.read_bytes()).hexdigest()))
    ready = json.loads((ROOT / 'start/ready.json').read_text())
    stop_result = ROOT / 'stop/result.json'
    stopped = json.loads((stop_result if stop_result.exists() else ROOT / 'restore/result.json').read_text())
    assert stopped['owned_capture_pid'] == ready['owner']['pid']
    assert stopped['owned_capture_process_end'] == 'absent' and stopped['capture_sessions_remaining'] == 0
    before_sha = run('trace-sha-before', ['/system/bin/sha256sum', trace_path])['stdout'].decode().split()[0]
    size = int(run('trace-size', ['/system/bin/stat', '-c', '%s', trace_path])['stdout'])
    r = run('trace-read', ['/system/bin/cat', trace_path], read_output=False, stdout_name='trace.pftrace')
    assert r['receipt']['stdout']['bytes'] == size and r['receipt']['stdout']['sha256'] == before_sha
    assert r['receipt']['stderr']['bytes'] == 0
    after_sha = run('trace-sha-after', ['/system/bin/sha256sum', trace_path])['stdout'].decode().split()[0]
    assert before_sha == after_sha
    save('result.json', dict(trace=dict(path=str(o / 'trace.pftrace'), bytes=size, sha256=before_sha), performance_acceptance=False))
print(json.dumps(dict(phase=phase, terminal=True, receipts=str(o))), flush=True)
