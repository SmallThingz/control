"""Read only the named completed RD host records; print a public projection.

No imported updater, device/network operation, file write or qualification rerun.
Full samples, device identifiers and operator admissions remain on RD.
"""
import ast
import datetime
import hashlib
import json
from pathlib import Path
import stat

U = Path('/mnt/downloads/dev/ai/control/.tmp/root-final-usb-update-20261125')
ROOT_FILES = ('app_update.py', 'app-profile.json', 'observer_update.py', 'observer-profile.json',
              'root-app-phase-01.py', 'root-observer-phase-01.py',
              'root-staging-receipt.json', 'root-observer-preparation.json')
DIRS = ('root-app-operation-01', 'app-update-01',
        'root-observer-operation-01', 'observer-update-01')
PINS = {
    'app_update.py': '747f6068da3e6cf3fe88fcf5f15d5050092c792de0943cd4e11168c66c107a9b',
    'app-profile.json': '6aeede362dd4ff7d6882d6238d179377fdbbf1d6377ca391ecd2c30571b71b36',
    'observer_update.py': '2bc08523ca73776c18cb0a3374a7d3c6bd8b70caa79acbcc46be1a9fd4749c07',
    'observer-profile.json': '1c426a280a99d64f29f3db03663cd9b4d5b1989dec82512c700a73a004063c4c',
    'root-app-phase-01.py': '8ff9c503cf485752241f711866bd26b05d43944446b185b300d3c9fbcc343308',
    'root-observer-phase-01.py': '6713c9f8a8ff1e822f8544cb157cb7e90828ca73b834a461af726ebb5982cd4f',
}
OLD_APP = 'e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53'
NEW_APP = '903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f'
OLD_OBSERVER = '9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f'
NEW_OBSERVER = '06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c'
checks = []


def check(name, condition):
    checks.append(dict(check=name, passed=bool(condition)))
    if not condition:
        raise AssertionError(name)


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


paths = [U/name for name in ROOT_FILES]
for directory in DIRS:
    p = U/directory
    check('regular directory:' + directory, p.is_dir() and not p.is_symlink())
    paths.extend(sorted(p.iterdir()))
raw = {}
inventory = []
for path in sorted(paths):
    before = path.lstat()
    check('regular bounded file:' + str(path.relative_to(U)), stat.S_ISREG(before.st_mode) and before.st_size < 1_000_000)
    data = path.read_bytes()
    after = path.lstat()
    stable = ('st_dev', 'st_ino', 'st_size', 'st_mtime_ns', 'st_ctime_ns')
    check('stable read:' + path.name, all(getattr(before, k) == getattr(after, k) for k in stable))
    name = str(path.relative_to(U))
    raw[name] = data
    inventory.append(dict(path=name, bytes=len(data), sha256=sha(data), retained_on_rd=True))
for name, pin in PINS.items():
    check('source pin:' + name, sha(raw[name]) == pin)
    if name.endswith('.py'):
        ast.parse(raw[name])
source_rows = {x['path']: x for x in inventory}


def j(name):
    return json.loads(raw[name])


def origin(name):
    return {k: source_rows[name][k] for k in ('path', 'bytes', 'sha256')}


def identity(sample, role):
    value = sample[role]
    return dict(uid=value['uid'], sha256=value['apk']['sha256'], bytes=value['apk']['bytes'])


def utc(ns):
    return datetime.datetime.fromtimestamp(ns/1e9, datetime.timezone.utc).isoformat()


results = {}
for role in ('app', 'observer'):
    d = role + '-update-01/'
    root = 'root-' + role + '-operation-01/'
    profile = j(role + '-profile.json')
    bound_profile = dict(profile, binding_sha256=PINS[role + '-profile.json'],
                         wrapper_sha256=PINS[role + '_update.py'])
    initial = j(root + 'observe-preflight.json')
    phase_rows = []
    for phase, expected_status in (('check', 'readonly_compatible'), ('stage', 'staged'), ('install', 'replacement_verified')):
        final = j(d + phase + '.final.json')
        before, after = j(d + phase + '.before.json'), j(d + phase + '.after.json')
        admission_name = root + phase + '-admission.json'
        admission = j(admission_name)
        preflight = j(root + phase + '-preflight.json')
        check(role + '/' + phase + ':status', final['status'] == expected_status)
        check(role + '/' + phase + ':all reported checks', bool(final['checks']) and all(v is True for v in final['checks'].values()))
        check(role + '/' + phase + ':profile', final['update_profile'] == bound_profile)
        check(role + '/' + phase + ':admission bytes/content', final['root_admission_sha256'] == sha(raw[admission_name]) and final['root_admission'] == admission)
        check(role + '/' + phase + ':source/profile admission', admission['wrapper_sha256'] == PINS[role + '_update.py'] and admission['profile_sha256'] == PINS[role + '-profile.json'])
        check(role + '/' + phase + ':allowed checks', admission['allowed'] is True and all(v is True for v in admission['checks'].values()))
        check(role + '/' + phase + ':dispatch window', admission['not_after_host_wall_ns'] - admission['issued_host_wall_ns'] == 90_000_000_000)
        check(role + '/' + phase + ':fresh operator preflight', admission['device'] == preflight['public']['device'] and admission['focus'] == preflight['focus'] and admission['selected_ime'] == preflight['ime'] and admission['external_activity_sha256'] == preflight['external_activity_sha256'])
        preserved = {k + '_equal': before[k] == after[k] for k in ('device', 'production', 'focus', 'ime', 'external_activity_sha256')}
        preserved['target_uid_equal'] = before['target']['uid'] == after['target']['uid'] == 11519
        preserved['observer_uid_equal'] = before['observer']['uid'] == after['observer']['uid'] == 11522
        preserved['untouched_package_equal'] = before['observer' if role == 'app' else 'target'] == after['observer' if role == 'app' else 'target']
        check(role + '/' + phase + ':public preservation independently compared', all(preserved.values()))
        check(role + '/' + phase + ':production UID', before['production']['uid'] == after['production']['uid'] == 11316)
        check(role + '/' + phase + ':root reference unchanged', all(initial[k] == preflight[k] for k in ('target', 'observer', 'focus', 'ime', 'external_activity_sha256')))
        check(role + '/' + phase + ':root reference public unchanged', all(initial['public'][k] == preflight['public'][k] for k in ('device', 'production')))
        check(role + '/' + phase + ':same profile/admission on samples', all(s['update_profile'] == bound_profile and s['root_admission_sha256'] == sha(raw[admission_name]) for s in (before, after)))
        check(role + '/' + phase + ':no qualification implied', final['physical_qualification'] is False and final['production_ready'] is False and final['requires_root_reconciliation'] is False)
        if phase in ('stage', 'install'):
            check(role + '/' + phase + ':check chain', final['check_receipt_sha256'] == sha(raw[d + 'check.final.json']))
        if phase == 'install':
            check(role + ':stage chain', final['stage_receipt_sha256'] == sha(raw[d + 'stage.final.json']))
        phase_rows.append(dict(phase=phase, status=final['status'], checks=final['checks'],
            independently_compared_public_preservation=preserved, device_mutation_attempted=final['device_mutation_attempted'],
            final_origin=origin(d + phase + '.final.json'), before_origin=origin(d + phase + '.before.json'),
            after_origin=origin(d + phase + '.after.json'), admission_origin=origin(admission_name),
            admission_issued_utc=utc(admission['issued_host_wall_ns']), dispatch_freshness_seconds=90,
            completed_sample_utc=utc(after['finished_host_wall_ns']), observer_runtime_qualified=False,
            physical_qualification=False, production_ready=False))
    before, last, install_admission = j(d + 'install.before.json'), j(d + 'install.after.json'), j(d + 'install.admission.json')
    check(role + ':immediate preinstall owned identities', before['target'] == install_admission['target'] and before['observer'] == install_admission['observer'])
    target_before, target_after = identity(before, 'target'), identity(last, 'target')
    observer_before, observer_after = identity(before, 'observer'), identity(last, 'observer')
    check(role + ':target transition', target_before == dict(uid=11519, sha256=OLD_APP if role == 'app' else NEW_APP, bytes=34564441 if role == 'app' else 34568537) and target_after == dict(uid=11519, sha256=NEW_APP, bytes=34568537))
    check(role + ':observer transition', observer_before == dict(uid=11522, sha256=OLD_OBSERVER, bytes=832289) and observer_after == dict(uid=11522, sha256=OLD_OBSERVER if role == 'app' else NEW_OBSERVER, bytes=832289 if role == 'app' else 836385))
    mutations = []
    for mutation in ('stage-mkdir', 'stage-chmod', 'install-pm'):
        terminal = j(d + mutation + '.result.json')
        pending = j(d + mutation + '.unknown.json')
        check(role + '/' + mutation + ':known drained exit0', terminal['exit_code'] == 0 and terminal['outcome'] == 'known_exit' and terminal['output_drained'] is True)
        check(role + '/' + mutation + ':raw stream hashes', all(terminal[k + '_sha256'] == sha(raw[d + mutation + '.' + k]) for k in ('stdout', 'stderr')))
        check(role + '/' + mutation + ':unknown-before retained', pending['outcome'] == 'unknown' and pending['retry_allowed'] is False)
        check(role + '/' + mutation + ':empty stderr', raw[d + mutation + '.stderr'] == b'')
        mutations.append(dict(name=mutation, exit_code=0, outcome=terminal['outcome'], output_drained=True,
            result_origin=origin(d + mutation + '.result.json'), unknown_before_origin=origin(d + mutation + '.unknown.json'),
            stdout_origin=origin(d + mutation + '.stdout'), stderr_origin=origin(d + mutation + '.stderr')))
    final = j(d + 'install.final.json')
    command = j(d + 'install-pm.unknown.json')['argv']
    check(role + ':one normal pm replacement', command == ['/system/bin/pm', 'install', '-r', '--user', '0', final['artifact']['path']])
    check(role + ':pm success stdout', raw[d + 'install-pm.stdout'] == b'Success\n')
    send = j(d + 'stage-send.result.json')
    check(role + ':sync acknowledged exact artifact', send['outcome'] == 'sync_okay' and send['sha256'] == profile['candidate']['apk_sha256'] and send['bytes'] == profile['candidate']['apk_bytes'])
    results[role] = dict(phases=phase_rows, target_before=target_before, target_after=target_after,
        observer_before=observer_before, observer_after=observer_after, mutations=mutations,
        sync_origin=origin(d + 'stage-send.result.json'), pm_command_prefix=command[:-1],
        pm_stdout='Success\n', pm_stderr_bytes=0, install_final_origin=origin(d + 'install.final.json'),
        root_helper_origin=origin('root-' + role + '-phase-01.py'),
        root_observe_origin=origin(root + 'observe-preflight.json'))

app_after, observer_before = j('app-update-01/install.after.json'), j('observer-update-01/install.before.json')
check('cross-role exact target continuity', app_after['target'] == observer_before['target'])
check('cross-role exact observer continuity', app_after['observer'] == observer_before['observer'])
check('cross-role public continuity', all(app_after[k] == observer_before[k] for k in ('device', 'production', 'focus', 'ime', 'external_activity_sha256')))
for row in inventory:
    check('end readback:' + row['path'], sha((U/row['path']).read_bytes()) == row['sha256'])

bindings = {}
for role in ('app', 'observer'):
    p = j(role + '-profile.json')
    bindings[role] = dict(wrapper=origin(role + '_update.py'), profile=origin(role + '-profile.json'),
        root_helper=origin('root-' + role + '-phase-01.py'),
        source_identity={k: v for k, v in p.items() if 'commit' in k or 'sha256' in k},
        candidate={k: p['candidate'][k] for k in ('apk_sha256', 'apk_bytes')},
        modules={k: v['sha256'] for k, v in p['modules'].items()},
        receipts={k: v['sha256'] for k, v in p['receipts'].items()})
output = dict(schema='control-bd555-usb-actual-dual-update-public-v1', canonical_rd_root=str(U),
    scope='Read-only archival projections of completed host files. No updater import or device/test/install replay.',
    roles=results, source_bindings=bindings, inventory=inventory,
    validation=dict(archival_consistency_checks=len(checks), passed=sum(x['passed'] for x in checks), checks=checks),
    root_reported=dict(outer_phase_exit_codes=0, no_ui_input_or_qa_launch=True, preserved_reverb_task=37175,
        limits='Outer process terminals and UI history were reported by root; this selected host folder directly establishes phase statuses, PM terminals and public sample comparisons.'),
    limits=['Full private samples/admissions/operator helpers remain on RD; only hashes and explicit public projections are archived.',
        'Unknown-before-dispatch records remain preserved; known terminal records close the corresponding mutation. They are not erased or represented as retries.',
        'Public equality is point-sample evidence, not private data or continuous process-birth preservation.',
        'Both receipts retain physical_qualification=false and production_ready=false. No runtime, visual-fit, performance or campaign acceptance.'])
print(json.dumps(output, separators=(',', ':')))
