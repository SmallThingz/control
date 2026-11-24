#!/usr/bin/env python3
"""Verify actual e4 recovery1 raw capture and derive explicitly bound metadata adapters."""
from datetime import datetime, timezone
import copy
import gzip
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as ET

import prepare as p

RAW = Path('/workspace/control/.tmp/control-final-e4/build-evidence')
ROOT = RAW.parent
OUT = ROOT / 'proof-input-adapter-f23305fa'
HERE = Path(__file__).resolve().parent


def require(ok, message):
    if not ok:
        raise ValueError(message)


def verify_inventory(repository, commit, inventory):
    keys = list(inventory)
    require(all('\n' not in name and not Path(name).is_absolute() and '..' not in Path(name).parts for name in keys), 'Unsafe source name')
    result = subprocess.run(['git', '-C', str(repository), 'cat-file', '--batch'],
                            input=''.join(commit + ':' + name + '\n' for name in keys).encode(), capture_output=True, check=True)
    data, offset, checked = result.stdout, 0, []
    for name in keys:
        end = data.index(b'\n', offset)
        header = data[offset:end].decode().split()
        require(len(header) == 3 and header[1] == 'blob', 'Missing source blob: ' + name)
        size = int(header[2]);start = end + 1
        value = hashlib.sha256(data[start:start + size]).hexdigest()
        require(value == inventory[name], 'Captured source differs from Git freeze: ' + name)
        require(data[start + size:start + size + 1] == b'\n', 'Git batch framing')
        offset = start + size + 1
        checked.append(dict(path=name, git_blob=header[0], sha256=value))
    require(offset == len(data), 'Git batch trailing bytes')
    return checked


def main():
    require(not OUT.exists(), 'Never overwrite a prior normalization attempt')
    p.audit_history()
    require(p.sha(ROOT / 'packet-transfer.tar.gz') == '53ed4f71796aced8deda05cdf04354043ef17e85b8086730a551eafb3e8b0441', 'Transport archive changed')
    require(p.sha(RAW / 'snapshot.json') == '5627261c99cda771e8bc0f653a6f4e1a1be8fab6c8493ac69fc4aaa36a51e6d5', 'Raw snapshot changed')
    require(p.sha(RAW / 'transfer-manifest.json') == 'aec7ec76988365d0120f62453cf53bb3b5f82828e67401d2d43d7769b739c69d', 'Raw transfer manifest changed')
    raw_snapshot, transfer = p.read(RAW / 'snapshot.json'), p.read(RAW / 'transfer-manifest.json')
    raw_files = {str(x.relative_to(RAW)) for x in RAW.rglob('*') if x.is_file()}
    require(raw_files == set(transfer['files']) | {'transfer-manifest.json'}, 'Unexpected raw member set')
    for name, row in transfer['files'].items():
        p.verify_file(dict(path=str(RAW / name), sha256=row['sha256'], bytes=row['bytes']))
    require(set(raw_snapshot['manifest']) == raw_files - {'snapshot.json', 'transfer-manifest.json'}, 'Snapshot manifest differs')
    for name, row in raw_snapshot['manifest'].items():
        p.verify_file(dict(path=str(RAW / name), sha256=row['sha256'], bytes=row['bytes']))
        require(row['unchanged_during_capture'] is True, 'Unstable capture: ' + name)
    require(raw_snapshot['blockers'] == [] and raw_snapshot['source_unchanged'] is True, 'Raw capture has blocker')
    proof = p.read(RAW / 'resolved-model/final-shared-jar-proof.json')
    model_transfer = p.read(RAW / 'resolved-model/transfer-receipt.json')
    require(proof['blockers'] == [], 'Raw dependency capture has blocker')
    for receipt in (raw_snapshot, transfer, proof, model_transfer):
        require(receipt['source_commit'] == p.SOURCE and receipt['library_commit'] == p.LIBRARY and receipt['R'] == p.RD, 'Raw identity mismatch')
        require(receipt['run_binding'] == raw_snapshot['run_binding'], 'Cross-run raw receipt')
    run = raw_snapshot['run_binding']
    require(run['run_directory'] == p.RD_PACKET, 'Wrong run directory')
    for name, field in [('qa-result.json', 'completed_qa_result_sha256'), ('source-hashes.json', 'source_before_sha256'),
                        ('source-hashes-end.json', 'source_after_sha256'), ('native-ui-source.json', 'source_pin_sha256')]:
        require(p.sha(RAW / name) == run[field], 'Run binding differs: ' + name)
    require(run['source_pin_sha256'] == p.PIN, 'Wrong final source pin')
    before, after = p.read(RAW / 'source-hashes.json'), p.read(RAW / 'source-hashes-end.json')
    require(before == after and p.sha(RAW / 'source-hashes.json') == p.sha(RAW / 'source-hashes-end.json'), 'Source changed')
    sources = verify_inventory(p.ROOT, p.SOURCE, before)
    library = p.read(RAW / 'library-source-hashes.json')
    require(library == p.read(RAW / 'native-ui-source.json')['files'], 'Library inventory differs from pin')
    library_sources = verify_inventory(Path('/workspace/kotlin-ui'), p.LIBRARY, library)
    require(p.sha(RAW / 'qa-app-proguard-rules.pro') == before['app/qa-app-proguard-rules.pro'], 'Source keep differs')
    provenance, terminal, qa = (p.read(RAW / name) for name in ('provenance.json', 'terminal.json', 'qa-result.json'))
    require(terminal['exit_code'] == 0 and terminal['source_unchanged'] is True, 'Terminal build failed/changed')
    require(qa['exit_code'] == 0 and qa['finished'] and qa['cwd'] == p.RD and qa in provenance['results'], 'QA result not bound to completed build')
    require(provenance['source_commit'] == qa['source_commit'] == terminal['source_commit'] == p.SOURCE
            and provenance['library_commit'] == qa['library_commit'] == terminal['library_commit'] == p.LIBRARY, 'Build identity differs')
    for result in provenance['results']:
        name = 'logs/' + result['name'] + '.log.gz'
        row = raw_snapshot['manifest'][name]
        data = gzip.decompress((RAW / name).read_bytes())
        require(row['original_path'] == result['log'] and len(data) == row['original_bytes']
                and hashlib.sha256(data).hexdigest() == row['original_sha256'] == result['log_sha256'],
                'Captured compressed log does not match actual build result: ' + name)
    require(raw_snapshot['unsigned_qa']['sha256'] == p.sha(ROOT / 'control-uiqa-unsigned.apk'), 'Raw capture not paired with transferred unsigned APK')
    signing = p.read(ROOT / 'signing-receipt.json')
    require(signing['signed_sha256'] == p.sha(ROOT / 'control-uiqa.apk') == 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e', 'Signed APK changed')
    require(signing['unsigned_sha256'] == raw_snapshot['unsigned_qa']['sha256'] and signing['unsigned_payload_entries_unchanged'] is True, 'Wrong signed/unsigned pairing')
    require(signing['certificate_sha256'] == '52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654', 'Wrong QA certificate')
    require(p.read(ROOT / 'signing-exit.json')['exit_code'] == 0 and p.read(ROOT / 'app-audit-exit.json')['exit_code'] == 0, 'Public sign/audit failed')
    tool = p.read(RAW / 'r8-tool.json')
    require(tool['builder_jar']['sha256'] == '9345243b3461be7aa4778d064689f279d7ec3133d79c98820e6516a4571a099b', 'Unqualified mapping compiler')
    # Independently resolve all captured external runtime roots; no cache scan.
    module = importlib.util.spec_from_file_location('qa_shared_abi_actual_packet', p.ROOT / 'scripts/qa_shared_abi.py')
    q = importlib.util.module_from_spec(module);sys.modules[module.name] = q;module.loader.exec_module(q)
    resolved = q.runtime_model(RAW / 'resolved-model')
    libs = {x.attrib['name']: x.attrib for x in ET.parse(RAW / 'resolved-model/uiQa-artifact-libraries.xml').getroot()}
    expected = {(name, path) for name, paths in resolved.items() for path in paths}
    observed = set()
    for row in proof['runtime_jars']:
        key = (row['library_name'], row['final_runtime_jar_path']);require(key not in observed, 'Duplicate captured runtime JAR');observed.add(key)
        require(row['member_of_final_package_dependency_model'] is True and row['jar_unchanged_after_hash'] is True, 'Unstable/nonruntime JAR')
        require(row['stability']['before'] == row['stability']['after'] and row['stability']['unchanged_during_capture'] is True, 'JAR capture changed')
        require(row['actual_sha256'] == row['stability']['sha256'] and row['bytes'] == row['stability']['bytes'], 'Actual JAR hash differs from capture')
        require(libs[row['library_name']]['jars'] == row['library_xml_jars_attribute'] and libs[row['library_name']]['resolved'] == row['library_resolved'], 'Resolved JAR attributes changed')
    require(expected == observed, 'Missing/extra actual resolved runtime JAR')
    native = proof['native_ui_project_runtime'];native_row = native['observed_runtime_jar']
    require(native['library_commit'] == p.LIBRARY and native['source_pin_sha256'] == p.PIN, 'NativeUI runtime wrong freeze')
    require(native_row['unchanged_during_capture'] is True and native_row['before'] == native_row['after'], 'Unstable NativeUI runtime')
    retained_native = p.ROOT / '.tmp/control-final-107/build-evidence/native-ui-release-runtime.jar'
    require(native['retained_payload']['sha256'] == native_row['sha256'] and native['retained_payload']['bytes'] == native_row['bytes'], 'Raw retained/native capture differs')
    require(native['retained_payload']['unchanged_during_capture'] is True and native['retained_payload']['before'] == native['retained_payload']['after'], 'Retained native capture changed')
    p.verify_file(dict(path=str(retained_native), sha256=native_row['sha256'], bytes=native_row['bytes']))
    package = ET.parse(RAW / 'resolved-model/uiQa-artifact-dependencies.xml').getroot().find('package')
    for membership in native['model_membership']:
        require(membership['library_name'] in package.attrib['roots'].split(',')
                and membership['attributes'] == libs[membership['library_name']], 'NativeUI project root mismatch')
    # All checks above precede adapter output creation. Raw files stay immutable.
    OUT.mkdir()
    derivation = dict(raw_snapshot=p.pin(RAW / 'snapshot.json'), raw_manifest=p.pin(RAW / 'transfer-manifest.json'),
                      transport=p.pin(ROOT / 'abi-owned-transfer/transfer-verification.json'),
                      normalizer=p.pin(__file__), created_utc=datetime.now(timezone.utc).isoformat(),
                      description='Explicit schema adapter of actual captured values; raw names, hashes, signing-pending and acceptance flags remain unchanged.')
    linked = {}
    def link(name, source):
        target = OUT / name;target.parent.mkdir(parents=True, exist_ok=True);os.link(source, target)
        linked[name] = dict(raw=p.pin(source), adapter=p.pin(target), method='hardlink, exact bytes; no mutation permitted')
    for name, source in [('mapping.txt.gz', RAW / 'mapping.txt.gz'), ('configuration.txt.gz', RAW / 'configuration.txt.gz'),
                         ('source-before.json', RAW / 'source-hashes.json'), ('source-hashes.json', RAW / 'source-hashes-end.json'),
                         ('source.json', RAW / 'native-ui-source.json'),
                         ('resolved-model/final-shared-jar-proof.json', RAW / 'resolved-model/final-shared-jar-proof.json'),
                         ('resolved-model/transfer-receipt.json', RAW / 'resolved-model/transfer-receipt.json')]:
        link(name, source)
    for name in p.MODEL_NAMES:link('resolved-model/' + name, RAW / 'resolved-model' / name)
    normalized_provenance = copy.deepcopy(provenance)
    normalized_provenance.update(commit=provenance['source_commit'], source_worktree=provenance['R'],
                                 rd_evidence_packet=run['run_directory'], build_finished=bool(provenance['finished']),
                                 build_exit_code=terminal['exit_code'], build_arguments=qa['argv'],
                                 source_before_sha256=run['source_before_sha256'],
                                 source_hash_receipt_sha256=run['source_after_sha256'],
                                 adapter_provenance={**derivation, 'raw_provenance': p.pin(RAW / 'provenance.json'),
                                                     'raw_terminal': p.pin(RAW / 'terminal.json'), 'raw_qa_result': p.pin(RAW / 'qa-result.json')})
    snapshot = copy.deepcopy(raw_snapshot)
    snapshot['adapter_provenance'] = derivation
    for name in ('mapping.txt.gz', 'configuration.txt.gz'):
        snapshot['manifest'][name]['source_unchanged_after_copy'] = raw_snapshot['manifest'][name]['unchanged_during_capture']
        require(snapshot['manifest'][name]['original_sha256'] == run['mapping_sha256' if name.startswith('mapping') else 'configuration_sha256'], 'Map/config association mismatch')
    signed = dict(signed_apk_sha256=signing['signed_sha256'], verified=True,
                  certificate_sha256=signing['certificate_sha256'],
                  adapter_provenance={**derivation, 'raw_signing_receipt':p.pin(ROOT / 'signing-receipt.json'),
                                      'raw_signer_verification':p.pin(ROOT / 'signer-verification.txt'),
                                      'raw_signing_exit':p.pin(ROOT / 'signing-exit.json'), 'raw_app_audit':p.pin(ROOT / 'app-audit.json')},
                  verification_scope='Root captured signer verification, checked exit0 and public certificate; no new signer tool invocation by this adapter.')
    for name, data in [('provenance.json', normalized_provenance), ('snapshot.json', snapshot), ('signing.json', signed)]:
        p.write_new(OUT / name, json.dumps(data, indent=2) + '\n')
    packet = dict(schema=1, **p.IDENTITY, new_candidate_acceptance=False, final_campaign_acceptance=False,
                  actual=dict(signed_apk=p.pin(ROOT / 'control-uiqa.apk'), evidence_directory=str(OUT),
                              files={name:p.pin(OUT / name) for name in p.FILES}), adapter_provenance=derivation)
    p.write_new(OUT / 'packet.json', json.dumps(packet, indent=2) + '\n')
    p.validate_packet(packet)
    report = dict(**derivation, status='ACTUAL_PACKET_VERIFIED_AND_ADAPTED_NOT_ACCEPTED', raw_files_verified=len(raw_files),
                  snapshot_members_verified=len(raw_snapshot['manifest']), raw_source_files_verified_against_git=len(sources),
                  raw_library_files_verified_against_git=len(library_sources), source_details=sources, library_source_details=library_sources,
                  resolved_external_runtime_jars_verified=len(observed), native_ui_runtime=p.pin(retained_native), native_ui_actual_capture=native,
                  native_ui_reuse='Actual e4 runtime capture hash/size independently matches retained original bytes; no old app acceptance inherited',
                  links=linked, packet=p.pin(OUT / 'packet.json'), new_candidate_acceptance=False, final_campaign_acceptance=False,
                  limits=['All 48 external runtime hashes are capture observations; eight original matches are independently verified by the next historical dependency gate.',
                          'Project runtime membership and source pin are checked without inventing a jars attribute in the original model.'])
    p.write_new(OUT / 'normalization-verification.json', json.dumps(report, indent=2) + '\n')
    print(json.dumps({k:report[k] for k in ('status','raw_files_verified','raw_source_files_verified_against_git','raw_library_files_verified_against_git','resolved_external_runtime_jars_verified','packet')},indent=2))


if __name__ == '__main__':
    main()
