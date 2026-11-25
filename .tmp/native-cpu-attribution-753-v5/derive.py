"""Host-only derivation from frozen V4; no module import, CLI or device."""
from pathlib import Path
import hashlib
import json

D = Path(__file__).resolve().parent
H = D.parent / 'native-cpu-attribution-b13/v4'
old = (H / 'b13-native-cpu-control-v4-init-stop-v2.py').read_bytes()
assert hashlib.sha256(old).hexdigest() == '7f8cb551352ee35cdcec3c0c7a1bd8d178e0298a47ec3c5fb8df023ec4628edb'
config = (H / 'native-cpu-v4.pending.pbtxt').read_bytes()
assert hashlib.sha256(config).hexdigest() == '6d4e47a7f698e582ce83c544f98cc8e12c94df214d99bac7ddf177922d37aeac'
config = config.replace(b'Native CPU V4', b'Native CPU 753 V5').replace(b'control-native-cpu-normal-navigation-v4-01', b'control-native-cpu-753-normal-navigation-v5-01')
line = b'        target_cmdline: "app.smallthingz.control.uiqa.cloud"\n'
assert config.count(line) == 1
config = config.replace(line, b'')
with (D / 'native-cpu-753-v5.pending.pbtxt').open('xb') as f: f.write(config)
s = old.decode().replace('V4: exact reviewed OEM', 'V5/753: exact reviewed OEM')
s = s.replace('native-cpu-normal-trace-v4-01', 'native-cpu-753-normal-trace-v5-01')
s = s.replace('control-native-cpu-v4-01', 'control-native-cpu-753-v5-01')
s = s.replace('native-cpu-v4.pending.pbtxt', 'native-cpu-753-v5.pending.pbtxt')
s = s.replace('6d4e47a7f698e582ce83c544f98cc8e12c94df214d99bac7ddf177922d37aeac', hashlib.sha256(config).hexdigest())
extra = '''APP_SOURCE = '7530138778fd37429fe5d9f00834b32426edfd2e'
LIBRARY_SOURCE = '7e4b0c382d255d4251e60c81306c35a2eeb1977d'
APP_SHA = 'd3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f'
APP_BYTES = 34552153
APP_AUDIT = dict(path='/mnt/downloads/dev/ai/control/.worktree/srgb-channel-qa-rd/.tmp/qa-build-srgb-channel-20261125/signing/app-audit.json', sha256='efcb447d2296138e27ba5622ab9f449f389471fc4ea6a8f70b751ec06efd1464')
'''
s = s.replace("QA_PACKAGE = 'app.smallthingz.control.uiqa.cloud'\n", "QA_PACKAGE = 'app.smallthingz.control.uiqa.cloud'\n" + extra, 1)
needle = "    assert value['schema'] == 1\n"
assert s.count(needle) == 1
s = s.replace(needle, needle + "    assert value['app_source_commit'] == APP_SOURCE and value['library_commit'] == LIBRARY_SOURCE\n    assert value['target']['apk_sha256'] == APP_SHA and value['target']['apk_bytes'] == APP_BYTES\n    assert value['target']['uid'] == 11519 and value['app_audit'] == APP_AUDIT\n", 1)
helpers = '''def real_perf_registration(raw, owner, expected=None):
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
        m = re.fullmatch(r'([1-9][0-9]*)\\s+([1-9][0-9]*)\\s+([0-9]+)\\s+(.+)', line)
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
        m = re.fullmatch(r'linux\\.perf\\s+(traced|perfetto\\.traced_perf)\\s+\\(([1-9][0-9]*)\\)\\s*', line)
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

'''
assert s.count('def process(label, pid, uid, birth=None, cmd_hash=None):\n') == 1
s = s.replace('def process(label, pid, uid, birth=None, cmd_hash=None):\n', helpers + 'def process(label, pid, uid, birth=None, cmd_hash=None):\n', 1)
needle = "        r = run(label + '-query', ['/system/bin/perfetto', '--query'])\n"
assert s.count(needle) == 1
s = s.replace(needle, needle + "        assert not r['stderr'], 'query error must not become registration evidence'\n", 1)
needle = "        result['owner'] = native_process('native-owner')\n"
assert s.count(needle) == 1
s = s.replace(needle, needle + "        result['real_registration'] = bind_real_registration('native-ready-query', result['owner'])\n", 1)
needle = "    native_process('native-before-start', native_owner['owner'])\n"
s = s.replace(needle, needle + "    real_registration = bind_real_registration('fresh-readiness', native_owner['owner'], native_owner['real_registration']['registration'])\n", 1)
needle = 'save(\'ready.json\', dict(identity=identity, owner=owner, config=config, source_start_acknowledged=True, capture_active=True, performance_acceptance=False))'
assert s.count(needle) == 1
s = s.replace(needle, "save('ready.json', dict(identity=identity, owner=owner, config=config, real_registration=real_registration, source_start_acknowledged=True, capture_active=True, performance_acceptance=False, target_sampling_proven=False))")
needle = "    assert native['states'] == dict(zip(NATIVE_KEYS, ('running', '1', '1', '1')))\n    save('native-active.json', native)\n"
replacement = '''    save('native-active.json', native)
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
'''
assert s.count(needle) == 1
s = s.replace(needle, replacement)
with (D / 'native_cpu_753_v5.py').open('x') as f: f.write(s)

inputs = (H / 'root-native-cpu-four-inputs-v4.py').read_bytes()
assert hashlib.sha256(inputs).hexdigest() == 'f445d7e53755d43dc7116f303a2ccfd86534ff0089905749974e861365859a71'
inputs = inputs.decode().replace('native-cpu-normal-trace-v4-01', 'native-cpu-753-normal-trace-v5-01').replace('native-cpu-normal-navigation-v4-01', 'native-cpu-753-normal-navigation-v5-01')
needle = "assert binding['target']['uid']==11519 and binding['target']['package']=='app.smallthingz.control.uiqa.cloud'\n"
inputs = inputs.replace(needle, needle + "assert binding['app_source_commit']=='7530138778fd37429fe5d9f00834b32426edfd2e'\nassert binding['library_commit']=='7e4b0c382d255d4251e60c81306c35a2eeb1977d'\nassert binding['target']['apk_sha256']=='d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f'\n")
with (D / 'root_native_cpu_four_inputs_753_v5.py').open('x') as f: f.write(inputs)
binding = json.loads((H / 'b4-1037856-prep/binding.pending.json').read_text())
binding['app_source_commit'] = '7530138778fd37429fe5d9f00834b32426edfd2e'
binding['library_commit'] = '7e4b0c382d255d4251e60c81306c35a2eeb1977d'
binding['target']['apk_sha256'] = 'd3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f'
binding['app_audit'] = dict(path='/mnt/downloads/dev/ai/control/.worktree/srgb-channel-qa-rd/.tmp/qa-build-srgb-channel-20261125/signing/app-audit.json',sha256='efcb447d2296138e27ba5622ab9f449f389471fc4ea6a8f70b751ec06efd1464')
with (D / 'binding.pending.json').open('x') as f: json.dump(binding, f, indent=2); f.write('\n')
for p in [D/'native_cpu_753_v5.py',D/'native-cpu-753-v5.pending.pbtxt',D/'root_native_cpu_four_inputs_753_v5.py',D/'binding.pending.json']:
    b=p.read_bytes(); print(p.name, hashlib.sha256(b).hexdigest(), len(b))
