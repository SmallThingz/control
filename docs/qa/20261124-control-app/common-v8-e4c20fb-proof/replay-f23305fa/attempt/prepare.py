#!/usr/bin/env python3
"""Prepare isolated original-symbol replay; never execute or accept a replay."""
import argparse
import ast
import copy
import gzip
import hashlib
import json
from pathlib import Path
import re
import stat
import sys

HERE = Path(__file__).resolve().parent
ROOT = Path('/workspace/control')
HISTORY = ROOT / '.worktree/plugin-discovery-docs-v1/.tmp/common-v7-symbol-review'
NAMESPACE = HISTORY.parent / 'common-v8-e4c20fb-proof'
SOURCE = 'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIBRARY = 'e17bec64e38a2d4f1758f993dc1199a57b321a1a'
PIN = 'c3592ad24bb6254470bec30307c339e4717ab0173b237a1e77198a7b5f1115ba'
OBSERVER = 'bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb'
BASELINE = 'eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79'
OLD_APK = '43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628'
RD = '/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd'
RD_PACKET = RD + '/.tmp/qa-build-e4c20fb-20261124-recovery1'
MODEL_NAMES = ('module.xml', 'uiQa.xml', 'uiQa-artifact-libraries.xml', 'uiQa-artifact-dependencies.xml')
FILES = ('mapping.txt.gz', 'configuration.txt.gz', 'source-hashes.json',
         'source-before.json', 'provenance.json', 'snapshot.json', 'source.json',
         'signing.json', 'resolved-model/final-shared-jar-proof.json',
         'resolved-model/transfer-receipt.json') + tuple('resolved-model/' + n for n in MODEL_NAMES)
IDENTITY = dict(source_commit=SOURCE, library_commit=LIBRARY, source_pin_sha256=PIN,
                observer_sha256=OBSERVER, baseline_sha256=BASELINE,
                rd_build_worktree=RD, rd_evidence_packet=RD_PACKET)


class Pending(ValueError):
    pass


def require(ok, message):
    if not ok:
        raise ValueError(message)


def sha(path):
    h = hashlib.sha256()
    with open(path, 'rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(block)
    return h.hexdigest()


def digest(value):
    require(isinstance(value, str) and re.fullmatch('[0-9a-f]{64}', value)
            and len(set(value)) > 1, 'Missing/placeholder SHA-256')
    return value


def read(path):
    return json.loads(Path(path).read_text())


def pin(path):
    path = Path(path).resolve()
    return dict(path=str(path), sha256=sha(path), bytes=path.stat().st_size)


def regular(path):
    path = Path(path)
    require(path.is_absolute() and '..' not in path.parts, 'Noncanonical input path')
    require(not any(p.is_symlink() for p in (path, *path.parents)), 'Symlink input path')
    require(stat.S_ISREG(path.lstat().st_mode), 'Input is not a regular file')
    return path


def verify_file(spec):
    require(isinstance(spec, dict), 'Missing file binding')
    path = regular(spec['path'])
    before = path.stat()
    require(type(spec['bytes']) is int and spec['bytes'] > 0, 'Invalid file size')
    require(before.st_size == spec['bytes'], 'File size changed')
    require(sha(path) == digest(spec['sha256']), 'File hash changed')
    after = path.stat()
    require((before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns, before.st_ctime_ns)
            == (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns),
            'File changed during hashing')
    return path


def validate_identity(packet):
    require(type(packet.get('schema')) is int and packet['schema'] == 1, 'Unknown packet schema')
    for key, value in IDENTITY.items():
        require(packet.get(key) == value, 'Wrong frozen identity: ' + key)
    require(packet.get('new_candidate_acceptance') is False, 'Preparation cannot assert acceptance')
    require(packet.get('final_campaign_acceptance') is False, 'Preparation cannot assert campaign acceptance')
    if packet.get('actual') is None:
        raise Pending('Actual signed APK and completed build/model packet are deferred')
    actual = packet['actual']
    apk = actual.get('signed_apk')
    require(isinstance(apk, dict), 'Missing signed APK binding')
    require(digest(apk.get('sha256')) == 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e', 'Wrong exact signed e4 candidate APK')
    require(set(actual.get('files', {})) == set(FILES), 'Incomplete or unexpected packet file set')
    return actual


def validate_source(provenance, before, after, snapshot, signing, actual):
    """Normalized metadata adapter contract, not an attestation of RD execution."""
    require(provenance['commit'] == SOURCE and provenance['library_commit'] == LIBRARY,
            'Wrong build source/library provenance')
    require(provenance['source_worktree'] == RD and provenance['rd_evidence_packet'] == RD_PACKET,
            'Wrong build provenance path')
    require(type(provenance['build_exit_code']) is int and provenance['build_exit_code'] == 0
            and provenance['build_finished'] is True, 'Build not completed successfully')
    require(isinstance(provenance['build_arguments'], list) and provenance['build_arguments'],
            'Missing build arguments')
    require(provenance['source_hash_receipt_sha256'] == actual['files']['source-hashes.json']['sha256']
            and provenance['source_before_sha256'] == actual['files']['source-before.json']['sha256'],
            'Source inventory receipt not bound')
    require(before == after and bool(after), 'Source changed or empty source inventory')
    for path, value in after.items():
        require(not Path(path).is_absolute() and '..' not in Path(path).parts, 'Unsafe source inventory path')
        digest(value)
    require(after.get('third_party/native-ui/source.json') == PIN, 'Source inventory lacks final pin')
    require('app/qa-app-proguard-rules.pro' in after, 'Missing source keep hash')
    require(snapshot['source_commit'] == SOURCE and snapshot['source_worktree'] == RD,
            'Wrong mapping snapshot source/worktree')
    require(signing['signed_apk_sha256'] == actual['signed_apk']['sha256']
            and signing['verified'] is True, 'Signed APK receipt mismatch')
    digest(signing['certificate_sha256'])
    # Public signer verification remains a root-owned gate; do not infer it from source pins.


def validate_compressed(path, row, name):
    require(row['original_path'] == RD + '/app/build/outputs/mapping/uiQa/' + name[:-3],
            'Wrong mapping/config original path')
    require(row['sha256'] == sha(path) and row['bytes'] == Path(path).stat().st_size,
            'Compressed snapshot binding mismatch')
    require(row['source_unchanged_after_copy'] is True, 'Unstable mapping/config capture')
    h, count = hashlib.sha256(), 0
    with gzip.open(path, 'rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(block)
            count += len(block)
    require(h.hexdigest() == digest(row['original_sha256']) and count == row['original_bytes'],
            'Raw mapping/config binding mismatch')


def validate_packet(packet):
    actual = validate_identity(packet)
    verify_file(actual['signed_apk'])
    files = actual['files']
    evidence = Path(actual['evidence_directory'])
    require(evidence.is_absolute() and '..' not in evidence.parts, 'Invalid evidence directory')
    require(not evidence.is_relative_to(NAMESPACE) and not evidence.is_relative_to(HISTORY),
            'Evidence cannot alias replay output or historical proof')
    for name in FILES:
        require(Path(files[name]['path']) == evidence / name, 'Unexpected evidence layout: ' + name)
        verify_file(files[name])
    require(files['source.json']['sha256'] == PIN, 'Wrong frozen source pin bytes')
    require(read(evidence / 'source.json')['base_commit'] == LIBRARY, 'Wrong library pin content')
    validate_source(read(evidence / 'provenance.json'), read(evidence / 'source-before.json'),
                    read(evidence / 'source-hashes.json'), read(evidence / 'snapshot.json'),
                    read(evidence / 'signing.json'), actual)
    snapshot = read(evidence / 'snapshot.json')
    for name in ('mapping.txt.gz', 'configuration.txt.gz'):
        validate_compressed(evidence / name, snapshot['manifest'][name], name)
    with gzip.open(evidence / 'mapping.txt.gz', 'rt') as stream:
        header = ''.join(next(stream, '') for _ in range(20))
    require('# compiler: R8\n' in header and '# compiler_version: 9.5.28\n' in header,
            'Mapping compiler differs from pinned typed reader/writer control')
    return actual


def audit_history():
    lock = read(HERE / 'procedure-lock.json')
    for path, expected in lock['files'].items():
        require(sha(regular(path)) == expected, 'Historical input changed: ' + path)
    return lock


def replace_once(text, old, new):
    require(text.count(old) == 1, 'Historical adaptation anchor drift: ' + old[:70])
    return text.replace(old, new, 1)


def sources():
    """Exact checked adaptations; generic semantic gates are retained verbatim."""
    audit_history()
    names = ['review.py', 'test_review.py', 'typed/typed_review.py', 'typed/TypedRetrace.java',
             'typed/run_controls.py', 'typed/test_typed_review.py', 'typed/omission_structure.py',
             'typed/writer-control/validation.json', 'typed/final-shared-jar-request.json']
    result = {name: (HISTORY / name).read_text() for name in names}
    dep = (HISTORY / 'prepare_final_dependencies.py').read_text()
    dep = replace_once(dep, 'from prepare_final_v7 import SOURCE, SOURCE_HASHES, EVIDENCE',
                       'from candidate_inputs import SOURCE, SOURCE_HASHES, EVIDENCE, ACTUAL')
    start, end = dep.index('PROOF_SHA = '), dep.index('\n\n\ndef require')
    dep = dep[:start] + ("PROOF_SHA = ACTUAL['files']['resolved-model/final-shared-jar-proof.json']['sha256']\n"
                        "XML_SHA = {name: ACTUAL['files']['resolved-model/' + name]['sha256']\n"
                        "           for name in ('module.xml', 'uiQa.xml', 'uiQa-artifact-libraries.xml', 'uiQa-artifact-dependencies.xml')}\n") + dep[end:]
    dep = replace_once(dep, '/mnt/downloads/dev/ai/control/.worktree/plugin-final-rd', RD)
    dep = replace_once(dep, 'Halley performed read-only RD observations; this local step verifies captured XML, original jars and provenance. It does not repeat RD observations.',
                       'This adapter verifies the supplied new capture, XML, retained original jars and bound provenance. Capture authorship is recorded in the input packet; this adapter performs no RD observations.')
    result['prepare_final_dependencies.py'] = dep
    assembly = (HISTORY / 'assemble_acceptance.py').read_text()
    assembly = replace_once(assembly, 'from prepare_final_v7 import SOURCE, APK, SOURCE_HASHES, EVIDENCE',
                            'from candidate_inputs import SOURCE, LIBRARY, OBSERVER, BASELINE, APK, SOURCE_HASHES, EVIDENCE')
    assembly = replace_once(assembly, '/mnt/downloads/dev/ai/control/.worktree/plugin-final-rd', RD)
    assembly = replace_once(assembly, "    require(base['groups']['candidate']['source_revision'] == SOURCE, 'Wrong final app source')\n",
                            "    require(base['groups']['candidate']['source_revision'] == SOURCE, 'Wrong final app source')\n"
                            "    require(base['groups']['candidate']['library_revision'] == LIBRARY, 'Wrong final library source')\n"
                            "    require(args.observer_sha256 == OBSERVER, 'Wrong frozen observer selection')\n"
                            "    require(base['artifacts']['baseline.apk']['sha256'] == BASELINE, 'Wrong frozen baseline')\n")
    result['assemble_acceptance.py'] = assembly
    binder = (HISTORY / 'make_binder_adapter.py').read_text()
    binder = replace_once(binder, 'import ast\n', 'import ast\nimport argparse\nfrom candidate_inputs import SOURCE, APK, OBSERVER, BASELINE\n')
    binder = replace_once(binder, "ACCEPTED_SHA = '608e236439fb6dd5f6e2a647a02c34f4bcfc41c6f1d9c8d81928793921a11f01'",
                          "parser = argparse.ArgumentParser()\nparser.add_argument('--accepted-sha256', required=True)\nACCEPTED_SHA = parser.parse_args().accepted_sha256")
    binder = replace_once(binder, "ROOT_COPY = Path('/workspace/control/.tmp/control-final-673/original-symbol-review-v8.json')\n", '')
    binder = replace_once(binder, 'for path in (ORIGINAL, ROOT_COPY):', 'for path in (ORIGINAL,):')
    binder = replace_once(binder, 'Accepted receipt is not immutable 608e', 'Fresh accepted receipt hash differs')
    binder = replace_once(binder, "    a.require(ORIGINAL.read_bytes() == ROOT_COPY.read_bytes(), 'Root copy differs')\n", '')
    binder = replace_once(binder, "    accepted = json.loads(ORIGINAL.read_text())\n",
                          "    accepted = json.loads(ORIGINAL.read_text())\n    a.require(accepted['source_commit'] == SOURCE and accepted['apps']['candidate']['sha256'] == APK, 'Wrong new candidate acceptance')\n    a.require(accepted['observer']['sha256'] == OBSERVER and accepted['apps']['baseline']['sha256'] == BASELINE, 'Wrong frozen accepted pairing')\n")
    binder = replace_once(binder, 'root_retained_original=a.pin(ROOT_COPY)', "candidate_input_packet=a.pin(HERE / 'packet.json')")
    binder = replace_once(binder, 'a.review.sha(ORIGINAL) == a.review.sha(ROOT_COPY) == ACCEPTED_SHA', 'a.review.sha(ORIGINAL) == ACCEPTED_SHA')
    binder = replace_once(binder, 'original_receipt=a.pin(ORIGINAL), root_copy=a.pin(ROOT_COPY), adapter=a.pin(output)',
                          "original_receipt=a.pin(ORIGINAL), candidate_input_packet=a.pin(HERE / 'packet.json'), adapter=a.pin(output)")
    result['make_binder_adapter.py'] = binder
    result['candidate_inputs.py'] = '''"""Revalidate real packet bytes on every import; no deferred value can pass."""
from pathlib import Path
from prepare import SOURCE, LIBRARY, OBSERVER, BASELINE, read, validate_packet
HERE = Path(__file__).resolve().parent
ACTUAL = validate_packet(read(HERE / 'packet.json'))
APK = ACTUAL['signed_apk']['sha256']
SOURCE_HASHES = ACTUAL['files']['source-hashes.json']['sha256']
EVIDENCE = Path(ACTUAL['evidence_directory'])
'''
    # Binder preparation is deliberately separate: its acceptance SHA cannot exist yet.
    # The historical binder source is retained by hash for a later real accepted receipt.
    for name, text in result.items():
        if name.endswith('.py'):
            ast.parse(text, filename=name)
    return result


def write_new(path, text):
    path = Path(path)
    require(not any(p.is_symlink() for p in (path, *path.parents)), 'Symlink output path')
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open('x') as stream:
        stream.write(text)


def initialize():
    bundle = sources()
    require(not any(p.is_symlink() for p in (NAMESPACE, *NAMESPACE.parents)), 'Symlink namespace path')
    require(not NAMESPACE.exists(), 'Namespace already exists; never overwrite')
    NAMESPACE.mkdir()
    for name, text in bundle.items():
        write_new(NAMESPACE / name, text)
    for name in ('prepare.py', 'procedure-lock.json', 'packet-template.json'):
        write_new(NAMESPACE / name, (HERE / name).read_text())
    return dict(status='PREPARED_INPUTS_DEFERRED', namespace=str(NAMESPACE),
                source_commit=SOURCE, library_commit=LIBRARY, replay_executed=False,
                new_candidate_acceptance=False, final_campaign_acceptance=False,
                files={str(p.relative_to(NAMESPACE)): pin(p) for p in sorted(NAMESPACE.rglob('*')) if p.is_file()})


def bind(packet_path):
    """Write metadata only into a new attempt; no subprocess, build or replay."""
    packet = read(packet_path)
    actual = validate_packet(packet)
    bundle = sources()
    require(NAMESPACE.is_dir() and not NAMESPACE.is_symlink(), 'Initialize namespace first')
    require(not any(p.is_symlink() for p in NAMESPACE.parents), 'Symlink namespace parent')
    attempt = NAMESPACE / ('attempt-' + actual['signed_apk']['sha256'])
    require(not attempt.exists(), 'Attempt already exists; preserve original failure/result')
    # All validation precedes creation; no payload is copied, extracted or linked.
    attempt.mkdir()
    for name, text in bundle.items():
        write_new(attempt / name, text)
    for name in ('prepare.py', 'procedure-lock.json'):
        write_new(attempt / name, (HERE / name).read_text())
    write_new(attempt / 'packet.json', json.dumps(packet, indent=2) + '\n')
    evidence = Path(actual['evidence_directory'])
    snap = dict(control_revision=SOURCE, library_revision=LIBRARY,
                files=read(evidence / 'source-hashes.json'),
                source_receipt=actual['files']['source-hashes.json'],
                provenance=actual['files']['provenance.json'],
                derivation='Schema adapter of the separately hashed new source inventory; no historical result inherited.')
    write_new(attempt / 'candidate-source-snapshot.json', json.dumps(snap, indent=2) + '\n')
    bindings = copy.deepcopy(read(HISTORY / 'final-v8-bindings.json'))
    bindings['label'] = 'New e4c20fb/e17bec6 candidate, unchanged bf76 observer and eae baseline; acceptance deferred'
    candidate = bindings['groups']['candidate']
    candidate['input_role'] = ('New exact signed APK/mapping/configuration/source inventory; retained v7 ABI archive is only an original-JAR inventory. '
                               'New actual RD model/JAR capture is mandatory for acceptance.')
    candidate['artifacts'].update(apk=actual['signed_apk'], mapping=actual['files']['mapping.txt.gz'],
                                  configuration=actual['files']['configuration.txt.gz'],
                                  source_snapshot=pin(attempt / 'candidate-source-snapshot.json'))
    bindings['groups']['observer']['input_role'] = ('Unchanged bf76 observer with hash-bound retained v8 compiled models/classes and historical generated export. '
                                                   'Its original source app_artifact=439 label is preserved; no new export generation claimed.')
    write_new(attempt / 'bindings.json', json.dumps(bindings, indent=2) + '\n')
    return dict(status='BOUND_NOT_REPLAYED', attempt=str(attempt), bindings=pin(attempt / 'bindings.json'),
                replay_executed=False, new_candidate_acceptance=False, final_campaign_acceptance=False)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument('--initialize', action='store_true')
    group.add_argument('--check-inputs')
    group.add_argument('--bind')
    args = parser.parse_args()
    try:
        if args.initialize:
            result = initialize()
        elif args.bind:
            result = bind(args.bind)
        else:
            validate_packet(read(args.check_inputs))
            result = dict(status='INPUT_BINDING_VALID_ONLY', replay_executed=False,
                          new_candidate_acceptance=False, final_campaign_acceptance=False)
    except Pending as error:
        print(json.dumps(dict(status='PENDING_ACTUAL_INPUTS', reason=str(error),
                              replay_executed=False, new_candidate_acceptance=False,
                              final_campaign_acceptance=False)))
        return 2
    print(json.dumps(result, indent=2))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
