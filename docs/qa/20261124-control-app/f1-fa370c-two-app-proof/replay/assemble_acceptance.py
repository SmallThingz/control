#!/usr/bin/env python3
"""Join fresh final artifact checks with captured final resolved dependencies.

Without --dependencies, emit a pending receipt and exit 2. With it, recompute
actual model membership via the production runtime_model, match all reviewed
original jar hashes, and accept only this offline artifact identity scope.
"""
import argparse
from datetime import datetime, timezone
import gzip
import hashlib
import importlib.util
import json
from pathlib import Path
import sys

import review
from candidate_inputs import SOURCE, LIBRARY, OBSERVER, BASELINE, APK, SOURCE_HASHES, EVIDENCE


def pin(path):
    path = Path(path).resolve()
    return dict(path=str(path), sha256=review.sha(path))


def verify(spec):
    if review.sha(spec['path']) != spec['sha256']:
        raise ValueError('Changed bound evidence: ' + spec['path'])
    return spec


def require(condition, message):
    if not condition:
        raise ValueError(message)


def dependency_evidence(spec, base):
    # This normalized adapter must retain the actual capture receipt binding.
    # No dependency hash is inferred from the reference inventory.
    verify(spec['capture_receipt'])
    require(spec['source_commit'] == SOURCE, 'Wrong final dependency source')
    require(spec['source_worktree'] == '/mnt/downloads/dev/ai/control/.worktree/f1-icon-density-qa-rd', 'Wrong final model checkout')
    require(spec['source_hashes_sha256'] == SOURCE_HASHES, 'Wrong final source hash receipt')
    with gzip.open(base['artifacts']['candidate.mapping']['path'], 'rb') as stream:
        require(hashlib.sha256(stream.read()).hexdigest() == spec['mapping_sha256'], 'Dependency capture not paired with final mapping')
    model_names = ('uiQa-artifact-libraries.xml', 'uiQa-artifact-dependencies.xml')
    directories = set()
    for name in model_names:
        model = verify(spec['models'][name])
        path = Path(model['path'])
        require(path.name == name, 'Model basename differs')
        expected = spec['source_worktree'] + '/app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel/' + name
        require(model['rd_path'] == expected, 'Not the final app resolved model')
        directories.add(path.parent)
    require(len(directories) == 1, 'Model files must share one captured directory')
    helper = base['artifacts']['helper']['path']
    module = importlib.util.spec_from_file_location('qa_shared_abi', helper)
    q = importlib.util.module_from_spec(module)
    sys.modules[module.name] = q
    module.loader.exec_module(q)
    resolved = q.runtime_model(next(iter(directories)))
    runtime_paths = {p for paths in resolved.values() for p in paths}
    rows = []
    for jar in base['shared_jars']:
        require(review.sha(jar['baseline_path']) == jar['sha256'], 'Original jar changed')
        matches = sorted(path for path, digest in spec['runtime_jars'].items()
                         if path in runtime_paths and digest == jar['sha256'])
        require(bool(matches), 'Final resolved runtime lacks matching original jar: ' + jar['baseline_path'])
        rows.append(dict(original_path=jar['baseline_path'], sha256=jar['sha256'],
                         final_runtime_paths=matches, provided_types=jar['provided_review_types']))
    return dict(verified=True, runtime_libraries=len(resolved), runtime_jar_paths=len(runtime_paths),
                matched_shared_jars=len(rows), jars=rows, source_commit=SOURCE,
                capture_receipt=spec['capture_receipt'], models=spec['models'],
                method='Production qa_shared_abi.runtime_model selects resolved package roots; captured final jar digests match real local originals.')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base-review', required=True)
    parser.add_argument('--typed-directory', required=True)
    parser.add_argument('--observer-sha256', required=True)
    parser.add_argument('--dependencies')
    parser.add_argument('--output', required=True)
    args = parser.parse_args()
    output = Path(args.output).resolve()
    output.unlink(missing_ok=True)
    typed_dir = Path(args.typed_directory)
    base = json.loads(Path(args.base_review).read_text())
    combined_path = typed_dir / 'combined-identity.json'
    combined = json.loads(combined_path.read_text())
    with gzip.open(typed_dir / 'typed-review.json.gz', 'rt') as stream:
        typed = json.load(stream)
    controls_path = typed_dir / 'controls/validation.json'
    controls = json.loads(controls_path.read_text())
    require(base['offline_checks_passed'] and not base['errors'], 'Base artifact review failed')
    require(base['stage'] == 'final_artifacts', 'Not a final artifact binding')
    require(base['groups']['candidate']['source_revision'] == SOURCE, 'Wrong final app source')
    require(base['groups']['candidate']['library_revision'] == LIBRARY, 'Wrong final library source')
    require(args.observer_sha256 == OBSERVER, 'Wrong frozen observer selection')
    require(base['artifacts']['baseline.apk']['sha256'] == BASELINE, 'Wrong frozen baseline')
    require(base['groups']['candidate']['compiled_keep_section_exact'] is True, 'Final compiled keep mismatch')
    require(base['artifacts']['candidate.apk']['sha256'] == APK, 'Stale/non-final candidate APK')
    require(base['artifacts']['observer.apk']['sha256'] == args.observer_sha256, 'Wrong selected observer')
    allowed_gap = 'baseline: compiled app R8 configuration unavailable; source keep hash is not proof of compiled inclusion'
    require(base['blockers'] in ([], [allowed_gap]), 'Unresolved artifact blocker beyond historical baseline metadata')
    for artifact in base['artifacts'].values():
        verify(artifact)
    verify(typed['base_review'])
    require(Path(typed['base_review']['path']).resolve() == Path(args.base_review).resolve(), 'Typed review references a different base')
    verify(typed['bindings'])
    require(typed['bindings']['sha256'] == base['bindings_sha256'], 'Base binding changed')
    for path, digest in typed['source_bindings'].items():
        verify(dict(path=path, sha256=digest))
    for path, digest in typed['compiled_reader'].items():
        verify(dict(path=path, sha256=digest))
    verify(combined['inputs']['typed_review'])
    verify(dict(path=str(Path(__file__).parent / 'typed/omission_structure.py'),
                sha256=combined['inputs']['script_sha256']))
    verify(combined['writer_control'])
    require(combined['inputs']['base_review'] == typed['base_review'], 'Combined review references a different base')
    require(combined['combined_identity_supported'] and not combined['errors'], 'Combined identity proof failed')
    require(controls['passed'] and controls['failures'] == 0, 'Typed API controls failed')
    for path, digest in controls['bindings'].items():
        verify(dict(path=path, sha256=digest))
    for label in ('baseline', 'candidate'):
        require(typed['summaries'][label]['inverse_collisions'] == 0, 'Inverse collision')
        require(typed['summaries'][label]['other_gaps'] == 0, 'Typed mismatch')
        require(combined['summaries'][label]['reference_records'] == len(base['original_members']), 'Reference count drift')
        require(all(row['fallback_used_as_proof'] is False for row in combined['evidence'][label]), 'Fallback counted as proof')
        verify(base['groups'][label]['link_receipt'])
        link = json.loads(Path(base['groups'][label]['link_receipt']['path']).read_text())
        require(link['passed'] and link['app_sha256'] == base['artifacts'][label + '.apk']['sha256']
                and link['test_sha256'] == args.observer_sha256, 'Stale linkage receipt')
    require(review.sha(EVIDENCE / 'source-hashes.json') == SOURCE_HASHES, 'Final source snapshot changed')
    dep = dependency_evidence(json.loads(Path(args.dependencies).read_text()), base) if args.dependencies else dict(verified=False)
    accepted = dep['verified']
    inputs = dict(base_review=pin(args.base_review), typed_review=pin(typed_dir / 'typed-review.json.gz'),
                  combined_identity=pin(combined_path), controls=pin(controls_path),
                  final_build_provenance=pin(EVIDENCE / 'provenance.json'),
                  final_build_source_hashes=pin(EVIDENCE / 'source-hashes.json'))
    if args.dependencies:
        inputs['dependency_adapter'] = pin(args.dependencies)
    for name in ('proof-input-binding.json', 'proof-tool-path-adapter.json', 'candidate_inputs.py'):
        inputs['usb_' + name] = pin(Path(__file__).resolve().parent / name)
    report = dict(schema=1, created_utc=datetime.now(timezone.utc).isoformat(),
                  status='accepted_offline_artifact_identity' if accepted else 'pending_final_dependency_binding',
                  offline_artifact_identity_accepted=accepted, final_campaign_acceptance=False,
                  apps={label: base['artifacts'][label + '.apk'] for label in ('baseline', 'candidate')},
                  observer=base['artifacts']['observer.apk'], source_commit=SOURCE, library_commit=LIBRARY, observer_source_commit='adffb568dc02518e9e5538bf7fd04a9063756d4e', observer_library_commit='e17bec64e38a2d4f1758f993dc1199a57b321a1a',
                  counts=base['counts'], identity=combined['summaries'],
                  final_compiled_keep_section_exact=True, final_dependencies=dep,
                  inputs=inputs, source_bindings={str(Path(__file__).resolve()): review.sha(__file__)},
                  historical_gap='Original baseline compiled configuration missing. Combined original-jar / full inverse mapping / actual DEX structural proof resolves member identity without claiming recovered configuration or compiled inclusion.',
                  remaining=[] if accepted else ['Final RD resolved app model XML and captured eight shared-jar hashes'],
                  invocation=[sys.executable, '-B', str(Path(__file__).resolve()), *sys.argv[1:]],
                  limits=['Artifact symbol/declaration identity only; no runtime/workload/performance pass.',
                          'RD host proof only; no app/baseline/native rebuild or device action by this review.',
                          'A new observer needs a separate fresh export/reference, linkage, typed and combined review.'],
                  metadata_note='Legacy base compiled_keep_review_complete remains false because original baseline configuration is not retained. This accepted scope is the explicitly requested combined artifact proof, not compiled-config recovery.')
    output.write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps(dict(status=report['status'], receipt=pin(output), candidate=APK,
                         observer=args.observer_sha256, remaining=report['remaining']), indent=2))
    return 0 if accepted else 2


if __name__ == '__main__':
    raise SystemExit(main())
