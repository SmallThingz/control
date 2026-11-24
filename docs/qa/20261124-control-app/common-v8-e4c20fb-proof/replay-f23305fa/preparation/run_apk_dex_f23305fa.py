#!/usr/bin/env python3
"""Actual independent APK/DEX checks; no mapping/dependency acceptance claim."""
from datetime import datetime, timezone
import hashlib
import importlib.util
import json
from pathlib import Path
import stat
import sys
from types import SimpleNamespace
import zipfile

ROOT = Path('/workspace/control')
HERE = Path(__file__).resolve().parent
OUT = HERE / 'apk-dex-f23305fa'
HIST = HERE.parent / 'common-v7-symbol-review'
ACTUAL = ROOT / '.tmp/control-final-e4'


def sha(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for data in iter(lambda: f.read(1024 * 1024), b''):
            h.update(data)
    return h.hexdigest()


def pin(path, expected=None):
    path = Path(path)
    a = path.lstat()
    assert stat.S_ISREG(a.st_mode) and not path.is_symlink(), str(path)
    value = sha(path)
    b = path.stat()
    assert (a.st_dev, a.st_ino, a.st_size, a.st_mtime_ns, a.st_ctime_ns) == (b.st_dev, b.st_ino, b.st_size, b.st_mtime_ns, b.st_ctime_ns)
    assert expected is None or value == expected, str(path)
    return dict(path=str(path), sha256=value, bytes=b.st_size)


def load_module(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    mod = importlib.util.module_from_spec(spec)
    sys.modules[name] = mod
    spec.loader.exec_module(mod)
    return mod


def entries(path):
    result = {}
    with zipfile.ZipFile(path) as archive:
        for info in archive.infolist():
            assert info.filename not in result, 'Duplicate ZIP name'
            h = hashlib.sha256()
            with archive.open(info) as f:
                for data in iter(lambda: f.read(1024 * 1024), b''):
                    h.update(data)
            result[info.filename] = dict(bytes=info.file_size, sha256=h.hexdigest())
    return result


def main():
    assert not OUT.exists(), 'Never overwrite prior attempt'
    lock = json.loads((ROOT / 'docs/qa/20261124-control-app/common-v8-1070763-proof/procedure-lock.json').read_text())
    for path, digest in lock['files'].items():
        pin(path, digest)
    helper = ROOT / 'scripts/qa_shared_abi.py'
    bindings = json.loads((HIST / 'final-v8-bindings.json').read_text())
    q = load_module('qa_shared_abi_apk_only', helper)
    review = load_module('historical_review_apk_only', HIST / 'review.py')
    abi = json.loads(Path(bindings['groups']['observer']['artifacts']['abi']['path']).read_text())
    platform = {path: pin(path, digest) for path, digest in abi['platform_jars'].items()}
    candidate = pin(ACTUAL / 'control-uiqa.apk', 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e')
    unsigned = pin(ACTUAL / 'control-uiqa-unsigned.apk', '682d85334e5d0caf58b237028896f1fbd805cd67915c1761f5d2e9097a038341')
    assert candidate['bytes'] == 34564441 and unsigned['bytes'] == 34547602
    baseline = bindings['groups']['baseline']['artifacts']['apk']
    observer = bindings['groups']['observer']['artifacts']['apk']
    baseline = pin(baseline['path'], 'eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79')
    observer = pin(observer['path'], 'bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb')
    raw_receipts = {name: pin(ACTUAL / name) for name in ('signing-receipt.json', 'signing-exit.json', 'signer-verification.txt', 'app-audit.json', 'app-audit-exit.json', 'transfer-spec.json', 'transfer-receipt.json', 'transfer-resumed-recovery1.json', 'transfer-paused-qa-failure.json')}
    sign = json.loads((ACTUAL / 'signing-receipt.json').read_text())
    assert sign['source_revision'] == 'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
    assert sign['library_revision'] == 'e17bec64e38a2d4f1758f993dc1199a57b321a1a'
    assert sign['signed_sha256'] == candidate['sha256'] and sign['unsigned_sha256'] == unsigned['sha256']
    assert sign['certificate_sha256'] == '52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654'
    assert json.loads((ACTUAL / 'signing-exit.json').read_text())['exit_code'] == 0
    for row in raw_receipts.values():
        pin(row['path'], row['sha256'])
    OUT.mkdir()
    original, signed = entries(unsigned['path']), entries(candidate['path'])
    changed = sorted(name for name, data in original.items() if signed.get(name) != data)
    additions = sorted(signed.keys() - original.keys())
    expected_added = ['META-INF/ANDROIDD.RSA', 'META-INF/ANDROIDD.SF', 'META-INF/MANIFEST.MF']
    payload = dict(unsigned_entries=len(original), signed_entries=len(signed),
                   changed_or_missing_unsigned_entries=changed, added_entries=additions,
                   passed=not changed and additions == expected_added,
                   unsigned_entry_hashes=original, added_entry_hashes={n: signed[n] for n in additions},
                   scope='Full uncompressed ZIP payload hashes only; public signer result is separately captured by root.')
    (OUT / 'payload-pairing.json').write_text(json.dumps(payload, indent=2) + '\n')
    android = next(path for path in platform if path.endswith('/android.jar'))
    links = {}
    for label, app in [('baseline', baseline), ('candidate', candidate)]:
        out = OUT / (label + '-link.json')
        code = q.check(SimpleNamespace(app_apk=app['path'], test_apk=observer['path'], android_jar=android, output=str(out)))
        result = json.loads(out.read_text())
        assert result['app_sha256'] == app['sha256'] and result['test_sha256'] == observer['sha256']
        links[label] = dict(exit_code=code, passed=result['passed'], receipt=pin(out),
                            missing={k: len(result[k]) for k in ('missing_types', 'missing_methods', 'missing_fields')},
                            hidden_sdk_methods_unverified=len(result['sdk_hidden_methods_unverified']))
    maps = {label: review.dex_map_ids(row['path']) for label, row in [('baseline', baseline), ('candidate', candidate), ('observer', observer)]}
    for row in [candidate, unsigned, baseline, observer, *platform.values(), *raw_receipts.values()]:
        pin(row['path'], row['sha256'])
    report = dict(created_utc=datetime.now(timezone.utc).isoformat(), source_commit=sign['source_revision'],
                  library_commit=sign['library_revision'], candidate=candidate, unsigned=unsigned, baseline=baseline,
                  observer=observer, platform=platform, source_bindings=[pin(__file__), pin(helper), pin(HIST / 'review.py')],
                  raw_signing_and_transfer_receipts=raw_receipts, payload_pairing=pin(OUT / 'payload-pairing.json'),
                  payload_pairing_passed=payload['passed'], symbolic_linkage=links, dex_mapping_ids=maps,
                  passed_in_this_scope=payload['passed'] and all(v['passed'] and v['exit_code'] == 0 for v in links.values()),
                  new_candidate_original_symbol_identity_accepted=False, final_campaign_acceptance=False,
                  mapping_identity_and_original_member_signatures=False,
                  pending=['New actual mapping/configuration/source/build and resolved model/JAR capture',
                           'Full base/original-signature, typed inverse, omission/dependency proof and acceptance binder'],
                  limits=['Actual APK/DEX symbolic presence only; access/invocation kind/reflection/execution not established.',
                          'Five hidden framework methods remain unverified, not waived.',
                          'No APK/JAR copy or archive extraction; no build/CM/RD operation.',
                          'Captured public signer evidence rehashed; signer tool was not rerun by this sidecar.'])
    (OUT / 'receipt.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps(dict(receipt=pin(OUT / 'receipt.json'), passed_in_this_scope=report['passed_in_this_scope'],
                         symbolic_linkage=links, dex_mapping_ids=maps, acceptance=False), indent=2))
    return 0 if report['passed_in_this_scope'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
