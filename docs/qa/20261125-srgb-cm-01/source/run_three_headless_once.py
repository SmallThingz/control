"""One exact three-method headless run, with read-only display/config endpoint samples."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import types

B = Path('/data/local/.tmp/control-cm-provider-e4-20261124')
DRIVER = B / 'code/run_headless_srgb.py'
DRIVER_SHA = 'd5a6a3ab4fd95ca158e5974601f50624cd416c0b90aa3e38e95adc3f0ce69f39'
CORE_SHA = '91adffd3b8cc0615a99c7b1ca9b34a67620f77b3262555b33e899d92879c6e10'
Q_SHA = '8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2'
os.umask(0o077)
OUT = B / 'cm-nativeui-srgb-operator-01'
OUT.mkdir(mode=0o700)

def module(path, sha):
    raw = path.read_bytes()
    assert hashlib.sha256(raw).hexdigest() == sha
    m = types.ModuleType(path.name); m.__file__ = str(path)
    exec(compile(raw, str(path), 'exec'), m.__dict__)
    return m

def save(name, value):
    with (OUT/name).open('x') as stream:
        json.dump(value, stream, sort_keys=True); stream.write('\n')
        stream.flush(); os.fsync(stream.fileno())

q = module(B/'code/qa_recovery.py', Q_SHA)
c = module(B/'code/launch_owned_cm_wide_91adffd3.py', CORE_SHA)

def observed(label):
    display = q.command('/system/bin/dumpsys', 'window', 'displays')
    (OUT/(label+'-display-private.txt')).write_text(display)
    result = {'size': q.command('/system/bin/wm', 'size'),
              'density': q.command('/system/bin/wm', 'density'),
              'font_scale': q.command('/system/bin/settings', 'get', 'system', 'font_scale'),
              'focus': c.focus(display),
              'boot': Path('/proc/sys/kernel/random/boot_id').read_text().strip()}
    save(label+'.json', result)
    return result

assert os.geteuid() == 0
assert q.command('/system/bin/getprop', 'ro.product.device').strip() == 'amethyst'
assert hashlib.sha256(DRIVER.read_bytes()).hexdigest() == DRIVER_SHA
before = observed('before')
assert before['boot'] == '38dbc44a-275f-4a97-8b1f-1a597938efaa'
argv = ['/data/data/com.termux/files/usr/bin/python', '-B', str(DRIVER),
        '--apk-sha256', 'e0553260f86e55eafe368d03bed1e6e2f531a58451dc5af7e70617b69b8f985c',
        '--runner', 'androidx.test.runner.AndroidJUnitRunner',
        '--attempt-dir', str(B/'code/srgb-7e-01'),
        '--app-sha256', 'd3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f']
process = None
with (OUT/'stdout.txt').open('xb') as stdout, (OUT/'stderr.txt').open('xb') as stderr:
    save('dispatch-unknown.json', {'argv': argv, 'driver_sha256': DRIVER_SHA,
                                 'retry_allowed': False})
    try:
        process = subprocess.Popen(argv, stdout=stdout, stderr=stderr)
        code = process.wait()  # No deadline, watchdog, signal or automatic retry.
    except BaseException as error:
        save('exit.json', {'known': False, 'error': type(error).__name__,
                          'dispatcher_pid': None if process is None else process.pid})
        raise
    os.fsync(stdout.fileno()); os.fsync(stderr.fileno())
save('exit.json', {'known': True, 'exit_code': code, 'dispatcher_pid': process.pid})
summary = json.loads((OUT/'stdout.txt').read_text())
after = observed('after')
checks = {key+'_samples_equal': before[key] == after[key] for key in before}
result = {'status': 'completed', 'driver_exit_code': code, 'summary': summary,
          'endpoint_checks': checks, 'global_settings_write_performed': False,
          'physical_ui_input_performed': False, 'physical_render_qualified': False,
          'limits': 'Endpoint observations only; no continuous-isolation or performance claim.'}
save('result.json', result)
print(json.dumps(result, sort_keys=True), flush=True)
raise SystemExit(0 if code == 0 and all(checks.values()) else 1)
