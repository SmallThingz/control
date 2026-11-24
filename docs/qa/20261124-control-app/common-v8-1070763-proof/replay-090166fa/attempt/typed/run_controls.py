#!/usr/bin/env python3
"""Exercise the actual matching Retracer's typed and fallback behavior."""
import argparse
import json
from pathlib import Path

import typed_review as t
from test_typed_review import MAPPING


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--output', required=True)
    args = parser.parse_args()
    out = Path(args.output).resolve()
    out.mkdir(parents=True, exist_ok=True)
    result_path = out / 'validation.json'
    result_path.unlink(missing_ok=True)
    if t.base.sha(t.JAR) != t.JAR_SHA:
        raise ValueError('Changed matching R8 binary')
    queries = [
        ('field_known', 'fields', 'La;', 'x', 'I'),
        ('field_wrong_type', 'fields', 'La;', 'x', 'J'),
        ('method_known', 'methods', 'La;', 'b', '(I)I'),
        ('method_wrong_type', 'methods', 'La;', 'b', '(J)I'),
        ('inline_outer', 'methods', 'La;', 'c', '(I)I'),
        ('residual_changed', 'methods', 'La;', 'd', '(J)I'),
        ('residual_original_wrong', 'methods', 'La;', 'd', '(I)I'),
        ('missing_method', 'methods', 'La;', 'neverExisted', '(J)I'),
        ('missing_field', 'fields', 'La;', 'neverExisted', 'J'),
        ('overload_int', 'methods', 'La;', 'e', '(I)I'),
        ('overload_long', 'methods', 'La;', 'e', '(J)I'),
        ('moved_member', 'methods', 'Lo;', 'z', '(I)I'),
    ]
    mapping, query_path = out / 'mapping.txt', out / 'queries.tsv'
    mapping.write_text(MAPPING)
    query_path.write_text('\n'.join('\t'.join(x) for x in queries) + '\n')
    invocations = []
    results = t.run_typed(mapping, query_path, out / 'results.jsonl', invocations)
    positive = {'field_known': ('field', 'I'), 'method_known': ('original', '(I)I'),
                'inline_outer': ('outer', '(I)I'), 'residual_changed': ('changed', '(I)I'),
                'overload_int': ('overloaded', '(I)I'), 'overload_long': ('overloaded', '(J)I'),
                'moved_member': ('moved', '(I)I')}
    negative = {'field_wrong_type': True, 'method_wrong_type': False,
                'residual_original_wrong': False, 'missing_method': False, 'missing_field': True}
    for key, (name, desc) in positive.items():
        value = results[key]
        expected = dict(unknown=False, holder='Lsample/A;', name=name, descriptor=desc)
        if value['ambiguous'] or value['empty'] or value['candidates'] != [expected]:
            raise ValueError('Positive typed control failed: ' + key)
    for key, unknown in negative.items():
        value = results[key]
        if not value['empty'] or len(value['candidates']) != 1 or value['candidates'][0]['unknown'] != unknown:
            raise ValueError('Fallback behavior control failed: ' + key)
    if set(results) != set(positive) | set(negative):
        raise ValueError('Control coverage mismatch')
    receipt = dict(tests=len(queries), positive=len(positive), negative=len(negative), failures=0,
                   passed=True, invocation=invocations, observations=results,
                   conclusion='A method reference may be isKnown while its lookup result isEmpty, even for a nonexistent method. Neither known/name echo nor unknown field fallback proves identity.',
                   bindings={str(p): t.base.sha(p) for p in [Path(__file__), t.HERE / 'test_typed_review.py',
                             t.HERE / 'typed_review.py', t.HERE / 'TypedRetrace.java', t.JAR, mapping, query_path, out / 'results.jsonl']},
                   compiled_reader={str(p): t.base.sha(p) for p in sorted((t.HERE / 'classes').glob('*.class'))})
    result_path.write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({k: receipt[k] for k in ['tests', 'positive', 'negative', 'failures', 'passed']}))


if __name__ == '__main__':
    main()
