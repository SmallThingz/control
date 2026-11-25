#!/usr/bin/env python3
"""One host-only pairing review using the retained common-observer readers.

Run from the isolated RD evidence directory containing the hash-pinned readers.
No build, target-code loading, device access, or performance execution occurs.
"""
from collections import Counter, defaultdict
from pathlib import Path
import gzip
import hashlib
import json
import os
import re
import subprocess
import sys
import zipfile

HERE = Path(__file__).resolve().parent
sys.path[:0] = [str(HERE), str(HERE / 'typed')]
import qa_shared_abi as q
import review as base
import typed_review as typed
import omission_structure as omission

ROOT = Path('/mnt/downloads/dev/ai/control')
BUILD = ROOT / '.worktree/outline-coherence-qa-rd/.tmp/qa-build-outline-coherence-20261125'
OBS = ROOT / '.worktree/usb-composite-observer-rd/.tmp/usb-composite-observer-20261124'
PACK = BUILD / 'packet'
APP = BUILD / 'artifacts/control-uiqa-signed.apk'
TEST = OBS / 'artifacts/control-usb-observer-signed.apk'
READER = ROOT / '.tmp/f1-fa370c-proof-heis/replay-v1/typed'
inputs = {}


def record(path, expected=None):
    path = Path(path)
    before = path.stat()
    digest = base.sha(path)
    after = path.stat()
    assert (before.st_ino, before.st_size, before.st_mtime_ns) == (after.st_ino, after.st_size, after.st_mtime_ns)
    assert expected is None or digest == expected, str(path)
    row = dict(path=str(path), bytes=after.st_size, sha256=digest)
    inputs[str(path)] = row
    return row


def save(name, value):
    with (HERE / name).open('x') as stream:
        json.dump(value, stream, indent=2, sort_keys=True)
        stream.write('\n')


def main():
    for name, digest in {
        'qa_shared_abi.py': 'e9570ca724a373df5f9e543cbbe51b2db7e82a90ca5968ecc208fba4d1318203',
        'review.py': '5cac4d25d3a7af2b6d075852f3e9b4d161fe4c2f1a26eac444a0d63ee2ef4411',
        'typed/typed_review.py': 'ef8f1622ec1bdd4d8872152dc2c84283e840ef5507f61b6149c78e9065c97fd5',
        'typed/omission_structure.py': 'e01acfde2e553e699d1eb3bc69c29e0fc8d31769e2053762ca5dd8321a129d89',
    }.items():
        record(HERE / name, digest)
    record(HERE / 'review-spacing.py')
    record(APP, '3cb65a6924f157a7dd09143d97bb2d705aaa21df77b7693bb1f62aaee640fd78')
    record(TEST, '06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c')
    assert APP.stat().st_size == 34552153 and TEST.stat().st_size == 836385
    mapping = PACK / 'mapping.txt.gz'
    config = PACK / 'configuration.txt.gz'
    record(mapping, '519d987500a6958199a59bbb935715c62a8fde86ba00e0ccd3246ac9c39bd864')
    record(config, 'ca66ad0e4f36d257d932dd943f3a075a82df34a375a58a011b0d34e7a670f4fa')
    assert hashlib.sha256(gzip.decompress(mapping.read_bytes())).hexdigest() == 'c7cd1d4147ea6460a72ea941b27c80050e6689241e918a70798a514e37de830b'
    assert hashlib.sha256(gzip.decompress(config.read_bytes())).hexdigest() == '37986f39494224d63f157167babd22af6db6de0d2af3b719fecb46192c88d906'
    rules_path = PACK / 'qa-app-proguard-rules.pro'
    rules = base.read(rules_path)
    record(rules_path, '10e2abe6308fb4dc2cf7c2e9420e8cf44a06c779ed31620517313a68ea7515ee')
    old_rules = OBS / 'proof-packet/source/app/qa-app-proguard-rules.pro'
    record(old_rules, q.sha(rules_path))
    keeps = base.keep_rules(rules)
    sections = re.findall(r'^# The proguard configuration file for the following section is ([^\n]*?/qa-app-proguard-rules\.pro)\n(.*?)^# End of content from \1\s*$', base.read(config), re.M | re.S)
    assert len(sections) == 1 and base.canonical(sections[0][1]) == base.canonical(rules)
    source = PACK / 'source-hashes.json'
    record(source, '4aef0319baed63db22a050e88fc02f98f45b7ebe70b9fae3618f2b193abda715')
    source_data = json.loads(source.read_text())
    assert source_data['app/qa-app-proguard-rules.pro'] == q.sha(rules_path)
    proof_path = PACK / 'resolved-model/final-shared-jar-proof.json'
    record(proof_path, 'e2784b786566a4ec4ea991d4cd2d1e4a41cb3bc71ac0655dba38f2499a6e47a9')
    proof = json.loads(proof_path.read_text())
    old_proof_path = OBS / 'proof-packet/retained-e4-final-shared-jar-proof.json'
    record(old_proof_path)
    old_proof = json.loads(old_proof_path.read_text())
    for model in proof['model_files'].values():
        record(model['path'], model['sha256'])
    runtime = q.runtime_model(proof['model_directory'])
    old_hashes = {row['library_name']: row['actual_sha256'] for row in old_proof['shared_jars']}
    jars = []
    for row in proof['shared_jars']:
        path = row['final_runtime_jar_path']
        assert path in runtime[row['library_name']]
        record(path, old_hashes[row['library_name']])
        jars.append(path)
    app = q.apk(APP)[0]
    test, refs, methods, fields = q.apk(TEST)
    assert not app.keys() & test.keys()
    external = {name for value in refs for name in q.descriptor_types(value)} & app.keys()
    assert not any(name.startswith(('Ldev/aicore/', 'Lsmallthingz/')) for name in external)
    originals, _ = q.jar_definitions(jars)
    assert external | keeps.keys() <= originals.keys()
    rows = []
    for kind, references in (('methods', methods), ('fields', fields)):
        for owner, name, desc in sorted(references):
            if owner not in external:
                continue
            declared = base.declaring_owners(originals, owner, (name, desc), kind)
            assert len(declared) == 1
            declaring = next(iter(declared))
            assert base.declaring_owners(app, owner, (name, desc), kind) == declared
            assert (kind, name, desc) in keeps[declaring]['members']
            rows.append(dict(owner=owner, kind=kind, name=name, descriptor=desc, declaring=declaring))
    wanted = external | {row['declaring'] for row in rows}
    classes, inverse, records, stats = typed.parse_mapping(mapping, wanted)
    assert all(inverse[name] == {name} for name in wanted)
    assert base.dex_map_ids(APP) == [base.mapping(mapping, set())[2]]
    incoming, outgoing, implicit = defaultdict(list), defaultdict(list), defaultdict(set)
    for row in records:
        incoming[typed.record_output(row)].append(row)
        outgoing[typed.record_identity(row)].append(row)
    for owner in wanted:
        for kind in ('methods', 'fields'):
            for name, desc in getattr(originals[owner], kind):
                ident = (owner, kind, name, desc)
                if not outgoing[ident]:
                    implicit[(owner, kind, name, typed.project(desc, classes))].add(ident)
    manifest = json.loads((READER / 'retained-reader.json').read_text())
    record(READER / 'retained-reader.json', 'f246b9290a7a350faab1e3ef4d4b8872d8de2153a9f86c51c15b8c33a7a54e6a')
    record(READER / 'TypedRetrace.java', manifest['source_sha256'])
    control = manifest['original_controls']
    record(control['path'], control['sha256'])
    assert json.loads(Path(control['path']).read_text())['passed']
    for row in manifest['classes']:
        record(READER / 'classes' / row['name'], row['sha256'])
    record(typed.JAR, typed.JAR_SHA)
    record(typed.JAVA, '4f2f0066d49b352d05a39a87221a5292f741e9aff59627b5f25ca364570a7d2d')
    queries = HERE / 'queries.tsv'
    with queries.open('x') as stream:
        for i, row in enumerate(rows):
            stream.write('\t'.join([str(i), row['kind'], row['declaring'], row['name'], row['descriptor']]) + '\n')
    # Reuse the compiled reader without its old numeric JVM heap cap.
    command = [typed.JAVA, '-cp', str(READER / 'classes') + ':' + str(typed.JAR), 'TypedRetrace', str(mapping), str(queries)]
    environment = dict(os.environ)
    for name in ('JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS'):
        environment.pop(name, None)
    with (HERE / 'typed.jsonl').open('xb') as out, (HERE / 'typed.stderr').open('xb') as err:
        result = subprocess.run(command, env=environment, stdout=out, stderr=err)
    save('typed-invocation.json', dict(argv=command, exit_code=result.returncode, compiled=False, controls_rerun=False))
    assert result.returncode == 0
    lines = [json.loads(line) for line in (HERE / 'typed.jsonl').read_text().splitlines()]
    assert lines[0]['r8_version'].startswith('9.5.28 (build ') and lines[-1]['diagnostics'] == []
    retraced = {row['id']: row for row in lines if 'id' in row}
    assert set(retraced) == {str(i) for i in range(len(rows))}
    classfile, dex = omission.observe_parsers(q)
    original_flags, original_members, actual_flags, actual_members = {}, {}, {}, {}
    for jar in jars:
        with zipfile.ZipFile(jar) as archive:
            for owner in wanted:
                entry = owner[1:-1] + '.class'
                if entry in archive.namelist():
                    data = archive.read(entry)
                    observed = classfile(data)
                    assert observed[:3] == q.classfile(data)
                    original_members[owner], original_flags[owner] = observed[3:]
    with zipfile.ZipFile(APP) as archive:
        for entry in archive.namelist():
            if re.fullmatch(r'classes\d*\.dex', entry):
                data = archive.read(entry)
                observed = dex(data)
                assert observed[:4] == q.dex(data)
                actual_members.update(observed[4])
                actual_flags.update(observed[5])
    examined = []
    for i, row in enumerate(rows):
        owner, kind, name, desc = expected = (row['declaring'], row['kind'], row['name'], row['descriptor'])
        explicit = {typed.record_identity(r) for r in incoming[expected]}
        status = typed.classify(expected, retraced[str(i)], explicit, implicit[expected], True)
        original = original_members[owner][(name, desc)]
        actual = actual_members[(owner, name, desc)]
        checks = dict(member_access_flags_match=original['access_flags'] == actual['access_flags'],
                      class_access_kind_match=(original_flags[owner] & 0x6211) == (actual_flags[owner] & 0x6211))
        if status == 'unproven_omitted_entry_unique_implicit_candidate':
            checks.update(no_incoming=not incoming[expected], no_outgoing=not outgoing[expected],
                          nonsynthetic=not original['access_flags'] & 0x1000)
            if kind == 'methods':
                checks.update(interface=bool(original_flags[owner] & actual_flags[owner] & 0x200),
                              abstract_public=original['access_flags'] == actual['access_flags'] == 0x401,
                              no_code=actual['code_offset'] == 0)
            else:
                checks['storage_kind'] = actual['group'] == (0 if original['access_flags'] & 8 else 1)
            status = 'combined_omitted_identity'
        checks['identity_supported'] = status in ('proven_explicit_typed_inverse', 'combined_omitted_identity')
        examined.append(dict(reference=row, status=status, checks=checks, original=original, actual=actual,
                             explicit_inverse=sorted(explicit), implicit_inverse=sorted(implicit[expected])))
    report = dict(app=inputs[str(APP)], observer=inputs[str(TEST)], external_types=sorted(external),
                  kept_types=len(keeps), shared_jars=[inputs[p] for p in jars], mapping_scan=stats,
                  methods=sum(r['kind'] == 'methods' for r in rows), fields=sum(r['kind'] == 'fields' for r in rows),
                  counts=dict(Counter(row['status'] for row in examined)), members=examined,
                  compiled_keep_exact=True, duplicate_definitions=0,
                  passed=all(all(row['checks'].values()) for row in examined), runtime_or_performance_acceptance=False,
                  limits=['Static target symbol/declaration compatibility only; no Android execution.',
                          'Five SDK-hidden delegation methods remain unverified in spacing-link.json.',
                          'Invocation-opcode/access-context, reflection, resource semantics, method bodies and timing are not proven.',
                          'Prior baseline proof is retained history; no fresh baseline pairing or campaign binder was run.'])
    save('identity.json', report)
    before = dict(inputs)
    for path, row in before.items():
        assert record(path) == row
    save('inputs.json', list(before.values()))
    print(json.dumps({k: report[k] for k in ('passed', 'methods', 'fields', 'counts', 'kept_types', 'duplicate_definitions')}))
    return 0 if report['passed'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
