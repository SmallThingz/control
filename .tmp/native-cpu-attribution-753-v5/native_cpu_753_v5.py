"""Root-only ordinary-input trace control; each phase dispatches once.

No duration/file limit, retry, app-state seeding, or global display change.
Run only after actual shared-phone admission. Receipts survive every phase.
V5/753: exact reviewed OEM traced_perf force-enable/normalize/restore lifecycle.
CLI: PHASE SUFFIX BINDING_PATH BINDING_SHA256 (supply empty suffix explicitly).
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
ROOT = B / 'native-cpu-753-normal-trace-v5-01'
CONFIG_TEMPLATE_SHA = 'af4e5e0f7b2284305dbaabba6f30a4db4a4a691fbc9b0f65779406353ed77aca'
NATIVE_RC_SHA = '757876dc3c2c849394c600b5b823d7a1cd45cb8ba63923c90020be45525341eb'
NATIVE_KEYS = ('init.svc.traced_perf', 'persist.traced_perf.enable', 'traced.lazy.traced_perf', 'sys.init.perf_lsm_hooks')
TRACING_KEYS = ('persist.traced.enable', 'init.svc.traced', 'init.svc.traced_probes', 'init.svc.traced_relay')
TRACING_RESTORED = dict(zip(TRACING_KEYS, ('false', 'stopped', 'stopped', 'stopped')))
QA_PACKAGE = 'app.smallthingz.control.uiqa.cloud'
APP_SOURCE = '7530138778fd37429fe5d9f00834b32426edfd2e'
LIBRARY_SOURCE = '7e4b0c382d255d4251e60c81306c35a2eeb1977d'
APP_SHA = 'd3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f'
APP_BYTES = 34552153
APP_AUDIT = dict(path='/mnt/downloads/dev/ai/control/.worktree/srgb-channel-qa-rd/.tmp/qa-build-srgb-channel-20261125/signing/app-audit.json', sha256='efcb447d2296138e27ba5622ab9f449f389471fc4ea6a8f70b751ec06efd1464')
ENGINE = B / 'usb-stage-install-f6f85f45.py'
assert hashlib.sha256(ENGINE.read_bytes()).hexdigest() == 'f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6'
spec = importlib.util.spec_from_file_location('engine', ENGINE)
e = importlib.util.module_from_spec(spec)
spec.loader.exec_module(e)
phase = sys.argv[1]
assert phase in ('enable-stage', 'ready', 'native-enable', 'native-ready', 'start', 'process-before', 'process-after', 'stop', 'restore', 'native-abort', 'native-stop', 'native-init-stop', 'native-stop-check', 'native-property-restore', 'restore-check', 'export')
suffix = sys.argv[2] if len(sys.argv) > 2 else ''
assert not suffix or (phase in ('ready', 'native-ready', 'native-stop-check', 'restore-check') and re.fullmatch(r'-[1-9][0-9]*', suffix))
assert len(sys.argv) == 5, 'PHASE SUFFIX BINDING_PATH BINDING_SHA256 required'
binding_path, binding_sha = Path(sys.argv[3]), sys.argv[4]
assert binding_path.is_absolute() and re.fullmatch(r'[0-9a-f]{64}', binding_sha)
binding_raw = binding_path.read_bytes()
assert hashlib.sha256(binding_raw).hexdigest() == binding_sha
binding = json.loads(binding_raw)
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
        assert not r['stderr'], 'query error must not become registration evidence'
        ready = all(x in r['stdout'] for x in (b'Tracing sessions: 0 (started: 0)',
                     b'android.surfaceflinger.frametimeline', b'linux.ftrace', b'linux.process_stats'))
        ready = ready and bool(re.search(rb'(?m)^linux\.perf\s+traced(?:_perf)?\s+\([0-9]+\)\s*$', r['stdout']))
    return dict(ready=ready, states=states)

def real_perf_registration(raw, owner, expected=None):
    # Closed parser for the retained v51.2 --query table format. Format drift holds.
    text = raw.decode('utf-8')
    headers = ('PRODUCER PROCESSES CONNECTED:', 'DATA SOURCES REGISTERED:', 'TRACING SESSIONS:')
    assert all(text.count(h) == 1 for h in headers), 'missing/ambiguous query table'
    positions = [text.index(h) for h in headers]
    assert positions == sorted(positions)
    producer_lines = [l.strip() for l in text[positions[0]+len(headers[0]):positions[1]].splitlines() if l.strip()]
    source_lines = [l.strip() for l in text[positions[1]+len(headers[1]):positions[2]].splitlines() if l.strip()]
    assert producer_lines[0].split() == ['ID', 'PID', 'UID', 'FLAGS', 'NAME', 'SDK']
    assert source_lines[0].split() == ['NAME', 'PRODUCER', 'DETAILS']
    assert all(set(l) <= {'=', ' '} for l in (producer_lines[1], source_lines[1]))
    producers = {}; real = []
    for line in producer_lines[2:]:
        m = re.fullmatch(r'([1-9][0-9]*)\s+([1-9][0-9]*)\s+([0-9]+)\s+(.+)', line)
        assert m, 'unknown producer row'
        ident, pid, uid = map(int, m.groups()[:3]); tail = m.group(4).split()
        assert ident not in producers, 'duplicate producer ID'
        producers[ident] = (pid, uid, tail)
        if 'perfetto.traced_perf' in tail:
            assert tail[0] == 'perfetto.traced_perf', 'unknown real producer flags'
            real.append((ident, pid, uid))
    assert len(real) == 1, 'exactly one real native producer required'
    ident, pid, uid = real[0]
    assert pid == owner['pid'] and uid == owner['uid'] == 9999, 'foreign/stale real native producer'
    native_sources = []
    for line in source_lines[2:]:
        if line.split()[0] != 'linux.perf':
            continue
        m = re.fullmatch(r'linux\.perf\s+(traced|perfetto\.traced_perf)\s+\(([1-9][0-9]*)\)\s*', line)
        assert m, 'unknown native source row'
        name, source_id = m.group(1), int(m.group(2))
        assert source_id in producers and producers[source_id][2][0] == name, 'producer/source mismatch'
        native_sources.append((name, source_id))
    assert len(native_sources) == len(set(native_sources)), 'duplicate native source row'
    assert native_sources.count(('perfetto.traced_perf', ident)) == 1, 'builtin registration is insufficient'
    result = dict(producer_id=ident, producer_name='perfetto.traced_perf', pid=pid, uid=uid, data_source='linux.perf')
    if expected is not None:
        assert result == expected, 'native producer registration changed'
    return result

def bind_real_registration(label, owner, expected=None):
    path = o / (label + '-query.stdout')
    raw = path.read_bytes()
    value = dict(registration=real_perf_registration(raw, owner, expected),
                 query=dict(path=str(path), sha256=hashlib.sha256(raw).hexdigest()),
                 service_availability_only=True, target_sampling_proven=False)
    save(label + '-real-registration.json', value)
    return value

def forced_native_available(native):
    s = native['states']
    return (native['init_rc_sha256'] == NATIVE_RC_SHA
            and s['init.svc.traced_perf'] == 'running' and s['persist.traced_perf.enable'] == '1'
            and s['traced.lazy.traced_perf'] in ('', '1') and s['sys.init.perf_lsm_hooks'] == '1')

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


def validate_binding(value):
    assert value['schema'] == 1
    assert value['app_source_commit'] == APP_SOURCE and value['library_commit'] == LIBRARY_SOURCE
    assert value['target']['apk_sha256'] == APP_SHA and value['target']['apk_bytes'] == APP_BYTES
    assert value['target']['uid'] == 11519 and value['app_audit'] == APP_AUDIT
    assert value['java_profile_terminal_and_released'] is True and value['fresh_fit_reviewed'] is True
    assert value['shell_profileable'] is True and value['debuggable'] is False
    for key in ('app_source_commit', 'library_commit'):
        assert re.fullmatch(r'[0-9a-f]{40}', value[key])
    t = value['target']
    assert t['package'] == QA_PACKAGE and type(t['uid']) is int and t['uid'] >= 10000
    for key in ('pid', 'start_ticks', 'apk_bytes'):
        assert type(t[key]) is int and t[key] > 0
    for key in ('apk_sha256', 'cmdline_sha256'):
        assert re.fullmatch(r'[0-9a-f]{64}', t[key])
    assert Path(value['fit_root']).is_absolute()
    assert len(value['settings_point']) == 2 and all(type(x) is int for x in value['settings_point'])
    assert 40 < value['settings_point'][0] < 1040 and 300 < value['settings_point'][1] < 1900
    for key in ('java_terminal_receipt', 'fit_receipt', 'app_audit', 'home_png'):
        d = value[key]
        assert Path(d['path']).is_absolute() and re.fullmatch(r'[0-9a-f]{64}', d['sha256'])
        if phase in ('enable-stage', 'start'):
            assert hashlib.sha256(Path(d['path']).read_bytes()).hexdigest() == d['sha256']
    return value

def native_observation(label):
    states = {}
    for key in NATIVE_KEYS:
        r = run(label + '-' + key, ['/system/bin/getprop', key])
        assert not r['stderr']; states[key] = r['stdout'].decode().strip()
    r = run(label + '-init-rc', ['/system/bin/cat', '/system/etc/init/traced_perf.rc'])
    assert not r['stderr']
    rc_sha = hashlib.sha256(r['stdout']).hexdigest()
    assert rc_sha == NATIVE_RC_SHA, 'unreviewed OEM init definition'
    return dict(states=states, init_rc_sha256=rc_sha)

def native_baseline_allowed(observed):
    s = observed['states']
    return (observed['init_rc_sha256'] == NATIVE_RC_SHA and s['init.svc.traced_perf'] in ('', 'stopped')
            and s['persist.traced_perf.enable'] == 'false' and s['traced.lazy.traced_perf'] == ''
            and s['sys.init.perf_lsm_hooks'] == '1')

def no_native_process(label):
    r = run(label, ['/system/bin/pidof', 'traced_perf'], (1,))
    assert not r['stdout'] and not r['stderr']

def native_process(label, expected=None):
    r = run(label + '-pidof', ['/system/bin/pidof', 'traced_perf'])
    assert not r['stderr'] and re.fullmatch(rb'\s*[1-9][0-9]*\s*', r['stdout'])
    pid = int(r['stdout'])
    if expected is not None:
        assert pid == expected['pid']
    p = process(label, pid, 9999, None if expected is None else expected['start_ticks'],
                None if expected is None else expected['cmdline_sha256'])
    assert p['argv'] == ['/system/bin/traced_perf']
    return p

def target_process(label):
    t = binding['target']
    r = run(label + '-pidof', ['/system/bin/pidof', QA_PACKAGE])
    assert not r['stderr'] and r['stdout'].strip() == str(t['pid']).encode()
    p = process(label, t['pid'], t['uid'], t['start_ticks'], t['cmdline_sha256'])
    assert p['argv'] == [QA_PACKAGE]
    return p

def native_restoration_verdict(baseline, final, lifecycle_complete):
    a, z = baseline['states'], final['states']
    properties_exact = all(a[k] == z[k] for k in NATIVE_KEYS if k != 'init.svc.traced_perf')
    service_exact = a['init.svc.traced_perf'] == z['init.svc.traced_perf']
    initialized_stopped = (a['init.svc.traced_perf'] == '' and z['init.svc.traced_perf'] == 'stopped'
                           and lifecycle_complete)
    accepted = (properties_exact and (service_exact or initialized_stopped)
                and z['init.svc.traced_perf'] in ('', 'stopped')
                and baseline['init_rc_sha256'] == final['init_rc_sha256'] == NATIVE_RC_SHA)
    return dict(accepted=accepted, properties_exact=properties_exact,
                service_state_byte_equal=service_exact, owned_initialized_stopped_transition=initialized_stopped)

def native_lifecycle_complete():
    for path, key in (('native-enable/result.json', 'force_enable_terminal'),
                      ('native-property-restore/result.json', 'persistent_property_restored')):
        p = ROOT / path
        if not p.exists() or json.loads(p.read_text()).get(key) is not True:
            return False
    return (ROOT / 'native-owner.json').exists()

def pre_capture_abort_terminal():
    # Never reinterpret an owned/restarted producer or any capture dispatch as this case.
    assert not (ROOT / 'start/start.dispatch.json').exists(), 'capture dispatch requires normal reconciliation'
    assert not (ROOT / 'start/ready.json').exists(), 'capture was acknowledged'
    assert not (ROOT / 'native-owner.json').exists(), 'native owner was established; abort path forbidden'
    baseline = json.loads((ROOT / 'enable-stage/baseline.json').read_text())
    assert baseline['identity'] == identity and native_baseline_allowed(baseline['native'])
    restored = json.loads((ROOT / 'restore/result.json').read_text())
    assert restored['restoration_commands_terminal'] and restored['capture_sessions_remaining'] == 0
    dispatch = json.loads((ROOT / 'native-enable/native-enable.dispatch.json').read_text())
    path = ROOT / 'native-enable/native-enable.json'
    raw = path.read_bytes(); terminal = json.loads(raw)
    argv = ['/system/bin/setprop', 'persist.traced_perf.enable', '1']
    assert dispatch['argv'] == terminal['argv'] == argv
    assert terminal['terminal'] is True and terminal['drained'] is True, 'unknown enable remains unknown; no automatic abort mutation'
    assert type(terminal['exit_code']) is int, 'known enable exit required'
    return dict(path=str(path), sha256=hashlib.sha256(raw).hexdigest(), exit_code=terminal['exit_code'])

def known_native_normalization():
    baseline = json.loads((ROOT / 'enable-stage/baseline.json').read_text())
    assert baseline['identity'] == identity and native_baseline_allowed(baseline['native'])
    restored = json.loads((ROOT / 'restore/result.json').read_text())
    assert restored['restoration_commands_terminal'] is True
    assert restored['capture_sessions_remaining'] == 0 and restored['owned_capture_process_end'] == 'absent'
    assert not (ROOT / 'native-abort/result.json').exists(), 'no ownerless abort substitution'
    owner = json.loads((ROOT / 'native-owner.json').read_text())
    assert owner['identity'] == identity and owner['ready'] is True
    assert json.loads(Path(owner['receipt']).read_text()) == {k: v for k, v in owner.items() if k not in ('receipt', 'identity')}
    normal = json.loads((ROOT / 'native-stop/result.json').read_text())
    assert normal['stop_normalize_terminal'] is True and normal['owner'] == owner['owner']
    path = ROOT / 'native-stop/native-stop-normalize.json'
    raw = path.read_bytes(); terminal = json.loads(raw)
    dispatch = json.loads((ROOT / 'native-stop/native-stop-normalize.dispatch.json').read_text())
    argv = ['/system/bin/setprop', 'persist.traced_perf.enable', '0']
    assert dispatch['argv'] == terminal['argv'] == argv
    assert terminal['terminal'] is True and terminal['drained'] is True
    assert type(terminal['exit_code']) is int and terminal['exit_code'] == 0
    assert terminal['stderr']['bytes'] == 0
    return owner, dict(path=str(path), sha256=hashlib.sha256(raw).hexdigest())

def native_init_stop_receipt():
    path = ROOT / 'native-init-stop/init-stop.json'
    raw = path.read_bytes(); terminal = json.loads(raw)
    dispatch = json.loads((ROOT / 'native-init-stop/init-stop.dispatch.json').read_text())
    argv = ['/system/bin/setprop', 'ctl.stop', 'traced_perf']
    assert dispatch['argv'] == terminal['argv'] == argv
    assert terminal['terminal'] is True and terminal['drained'] is True
    assert type(terminal['exit_code']) is int and terminal['exit_code'] == 0
    assert terminal['stderr']['bytes'] == 0
    result = json.loads((ROOT / 'native-init-stop/result.json').read_text())
    descriptor = dict(path=str(path), sha256=hashlib.sha256(raw).hexdigest())
    assert result['init_stop_terminal'] is True and result['command'] == descriptor
    return descriptor

def native_cleanup_record():
    normal, aborted = ROOT / 'native-stop/result.json', ROOT / 'native-abort/result.json'
    assert normal.exists() != aborted.exists(), 'exactly one cleanup path required'
    if aborted.exists():
        pre_capture_abort_terminal()
        value = json.loads(aborted.read_text())
        assert value['cleanup_mode'] == 'pre_capture_abort'
        return 'pre_capture_abort', value
    value = json.loads(normal.read_text())
    if (ROOT / 'native-init-stop/init-stop.dispatch.json').exists():
        value = dict(value, cleanup_mechanism='init_ctl_stop', init_stop_receipt=native_init_stop_receipt())
    else:
        value = dict(value, cleanup_mechanism='property_normalization')
    return 'normal_owner', value

def native_abort_complete():
    path = ROOT / 'native-abort/result.json'
    if not path.exists():
        return False
    pre_capture_abort_terminal()
    value = json.loads(path.read_text())
    assert value['cleanup_mode'] == 'pre_capture_abort'
    if value.get('no_effect_restored') is True:
        return True
    restored = ROOT / 'native-property-restore/result.json'
    if not restored.exists():
        return False
    result = json.loads(restored.read_text())
    return (value.get('stop_normalize_terminal') is True
            and result.get('persistent_property_restored') is True
            and result.get('cleanup_mode') == 'pre_capture_abort')

def tracing_restored_observation(label):
    result = {}
    for key in TRACING_KEYS:
        r = run(label + '-' + key, ['/system/bin/getprop', key])
        assert not r['stderr']; result[key] = r['stdout'].decode().strip()
    return result

validate_binding(binding)
if phase == 'enable-stage':
    with (ROOT / 'binding.json').open('xb') as f:
        f.write(binding_raw)
else:
    assert (ROOT / 'binding.json').read_bytes() == binding_raw, 'attempt binding changed'
save('binding-descriptor.json', dict(path=str(binding_path), sha256=binding_sha))

a = e.Adb()
identity = e.identity(a)
assert identity == binding['identity'], 'fresh exact device/boot/transport binding required'
assert identity['shell_uid'] == '2000' and identity['sdk'] == '36'
save('identity.json', identity)
config_path = '/data/misc/perfetto-configs/control-native-cpu-753-v5-01.pbtxt'
staged_config_path = '/data/local/tmp/control-native-cpu-753-v5-01.pbtxt'
trace_path = '/data/misc/perfetto-traces/control-native-cpu-753-v5-01.pftrace'

if phase == 'enable-stage':
    prop('original-property', 'persist.traced.enable', 'false')
    for key in ('init.svc.traced', 'init.svc.traced_probes', 'init.svc.traced_relay'):
        prop('original-' + key, key, 'stopped')
    native = native_observation('native-baseline')
    assert native_baseline_allowed(native), 'unrecognized or active native producer baseline'
    no_native_process('native-baseline-pidof')
    package = e.package_identity(a, QA_PACKAGE)
    t = binding['target']
    assert package['uid'] == t['uid'] and package['apk']['sha256'] == t['apk_sha256'] and package['apk']['bytes'] == t['apk_bytes']
    save('target-package.json', package)
    save('target-process.json', target_process('target-before-enable'))
    save('baseline.json', dict(identity=identity, original_property='false', original_services='stopped', native=native))
    for label, path in (('stage-absent', staged_config_path), ('config-absent', config_path), ('trace-absent', trace_path)):
        r = run(label, ['/system/bin/test', '-e', path], (1,))
        assert not r['stdout'] and not r['stderr']
    source = Path(__file__).with_name('native-cpu-753-v5.pending.pbtxt')
    raw = source.read_bytes()
    assert hashlib.sha256(raw).hexdigest() == CONFIG_TEMPLATE_SHA
    assert raw.count(b'__FRESH_QA_TGID__') == 1
    raw = raw.replace(b'__FRESH_QA_TGID__', str(binding['target']['pid']).encode())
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
elif phase == 'native-enable':
    assert json.loads((ROOT / 'readiness.json').read_text())['ready']
    fresh = readiness('before-native-enable'); save('readiness.json', fresh)
    assert fresh['ready']
    baseline = json.loads((ROOT / 'enable-stage/baseline.json').read_text())
    current = native_observation('before-native-enable')
    assert current == baseline['native'] and native_baseline_allowed(current)
    no_native_process('before-native-enable-pidof')
    run('native-enable', ['/system/bin/setprop', 'persist.traced_perf.enable', '1'])
    prop('native-enabled-property', 'persist.traced_perf.enable', '1')
    save('result.json', dict(force_enable_terminal=True, daemon_readiness_pending=True,
                             previous=current, service_ownership_pending=True))
elif phase == 'native-ready':
    assert json.loads((ROOT / 'native-enable/result.json').read_text())['force_enable_terminal']
    fresh = readiness('native-ready-query'); save('readiness.json', fresh)
    native = native_observation('native-ready')
    ready = fresh['ready'] and native['states'] == dict(zip(NATIVE_KEYS, ('running', '1', '', '1')))
    result = dict(ready=ready, native=native, registration_and_service_only=True, sampling_success=False)
    if ready:
        result['owner'] = native_process('native-owner')
        result['real_registration'] = bind_real_registration('native-ready-query', result['owner'])
        with (ROOT / 'native-owner.json').open('x') as f:
            json.dump(dict(identity=identity, receipt=str(o / 'result.json'), **result), f, indent=2)
    save('result.json', result)
elif phase == 'start':
    accepted = json.loads((ROOT / 'readiness.json').read_text())
    assert accepted['ready'] and json.loads(Path(accepted['receipt']).read_text()) == {'ready': True, 'states': accepted['states']}
    config = json.loads((ROOT / 'enable-stage/config.json').read_text())
    r = run('config-sha', ['/system/bin/sha256sum', config_path])
    assert r['stdout'].decode().strip() == config['sha256'] + '  ' + config_path
    fresh = readiness('fresh-readiness'); save('fresh-readiness.json', fresh)
    assert fresh['ready']
    native_owner = json.loads((ROOT / 'native-owner.json').read_text())
    assert native_owner['identity'] == identity and native_owner['ready']
    assert json.loads(Path(native_owner['receipt']).read_text()) == {k: v for k, v in native_owner.items() if k not in ('receipt', 'identity')}
    native_process('native-before-start', native_owner['owner'])
    real_registration = bind_real_registration('fresh-readiness', native_owner['owner'], native_owner['real_registration']['registration'])
    native = native_observation('native-before-start')
    assert native['states'] == dict(zip(NATIVE_KEYS, ('running', '1', '', '1')))
    save('target-before-start.json', target_process('target-before-start'))
    run('trace-absent', ['/system/bin/test', '-e', trace_path], (1,))
    r = run('start', ['/system/bin/perfetto', '--background-wait', '--txt', '-c', config_path, '-o', trace_path])
    assert re.fullmatch(rb'\s*[1-9][0-9]*\s*', r['stdout'])
    owner = process('owner', int(r['stdout']), 2000)
    assert config_path in owner['argv'] and trace_path in owner['argv']
    save('ready.json', dict(identity=identity, owner=owner, config=config, real_registration=real_registration, source_start_acknowledged=True, capture_active=True, performance_acceptance=False, target_sampling_proven=False))
elif phase in ('process-before', 'process-after'):
    result = {}
    owner = json.loads((ROOT / 'native-owner.json').read_text())['owner']
    native_process('native-active', owner)
    native = native_observation('native-active')
    save('native-active.json', native)
    assert forced_native_available(native), 'unknown forced-native availability state'
    capture = json.loads((ROOT / 'start/ready.json').read_text())
    assert capture['identity'] == identity and capture['capture_active'] is True
    client = capture['owner']
    assert process('capture-active', client['pid'], 2000, client['start_ticks'], client['cmdline_sha256']) == client
    registered = capture['real_registration']
    raw_query = Path(registered['query']['path']).read_bytes()
    assert hashlib.sha256(raw_query).hexdigest() == registered['query']['sha256']
    assert real_perf_registration(raw_query, owner) == registered['registration']
    save('native-availability.json', dict(forced_running_owned_available=True,
         real_registration=registered, lazy_property=native['states']['traced.lazy.traced_perf'],
         registration_observed_before_start=True, target_sampling_proven=False))
    save('target-identity.json', target_process('target-active'))
    for label, name, uid in (('app', QA_PACKAGE, binding['target']['uid']), ('surfaceflinger', 'surfaceflinger', 1000)):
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
elif phase == 'native-abort':
    # Explicit root-selected pre-capture recovery, not a retry of enable or capture.
    terminal = pre_capture_abort_terminal()
    assert tracing_restored_observation('abort-tracing') == TRACING_RESTORED
    baseline = json.loads((ROOT / 'enable-stage/baseline.json').read_text())['native']
    current = native_observation('abort-native')
    s = current['states']
    assert s['init.svc.traced_perf'] in ('', 'stopped'), 'active or unknown service cannot be aborted'
    assert s['traced.lazy.traced_perf'] == '' and s['sys.init.perf_lsm_hooks'] == '1'
    assert s['persist.traced_perf.enable'] in ('false', '1'), 'unrecognized partial state'
    no_native_process('abort-pidof')
    fresh = native_observation('abort-fresh')
    assert fresh == current, 'native state changed during abort admission'
    no_native_process('abort-fresh-pidof')
    save('admission.json', dict(enable_terminal=terminal, baseline=baseline, current=current,
                               no_capture_dispatch=True, no_native_owner=True, no_native_process=True))
    if s['persist.traced_perf.enable'] == 'false':
        assert current == baseline, 'no-effect reconciliation requires exact baseline'
        save('result.json', dict(cleanup_mode='pre_capture_abort', no_effect_restored=True,
                                 stop_normalize_terminal=False, mutation_performed=False,
                                 enable_terminal=terminal, original_unknown_receipt_preserved=True))
    else:
        # Successful/partial acknowledged enable, no daemon: normalize once, then observe.
        run('native-abort-normalize', ['/system/bin/setprop', 'persist.traced_perf.enable', '0'])
        save('result.json', dict(cleanup_mode='pre_capture_abort', no_effect_restored=False,
                                 stop_normalize_terminal=True, settlement_pending=True,
                                 mutation_performed=True, enable_terminal=terminal,
                                 original_unknown_receipt_preserved=True))
elif phase == 'native-stop':
    restoration = json.loads((ROOT / 'restore/result.json').read_text())
    assert restoration['restoration_commands_terminal'] and restoration['capture_sessions_remaining'] == 0
    assert tracing_restored_observation('before-native-stop') == TRACING_RESTORED, 'wait for original V3 services to settle'
    native = native_observation('before-native-stop')
    assert native['states'] == dict(zip(NATIVE_KEYS, ('running', '1', '', '1'))), 'lazy activity or unknown native state'
    owner = json.loads((ROOT / 'native-owner.json').read_text())
    assert owner['identity'] == identity
    native_process('before-native-stop-owner', owner['owner'])
    # Reviewed RC expects normalization and stop; actual settlement must be observed, not inferred.
    run('native-stop-normalize', ['/system/bin/setprop', 'persist.traced_perf.enable', '0'])
    save('result.json', dict(stop_normalize_terminal=True, settlement_pending=True,
                             owner=owner['owner'], no_direct_process_signal=True))
elif phase == 'native-init-stop':
    # Explicit separate cleanup only, never an automatic property retry or capture retry.
    owner, normalization = known_native_normalization()
    samples = []
    for prefix in ('init-stop-before', 'init-stop-fresh'):
        general = tracing_restored_observation(prefix + '-tracing')
        assert general == TRACING_RESTORED, 'general tracing is not restored'
        native = native_observation(prefix + '-native')
        assert native['states'] == dict(zip(NATIVE_KEYS, ('running', '', '', '1'))), 'not the known normalized inactive native state'
        observed_owner = native_process(prefix + '-owner', owner['owner'])
        assert observed_owner == owner['owner'], 'foreign or restarted native producer'
        samples.append(dict(general=general, native=native, owner=observed_owner))
    assert samples[0] == samples[1]
    save('admission.json', dict(identity=identity, normalization=normalization, samples=samples,
                               purpose='explicit owned init-service cleanup after known property normalization'))
    command = run('init-stop', ['/system/bin/setprop', 'ctl.stop', 'traced_perf'])
    assert not command['stderr'], 'nonempty stderr requires explicit reconciliation, no retry'
    path = o / 'init-stop.json'
    save('result.json', dict(init_stop_terminal=True, settlement_pending=True,
                            command=dict(path=str(path), sha256=hashlib.sha256(path.read_bytes()).hexdigest()),
                            cleanup_mechanism='init_ctl_stop', no_direct_pid_signal=True,
                            original_property_route_failure_preserved=True))
elif phase == 'native-stop-check':
    cleanup_mode, cleanup = native_cleanup_record()
    assert cleanup['stop_normalize_terminal']
    states = tracing_restored_observation('native-stopped-tracing')
    native = native_observation('native-stopped')
    allowed_service = ('', 'stopped') if cleanup_mode == 'pre_capture_abort' else ('stopped',)
    wanted = dict(zip(NATIVE_KEYS, (native['states']['init.svc.traced_perf'], '', '', '1')))
    stopped = (states == TRACING_RESTORED and native['states'] == wanted
               and native['states']['init.svc.traced_perf'] in allowed_service)
    result = dict(stopped_and_normalized=False, native=native, tracing_states=states, cleanup_mode=cleanup_mode)
    if cleanup_mode == 'normal_owner':
        result['cleanup_mechanism'] = cleanup['cleanup_mechanism']
        if 'init_stop_receipt' in cleanup:
            result['init_stop_receipt'] = cleanup['init_stop_receipt']
    if stopped:
        no_native_process('native-stopped-pidof')
        result['stopped_and_normalized'] = True
        with (ROOT / 'native-stopped.json').open('x') as f:
            json.dump(dict(receipt=str(o / 'result.json'), **result), f, indent=2)
    save('result.json', result)
elif phase == 'native-property-restore':
    accepted = json.loads((ROOT / 'native-stopped.json').read_text())
    assert accepted['stopped_and_normalized']
    assert json.loads(Path(accepted['receipt']).read_text()) == {k: v for k, v in accepted.items() if k != 'receipt'}
    cleanup_mode, cleanup = native_cleanup_record()
    assert cleanup['stop_normalize_terminal'] and accepted['cleanup_mode'] == cleanup_mode
    assert tracing_restored_observation('native-restore-tracing') == TRACING_RESTORED
    native = native_observation('native-restore')
    allowed_service = ('', 'stopped') if cleanup_mode == 'pre_capture_abort' else ('stopped',)
    assert native['states']['init.svc.traced_perf'] in allowed_service
    assert native['states'] == dict(zip(NATIVE_KEYS, (native['states']['init.svc.traced_perf'], '', '', '1')))
    no_native_process('native-restore-pidof')
    run('native-persistent-restore', ['/system/bin/setprop', 'persist.traced_perf.enable', 'false'])
    prop('native-persistent-restored', 'persist.traced_perf.enable', 'false')
    save('result.json', dict(persistent_property_restored=True, original_value='false',
                            service_initialized_stopped=native['states']['init.svc.traced_perf'] == 'stopped',
                            cleanup_mode=cleanup_mode, final_check_pending=True))
elif phase == 'restore-check':
    result = {}
    for key in ('persist.traced.enable', 'init.svc.traced', 'init.svc.traced_probes', 'init.svc.traced_relay'):
        r = run('restored-' + key, ['/system/bin/getprop', key])
        assert not r['stderr']; result[key] = r['stdout'].decode().strip()
    confirmed = result == {'persist.traced.enable': 'false', 'init.svc.traced': 'stopped',
                           'init.svc.traced_probes': 'stopped', 'init.svc.traced_relay': 'stopped'}
    baseline = json.loads((ROOT / 'enable-stage/baseline.json').read_text())
    native = native_observation('restored-native')
    force_dispatched = (ROOT / 'native-enable/native-enable.dispatch.json').exists()
    lifecycle_complete = native_lifecycle_complete()
    abort_complete = native_abort_complete()
    verdict = native_restoration_verdict(baseline['native'], native, lifecycle_complete or abort_complete)
    if force_dispatched and not (lifecycle_complete or abort_complete):
        verdict['accepted'] = False
    if verdict['accepted']:
        no_native_process('restored-native-pidof')
    save('result.json', dict(states=result, native=native, native_restoration=verdict,
                            native_lifecycle_complete=lifecycle_complete,
                            pre_capture_abort_complete=abort_complete,
                            restoration_confirmed=confirmed and verdict['accepted']))
elif phase == 'export':
    restoration = json.loads((ROOT / 'restore/result.json').read_text())
    assert restoration['restoration_commands_terminal']
    confirmations = [p for p in ROOT.glob('restore-check*/result.json')
                     if json.loads(p.read_text()).get('restoration_confirmed') is True]
    assert confirmations, 'confirmed restoration required before export'
    confirmation = max(confirmations, key=lambda p: p.stat().st_mtime_ns)
    final = json.loads(confirmation.read_text())
    assert final['native_restoration']['accepted'] and final['native_lifecycle_complete']
    baseline = json.loads((ROOT / 'enable-stage/baseline.json').read_text())
    native = native_observation('export-native')
    assert native_restoration_verdict(baseline['native'], native, native_lifecycle_complete())['accepted']
    assert tracing_restored_observation('export-tracing') == TRACING_RESTORED
    no_native_process('export-native-pidof')
    save('restoration-binding.json', dict(path=str(confirmation), sha256=hashlib.sha256(confirmation.read_bytes()).hexdigest(),
                                         native=final['native_restoration']))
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
