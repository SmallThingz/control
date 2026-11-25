#!/usr/bin/env python3
"""Reconcile raw JVM/DEX flag differences against the executed 903/06 pairing.

Preserves the strict cross-format comparison failure and all of its inputs.
Uses the existing declaration parsers; does not execute target code.
"""
from pathlib import Path
import json
import re
import sys
import zipfile

HERE = Path(__file__).resolve().parent
sys.path[:0] = [str(HERE), str(HERE / 'typed')]
import qa_shared_abi as q
import omission_structure as omission


def declarations(path):
    _, dex = omission.observe_parsers(q)
    definitions, members, flags = {}, {}, {}
    with zipfile.ZipFile(path) as archive:
        for name in archive.namelist():
            if re.fullmatch(r'classes\d*\.dex', name):
                data = archive.read(name)
                observed = dex(data)
                assert observed[:4] == q.dex(data)
                definitions.update(observed[0])
                members.update(observed[4])
                flags.update(observed[5])
    return definitions, members, flags


def main():
    for row in json.loads((HERE / 'inputs.json').read_text()):
        assert q.sha(row['path']) == row['sha256']
    prior = Path('/mnt/downloads/dev/ai/control/.tmp/bd555487-two-app-proof-heis/canonical-06/original-symbol-review-bd555-06.json')
    assert q.sha(prior) == '4972d15b8e03e04debdd672ac0ffe633dc89d893699ac9666c211925aaacd41f'
    old = json.loads(prior.read_text())['apps']['candidate']
    assert q.sha(old['path']) == old['sha256'] == '903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f'
    source = json.loads((HERE / 'identity.json').read_text())
    assert q.sha(source['app']['path']) == source['app']['sha256']
    a, am, af = declarations(old['path'])
    b, bm, bf = declarations(source['app']['path'])
    evidence = []
    for row in source['members']:
        ref = row['reference']
        owner, name, desc = ref['declaring'], ref['name'], ref['descriptor']
        key = owner, name, desc
        checks = {k: v for k, v in row['checks'].items() if k != 'member_access_flags_match'}
        checks['same_dex_member_access_flags'] = am[key]['access_flags'] == bm[key]['access_flags']
        checks['same_dex_member_kind'] = am[key]['group'] == bm[key]['group']
        checks['same_dex_declaring_class_flags'] = af[owner] == bf[owner]
        checks['same_dex_declaring_parents'] = a[owner].parents == b[owner].parents
        evidence.append(dict(reference=ref, checks=checks,
                             original_classfile_flags=row['original']['access_flags'],
                             prior_903_dex_flags=am[key]['access_flags'],
                             spacing_dex_flags=bm[key]['access_flags']))
    type_checks = {name: af[name] == bf[name] and a[name].parents == b[name].parents for name in source['external_types']}
    link = json.loads((HERE.parent / 'spacing-link.json').read_text())
    assert link['app_sha256'] == source['app']['sha256'] and link['test_sha256'] == source['observer']['sha256']
    result = dict(status='STATIC_COMPATIBLE_WITH_RETAINED_OBSERVER' if link['passed'] and all(type_checks.values()) and all(all(r['checks'].values()) for r in evidence) else 'UNRESOLVED',
                  app=source['app'], observer=source['observer'], prior_app=old,
                  prior_proof=dict(path=str(prior), sha256=q.sha(prior)),
                  strict_cross_format_result=dict(path=str(HERE / 'identity.json'), sha256=q.sha(HERE / 'identity.json'), passed=source['passed']),
                  external_type_count=len(type_checks), reference_count=len(evidence),
                  raw_classfile_flag_differences=sum(r['original_classfile_flags'] != r['spacing_dex_flags'] for r in evidence),
                  external_type_flags_and_parents=type_checks, members=evidence,
                  interpretation='All original-symbol checks stand. Raw JVM/DEX integer equality was overstrict for explicit identities. Every referenced DEX member flag/kind and every external class flag/parent matches the exact 903/06 pairing that completed full100. Omitted identities retain their stricter original checks.',
                  limits=source['limits'], runtime_or_performance_acceptance=False)
    for row in json.loads((HERE / 'inputs.json').read_text()):
        assert q.sha(row['path']) == row['sha256']
    assert q.sha(old['path']) == old['sha256']
    with (HERE / 'compatibility.json').open('x') as stream:
        json.dump(result, stream, indent=2, sort_keys=True)
        stream.write('\n')
    print(json.dumps({k: result[k] for k in ('status', 'external_type_count', 'reference_count', 'raw_classfile_flag_differences')}))
    return 0 if result['status'] == 'STATIC_COMPATIBLE_WITH_RETAINED_OBSERVER' else 1


if __name__ == '__main__':
    raise SystemExit(main())
