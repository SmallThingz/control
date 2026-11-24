#!/usr/bin/env python3
"""Verify actual final RD capture, then emit a labeled schema adapter in scratch."""
import gzip
import hashlib
import importlib.util
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET
import zipfile

import review
from candidate_inputs import SOURCE, SOURCE_HASHES, EVIDENCE, ACTUAL

HERE = Path(__file__).resolve().parent
CAPTURE = EVIDENCE / 'resolved-model'
PROOF_SHA = ACTUAL['files']['resolved-model/final-shared-jar-proof.json']['sha256']
XML_SHA = {name: ACTUAL['files']['resolved-model/' + name]['sha256']
           for name in ('module.xml', 'uiQa.xml', 'uiQa-artifact-libraries.xml', 'uiQa-artifact-dependencies.xml')}



def require(condition, message):
    if not condition:
        raise ValueError(message)


def pin(path):
    return dict(path=str(path), sha256=review.sha(path))


def main():
    output = HERE / 'final-dependencies.json'
    output.unlink(missing_ok=True)
    proof_path = CAPTURE / 'final-shared-jar-proof.json'
    require(review.sha(proof_path) == PROOF_SHA, 'Actual capture proof changed')
    proof = json.loads(proof_path.read_text())
    transfer = json.loads((CAPTURE / 'transfer-receipt.json').read_text())
    for name, row in transfer['files'].items():
        path = CAPTURE / name
        require(path.name == name, 'Unexpected transport path')
        require(path.stat().st_size == row['bytes'] and review.sha(path) == row['sha256'], 'Changed transport member: ' + name)
    worktree = '/mnt/downloads/dev/ai/control/.worktree/onboarding-final-rd'
    directory = worktree + '/app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel'
    require(proof['source_commit'] == SOURCE and proof['source_worktree'] == worktree, 'Wrong final source capture')
    require(proof['model_directory'] == directory, 'Wrong final app model')
    require(proof['model_files_unchanged_during_capture'] is True, 'Unstable model capture')
    require(set(proof['model_files']) == set(XML_SHA), 'Unexpected captured model set')
    models = {}
    for name, digest in XML_SHA.items():
        row, path = proof['model_files'][name], CAPTURE / name
        require(row['sha256'] == digest == review.sha(path), 'Captured XML hash mismatch')
        require(row['path'] == directory + '/' + name and row['bytes'] == path.stat().st_size, 'Captured XML identity mismatch')
        models[name] = dict(**pin(path), rd_path=row['path'])
    module = ET.parse(CAPTURE / 'module.xml').getroot()
    variant = ET.parse(CAPTURE / 'uiQa.xml').getroot()
    require(module.attrib['type'] == 'APP' and module.attrib['dir'] == worktree + '/app', 'Not final app module')
    require(variant.attrib['name'] == 'uiQa' and variant.attrib['shrinking'] == 'true', 'Not final shrunk QA variant')
    require(variant.find('artifact').attrib['type'] == 'MAIN' and
            variant.find('artifact').attrib['applicationId'] == 'app.smallthingz.control.uiqa.cloud', 'Wrong final application model')
    helper_path = Path('/workspace/control/scripts/qa_shared_abi.py')
    module_spec = importlib.util.spec_from_file_location('qa_shared_abi', helper_path)
    q = importlib.util.module_from_spec(module_spec)
    sys.modules[module_spec.name] = q
    module_spec.loader.exec_module(q)
    runtime = q.runtime_model(CAPTURE)
    libraries = {row.attrib['name']: row.attrib for row in ET.parse(CAPTURE / 'uiQa-artifact-libraries.xml').getroot()}
    package = ET.parse(CAPTURE / 'uiQa-artifact-dependencies.xml').getroot().find('package')
    package_names = {row.attrib['name'] for row in package}
    require(len(package_names) == proof['runtime_dependency_name_count'], 'Captured package dependency count mismatch')
    request_path = HERE / 'typed/final-shared-jar-request.json'
    expected = {row['cloud_original_path']: row for row in json.loads(request_path.read_text())['expected_original_shared_jars']}
    rows = proof['shared_jars']
    require(len(rows) == len(expected) and {row['expected_cloud_original_path'] for row in rows} == expected.keys(), 'Unexpected/missing requested shared jar')
    runtime_jars, checked = {}, []
    for row in rows:
        original = expected[row['expected_cloud_original_path']]
        jar, name = row['final_runtime_jar_path'], row['library_name']
        require(row['actual_sha256'] == row['expected_sha256'] == original['sha256'] == review.sha(original['cloud_original_path']), 'Actual final jar differs from original')
        require(name in package_names and jar in runtime.get(name, []), 'Jar is not a final resolved package root')
        require(libraries[name]['jars'] == row['library_xml_jars_attribute'] and libraries[name]['resolved'] == row['library_resolved'], 'Library attributes differ from capture')
        require(row['jar_unchanged_after_hash'] is True and row['member_of_final_package_dependency_model'] is True, 'Unstable/non-runtime capture')
        require(row['requested_types_present'] == {name: True for name in original['provides_types']}, 'Captured requested type set differs')
        with zipfile.ZipFile(original['cloud_original_path']) as archive:
            require(all(name[1:-1] + '.class' in archive.namelist() for name in original['provides_types']), 'Original jar lacks a captured type')
        require(Path(original['cloud_original_path']).stat().st_size == row['bytes'], 'Original/captured jar size mismatch')
        require(jar not in runtime_jars, 'Duplicate captured jar')
        runtime_jars[jar] = row['actual_sha256']
        checked.append(dict(library=name, original_path=original['cloud_original_path'], final_runtime_path=jar,
                            sha256=row['actual_sha256'], requested_types=len(original['provides_types'])))
    snapshot = json.loads((EVIDENCE / 'snapshot.json').read_text())
    provenance = json.loads((EVIDENCE / 'provenance.json').read_text())
    require(snapshot['source_commit'] == provenance['commit'] == SOURCE and snapshot['source_worktree'] == worktree, 'Mapping/model source provenance differs')
    require(provenance['source_hash_receipt_sha256'] == SOURCE_HASHES == review.sha(EVIDENCE / 'source-hashes.json'), 'Final source hash receipt differs')
    mapping = snapshot['manifest']['mapping.txt.gz']
    require(mapping['original_path'] == worktree + '/app/build/outputs/mapping/uiQa/mapping.txt', 'Wrong mapping capture')
    require(mapping['sha256'] == review.sha(EVIDENCE / 'mapping.txt.gz'), 'Compressed final mapping changed')
    with gzip.open(EVIDENCE / 'mapping.txt.gz', 'rb') as stream:
        require(hashlib.sha256(stream.read()).hexdigest() == mapping['original_sha256'], 'Original final mapping changed')
    result = dict(schema=1, capture_receipt=pin(proof_path), transfer_receipt=pin(CAPTURE / 'transfer-receipt.json'),
                  source_commit=SOURCE, source_worktree=worktree, source_hashes_sha256=SOURCE_HASHES,
                  mapping_sha256=mapping['original_sha256'], models=models, runtime_jars=runtime_jars,
                  checked_jars=checked, final_package_dependencies=len(package_names),
                  final_runtime_libraries_with_jars=len(runtime), final_runtime_jar_paths=len({jar for jars in runtime.values() for jar in jars}),
                  build_source_binding=dict(snapshot=pin(EVIDENCE / 'snapshot.json'), provenance=pin(EVIDENCE / 'provenance.json')),
                  derivation='Schema adapter from actual final RD capture; captured actual_sha256 values, never expected/cloud hashes, populate runtime_jars. Mapping association is via the same source commit/worktree and earlier immutable completed-QA snapshot.',
                  observation_boundary='This adapter verifies the supplied new capture, XML, retained original jars and bound provenance. Capture authorship is recorded in the input packet; this adapter performs no RD observations.',
                  source_bindings={str(path): review.sha(path) for path in (Path(__file__).resolve(), helper_path, request_path)})
    output.write_text(json.dumps(result, indent=2) + '\n')
    print(json.dumps(dict(adapter=pin(output), matched_jars=len(checked),
                         runtime_libraries_with_jars=len(runtime), runtime_jar_paths=result['final_runtime_jar_paths'],
                         exact_model_files=len(models), source_commit=SOURCE), indent=2))


if __name__ == '__main__':
    main()
