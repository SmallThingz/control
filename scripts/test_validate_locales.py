#!/usr/bin/env python3
"""Regression tests for translation integrity checks."""
import importlib.util
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location("validate_locales", Path(__file__).with_name("validate-locales.py"))
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class LocaleValidationTest(unittest.TestCase):
    def validate(self, english, translated, locale="de"):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "values").mkdir()
            (root / f"values-{locale}").mkdir()
            (root / "values" / "strings.xml").write_text(f"<resources>{english}</resources>", encoding="utf-8")
            (root / f"values-{locale}" / "strings.xml").write_text(f"<resources>{translated}</resources>", encoding="utf-8")
            return MODULE.validate(root, [locale])

    def test_indexed_arguments_may_be_reordered(self):
        self.assertFalse(self.validate(
            '<string name="label">%1$s has %2$d tabs</string>',
            '<string name="label">%2$d Tabs für %1$s</string>'))

    def test_changed_argument_type_is_rejected(self):
        errors = self.validate('<string name="label">%1$d tabs</string>',
                               '<string name="label">%1$s Tabs</string>')
        self.assertTrue(any("format arguments" in error for error in errors))

    def test_missing_and_unknown_keys_are_rejected(self):
        errors = self.validate('<string name="label">Tabs</string>',
                               '<string name="other">Tabs</string>')
        self.assertTrue(any("missing label" in error for error in errors))
        self.assertTrue(any("unknown resource other" in error for error in errors))

    def test_brands_are_not_required_or_translated(self):
        self.assertFalse(self.validate('<string name="brand" translatable="false">control</string>', ""))
        self.assertTrue(self.validate('<string name="brand" translatable="false">control</string>',
                                      '<string name="brand">Kontrolle</string>'))

    def test_arabic_plural_categories_keep_argument(self):
        source = '<plurals name="tabs"><item quantity="one">%1$d tab</item><item quantity="other">%1$d tabs</item></plurals>'
        target = '<plurals name="tabs">' + ''.join(
            f'<item quantity="{quantity}">%1$d</item>'
            for quantity in ("zero", "one", "two", "few", "many", "other")) + '</plurals>'
        self.assertFalse(self.validate(source, target, "ar"))

    def test_dual_can_express_count_without_digits(self):
        source = '<plurals name="tabs"><item quantity="other">%1$d tabs for %2$s</item></plurals>'
        target = '<plurals name="tabs"><item quantity="two">علامتا تبويب لـ %2$s</item><item quantity="other">%1$d %2$s</item></plurals>'
        self.assertFalse(self.validate(source, target, "ar"))
        self.assertTrue(self.validate(source, target.replace("%2$s", "%2$d"), "ar"))

    def test_plural_without_other_is_rejected(self):
        source = '<plurals name="tabs"><item quantity="one">%1$d tab</item><item quantity="other">%1$d tabs</item></plurals>'
        target = '<plurals name="tabs"><item quantity="one">%1$d Tab</item></plurals>'
        self.assertTrue(any("other" in error for error in self.validate(source, target)))

    def test_array_lengths_are_preserved(self):
        self.assertTrue(self.validate('<string-array name="choices"><item>One</item><item>Two</item></string-array>',
                                      '<string-array name="choices"><item>Eins</item></string-array>'))

    def test_bad_xml_escaping_is_rejected(self):
        self.assertTrue(self.validate('<string name="label">A &amp; B</string>',
                                      '<string name="label">A & B</string>'))

    def test_android_apostrophes_need_more_than_xml_entities(self):
        source = '<string name="label">Do not stop</string>'
        self.assertTrue(self.validate(source, '<string name="label">Don&apos;t stop</string>'))
        self.assertFalse(self.validate(source, '<string name="label">Don\\&apos;t stop</string>'))
        self.assertFalse(self.validate(source, '<string name="label">&quot;Don&apos;t stop&quot;</string>'))

    def test_formatted_text_rejects_dangling_percent(self):
        source = '<string name="label">%1$s ready</string>'
        self.assertTrue(self.validate(source, '<string name="label">%1$s 100%</string>'))
        self.assertFalse(self.validate(source, '<string name="label">%1$s 100%%</string>'))

    def test_configuration_key_must_remain_exact(self):
        source = '<string name="label">Enable allow-external-apps in Termux.</string>'
        self.assertFalse(self.validate(source, '<string name="label">Aktivieren Sie allow-external-apps in Termux.</string>'))
        self.assertTrue(self.validate(source, '<string name="label">Aktivieren Sie externe-apps-erlauben in Termux.</string>'))

    def test_command_syntax_must_remain_exact(self):
        source = '<string name="label">Use su -c to run the command.</string>'
        self.assertFalse(self.validate(source, '<string name="label">Führen Sie den Befehl mit su -c aus.</string>'))
        self.assertTrue(self.validate(source, '<string name="label">Führen Sie den Befehl mit su -C aus.</string>'))

    def test_url_must_remain_exact_with_local_punctuation(self):
        source = '<string name="label">Route to http://127.0.0.1:8766.</string>'
        self.assertFalse(self.validate(source, '<string name="label">接続先: http://127.0.0.1:8766。次の手順へ</string>', "ja"))
        self.assertTrue(self.validate(source, '<string name="label">Mit http://127.0.0.1:8767 verbinden.</string>'))

    def test_known_shared_theme_override_is_optional_and_validated(self):
        source = '<string name="label">Tabs</string>'
        normal = '<string name="label">Karty</string>'
        override = '<string name="native_theme_title">Motyw</string>'
        self.assertFalse(self.validate(source, normal, "pl"))
        self.assertFalse(self.validate(source, normal + override, "pl"))
        self.assertTrue(self.validate(source, normal + override.replace("native_theme_title", "native_unknown"), "pl"))
        self.assertTrue(self.validate(source, normal + override.replace("Motyw", "%1$s"), "pl"))
        self.assertTrue(self.validate(source, normal + override, "de"))

    def test_shared_theme_override_rejects_empty_and_wrong_type(self):
        source = '<string name="label">Tabs</string>'
        normal = '<string name="label">Karty</string>'
        self.assertTrue(self.validate(source, normal + '<string name="native_theme_title"></string>', "pl"))
        self.assertTrue(self.validate(source, normal + '<string-array name="native_theme_title"><item>Motyw</item></string-array>', "pl"))
        self.assertTrue(self.validate(source + '<string name="native_theme_title">Theme</string>', normal, "pl"))

    def test_japanese_postposition_is_not_part_of_setup_url(self):
        source = '<string name="label">Route to http://127.0.0.1:8766 and use https://your-hostname/mcp.</string>'
        target = '<string name="label">http://127.0.0.1:8766に追加し、https://your-hostname/mcpに設定します。</string>'
        self.assertFalse(self.validate(source, target, "ja"))
        self.assertTrue(self.validate(source, target.replace(":8766", ":8767"), "ja"))
        self.assertTrue(self.validate(source, target.replace("/mcp", "/mcpx"), "ja"))

    def test_percent_literals_are_not_arguments(self):
        self.assertEqual(MODULE.signature("100%% %1$d"), MODULE.signature("%1$d 100%%"))


if __name__ == "__main__":
    unittest.main()
