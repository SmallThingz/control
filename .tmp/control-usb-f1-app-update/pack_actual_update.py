"""Archive only completed host receipts; never imports an updater or uses ADB."""
from pathlib import Path
import gzip
import hashlib
import io
import json
import stat
import tarfile

B = Path('/mnt/downloads/dev/ai/control/.tmp/f1-usb-app-update-20261124')
O = B / 'archive-halley-01'


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    O.mkdir(mode=0o700, exist_ok=False)
    paths = [B / name for name in ('root-phase-01.py', 'root-phase-02.py',
        'offline-binding-validation.json', 'admission.bound-template.json')]
    for sub in ('app-update-01', 'root-operation-01', 'root-operation-02', 'source'):
        paths += sorted((B / sub).iterdir())
    raw = {}
    rows = []
    for p in paths:
        info = p.lstat()
        assert stat.S_ISREG(info.st_mode) and not p.is_symlink() and info.st_size < 60000, p
        data = p.read_bytes()
        assert len(data) == info.st_size
        relative = str(p.relative_to(B))
        assert relative not in raw
        raw[relative] = data
        rows.append(dict(path=relative, origin=str(p), bytes=len(data), sha256=digest(data)))
    def j(name):
        return json.loads(raw[name])
    assert digest(raw['source/app_update.py']) == 'dcb25ba9ef9bcf723b0b29811465c78d6b40b569de2390aea30d8546bf4f6021'
    assert digest(raw['source/profile.actual.json']) == '645afecd13bbff6bbeb18d7abf9a3714a41a9d1eb28d4cd12f284644defb16d9'
    assert digest(raw['root-phase-01.py']) == 'acba09815519cab437a4cd7642b4636eba8f0d7524f45a30b4b22bd16879a835'
    assert digest(raw['root-phase-02.py']) == '5edc2618b95bc1be27e8c3c7fd868de1e50c626427dc1e819a2d59fe074d6cf1'
    phases = {}
    for op, count, status in [('check', 8, 'readonly_compatible'), ('stage', 8, 'staged'), ('install', 7, 'replacement_verified')]:
        v = j('app-update-01/' + op + '.final.json')
        admission_name = 'root-operation-02/' + op + '-admission.json'
        assert v['status'] == status and len(v['checks']) == count and all(x is True for x in v['checks'].values())
        assert v['root_admission_sha256'] == digest(raw[admission_name]) and v['root_admission'] == j(admission_name)
        a = v['root_admission']
        assert a['not_after_host_wall_ns'] - a['issued_host_wall_ns'] == 90000000000
        phases[op] = dict(status=status, checks_passed=count, checks_total=count, final_sha256=digest(raw['app-update-01/' + op + '.final.json']), admission_sha256=v['root_admission_sha256'])
    pm = j('app-update-01/install-pm.result.json')
    assert pm['exit_code'] == 0 and pm['outcome'] == 'known_exit' and pm['output_drained'] is True
    assert raw['app-update-01/install-pm.stdout'] == b'Success\n' and raw['app-update-01/install-pm.stderr'] == b''
    a = j('root-operation-01/observe-preflight.json')
    z = j('root-operation-01/check-preflight.json')
    semantic = ('0_installed', '0_including_retained', 'global_registry')
    assert all(a['public']['qa'][k] == z['public']['qa'][k] for k in semantic)
    assert a['public']['qa']['global_registry_stdout_sha256'] != z['public']['qa']['global_registry_stdout_sha256']
    assert all(a[k] == z[k] for k in ('target', 'observer', 'focus', 'ime', 'external_activity_sha256'))
    assert all(a['public'][k] == z['public'][k] for k in ('device', 'production'))
    assert sorted(x for x in raw if x.startswith('root-operation-01/')) == ['root-operation-01/check-preflight.json', 'root-operation-01/observe-preflight.json']
    summary = dict(schema='control-f1-actual-app-update-archive-v1', phases=phases,
        pm_terminal=dict(exit_code=pm['exit_code'], outcome=pm['outcome'], output_drained=pm['output_drained'], stdout='Success\\n', stderr_bytes=0),
        root_report=dict(outer_phase_exit_codes={'check': 0, 'stage': 0, 'install': 0}, provenance='Root-reported; no independent outer-process terminal file in this packet.'),
        preserved_original_hold=dict(namespace='root-operation-01', root_report='Preflight assertion held before admission or wrapper CLI.', retained_observation='Only global_registry_stdout_sha256 differs in QA inventory; three semantic QA values, owned fields, device and production samples equal.', why_raw_hash_changed='unknown; not inferred', admission_file_present=False),
        correction=dict(source_before='root-phase-01.py', source_after='root-phase-02.py', scope='Own operation namespace and whole QA dictionary equality replaced by three semantic keys. Other guards retained.'),
        limits=['Replacement only; no UI, private-data preservation/migration or performance acceptance.', 'Public endpoint samples do not prove continuous isolation.', 'Original unknown-before records and preflight failure retained. No operations rerun by archiver.'])
    raw['summary.json'] = (json.dumps(summary, indent=2) + '\n').encode()
    manifest = dict(schema='control-f1-actual-update-raw-manifest-v1', root=str(B), members=rows,
        summary=dict(path='summary.json', bytes=len(raw['summary.json']), sha256=digest(raw['summary.json'])))
    raw['manifest.json'] = (json.dumps(manifest, indent=2) + '\n').encode()
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode='w', format=tarfile.USTAR_FORMAT) as archive:
        for name, data in sorted(raw.items()):
            entry = tarfile.TarInfo(name)
            entry.size = len(data)
            entry.mode = 0o600
            archive.addfile(entry, io.BytesIO(data))
    packed = gzip.compress(buffer.getvalue(), mtime=0)
    path = O / 'actual-update-raw.tar.gz'
    with path.open('xb') as stream:
        stream.write(packed)
    descriptor = dict(path=str(path), bytes=len(packed), sha256=digest(packed), raw_members=len(rows), total_members=len(raw), source_sha256=digest(Path(__file__).read_bytes()))
    with (O / 'packet-receipt.json').open('x') as stream:
        json.dump(descriptor, stream, indent=2)
        stream.write('\n')
    print(json.dumps(descriptor))


if __name__ == '__main__':
    main()
