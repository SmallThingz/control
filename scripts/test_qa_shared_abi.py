"""Offline regression oracles for the QA ABI checker (no Gradle/device)."""
import struct
import tempfile
from pathlib import Path
import unittest
import zipfile

from qa_shared_abi import Definition, allowed_diagnostic, apk, classfile, dex, resolves

SCRATCH = Path(__file__).resolve().parents[1] / '.tmp'
SCRATCH.mkdir(exist_ok=True)


def fixture_dex(owner='Lfixture/Child;'):
    # One declared constructor/field, plus an UNDEFINED method-table reference.
    strings = [owner, 'Ljava/lang/Object;', 'V', 'I', '<init>', 'missing', 'value']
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
    classes = table(96, [(0, 1, 1, 0, 0xffffffff, 0, 0, 0)], 'IIIIIIII')
    for i, value in enumerate(strings):
        struct.pack_into('<I', data, string_table + i * 4, len(data))
        data.extend(bytes([len(value)]) + value.encode() + b'\0')
    struct.pack_into('<I', data, classes + 24, len(data))
    # static fields=0, instance fields=1, direct methods=1, virtual methods=0;
    # field index=0/public; constructor index=0/public/code offset=0.
    data.extend(bytes([0, 1, 1, 0, 0, 1, 0, 1, 0]))
    return bytes(data)


class QaSharedAbiTests(unittest.TestCase):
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
        self.assertIn('Lkotlin/ReplaceWith;', refs)

    def test_missing_runtime_dependency_is_never_an_accepted_diagnostic(self):
        self.assertFalse(allowed_diagnostic('Missing class kotlin.jvm.internal.Lambda'))
        self.assertFalse(allowed_diagnostic('Missing class androidx.tracing.Trace'))
        self.assertTrue(allowed_diagnostic('Missing class com.google.errorprone.annotations.InlineMe'))
        self.assertFalse(allowed_diagnostic('Missing class com.google.errorprone.annotations.Other'))


if __name__ == '__main__':
    unittest.main()
