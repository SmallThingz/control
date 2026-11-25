"""Host-only immutable derivative; never imports or runs a controller."""
from pathlib import Path
import hashlib

H = Path(__file__).resolve().parent.parent
old = (H / 'b13-native-cpu-control-v4-abort.py').read_bytes()
assert hashlib.sha256(old).hexdigest() == '9584fafa6b06e24af1076548c0725bf412cb1f7e98bac884461b66a6e3c539ab'
s = old.decode()
s = s.replace("'native-abort', 'native-stop', 'native-stop-check'", "'native-abort', 'native-stop', 'native-init-stop', 'native-stop-check'", 1)
helpers = '''def known_native_normalization():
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

'''
needle = 'def native_cleanup_record():\n'
assert s.count(needle) == 1
s = s.replace(needle, helpers + needle)
needle = "    return 'normal_owner', json.loads(normal.read_text())\n"
replacement = '''    value = json.loads(normal.read_text())
    if (ROOT / 'native-init-stop').exists():
        value = dict(value, cleanup_mechanism='init_ctl_stop', init_stop_receipt=native_init_stop_receipt())
    else:
        value = dict(value, cleanup_mechanism='property_normalization')
    return 'normal_owner', value
'''
assert s.count(needle) == 1
s = s.replace(needle, replacement)
phase = '''elif phase == 'native-init-stop':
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
'''
needle = "elif phase == 'native-stop-check':\n"
assert s.count(needle) == 1
s = s.replace(needle, phase + needle)
needle = '    if stopped:\n        no_native_process'
replacement = "    if cleanup_mode == 'normal_owner':\n        result['cleanup_mechanism'] = cleanup['cleanup_mechanism']\n        if 'init_stop_receipt' in cleanup:\n            result['init_stop_receipt'] = cleanup['init_stop_receipt']\n    if stopped:\n        no_native_process"
assert s.count(needle) == 1
s = s.replace(needle, replacement)
s = s.replace('# Reviewed OEM rule: 0 normalizes to empty; hooks1/lazyempty then stops this owned service.', '# Reviewed RC expects normalization and stop; actual settlement must be observed, not inferred.', 1)
target = H / 'b13-native-cpu-control-v4-init-stop.py'
with target.open('xb') as f:
    f.write(s.encode())
print(hashlib.sha256(s.encode()).hexdigest(), len(s.encode()), str(target))
