#!/usr/bin/env python3
"""Small adversarial checks for the added review logic (no builds/devices)."""
import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest

import review as r

spec = importlib.util.spec_from_file_location('qa_shared_abi', '/workspace/control/scripts/qa_shared_abi.py')
q = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = q
spec.loader.exec_module(q)


class ReviewTests(unittest.TestCase):
    def parse(self, text):
        with tempfile.TemporaryDirectory(dir=Path(__file__).parent) as d:
            path = Path(d) / 'mapping.txt'
            path.write_text(text)
            return r.mapping(path, {'Lsample/A;'})

    def test_complete_descriptors(self):
        self.assertEqual(r.member('public java.lang.Object get(long, java.util.concurrent.TimeUnit);'),
                         ('methods', 'get', '(JLjava/util/concurrent/TimeUnit;)Ljava/lang/Object;'))
        self.assertNotEqual(r.member('void f(int);'), r.member('void f(long);'))
        self.assertEqual(r.member('public java.lang.String[] names();')[2], '()[Ljava/lang/String;')

    def test_inherited_resolution_is_descriptor_sensitive(self):
        definitions = {'Lsample/A;': q.Definition(('Lsample/B;',), set(), set(), False),
                       'Lsample/B;': q.Definition((), {('get', '(J)I'), ('<init>', '()V')}, {('field', 'J')}, False)}
        self.assertTrue(q.resolves(definitions, 'Lsample/A;', ('get', '(J)I'), 'methods'))
        self.assertFalse(q.resolves(definitions, 'Lsample/A;', ('get', '(I)I'), 'methods'))
        self.assertEqual(r.declaring_owners(definitions, 'Lsample/A;', ('get', '(J)I'), 'methods'), {'Lsample/B;'})
        self.assertFalse(q.resolves(definitions, 'Lsample/A;', ('<init>', '()V'), 'methods'))
        self.assertFalse(r.declaring_owners(definitions, 'Lsample/A;', ('<init>', '()V'), 'methods'))

    def test_inline_constructor_is_not_a_rename(self):
        inv, members, _ = self.parse('sample.A -> sample.A:\n    1:2:void <init>(int):10:11 -> <init>\n    3:4:void <init>(int):20:21 -> z\n    3:4:void outer():40 -> z\n')
        result = r.mapping_evidence(inv, members, 'Lsample/A;', 'methods', '<init>', '(I)V')
        self.assertEqual(result['basis'], 'explicit_identity_entry')
        self.assertTrue(result['no_conflicting_direct_entry'])
        self.assertFalse(r.mapping_evidence(inv, members, 'Lsample/A;', 'methods', 'outer', '()V')['no_conflicting_direct_entry'])

    def test_omitted_identity_is_explicitly_conditional(self):
        inv, members, _ = self.parse('sample.A -> sample.A:\n')
        evidence = r.mapping_evidence(inv, members, 'Lsample/A;', 'fields', 'value', 'I')
        self.assertEqual(evidence['basis'], 'omitted_entry_requires_exact_keep_and_original_signature')
        self.assertEqual(evidence['direct_entries'], [])

    def test_member_rename_is_rejected(self):
        inv, members, _ = self.parse('sample.A -> sample.A:\n    int value -> z\n')
        self.assertFalse(r.mapping_evidence(inv, members, 'Lsample/A;', 'fields', 'value', 'I')['no_conflicting_direct_entry'])

    def test_class_collision_is_rejected(self):
        inv, members, _ = self.parse('sample.A -> sample.A:\nsample.B -> sample.A:\n')
        self.assertFalse(r.mapping_evidence(inv, members, 'Lsample/A;', 'fields', 'value', 'I')['no_conflicting_direct_entry'])

    def test_broad_keep_cannot_replace_exact_surface(self):
        with self.assertRaises(ValueError):
            r.keep_rules('-keep class sample.** { *; }')
        with self.assertRaises(ValueError):
            r.keep_rules('-keep,allowobfuscation class sample.A { int value; }')

    def test_changed_keep_signature_is_not_equivalent(self):
        a = '-keep class sample.A { public int get(long); }'
        b = '-keep class sample.A { public int get(int); }'
        self.assertNotEqual(r.keep_rules(a), r.keep_rules(b))
        self.assertNotEqual(r.canonical(a), r.canonical(b))


if __name__ == '__main__':
    unittest.main()
