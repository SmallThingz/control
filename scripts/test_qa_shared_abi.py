"""Offline regression oracles for the QA ABI checker (no Gradle/device)."""
import struct
import tempfile
from pathlib import Path
import unittest
import zipfile

from qa_shared_abi import Definition, allowed_diagnostic, apk, classfile, dex, inheritance_access_errors, package_access_pins, resolves

SCRATCH = Path(__file__).resolve().parents[1] / '.tmp'
SCRATCH.mkdir(exist_ok=True)


def fixture_dex(owner='Lfixture/Child;', parent='Ljava/lang/Object;', access_flags=1):
    # One declared constructor/field, plus an UNDEFINED method-table reference.
    strings = [owner, parent, 'V', 'I', '<init>', 'missing', 'value']
    data = bytearray(112)
    data[:8] = b'dex\n039\0'
    struct.pack_into('<I', data, 40, 0x12345678)

    def table(header, records, fmt):
        offset = len(data)
        struct.pack_into('<II', data, header, len(records), offset)
        for record in records:
            data.extend(struct.pack('<' + fmt, *record))
        return offset

    string_table = table(56, [(0,)] * len(strings), 'I')
    table(64, [(i,) for i in range(4)], 'I')
    table(72, [(2, 2, 0)], 'III')
    table(80, [(0, 3, 6)], 'HHI')
    table(88, [(0, 0, 4), (0, 0, 5)], 'HHI')
    classes = table(96, [(0, access_flags, 1, 0, 0xffffffff, 0, 0, 0)], 'IIIIIIII')
    for i, value in enumerate(strings):
        struct.pack_into('<I', data, string_table + i * 4, len(data))
        data.extend(bytes([len(value)]) + value.encode() + b'\0')
    struct.pack_into('<I', data, classes + 24, len(data))
    # static fields=0, instance fields=1, direct methods=1, virtual methods=0;
    # field index=0/public; constructor index=0/public/code offset=0.
    data.extend(bytes([0, 1, 1, 0, 0, 1, 0, 1, 0]))
    return bytes(data)


class QaSharedAbiTests(unittest.TestCase):
    def test_package_pins_include_collapsible_intermediates_stop_at_public_boundary(self):
        # Independent original hierarchy: R8 can collapse Middle into Leaf.
        # Keeping only the eventual optimized survivor would miss the chain.
        defs = {'Lp/Abi;': Definition(access_flags=0),
                'Lp/Middle;': Definition(('Lp/Abi;',), access_flags=0),
                'Lp/Leaf;': Definition(('Lp/Middle;',), access_flags=0),
                'Lp/Public;': Definition(('Lp/Leaf;',), access_flags=1),
                'Lother/BelowPublic;': Definition(('Lp/Public;',)),
                'Lp/Unrelated;': Definition(access_flags=0)}
        self.assertEqual(package_access_pins(defs, {'Lp/Abi;'}),
                         ['Lp/Leaf;', 'Lp/Middle;', 'Lp/Public;'])
        self.assertEqual(package_access_pins(defs, {'Lp/Abi;', 'Lp/Public;'}),
                         ['Lp/Leaf;', 'Lp/Middle;'])
        self.assertEqual(package_access_pins(defs, {'Lp/Public;'}), [])

    def test_package_pins_cover_nonpublic_interface_and_reject_invalid_original_edge(self):
        defs = {'Lp/Api;': Definition(access_flags=0x600),
                'Lp/Impl;': Definition(('Ljava/lang/Object;', 'Lp/Api;'))}
        self.assertEqual(package_access_pins(defs, {'Lp/Api;'}), ['Lp/Impl;'])
        defs['Lwrong/Impl;'] = Definition(('Lp/Api;',))
        with self.assertRaisesRegex(ValueError, 'inaccessible parent'):
            package_access_pins(defs, {'Lp/Api;'})

    def test_actual_relocated_child_cannot_extend_package_private_abi_parent(self):
        # The e8 startup failure: the child was moved to the default package,
        # but the exact kept Kotlin ABI ancestor remained package-private.
        parent = 'Lkotlin/collections/CollectionsKt__IterablesKt;'
        definitions = {**dex(fixture_dex('Lqd;', parent, 0x401))[0],
                       **dex(fixture_dex(parent, access_flags=0))[0]}
        self.assertEqual(inheritance_access_errors(definitions, definitions), [
            dict(child='Lqd;', parent=parent, child_access_flags=0x401, parent_access_flags=0)])
        self.assertEqual(definitions[parent].access_flags, 0)

    def test_parent_access_allows_same_package_or_public_parent_only(self):
        parent = 'Lcollections/Base;'
        for child, flags, allowed in [('Lcollections/Child;', 0, True),
                                      ('Lother/Child;', 1, True),
                                      ('Lother/Child;', 0, False)]:
            with self.subTest(child=child, parent_flags=flags):
                definitions = {**dex(fixture_dex(child, parent))[0],
                               **dex(fixture_dex(parent, access_flags=flags))[0]}
                self.assertEqual(not inheritance_access_errors(definitions, definitions), allowed)

    def test_parent_access_checks_interfaces_and_app_as_well_as_test_classes(self):
        parent = 'Lhidden/Interface;'
        definitions = {parent: Definition(access_flags=0x600),
                       'Lapp/Child;': Definition(('Ljava/lang/Object;', parent)),
                       'Ltests/Child;': Definition((parent,))}
        errors = inheritance_access_errors(definitions, definitions)
        self.assertEqual({e['child'] for e in errors}, {'Lapp/Child;', 'Ltests/Child;'})

    def test_dex_reference_is_not_mistaken_for_a_definition(self):
        definitions, types, methods, fields = dex(fixture_dex())
        self.assertIn(('Lfixture/Child;', 'missing', '()V'), methods)
        self.assertNotIn(('missing', '()V'), definitions['Lfixture/Child;'].methods)
        self.assertIn(('value', 'I'), definitions['Lfixture/Child;'].fields)
        self.assertIn(('Lfixture/Child;', 'value', 'I'), fields)
        self.assertIn('Ljava/lang/Object;', types)

    def test_inherited_lookup_checks_full_descriptor_and_not_constructors(self):
        definitions = {
            'LParent;': Definition(methods={('call', '(I)V'), ('<init>', '()V')}, fields={('value', 'I')}),
            'LChild;': Definition(('LParent;',)),
        }
        self.assertTrue(resolves(definitions, 'LChild;', ('call', '(I)V'), 'methods'))
        self.assertFalse(resolves(definitions, 'LChild;', ('call', '(J)V'), 'methods'))
        self.assertFalse(resolves(definitions, 'LChild;', ('<init>', '()V'), 'methods'))
        self.assertTrue(resolves(definitions, 'LChild;', ('value', 'I'), 'fields'))
        self.assertFalse(resolves(definitions, 'LMissing;', ('call', '(I)V'), 'methods'))

    def test_multidex_includes_classes10_and_rejects_duplicates(self):
        with tempfile.TemporaryDirectory(dir=SCRATCH) as temp:
            path = Path(temp) / 'fixture.apk'
            with zipfile.ZipFile(path, 'w') as archive:
                archive.writestr('classes.dex', fixture_dex())
                archive.writestr('classes10.dex', fixture_dex('Lfixture/Tenth;'))
            self.assertEqual(len(apk(path)[0]), 2)
            with zipfile.ZipFile(path, 'w') as archive:
                archive.writestr('classes.dex', fixture_dex())
                archive.writestr('classes2.dex', fixture_dex())
            with self.assertRaisesRegex(ValueError, 'Duplicate'):
                apk(path)

    def test_empty_apk_and_unknown_dex_version_fail_closed(self):
        with tempfile.TemporaryDirectory(dir=SCRATCH) as temp:
            path = Path(temp) / 'empty.apk'
            with zipfile.ZipFile(path, 'w'):
                pass
            with self.assertRaisesRegex(ValueError, 'no DEX'):
                apk(path)
        with self.assertRaisesRegex(ValueError, 'version'):
            dex(b'dex\n041\0' + fixture_dex()[8:])

    def test_classfile_annotation_descriptor_is_a_type_reference(self):
        # Minimal classfile without code; the annotation descriptor occurs only
        # in UTF8 constants, not as a CONSTANT_Class entry.
        constants = []
        for value in ('fixture/Child', 'java/lang/Object', 'Lkotlin/ReplaceWith;'):
            constants.append(b'\x01' + struct.pack('>H', len(value)) + value.encode())
        constants += [b'\x07\x00\x01', b'\x07\x00\x02']
        data = b'\xca\xfe\xba\xbe' + struct.pack('>HHH', 0, 52, 6) + b''.join(constants)
        data += struct.pack('>HHHHHHH', 1, 4, 5, 0, 0, 0, 0)
        name, definition, refs = classfile(data)
        self.assertEqual(name, 'Lfixture/Child;')
        self.assertEqual(definition.parents, ('Ljava/lang/Object;',))
        self.assertEqual(definition.access_flags, 1)
        package_private = data[:-14] + b'\x00\x00' + data[-12:]
        self.assertEqual(classfile(package_private)[1].access_flags, 0)
        self.assertIn('Lkotlin/ReplaceWith;', refs)

    def test_missing_runtime_dependency_is_never_an_accepted_diagnostic(self):
        self.assertFalse(allowed_diagnostic('Missing class kotlin.jvm.internal.Lambda'))
        self.assertFalse(allowed_diagnostic('Missing class androidx.tracing.Trace'))
        self.assertTrue(allowed_diagnostic('Missing class com.google.errorprone.annotations.InlineMe'))
        self.assertFalse(allowed_diagnostic('Missing class com.google.errorprone.annotations.Other'))


if __name__ == '__main__':
    unittest.main()
