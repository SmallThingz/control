#!/usr/bin/env python3
"""Add the campaign binder's four flat keys to the immutable accepted proof."""
import ast
import argparse
from candidate_inputs import SOURCE, APK, OBSERVER, BASELINE
import copy
from datetime import datetime, timezone
import gzip
import importlib.util
import json
from pathlib import Path
import sys

import assemble_acceptance as a

HERE = Path(__file__).resolve().parent
parser = argparse.ArgumentParser()
parser.add_argument('--accepted-sha256', required=True)
ACCEPTED_SHA = parser.parse_args().accepted_sha256
ORIGINAL = HERE / 'final-semantic/accepted.json'
BINDER = Path('/workspace/control/docs/qa/20261124-control-app/performance/campaign2-binding/bind.py')


def main():
    output = HERE / 'final-semantic/binder-compatible.json'
    validation_path = HERE / 'final-semantic/binder-adapter-validation.json'
    output.unlink(missing_ok=True)
    validation_path.unlink(missing_ok=True)
    for path in (ORIGINAL,):
        a.require(a.review.sha(path) == ACCEPTED_SHA, 'Fresh accepted receipt hash differs')
    accepted = json.loads(ORIGINAL.read_text())
    a.require(accepted['source_commit'] == SOURCE and accepted['apps']['candidate']['sha256'] == APK, 'Wrong new candidate acceptance')
    a.require(accepted['observer']['sha256'] == OBSERVER and accepted['apps']['baseline']['sha256'] == BASELINE, 'Wrong frozen accepted pairing')
    a.require(accepted['offline_artifact_identity_accepted'] is True and accepted['remaining'] == []
              and accepted['final_campaign_acceptance'] is False, 'Wrong accepted proof status/scope')
    for spec in accepted['inputs'].values():
        a.verify(spec)
    for path, digest in accepted['source_bindings'].items():
        a.verify(dict(path=path, sha256=digest))
    for spec in [accepted['observer'], *accepted['apps'].values()]:
        a.verify(spec)
        a.require(Path(spec['path']).stat().st_size == spec['bytes'], 'Bound APK size changed')
    base = json.loads(Path(accepted['inputs']['base_review']['path']).read_text())
    for spec in base['artifacts'].values():
        a.verify(spec)
    a.require(base['offline_checks_passed'] and base['errors'] == [], 'Base review failed')
    with gzip.open(accepted['inputs']['typed_review']['path'], 'rt') as stream:
        typed = json.load(stream)
    combined = json.loads(Path(accepted['inputs']['combined_identity']['path']).read_text())
    a.require(combined['combined_identity_supported'] and not combined['errors'], 'Combined proof failed')
    a.require(combined['inputs']['typed_review'] == accepted['inputs']['typed_review'], 'Combined/typed pairing changed')
    for label in ('baseline', 'candidate'):
        summary = accepted['identity'][label]
        a.require(summary == combined['summaries'][label], 'Accepted identity count differs from proof')
        a.require(summary['reference_records'] == accepted['counts']['original_methods'] + accepted['counts']['original_fields']
                  == len(base['original_members']) == typed['summaries'][label]['references'], 'Count mismatch')
        a.require(summary['explicit_typed_inverse'] == typed['summaries'][label]['proven']
                  and summary['explicit_typed_inverse'] + summary['omitted_combined'] == summary['reference_records'], 'Incomplete identity coverage')
        a.require(typed['summaries'][label]['inverse_collisions'] == 0 and typed['summaries'][label]['other_gaps'] == 0, 'Inverse mismatch')
        rows = combined['evidence'][label]
        a.require(len(rows) == summary['omitted_combined'] and all(row['combined_identity_supported']
                  and all(row['conditions'].values()) and row['fallback_used_as_proof'] is False for row in rows), 'Omitted-entry proof mismatch')
        link_spec = a.verify(base['groups'][label]['link_receipt'])
        link = json.loads(Path(link_spec['path']).read_text())
        a.require(link['passed'] and link['app_sha256'] == accepted['apps'][label]['sha256']
                  and link['test_sha256'] == accepted['observer']['sha256']
                  and all(link[k] == [] for k in ('missing_types', 'missing_methods', 'missing_fields')), 'Linkage pairing changed')
    dependencies = json.loads(Path(accepted['inputs']['dependency_adapter']['path']).read_text())
    a.require(a.dependency_evidence(dependencies, base) == accepted['final_dependencies'], 'Actual final dependency evidence changed')
    result = copy.deepcopy(accepted)
    result.update(test_sha256=accepted['observer']['sha256'],
                  baseline_sha256=accepted['apps']['baseline']['sha256'],
                  candidate_sha256=accepted['apps']['candidate']['sha256'],
                  mapping_identity_and_original_member_signatures=True)
    result['binder_adapter'] = dict(
        derived_from=a.pin(ORIGINAL), candidate_input_packet=a.pin(Path('/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/common-v8-e4c20fb-proof/attempt-f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e/packet.json')),
        transformation='Four flat binder fields added from verified accepted artifact identities. Existing evidence, limits and flags preserved verbatim.',
        claim_scope='Same accepted offline symbol/declaration identity scope; no runtime, campaign or capture approval.',
        script=a.pin(Path(__file__).resolve()), binder_source=a.pin(BINDER))
    output.write_text(json.dumps(result, indent=2) + '\n')

    # Use the actual binder's strict JSON reader and original AST predicate;
    # do not run bind(), generate campaign outputs, or duplicate its condition.
    sys.path.insert(0, str(BINDER.parent))
    spec = importlib.util.spec_from_file_location('reviewed_campaign_binder', BINDER)
    binder = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(binder)
    parsed = binder.read(output)
    message = 'original-symbol review must cover both exact app/observer pairings'
    matches = [node for node in ast.walk(ast.parse(BINDER.read_text()))
               if isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and node.func.id == 'require'
               and len(node.args) == 2 and isinstance(node.args[1], ast.Constant) and node.args[1].value == message]
    a.require(len(matches) == 1, 'Cannot uniquely locate actual binder symbol predicate')
    expression = compile(ast.Expression(matches[0].args[0]), str(BINDER), 'eval')
    context = dict(observer={'apk': {'sha256': accepted['observer']['sha256']}},
                   builds={label: {'controlqa_app_sha256': accepted['apps'][label]['sha256']} for label in ('baseline', 'candidate')})
    def predicate(symbols):
        return eval(expression, {'__builtins__': {}}, dict(context, symbols=symbols))
    binder.require(predicate(parsed), message)
    negatives = {}
    for key in ('test_sha256', 'baseline_sha256', 'candidate_sha256', 'mapping_identity_and_original_member_signatures'):
        changed = copy.deepcopy(parsed)
        changed[key] = False if key == 'mapping_identity_and_original_member_signatures' else '0' * 64
        negatives[key] = predicate(changed) is False
    a.require(all(negatives.values()), 'Actual binder predicate accepted negative control')
    a.require(a.review.sha(ORIGINAL) == ACCEPTED_SHA, 'Original receipt changed')
    validation = dict(created_utc=datetime.now(timezone.utc).isoformat(), exit_code=0,
                      original_receipt=a.pin(ORIGINAL), candidate_input_packet=a.pin(Path('/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/common-v8-e4c20fb-proof/attempt-f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e/packet.json')), adapter=a.pin(output),
                      actual_artifact_sha256={key: parsed[key] for key in ('test_sha256', 'baseline_sha256', 'candidate_sha256')},
                      source_bindings={str(path): a.review.sha(path) for path in (Path(__file__).resolve(), BINDER, Path(a.__file__).resolve())},
                      actual_binder_validation=dict(reader='bind.read', predicate_source_line=matches[0].lineno,
                                                    positive_passed=True, negative_controls_rejected=negatives,
                                                    full_campaign_binder_invoked=False, campaign_outputs_written=False),
                      retained_identity=parsed['identity'], retained_proof_references=parsed['inputs'],
                      final_campaign_acceptance=False,
                      invocation=[sys.executable, '-B', str(Path(__file__).resolve())])
    validation_path.write_text(json.dumps(validation, indent=2) + '\n')
    print(json.dumps(dict(adapter=a.pin(output), validation=a.pin(validation_path),
                         flat_fields={key: parsed[key] for key in ('test_sha256', 'baseline_sha256', 'candidate_sha256', 'mapping_identity_and_original_member_signatures')},
                         actual_binder_predicate_passed=True, negative_controls_rejected=len(negatives), original_preserved=True), indent=2))


if __name__ == '__main__':
    main()
