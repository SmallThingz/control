"""Read only the eight named completed host directories; emit public metadata."""
from pathlib import Path
import datetime
import hashlib
import json
import stat
import base64
import gzip

P = Path('/mnt/downloads/control-usb-outline-update-fit-prep-20261125-01')
B = Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
ROOTS = {
    'operation': P / 'root-outline-app-operation-01',
    'update': P / 'outline-app-update-01',
    'attestation': P / 'root-fit-attestation-01',
    **{name: B / ('outline-observer06-' + name + '-01') for name in
       ['normal-fit', 'settings-view', 'settings-lower-view', 'home-return-view', 'owned-close']},
}
EXPECTED = {
    'manual-fit.json': 'd4463a7ea33ebcc0e04b692daede7870734bd06a20d2628133a04d9872afc87a',
    'root-postchecks.json': 'ec8d6fa69fb5529f82ffbf53d61632567609d94b1de36eec183926ab174c7922',
    'root-journal.json': 'f74107ce49eb9702542beb7a1e55a11c53ed77fc81807aae8b43b169c729b6a9',
}
started = datetime.datetime.now(datetime.timezone.utc).isoformat()
descriptors = {}
states = {}

def state(path):
    s = path.lstat()
    assert stat.S_ISREG(s.st_mode), str(path)
    return (s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns, s.st_ctime_ns)

def observe(path):
    before = state(path)
    h = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(chunk)
    assert state(path) == before, str(path)
    descriptor = {'original_path': str(path), 'bytes': before[2],
                  'sha256': h.hexdigest(), 'unchanged_during_hash': True}
    descriptors[str(path)] = descriptor
    states[str(path)] = before
    return descriptor

for label, root in ROOTS.items():
    assert root.is_dir(), str(root)
    for path in sorted(root.iterdir()):
        # No recursive walk: full100 and other attempts cannot enter this selection.
        descriptor = observe(path)
        descriptor['logical_path'] = label + '/' + path.name

def read(path):
    raw = path.read_bytes()
    assert hashlib.sha256(raw).hexdigest() == descriptors[str(path)]['sha256']
    return json.loads(raw)

payloads = {}
copies = []

def copy(path, destination):
    raw = path.read_bytes()
    assert hashlib.sha256(raw).hexdigest() == descriptors[str(path)]['sha256']
    payloads[destination] = raw.decode('utf-8')
    copies.append({'path': destination, **descriptors[str(path)], 'byte_exact': True})

for name, digest in EXPECTED.items():
    path = ROOTS['attestation'] / name
    assert descriptors[str(path)]['sha256'] == digest
    copy(path, 'root-attestation/' + name)

fit = read(ROOTS['attestation'] / 'manual-fit.json')
post = read(ROOTS['attestation'] / 'root-postchecks.json')
journal = read(ROOTS['attestation'] / 'root-journal.json')
assert fit['postcheck_sha256'] == EXPECTED['root-postchecks.json']
assert len(post['checks']) == post['count'] == 14
assert all(value is True for value in post['checks'].values())
assert post['raw_qa_registry_sha256_equal'] is False
assert post['raw_whole_dump_preservation_claimed'] is False
for image in fit['images'].values():
    descriptor = descriptors[image['path']]
    assert (descriptor['bytes'], descriptor['sha256']) == (image['bytes'], image['sha256'])
    assert image['root_individually_viewed'] is True

update = ROOTS['update']
finals = {phase: read(update / (phase + '.final.json')) for phase in ['check', 'stage', 'install']}
assert [finals[phase]['status'] for phase in finals] == ['readonly_compatible', 'staged', 'replacement_verified']
for phase, result in finals.items():
    assert all(value is True for value in result['checks'].values())
    assert result['physical_qualification'] is False and result['production_ready'] is False
    assert result['requires_root_reconciliation'] is False
    admission = ROOTS['operation'] / (phase + '-admission.json')
    assert result['root_admission_sha256'] == descriptors[str(admission)]['sha256']
    assert result['root_admission']['allowed'] is True
assert finals['stage']['check_receipt_sha256'] == descriptors[str(update / 'check.final.json')]['sha256']
assert finals['install']['check_receipt_sha256'] == descriptors[str(update / 'check.final.json')]['sha256']
assert finals['install']['stage_receipt_sha256'] == descriptors[str(update / 'stage.final.json')]['sha256']
before = read(update / 'install.before.json')
after = read(update / 'install.after.json')
profile = finals['install']['update_profile']
assert profile['source_commit'] == 'c73aef34ddfb4e1be5cac5e36cd4a0a62b79460f'
assert profile['library_commit'] == '40b5aaf710af213eee30a5b2da619ee18d1e5da7'
assert fit['source'] == profile['source_commit'] and fit['library'] == profile['library_commit']
assert fit['app'] == profile['candidate']['apk_sha256'] == after['target']['apk']['sha256']
assert before['target']['apk']['sha256'] == profile['predecessor_sha256']
assert before['target']['uid'] == after['target']['uid'] == 11519
assert before['observer'] == after['observer']
assert after['observer']['apk']['sha256'] == profile['observer_sha256']
pm = read(update / 'install-pm.result.json')
unknown = read(update / 'install-pm.unknown.json')
assert pm['outcome'] == 'known_exit' and pm['exit_code'] == 0 and pm['output_drained'] is True
assert unknown['outcome'] == 'unknown' and unknown['retry_allowed'] is False
assert pm['stdout_sha256'] == descriptors[str(update / 'install-pm.stdout')]['sha256']
assert pm['stderr_sha256'] == descriptors[str(update / 'install-pm.stderr')]['sha256']
assert (update / 'install-pm.stdout').read_bytes() == b'Success\n'
assert descriptors[str(update / 'install-pm.stderr')]['bytes'] == 0
copy(update / 'install-pm.stdout', 'update/install-pm.stdout')
copy(update / 'install-pm.stderr', 'update/install-pm.stderr')

def identity(sample):
    return {'package': sample['package'], 'uid': sample['uid'],
            'apk': {key: sample['apk'][key] for key in ['sha256', 'bytes']}}

public_update = {
    'schema': 'control-c73-public-update-projection-v1',
    'projection_not_original_receipt': True,
    'source_final': descriptors[str(update / 'install.final.json')],
    'source_before': descriptors[str(update / 'install.before.json')],
    'source_after': descriptors[str(update / 'install.after.json')],
    'before_target': identity(before['target']), 'after_target': identity(after['target']),
    'observer_before': identity(before['observer']), 'observer_after': identity(after['observer']),
    'profile': profile,
    'phases': {phase: {
        'status': value['status'], 'checks': value['checks'],
        'device_mutation_attempted': value['device_mutation_attempted'],
        'physical_qualification': value['physical_qualification'],
        'production_ready': value['production_ready'],
        'requires_root_reconciliation': value['requires_root_reconciliation'],
        'source': descriptors[str(update / (phase + '.final.json'))],
        'root_admission': {'allowed': value['root_admission']['allowed'],
                           'source': descriptors[str(ROOTS['operation'] / (phase + '-admission.json'))]},
    } for phase, value in finals.items()},
    'pm_result': {key: pm[key] for key in ['exit_code', 'outcome', 'output_drained', 'stdout_sha256', 'stderr_sha256']},
    'pm_result_source': descriptors[str(update / 'install-pm.result.json')],
    'write_ahead_journal': {'outcome': unknown['outcome'], 'retry_allowed': unknown['retry_allowed'],
                          'source': descriptors[str(update / 'install-pm.unknown.json')],
                          'interpretation': 'Pre-dispatch unknown record retained; separate terminal0/drained receipt resolves this execution. No replay.'},
    'limits': finals['install']['limits'],
    'excluded': ['device serial/transport', 'admission nonce/timestamps/caller IME details',
                 'raw package/activity/process/service dumps', 'private UI/images', 'private data', 'live full100'],
}
payloads['update/public-outcome.json'] = json.dumps(public_update, indent=2) + '\n'

public_fit_files = {
    'normal-fit': ['owned.json', 'guard.json', 'home-capture.json', 'probe.terminal.json', 'launch.terminal.json', 'home-screen.terminal.json'],
    'settings-view': ['view.json', 'hierarchy.terminal.json', 'screen.terminal.json'],
    'settings-lower-view': ['view.json', 'hierarchy.terminal.json', 'screen.terminal.json'],
    'home-return-view': ['view.json', 'hierarchy.terminal.json', 'screen.terminal.json'],
    'owned-close': ['closed.json', 'remove.terminal.json'],
}
# Guard.json is descriptor-only: it may carry private guard samples.
public_fit_files['normal-fit'].remove('guard.json')
terminal_count = 0
for group, names in public_fit_files.items():
    for name in names:
        path = ROOTS[group] / name
        value = read(path)
        if name.endswith('.terminal.json'):
            assert value['exit_code'] == 0 and value['drained'] is True
            terminal_count += 1
        copy(path, 'fit/' + group + '/' + name)
closed = read(ROOTS['owned-close'] / 'closed.json')
assert closed['task'] == 37368 and closed['status'] == 'owned_task_closed_and_samples_restored'
assert closed['private_data_preservation_claimed'] is False
owned = read(ROOTS['normal-fit'] / 'owned.json')
assert owned['qa_root']['task'] == 37368
assert owned['unobscured_fit_verified'] is False and owned['ui_test_pass_claimed'] is False

for path, original_state in states.items():
    assert state(Path(path)) == original_state, path
capture = {
    'schema': 'control-c73-public-archive-capture-v1',
    'started_utc': started, 'finished_utc': datetime.datetime.now(datetime.timezone.utc).isoformat(),
    'roots': {key: str(value) for key, value in ROOTS.items()},
    'scope': 'Only named completed update/fit/closure host directories; no recursive walk or live attempt read.',
    'raw_sources_retained_in_place': True,
    'descriptor_count': len(descriptors), 'unchanged_through_capture': True,
    'atime_excluded_from_stability_check': True,
    'public_original_copies': copies,
    'all_source_descriptors': list(descriptors.values()),
    'metadata_checks': {'root_hashes_matched': 3, 'image_descriptors_rehashed': 4,
                        'final_update_statuses': 3, 'install_checks_true': len(finals['install']['checks']),
                        'closed_task': 37368, 'postchecks_true': len(post['checks']),
                        'fit_terminal0_drained': terminal_count},
    'history': {'journal_full100_not_yet_started': journal['full100_not_yet_started'],
               'interpretation': 'Journal is pre-full100 history. User reports full100 active under the same custody at archive assignment; no live attempt collected.',
               'actual_phone_return_claimed': False},
    'acceptance': {'production': False, 'performance': False, 'full100': False},
    'archive_actions': {'device': False, 'driver_import': False, 'test': False, 'build': False,
                        'trace_query': False, 'source_changes': False, 'live_attempt_read': False},
}
payloads['capture-receipt.json'] = json.dumps(capture, indent=2) + '\n'
raw = json.dumps({'payloads': payloads, 'files': len(payloads), 'descriptor_count': len(descriptors)}).encode()
packed = gzip.compress(raw, mtime=0)
print(json.dumps({'gzip_base64': base64.b64encode(packed).decode(),
                  'gzip_sha256': hashlib.sha256(packed).hexdigest(), 'gzip_bytes': len(packed),
                  'raw_sha256': hashlib.sha256(raw).hexdigest(), 'raw_bytes': len(raw),
                  'files': len(payloads), 'descriptor_count': len(descriptors)}))
