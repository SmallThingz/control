#!/usr/bin/env python3
import json
from pathlib import Path
import tempfile
import unittest

import typed_review as t


MAPPING = '''# {"id":"com.android.tools.r8.mapping","version":"2.2"}
sample.A -> a:
    int field -> x
    1:1:int original(int):10:10 -> b
    1:1:int inlined(int):20:20 -> c
    1:1:int outer(int):30 -> c
    2:2:int changed(int):40:40 -> d
      # {"id":"com.android.tools.r8.residualsignature","signature":"(J)I"}
    3:3:int changed(int):41:41 -> d
    4:4:int overloaded(long):50:50 -> e
    5:5:int overloaded(int):51:51 -> e
sample.Other -> o:
    1:1:int sample.A.moved(int):60:60 -> z
'''


class Tests(unittest.TestCase):
    def parse(self, value=MAPPING):
        with tempfile.TemporaryDirectory(dir=t.HERE) as directory:
            p = Path(directory) / 'mapping.txt'
            p.write_text(value)
            return t.parse_mapping(p, {'La;', 'Lsample/A;'})

    def test_direct_inline_frame(self):
        _, _, records, _ = self.parse()
        got = [r for r in records if r['output_name'] == 'c']
        self.assertEqual(len(got), 1)
        self.assertEqual(got[0]['original_name'], 'outer')
        self.assertEqual(got[0]['inline_frames'][0]['name'], 'inlined')

    def test_residual_across_ranges(self):
        _, _, records, _ = self.parse()
        got = [r for r in records if r['output_name'] == 'd']
        self.assertEqual(len(got), 2)
        self.assertEqual({r['output_descriptor'] for r in got}, {'(J)I'})
        self.assertEqual(got[1]['descriptor_basis'], 'residualsignature_shared_across_source_member_ranges')

    def test_overloads_remain_distinct(self):
        _, _, records, _ = self.parse()
        self.assertEqual({r['output_descriptor'] for r in records if r['output_name'] == 'e'}, {'(I)I', '(J)I'})

    def test_moved_outgoing_member_is_not_implicit(self):
        _, _, records, _ = self.parse()
        moved = [r for r in records if r['original_name'] == 'moved']
        self.assertEqual(len(moved), 1)
        self.assertEqual(moved[0]['original_holder'], 'Lsample/A;')
        self.assertEqual(moved[0]['output_holder'], 'Lo;')

    def test_qualified_incoming_collision_preserved(self):
        _, _, records, _ = self.parse('sample.A -> a:\n    int first -> x\n    int sample.B.second -> x\n')
        self.assertEqual({r['original_holder'] for r in records}, {'Lsample/A;', 'Lsample/B;'})

    def test_conflicting_residual_fails_closed(self):
        with self.assertRaises(ValueError):
            self.parse('sample.A -> a:\n    1:1:int f(int):1:1 -> b\n      # {"id":"com.android.tools.r8.residualsignature","signature":"(J)I"}\n    2:2:int f(int):2:2 -> b\n      # {"id":"com.android.tools.r8.residualsignature","signature":"(D)I"}\n')

    def test_unknown_never_proves_identity(self):
        expected = ('Lsample/A;', 'fields', 'f', 'I')
        typed = dict(ambiguous=False, empty=False, candidates=[dict(unknown=True, holder=expected[0], name='f', descriptor=None)])
        self.assertNotEqual(t.classify(expected, typed, {expected}, set(), True), 'proven_explicit_typed_inverse')

    def test_known_echo_without_mapping_never_proves_identity(self):
        expected = ('Lsample/A;', 'methods', 'm', '(I)I')
        typed = dict(ambiguous=False, empty=False, candidates=[dict(unknown=False, holder=expected[0], name='m', descriptor='(I)I')])
        self.assertEqual(t.classify(expected, typed, set(), {expected}, True), 'unproven_omitted_entry_unique_implicit_candidate')
        self.assertEqual(t.classify(expected, typed, {expected}, set(), True), 'proven_explicit_typed_inverse')
        self.assertNotEqual(t.classify(expected, typed, {expected, ('Lsample/B;', 'methods', 'm', '(I)I')}, set(), True), 'proven_explicit_typed_inverse')


if __name__ == '__main__':
    unittest.main()
