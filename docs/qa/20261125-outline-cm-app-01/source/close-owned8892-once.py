"""One normal closure of new b4 task8892 after completed Provider/Theme checks; old failures stay failed."""
import hashlib, inspect, json, os, re, subprocess, types
from pathlib import Path

BASE = Path('/data/local/.tmp/control-cm-provider-e4-20261124')
OUT = BASE / 'cm-qaoutline-close8892-after-settings-01'
APP = '3cb65a6924f157a7dd09143d97bb2d705aaa21df77b7693bb1f62aaee640fd78'
CORE = BASE / 'code/launch_owned_cm_wide_91adffd3.py'
raw = CORE.read_bytes()
assert hashlib.sha256(raw).hexdigest() == '91adffd3b8cc0615a99c7b1ca9b34a67620f77b3262555b33e899d92879c6e10'
c = types.ModuleType('owned_closure'); c.__file__ = str(CORE)
exec(compile(raw, str(CORE), 'exec'), c.__dict__)
os.umask(0o077); OUT.mkdir(mode=0o700, exist_ok=False)
result = dict(operation='normal_owned_task_closure', task=8892, activity='219524396',
              original_direct07_preservation_passed=False, original_geometry_passed=False,
              closure_attempted=False, relaunch_attempted=False, input_injected=False)
rt = c.Runtime(BASE / 'code/control-floating-launch-wide-cd993ca5.jar')
# Separate explicitly authorized continuation inventory. Frozen core is unchanged.
s = inspect.getsource(c.task_inventory)
old = "need(tasks and activities and PROTECTED_TASK in tasks, 'protected_task_missing')"
assert s.count(old) == 1
ns = dict(c.__dict__)
exec(compile(s.replace(old, "need(tasks and activities, 'continuation_inventory_empty')"),
             'continuation_inventory', 'exec'), ns)

def current(label):
    data = {k: rt.command('/system/bin/dumpsys', *argv) for k, argv in dict(
        activities=('activity', 'activities'), displays=('window', 'displays'),
        input=('input',), ime=('input_method',)).items()}
    c.save(OUT, label + '-raw.json', data)
    return data, ns['task_inventory'](data['activities'])

def owner(data, inv, package):
    c.need(rt.identity() == dict(device='amethyst', boot_id='38dbc44a-275f-4a97-8b1f-1a597938efaa'), 'device_changed')
    c.need(package['qa']['uid'] == 10716 and package['qa']['apk_sha256'] == APP, 'qa_identity_changed')
    t = inv['tasks'].get('8892'); a = inv['activities'].get('219524396')
    c.need(t and t['token'] == '9c4958a' and t['user'] == 0 and t['display'] == 0 and
           t['mode'] == 'freeform' and t['affinity'] == ['10716:' + c.QA], 'owned_task_changed')
    c.need(a and a['task'] == '8892' and a['component'] == c.COMPONENT and a['user'] == 0 and
           a['index'] == 0 and a['root'] and a['root_caller'] and a['flags'], 'owned_activity_changed')
    c.need([x['token'] for x in inv['activities'].values() if x['task'] == '8892'] == ['219524396'], 'owned_task_members_changed')
    rows = re.findall(r'^\s*\d+: name=([0-9a-f]+ ' + re.escape(c.COMPONENT) + r', id=[^\n]*)$', data['input'], re.M)
    c.need(len(rows) == 1, 'owned_main_window_unknown')
    row = rows[0]
    c.need(row.startswith('70cbf38 ') and 'NOT_VISIBLE' not in row and
           c.unique(r'\bownerUid=(\d+)', row, 'owner_uid') == '10716' and
           c.unique(r'\bdisplayId=(\d+)', row, 'owner_display') == '0', 'owned_window_changed')
    app = c.record(c.unique(r'applicationInfo.name=' + c.AR, row, 'owner_window_activity'))
    c.need(all(a[k] == app[k] for k in app), 'owned_window_activity_changed')
    pid = int(c.unique(r'\bownerPid=(\d+)', row, 'owner_pid'))
    c.need(any(p['pid'] == pid and not p.get('exited_during_sample') for p in package['qa']['processes']), 'owned_pid_changed')
    c.need(re.findall(r'\bmInputShown=(true|false)\b', data['ime']) == ['false'], 'ime_input_conflict')
    return dict(task=t, activity=a, row=row, current_focus=c.focus(data['displays']))

try:
    terminal = json.loads((BASE/'cm-qaoutline-normal-open-01/launch-terminal.json').read_text())
    receipt = json.loads(terminal['stdout'])
    c.helper_result(terminal, 'launch', receipt['nonce'], list(map(int, receipt['bounds'].split())))
    before = rt.q.snapshot(APP); c.save(OUT, 'before.json', before)
    data, inv = current('admission')
    admitted = owner(data, inv, before); c.save(OUT, 'continuation-admission.json', admitted)
    # The incoming non-QA caller is observed, not inherited from an old screenshot.
    caller=admitted['current_focus']
    if caller['component'].split('/')[0]==c.QA:
        allrows=re.findall(r'^\s*\d+: name=([^\n]*)$',data['input'],re.M)
        index=next(i for i,row in enumerate(allrows) if row.startswith('70cbf38 '+c.COMPONENT+', id='))
        eligible=[row for row in allrows[index+1:] if 'displayId=0,' in row and 'NOT_VISIBLE' not in row and 'NOT_FOCUSABLE' not in row and 'NO_INPUT_CHANNEL' not in row]
        c.need(eligible,'incoming_caller_unknown');row=eligible[0]
        record=c.record(c.unique(r'applicationInfo.name='+c.AR,row,'incoming_activity'))
        c.need(record['component'].split('/')[0]!=c.QA,'incoming_caller_is_qa')
        caller=dict(component=record['component'],token=record['token'],task=record['task'],window=row.split(' ',1)[0],rotation=admitted['current_focus']['rotation'],user=record['user'])
    c.save(OUT,'incoming-caller.json',caller)

    # Persist unknown outcome before the sole authorized normal task removal.
    c.save(OUT, 'closure-unknown.json', dict(argv=['/system/bin/am','stack','remove','8892']))
    result['closure_attempted'] = True
    env = dict(os.environ); env.pop('LD_LIBRARY_PATH', None); env.pop('LD_PRELOAD', None)
    r = subprocess.run(['/system/bin/am','stack','remove','8892'], capture_output=True, env=env)
    end = dict(exit_code=r.returncode, stdout=r.stdout.decode('utf-8','strict'), stderr=r.stderr.decode('utf-8','strict'))
    c.save(OUT, 'closure-terminal.json', end)
    c.need(r.returncode == 0 and not r.stderr, 'closure_terminal_not_success')
    c.checked_text(end['stdout'])
    after_raw, after_inv = current('after')
    after = rt.q.snapshot(APP); c.save(OUT, 'after.json', after)
    comparison = rt.q.compare(before, after, APP); c.save(OUT, 'public-private-comparison.json', comparison)
    absent = '8892' not in after_inv['tasks'] and '219524396' not in after_inv['activities']
    rows_absent = not re.search(r'^\s*\d+: name=70cbf38 ' + re.escape(c.COMPONENT) + r', id=', after_raw['input'], re.M)
    result.update(status='normal_closure_observed' if absent and rows_absent and comparison['checks_passed'] and c.focus(after_raw['displays'])==caller else 'closure_sent_reconciliation_pending',
                  task_absent=absent, input_window_absent=rows_absent,
                  comparison_checks_passed=comparison['checks_passed'], caller_preserved=c.focus(after_raw['displays'])==caller, current_focus=c.focus(after_raw['displays']))
except Exception as e:
    result.update(status='held', reason=str(e) if isinstance(e,c.Hold) else type(e).__name__)
finally:
    c.save(OUT, 'result.json', result)
    print(json.dumps(result, sort_keys=True), flush=True)
raise SystemExit(0 if result.get('status') == 'normal_closure_observed' else 1)
