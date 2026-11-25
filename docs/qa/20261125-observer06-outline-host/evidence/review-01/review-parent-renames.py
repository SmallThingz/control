#!/usr/bin/env python3
"""Resolve changed R8 parent spellings using the retained class-map/DEX readers.
Preserve the raw-parent reconciliation failure; do not change member checks.
"""
from pathlib import Path
import hashlib
import json
import runpy
import sys

HERE = Path(__file__).resolve().parent
sys.path[:0] = [str(HERE), str(HERE / 'typed')]
import qa_shared_abi as q
import review as base
import typed_review as typed

def main():
    inputs = {}
    def record(path, expected=None):
        path = Path(path)
        a = path.stat()
        raw = path.read_bytes()
        b = path.stat()
        assert (a.st_ino, a.st_size, a.st_mtime_ns) == (b.st_ino, b.st_size, b.st_mtime_ns)
        digest = hashlib.sha256(raw).hexdigest()
        assert expected is None or digest == expected, str(path)
        inputs[str(path)] = dict(path=str(path), bytes=len(raw), sha256=digest)
        return inputs[str(path)]
    for row in json.loads((HERE / 'inputs.json').read_text()):
        record(row['path'], row['sha256'])
    record(HERE / 'reconcile-flags.py', '919744fceb1597e51151909be6f7ebde6239544242751cc543d8b217dbfeb119')
    record(HERE / 'identity.json', '88e8e37ab0ec96b2fd9acca556075bfd9ea89481b642540b8ad698e4b995243a')
    record(HERE / 'compatibility.json', '731a9ba4eb34e57493e65d1dde63b87ae65c1c988d687e9a9a335a13f991fa5d')
    record(Path(__file__).resolve())
    prior = json.loads((HERE / 'compatibility.json').read_text())
    identity = json.loads((HERE / 'identity.json').read_text())
    assert prior['status'] == 'UNRESOLVED'
    assert all(all(v for k,v in row['checks'].items() if k != 'same_dex_declaring_parents') for row in prior['members'])
    old_proof = Path(prior['prior_proof']['path'])
    record(old_proof, prior['prior_proof']['sha256'])
    old_base_row = json.loads(old_proof.read_text())['inputs']['base_review']
    record(old_base_row['path'], old_base_row['sha256'])
    old_map_row = json.loads(Path(old_base_row['path']).read_text())['artifacts']['candidate.mapping']
    old_map = Path(old_map_row['path'])
    record(old_map, old_map_row['sha256'])
    new_map = Path('/mnt/downloads/dev/ai/control/.worktree/outline-coherence-qa-rd/.tmp/qa-build-outline-coherence-20261125/packet/mapping.txt.gz')
    record(new_map, '519d987500a6958199a59bbb935715c62a8fde86ba00e0ccd3246ac9c39bd864')
    old_app, new_app = Path(prior['prior_app']['path']), Path(prior['app']['path'])
    record(old_app, prior['prior_app']['sha256'])
    record(new_app, prior['app']['sha256'])
    assert base.dex_map_ids(old_app) == [base.mapping(old_map, set())[2]]
    assert base.dex_map_ids(new_app) == [base.mapping(new_map, set())[2]]
    declarations = runpy.run_path(str(HERE / 'reconcile-flags.py'), run_name='retained_parent_reader')['declarations']
    old_defs, _, old_flags = declarations(old_app)
    new_defs, _, new_flags = declarations(new_app)
    roots = set(identity['external_types']) | {r['reference']['declaring'] for r in prior['members']}
    old_classes, old_inverse, _, _ = typed.parse_mapping(old_map, roots)
    new_classes, new_inverse, _, _ = typed.parse_mapping(new_map, roots)
    originals, _ = q.jar_definitions([r['path'] for r in identity['shared_jars']])
    link_path = HERE.parent / 'spacing-link.json'
    record(link_path)
    link = json.loads(link_path.read_text())
    assert link['passed'] and link['app_sha256'] == prior['app']['sha256'] and link['test_sha256'] == prior['observer']['sha256']
    for path, digest in link['platform_jars'].items():
        record(path, digest)
    platform, _ = q.jar_definitions(list(link['platform_jars']))
    def original_name(raw, definitions, classes, inverse):
        if raw in definitions:
            candidates = inverse.get(raw, set())
            assert len(candidates) == 1, ('nonunique_app_parent_inverse', raw, sorted(candidates))
            name = next(iter(candidates))
            assert name in originals and classes[name] == raw, ('original_declaration_missing', name)
            return name
        assert raw in platform and raw not in inverse and raw not in classes, ('unproven_external_parent', raw)
        return raw
    pending = list(sorted(roots))
    seen, rows = set(), []
    while pending:
        name = pending.pop()
        if name in seen:
            continue
        seen.add(name)
        old_raw, new_raw = old_classes[name], new_classes[name]
        assert original_name(old_raw, old_defs, old_classes, old_inverse) == name
        assert original_name(new_raw, new_defs, new_classes, new_inverse) == name
        old_parents, new_parents = old_defs[old_raw].parents, new_defs[new_raw].parents
        old_original = [original_name(x, old_defs, old_classes, old_inverse) for x in old_parents]
        new_original = [original_name(x, new_defs, new_classes, new_inverse) for x in new_parents]
        assert old_original == new_original, ('changed_original_parent_vector', name, old_original, new_original)
        assert old_flags[old_raw] == new_flags[new_raw], ('changed_class_flags', name)
        rows.append(dict(original=name, prior_descriptor=old_raw, candidate_descriptor=new_raw,
                         prior_parents=old_parents, candidate_parents=new_parents,
                         proven_original_parents=new_original, class_flags=old_flags[old_raw],
                         direct_boundary=name in roots, spelling_changed=old_parents != new_parents))
        for old_parent, new_parent, parent_name in zip(old_parents, new_parents, new_original):
            assert (old_parent in old_defs) == (new_parent in new_defs)
            if old_parent in old_defs:
                pending.append(parent_name)
    before = dict(inputs)
    for path, row in before.items():
        assert record(path) == row
    result = dict(status='STATIC_COMPATIBLE_WITH_RETAINED_OBSERVER', app=prior['app'], observer=prior['observer'],
                  raw_parent_result=before[str(HERE / 'compatibility.json')],
                  strict_cross_format_result=prior['strict_cross_format_result'],
                  roots=len(roots), ancestral_app_types=len(rows),
                  direct_boundary_parent_spelling_changes=sum(r['spelling_changed'] and r['direct_boundary'] for r in rows),
                  external_type_count=prior['external_type_count'], reference_count=prior['reference_count'],
                  all_prior_nonparent_checks_retained=True, unique_class_inverses_required=True,
                  exact_ordered_original_parent_vectors_equal=True, ancestral_class_flags_equal=True,
                  platform_parent_identity_supported_by_pinned_platform_jars=True,
                  original_shared_declarations_required=True, inputs_unchanged=True,
                  parents=sorted(rows, key=lambda r:r['original']), inputs=list(before.values()),
                  limits=prior['limits'] + ['Only R8 class-name spelling differences are reconciled; no method-body or Android runtime proof.'],
                  runtime_or_performance_acceptance=False, device_actions=False, build_actions=False)
    with (HERE / 'compatibility-parent-renames.json').open('x') as out:
        json.dump(result, out, indent=2, sort_keys=True)
        out.write('\n')
    print(json.dumps({k:result[k] for k in ('status','roots','ancestral_app_types','direct_boundary_parent_spelling_changes','reference_count')}))
    return 0

if __name__ == '__main__':
    raise SystemExit(main())
