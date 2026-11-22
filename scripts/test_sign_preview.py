import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location(
    'sign_preview', Path(__file__).with_name('sign-preview.py')
)
sign_preview = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sign_preview)


class DexDeclarationTests(unittest.TestCase):
    def test_modified_utf8_string_preserves_core_declarations(self):
        dump = (
            b"  Class descriptor  : 'Ldev/aicore/app/phone/PhoneAppTools;'\n"
            b"    string literal contains a modified UTF-8 NUL: " + bytes.fromhex("c080") + b"\n"
            b"  Class descriptor  : 'Landroidx/Example;'\n"
            b"  Class descriptor  : 'Ldev/aicore/app/BuildConfig;'\n"
        )
        self.assertEqual(sign_preview.declared_core_classes(dump), [
            'Ldev/aicore/app/BuildConfig;',
            'Ldev/aicore/app/phone/PhoneAppTools;',
        ])

    def test_modified_utf8_does_not_mask_unexpected_core_namespace(self):
        dump = (
            b"    modified UTF-8 NUL: " + bytes.fromhex("c080") + b"\n"
            b"  Class descriptor  : 'Ldev/aicore/app/ipc/Forbidden;'\n"
        )
        with self.assertRaisesRegex(ValueError, 'Unexpected declared Core or IPC class'):
            sign_preview.declared_core_classes(dump)

    def test_non_declaration_text_cannot_satisfy_gate(self):
        dump = b"    const-string \"Ldev/aicore/app/phone/PhoneAppTools;\"\n"
        with self.assertRaisesRegex(ValueError, 'no class declarations'):
            sign_preview.declared_core_classes(dump)


if __name__ == '__main__':
    unittest.main()
