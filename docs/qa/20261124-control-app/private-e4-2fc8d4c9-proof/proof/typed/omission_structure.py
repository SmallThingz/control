#!/usr/bin/env python3
"""Read-only combined identity supplement for omitted R8 identity entries."""
import argparse
from datetime import datetime, timezone
import gzip
import importlib.util
import inspect
import json
from pathlib import Path
import sys
import zipfile

import typed_review as t


def observe_parsers(q):
    # Retain flags/code offsets which the production symbolic parser discards.
    # No independent constant-pool/DEX parser copy: instrument its exact source,
    # require unique insertion sites, and compare all original return values.
    cf = inspect.getsource(q.classfile)
    dx = inspect.getsource(q.dex)
    edits = [
        ('    pos = 8\n', '    pos = 8\n    details = {}\n'),
        ("            _, member, descriptor = read('HHH')", "            access, member, descriptor = read('HHH')\n            details[(cp[member], cp[descriptor])] = {'access_flags': access}"),
        ('bool(flags & 0x2000)), refs', 'bool(flags & 0x2000)), refs, details, flags'),
    ]
    for old, new in edits:
        if cf.count(old) != 1:
            raise ValueError('Classfile observation insertion changed')
        cf = cf.replace(old, new)
    edits = [
        ('    definitions = {}', '    definitions = {}\n    details, class_flags = {}, {}'),
        ('        definitions[types[owner]] = definition', '        definitions[types[owner]] = definition\n        class_flags[types[owner]] = flags'),
        ('                    _, pos = uleb(pos)  # access flags', '                    access, pos = uleb(pos)  # access flags'),
        ('                        _, pos = uleb(pos)  # code offset', '                        code_offset, pos = uleb(pos)  # code offset\n                        details[methods[index]] = {"access_flags": access, "code_offset": code_offset, "group": group}'),
        ('                        definition.fields.add(fields[index][1:])', '                        definition.fields.add(fields[index][1:])\n                        details[fields[index]] = {"access_flags": access, "group": group}'),
        ('    return definitions, set(types), set(methods), set(fields)', '    return definitions, set(types), set(methods), set(fields), details, class_flags'),
    ]
    for old, new in edits:
        if dx.count(old) != 1:
            raise ValueError('DEX observation insertion changed')
        dx = dx.replace(old, new)
    namespace = dict(vars(q))
    exec(compile(cf, '<classfile-flag-observation>', 'exec'), namespace)
    exec(compile(dx, '<dex-flag-observation>', 'exec'), namespace)
    return namespace['classfile'], namespace['dex']


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--typed-review', required=True)
    parser.add_argument('--output', required=True)
    args = parser.parse_args()
    output = Path(args.output).resolve()
    output.parent.mkdir(parents=True, exist_ok=True)
    output.unlink(missing_ok=True)
    with gzip.open(args.typed_review, 'rt') as stream:
        typed = json.load(stream)
    source_path = typed['base_review']['path']
    if t.base.sha(source_path) != typed['base_review']['sha256']:
        raise ValueError('Changed base review')
    source = json.loads(Path(source_path).read_text())
    writer_path = t.HERE / 'writer-control/validation.json'
    writer = json.loads(writer_path.read_text())
    if not writer['passed'] or writer['bindings'].get(str(t.JAR)) != t.JAR_SHA:
        raise ValueError('Matching writer control not validated')
    for path, digest in writer['bindings'].items():
        if t.base.sha(path) != digest:
            raise ValueError('Changed writer-control input/output')
    for artifact in source['artifacts'].values():
        if t.base.sha(artifact['path']) != artifact['sha256']:
            raise ValueError('Changed frozen artifact')
    for path, digest in typed['source_bindings'].items():
        if t.base.sha(path) != digest:
            raise ValueError('Changed typed-review implementation/binary')
    spec = importlib.util.spec_from_file_location('qa_shared_abi', source['artifacts']['helper']['path'])
    q = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = q
    spec.loader.exec_module(q)
    classfile, dex = observe_parsers(q)
    gaps = {label: [row for row in rows if row['result'] != 'proven_explicit_typed_inverse']
            for label, rows in typed['per_member'].items()}
    owners = {row['expected_original'][0] for rows in gaps.values() for row in rows}
    originals, original_class_flags, original_jar_evidence = {}, {}, {}
    for jar in source['shared_jars']:
        if t.base.sha(jar['baseline_path']) != jar['sha256']:
            raise ValueError('Changed original jar')
        for paths in jar['matching_paths'].values():
            if not paths or any(t.base.sha(p) != jar['sha256'] for p in paths):
                raise ValueError('Changed shared jar')
        with zipfile.ZipFile(jar['baseline_path']) as archive:
            names = set(archive.namelist())
            for owner in owners:
                name = owner[1:-1] + '.class'
                if name not in names:
                    continue
                data = archive.read(name)
                observed = classfile(data)
                if observed[:3] != q.classfile(data) or owner in originals:
                    raise ValueError('Original parser disagreement or duplicate original class')
                originals[owner], original_class_flags[owner] = observed[3:]
                original_jar_evidence[owner] = dict(path=jar['baseline_path'], sha256=jar['sha256'], entry=name)
    summaries, evidence, errors = {}, {}, []
    for label, rows in gaps.items():
        members, flags = {}, {}
        with zipfile.ZipFile(source['artifacts'][label + '.apk']['path']) as archive:
            for name in archive.namelist():
                if not q.re.fullmatch(r'classes\d*\.dex', name):
                    continue
                data = archive.read(name)
                observed = dex(data)
                if observed[:4] != q.dex(data):
                    raise ValueError('DEX observation differs from real parser')
                members.update(observed[4])
                flags.update(observed[5])
        rules_path = source['artifacts'][label + '.rules']['path']
        keeps = t.base.keep_rules(t.base.read(rules_path))
        snapshot = json.loads(t.base.read(source['artifacts'][label + '.source_snapshot']['path']))
        source_keep_bound = snapshot['files']['app/qa-app-proguard-rules.pro'] == t.base.sha(rules_path)
        checked = []
        for row in rows:
            owner, kind, name, desc = expected = row['expected_original']
            original = originals.get(owner, {}).get((name, desc))
            actual = members.get((owner, name, desc))
            conditions = dict(
                known_omitted_case=row['result'] == 'unproven_omitted_entry_unique_implicit_candidate',
                original_declaration_exists=original is not None,
                actual_declaration_exists=actual is not None,
                original_class_identity=row['original_class_identity'],
                declaring_owner_matches=row['actual_dex_declaring_owners'] == row['original_declaring_owners'] == [owner],
                unique_original_candidate=row['implicit_inverse_candidates'] == [expected],
                no_explicit_incoming=row['explicit_inverse_candidates'] == [] and row['incoming_mapping_records'] == [],
                no_explicit_outgoing=row['outgoing_mapping_records'] == [],
                exact_source_keep=source_keep_bound and (kind, name, desc) in keeps.get(owner, {}).get('members', []),
                access_flags_match=original is not None and actual is not None and original['access_flags'] == actual['access_flags'],
                non_synthetic=original is not None and actual is not None and not ((original['access_flags'] | actual['access_flags']) & 0x1000),
            )
            if kind == 'methods':
                conditions.update(
                    original_and_actual_interface=bool(original_class_flags.get(owner, 0) & flags.get(owner, 0) & 0x200),
                    public_abstract_nonstatic=original is not None and actual is not None and original['access_flags'] == actual['access_flags'] == 0x401,
                    actual_has_no_code=actual is not None and actual.get('code_offset') == 0,
                )
                why = 'Unchanged public abstract interface declaration has no code/positions; pure identity method entry is omitted.'
            else:
                conditions['static_instance_storage_matches'] = original is not None and actual is not None and actual['group'] == (0 if original['access_flags'] & 8 else 1)
                why = 'Field keeps original declaring holder, name and type; identity field entry is omitted.'
            passed = all(conditions.values())
            if not passed:
                errors.append(dict(app=label, reference=row['reference'], failed=[k for k, v in conditions.items() if not v]))
            checked.append(dict(reference=row['reference'], original_declaring_owner=owner, original=original, actual=actual,
                                original_jar=original_jar_evidence.get(owner), conditions=conditions,
                                combined_identity_supported=passed, omission_reason=why,
                                retracer_empty=row['typed_retrace']['empty'], fallback_used_as_proof=False))
        evidence[label] = checked
        explicit = typed['summaries'][label]['proven']
        combined = sum(x['combined_identity_supported'] for x in checked)
        summaries[label] = dict(reference_records=typed['summaries'][label]['references'], explicit_typed_inverse=explicit,
                                omitted_combined=combined, omitted_methods=sum(x['reference']['kind'] == 'methods' for x in checked),
                                omitted_fields=sum(x['reference']['kind'] == 'fields' for x in checked),
                                combined_identity_supported=explicit + combined == typed['summaries'][label]['references'])
    report = dict(schema=1, reviewed_utc=datetime.now(timezone.utc).isoformat(), provisional=typed['provisional'],
                  combined_identity_supported=not errors and all(s['combined_identity_supported'] for s in summaries.values()),
                  final_acceptance=False, summaries=summaries, errors=errors, evidence=evidence,
                  interpretation='Symbol/declaration identity under ordinary complete R8 mapping semantics. Omitted pure identity entries are supported by actual declarations, matching original jars, source keeps, class identity, structural flags and complete incoming/outgoing inverse review; not by Retracer fallback.',
                  historical_gap='Baseline compiled R8 configuration is still not retained; this supplement does not claim its recovery or compiled inclusion.',
                  source_semantics=dict(url='https://r8.googlesource.com/r8/+/c25e5503d68ba113cae7da58e1e799fd9994c7e9/src/main/java/com/android/tools/r8/utils/positions/MappedPositionToClassNameMapperBuilder.java',
                                        functions=['addFields', 'isIdentityMapping'],
                                        limitation='Published implementation documents the semantics; it is not presented as the exact local compiler source revision. The pinned local R8 9.5.28 writer control independently reproduced omission.'),
                  inputs=dict(typed_review=dict(path=str(Path(args.typed_review).resolve()), sha256=t.base.sha(args.typed_review)),
                              base_review=typed['base_review'], script_sha256=t.base.sha(__file__), helper=source['artifacts']['helper']),
                  writer_control=dict(path=str(writer_path), sha256=t.base.sha(writer_path),
                                      omitted_retained_methods=writer['omitted_retained_methods'],
                                      omitted_retained_fields=writer['omitted_retained_fields']),
                  invocation=[sys.executable, '-B', str(Path(__file__).resolve()), '--typed-review', str(Path(args.typed_review).resolve()), '--output', str(output)],
                  limits=['No baseline/app/native rebuild or device action. This supplement reads existing APKs/jars.',
                          'No runtime or performance equivalence, initializer-value or method-body equivalence claim.',
                          'Final APK requires its own mapping/model bindings and a complete rerun.'])
    output.write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps({k: report[k] for k in ['combined_identity_supported', 'summaries', 'errors']}, indent=2))
    return 0 if report['combined_identity_supported'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
