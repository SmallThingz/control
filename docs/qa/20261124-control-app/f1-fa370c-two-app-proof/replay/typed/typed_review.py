#!/usr/bin/env python3
"""Typed R8 + independent inverse audit; unknown fallback never proves identity."""
import argparse
from collections import defaultdict
from datetime import datetime, timezone
import gzip
import importlib.util
import json
from pathlib import Path
import re
import subprocess
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import review as base

JAR = Path('/mnt/downloads/dev/ai/control/.worktree/plugin-final-rd/.tmp/gradle-home/caches/modules-2/files-2.1/com.android.tools.build/builder/9.5.0/a4c80a399819c3b217c52608a7d9efe96a1e937b/builder-9.5.0.jar')
JAR_SHA = '9345243b3461be7aa4778d064689f279d7ec3133d79c98820e6516a4571a099b'
JAVA = '/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2/bin/java'
JAVAC = '/workspace/android-toolchain/jdk/bin/javac'
RETAINED_READER_MANIFEST_SHA = 'f246b9290a7a350faab1e3ef4d4b8872d8de2153a9f86c51c15b8c33a7a54e6a'


def project(desc, classes):
    return re.sub(r'L[^;]+;', lambda m: classes.get(m[0], m[0]), desc)


def parse_mapping(path, wanted):
    """Scan ALL class blocks, retaining direct incoming/outgoing wanted members.

    Last frame of a contiguous residual range is the direct outer member.
    Full residual signatures override projected original descriptors. Qualified
    original holders are preserved, including members moved across class blocks.
    """
    classes, inverse = {}, defaultdict(set)
    with (gzip.open if str(path).endswith('.gz') else open)(path, 'rt') as f:
        for line in f:
            if not line.startswith((' ', '#')) and line.rstrip().endswith(':'):
                original, renamed = line.strip()[:-1].split(' -> ')
                a, b = base.descriptor(original), base.descriptor(renamed)
                if a in classes and classes[a] != b:
                    raise ValueError('Ambiguous forward class mapping')
                classes[a] = b
                inverse[b].add(a)
    records, pending, frame_key = [], [], None
    original = renamed = None
    stats = dict(class_blocks=len(classes), direct_groups_scanned=0, retained_groups=0,
                 retained_inline_frames=0, retained_residual_signatures=0)

    def flush():
        nonlocal pending
        if not pending:
            return
        stats['direct_groups_scanned'] += 1
        outer = pending[-1]
        if renamed in wanted or outer['holder'] in wanted:
            residuals = [m['signature'] for m in outer['metadata'] if m.get('id') == 'com.android.tools.r8.residualsignature']
            if len(set(residuals)) > 1:
                raise ValueError('Conflicting residual signatures')
            residual = residuals[0] if residuals else project(outer['descriptor'], classes)
            records.append(dict(output_holder=renamed, output_name=outer['renamed'],
                                output_descriptor=residual, kind=outer['kind'],
                                original_holder=outer['holder'], original_name=outer['name'],
                                original_descriptor=outer['descriptor'],
                                descriptor_basis='residualsignature' if residuals else 'projected_original_descriptor',
                                inline_frames=pending[:-1], outer_frame=outer))
            stats['retained_groups'] += 1
            stats['retained_inline_frames'] += len(pending) - 1
            stats['retained_residual_signatures'] += bool(residuals)
        pending = []

    with (gzip.open if str(path).endswith('.gz') else open)(path, 'rt') as f:
        for line_no, line in enumerate(f, 1):
            if not line.strip():
                continue
            if line.lstrip().startswith('#'):
                comment = line.strip()[1:].strip()
                if line.startswith(' ') and pending and comment.startswith('{'):
                    pending[-1]['metadata'].append(json.loads(comment))
                continue
            if not line.startswith(' ') and line.rstrip().endswith(':'):
                flush()
                a, b = line.strip()[:-1].split(' -> ')
                original, renamed = base.descriptor(a), base.descriptor(b)
                frame_key = None
                continue
            if not line.startswith(' ') or ' -> ' not in line or original is None:
                raise ValueError('Unrecognized mapping syntax at ' + str(line_no))
            left, right = line.strip().split(' -> ')
            match = re.match(r'^(\d+:\d+):', left)
            key = (match[1], right) if match else None
            if key is None or key != frame_key:
                flush()
            kind, name, desc = base.member(left)
            holder = original
            if '.' in name:
                holder, name = name.rsplit('.', 1)
                holder = base.descriptor(holder)
            pending.append(dict(line=line_no, holder=holder, name=name, descriptor=desc,
                                kind=kind, renamed=right, residual_range=match[1] if match else None,
                                raw=line.strip(), metadata=[]))
            frame_key = key
        flush()
    # A residual-signature annotation belongs to the original member naming,
    # not just the one line range where it was emitted. Propagate its unique
    # value to the other ranges of that same source member/destination. Never
    # merge overloads or different source holders.
    residual_by_member = defaultdict(set)
    for record in records:
        if record['descriptor_basis'] == 'residualsignature':
            key = (record['output_holder'], record['output_name'], *record_identity(record))
            residual_by_member[key].add(record['output_descriptor'])
    for record in records:
        key = (record['output_holder'], record['output_name'], *record_identity(record))
        signatures = residual_by_member[key]
        if len(signatures) > 1:
            raise ValueError('Ambiguous residual signatures for one original member/destination')
        if signatures and record['descriptor_basis'] != 'residualsignature':
            record['output_descriptor'] = next(iter(signatures))
            record['descriptor_basis'] = 'residualsignature_shared_across_source_member_ranges'
    return classes, inverse, records, stats


def record_identity(record):
    return (record['original_holder'], record['kind'], record['original_name'], record['original_descriptor'])


def record_output(record):
    return (record['output_holder'], record['kind'], record['output_name'], record['output_descriptor'])


def classify(expected, typed, explicit_candidates, implicit_candidates, consistent):
    known = {(c['holder'], expected[1], c['name'], c['descriptor'])
             for c in typed['candidates'] if not c['unknown']}
    unknown = any(c['unknown'] for c in typed['candidates'])
    proven = (consistent and not unknown and not typed['ambiguous'] and not typed['empty']
              and known == {expected} and explicit_candidates == {expected}
              and not (implicit_candidates - {expected}))
    if proven:
        return 'proven_explicit_typed_inverse'
    if consistent and not explicit_candidates and implicit_candidates == {expected}:
        return 'unproven_omitted_entry_unique_implicit_candidate'
    return 'unproven_ambiguity_or_mismatch'


def run_typed(mapping, queries, output, invocations):
    cmd = [JAVA, '-Xmx512m', '-XX:-UsePerfData', '-Djava.io.tmpdir=' + str(HERE / 'jvm-tmp'),
           '-cp', str(HERE / 'classes') + ':' + str(JAR), 'TypedRetrace', str(mapping), str(queries)]
    result = subprocess.run(cmd, capture_output=True, text=True)
    output.write_text(result.stdout)
    output.with_suffix('.stderr').write_text(result.stderr)
    invocations.append(dict(command=cmd, exit_code=result.returncode, output=str(output)))
    if result.returncode or result.stderr:
        raise ValueError('Typed retracer failed: ' + result.stderr[:1000])
    values = [json.loads(line) for line in result.stdout.splitlines()]
    if values[0].get('r8_version', '').split(' ')[0] != '9.5.28':
        raise ValueError('R8 compiler/retracer version mismatch')
    if values[-1].get('diagnostics') != []:
        raise ValueError('Unexpected R8 diagnostics: ' + str(values[-1]))
    return {v['id']: v for v in values if 'id' in v}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base-review', required=True)
    parser.add_argument('--bindings', required=True)
    parser.add_argument('--output', required=True)
    args = parser.parse_args()
    output = Path(args.output).resolve()
    output.mkdir(parents=True, exist_ok=True)
    receipt_path = output / 'typed-review.json.gz'
    receipt_path.unlink(missing_ok=True)
    (output / 'typed-summary.json').unlink(missing_ok=True)
    (output / 'typed-review.json').unlink(missing_ok=True)
    source = json.loads(Path(args.base_review).read_text())
    if source['bindings_sha256'] != base.sha(args.bindings):
        raise ValueError('Base receipt/bindings mismatch; rerun base review')
    if source['script_sha256'] != base.sha(HERE.parent / 'review.py'):
        raise ValueError('Base review code changed; rerun base review')
    if not source['offline_checks_passed'] or source['errors']:
        raise ValueError('Underlying artifact checks failed')
    for name, item in source['artifacts'].items():
        if base.sha(item['path']) != item['sha256']:
            raise ValueError('Changed frozen artifact: ' + name)
    for jar in source['shared_jars']:
        if base.sha(jar['baseline_path']) != jar['sha256']:
            raise ValueError('Changed original shared jar')
        for matches in jar['matching_paths'].values():
            if not matches or any(base.sha(p) != jar['sha256'] for p in matches):
                raise ValueError('Changed matching shared jar')
    if base.sha(JAR) != JAR_SHA:
        raise ValueError('Matching R8 binary changed')
    spec = importlib.util.spec_from_file_location('qa_shared_abi', source['artifacts']['helper']['path'])
    q = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = q
    spec.loader.exec_module(q)
    originals, _ = q.jar_definitions([j['baseline_path'] for j in source['shared_jars']])
    for path in ('classes', 'jvm-tmp'):
        (HERE / path).mkdir(exist_ok=True)
    retained_path = HERE / 'retained-reader.json'
    if base.sha(retained_path) != RETAINED_READER_MANIFEST_SHA:
        raise ValueError('Retained reader manifest changed')
    retained = json.loads(retained_path.read_text())
    if base.sha(HERE / 'TypedRetrace.java') != retained['source_sha256']:
        raise ValueError('Retained reader source changed')
    control = retained['original_controls']
    if base.sha(control['path']) != control['sha256']:
        raise ValueError('Retained reader controls changed')
    controls = json.loads(Path(control['path']).read_text())
    if not controls['passed'] or controls['failures'] != 0:
        raise ValueError('Retained reader controls not passing')
    if {row['origin']: row['sha256'] for row in retained['classes']} != controls['compiled_reader']:
        raise ValueError('Retained reader origins differ from controls')
    if {p.name for p in (HERE / 'classes').glob('*.class')} != {row['name'] for row in retained['classes']}:
        raise ValueError('Unexpected compiled mapping-reader class')
    for row in retained['classes']:
        for path in (Path(row['origin']), HERE / 'classes' / row['name']):
            if path.stat().st_size != row['bytes'] or base.sha(path) != row['sha256']:
                raise ValueError('Retained compiled mapping reader changed')
    invocations = [dict(operation='reuse_exact_retained_mapping_reader',
                        manifest=str(retained_path), manifest_sha256=RETAINED_READER_MANIFEST_SHA,
                        compiled=False, controls_rerun=False)]
    rows = source['original_members']
    wanted = {d for row in rows for d in row['original_declaring_owners']}
    queries = []
    for index, row in enumerate(rows):
        if len(row['original_declaring_owners']) != 1:
            raise ValueError('Ambiguous original declaring owner')
        queries.append('\t'.join([str(index), row['kind'], row['original_declaring_owners'][0], row['name'], row['descriptor']]))
    query_path = output / 'queries.tsv'
    query_path.write_text('\n'.join(queries) + '\n')
    all_rows, summaries, gaps = {}, {}, []
    for label in ('baseline', 'candidate'):
        path = source['artifacts'][label + '.mapping']['path']
        app_path = source['artifacts'][label + '.apk']['path']
        app = q.apk(app_path)[0]
        if base.dex_map_ids(app_path) != [source['groups'][label]['mapping_id']]:
            raise ValueError('APK/mapping marker mismatch')
        classes, inverse, records, stats = parse_mapping(path, wanted)
        incoming, outgoing = defaultdict(list), defaultdict(list)
        for record in records:
            incoming[record_output(record)].append(record)
            outgoing[record_identity(record)].append(record)
        # Enumerate unchanged original declarations only where there is NO
        # direct outgoing mapping anywhere in the complete mapping. These are
        # consistency candidates, never positive identity evidence by themselves.
        implicit_inverse = defaultdict(set)
        for residual_owner in wanted:
            for original_owner in inverse[residual_owner]:
                definition = originals.get(original_owner)
                if definition is None:
                    continue
                for kind in ('methods', 'fields'):
                    for name, desc in getattr(definition, kind):
                        ident = (original_owner, kind, name, desc)
                        if not outgoing[ident]:
                            implicit_inverse[(residual_owner, kind, name, project(desc, classes))].add(ident)
        typed = run_typed(path, query_path, output / (label + '-typed.jsonl'), invocations)
        if set(typed) != {str(i) for i in range(len(rows))}:
            raise ValueError('Typed query coverage differs')
        examined = []
        for index, row in enumerate(rows):
            owner = row['original_declaring_owners'][0]
            expected = (owner, row['kind'], row['name'], row['descriptor'])
            actual_owners = base.declaring_owners(app, row['owner'], (row['name'], row['descriptor']), row['kind'])
            original_owners = base.declaring_owners(originals, row['owner'], (row['name'], row['descriptor']), row['kind'])
            class_identity = inverse[owner] == {owner}
            matching = incoming[expected]
            explicit = {record_identity(x) for x in matching}
            implicit = implicit_inverse[expected]
            consistent = actual_owners == original_owners == {owner} and class_identity
            result = classify(expected, typed[str(index)], explicit, implicit, consistent)
            entry = dict(index=index, reference=dict(owner=row['owner'], kind=row['kind'], name=row['name'], descriptor=row['descriptor']),
                         expected_original=list(expected), original_declaring_owners=sorted(original_owners),
                         actual_dex_declaring_owners=sorted(actual_owners), original_class_identity=class_identity,
                         typed_retrace=typed[str(index)], explicit_inverse_candidates=sorted(explicit),
                         implicit_inverse_candidates=sorted(implicit), incoming_mapping_records=matching,
                         outgoing_mapping_records=outgoing[expected], result=result)
            examined.append(entry)
        all_rows[label] = examined
        summary = dict(references=len(examined), parser=stats,
                       proven=sum(x['result'] == 'proven_explicit_typed_inverse' for x in examined),
                       omitted_entry_gaps=sum(x['result'] == 'unproven_omitted_entry_unique_implicit_candidate' for x in examined),
                       other_gaps=sum(x['result'] == 'unproven_ambiguity_or_mismatch' for x in examined),
                       typed_unknown=sum(any(c['unknown'] for c in x['typed_retrace']['candidates']) for x in examined),
                       typed_empty=sum(x['typed_retrace']['empty'] for x in examined),
                       typed_ambiguous=sum(x['typed_retrace']['ambiguous'] for x in examined),
                       inverse_collisions=sum(len(set(map(tuple, x['explicit_inverse_candidates'])) | set(map(tuple, x['implicit_inverse_candidates']))) > 1 for x in examined))
        summaries[label] = summary
        gaps.extend(dict(app=label, index=x['index'], reference=x['reference'], result=x['result']) for x in examined if x['result'] != 'proven_explicit_typed_inverse')
    report = dict(schema=1, created_utc=datetime.now(timezone.utc).isoformat(),
                  label=source['label'], stage=source['stage'], provisional=source['provisional'], final_acceptance=False,
                  all_member_identities_proven=not gaps, summaries=summaries, proof_gaps=gaps,
                  base_review=dict(path=str(Path(args.base_review).resolve()), sha256=base.sha(args.base_review)),
                  bindings=dict(path=str(Path(args.bindings).resolve()), sha256=base.sha(args.bindings)),
                  source_bindings={str(p): base.sha(p) for p in [Path(__file__), HERE / 'TypedRetrace.java', HERE / 'retained-reader.json', JAR,
                                   HERE.parent / 'review.py', Path(source['artifacts']['helper']['path'])]},
                  compiled_reader={str(p): base.sha(p) for p in sorted((HERE / 'classes').glob('*.class'))},
                  invocations=invocations, per_member=all_rows,
                  historical_artifact_gap='Original baseline compiled R8 configuration remains unavailable. No regenerated file substitutes for it.',
                  acceptance_rule='Require matching original/actual declaring owner and class identity, unique full-descriptor explicit inverse mapping, typed known unambiguous matching original, and no conflicting implicit inverse candidate. Unknown fallback and uniquely consistent omitted-entry candidates are not proof.',
                  limits=['Offline symbol identity only; no target code loaded or executed.',
                          'No app/Gradle/native/reader build or device actions. Exact retained mapping-reader classes reused with source/control hashes.',
                          'Final candidate requires fresh bound base and typed reviews; no current receipt qualifies QA673.',
                          'No access/invocation-kind, reflection, resource, performance, rendering or workload guarantee.'])
    with gzip.open(receipt_path, 'wt') as stream:
        json.dump(report, stream, indent=2)
        stream.write('\n')
    summary = dict(all_member_identities_proven=not gaps, summaries=summaries, proof_gap_records=len(gaps),
                   receipt=dict(path=str(receipt_path), sha256=base.sha(receipt_path)))
    (output / 'typed-summary.json').write_text(json.dumps(summary, indent=2) + '\n')
    print(json.dumps(summary, indent=2))
    return 0 if not gaps else 2


if __name__ == '__main__':
    raise SystemExit(main())
