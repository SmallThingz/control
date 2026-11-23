#!/usr/bin/env python3
"""Check Android translation coverage and formatting without changing resources."""
from __future__ import annotations

import argparse
from collections import Counter
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

FORMAT = re.compile(r"%(?:(\d+)\$)?([-#+ 0,(<]*)(\d+)?(?:\.(\d+))?([tT][A-Za-z]|[A-Za-z%])")
KINDS = {"string", "plurals", "string-array"}
# NativeUI 411a6ef59ef0ed21018c34861fb48bba05d16183,
# src/main/res/values/native_theme_strings.xml. The library owns default values;
# these app-local overrides only fill known gaps in the pinned translations.
LIBRARY_STRINGS = {
    "native_theme_title": "Theme",
    "native_theme_system": "Auto",
    "native_theme_light": "Light",
    "native_theme_dark": "Dark",
}
LIBRARY_OVERRIDE_LOCALES = {"pl", "pa-rIN", "vi", "zh-rTW"}

# Actual configuration/command syntax, not ordinary English or translatable labels.
TECHNICAL_LITERALS = ("allow-external-apps", "su -c")
# Setup links use ASCII URI syntax. Non-ASCII postpositions are surrounding text,
# not URL path characters (for example, /mcpに設定 in Japanese).
URL = re.compile(r"https?://[A-Za-z0-9:/?#\[\]@!$&()*+,;=%._~-]+")
URL_TRAILING_PUNCTUATION = ".,;:!?)]}。，、；：！？）】》»"




def text(node: ET.Element) -> str:
    return "".join(node.itertext())


def signature(value: str) -> Counter:
    """Preserve argument indexes/types/counts; allow translator reordering."""
    result: Counter = Counter()
    implicit = 0
    previous = None
    for match in FORMAT.finditer(value):
        explicit, flags, _, _, conversion = match.groups()
        if conversion in {"%", "n"}:
            continue
        if "<" in flags:
            if previous is None:
                raise ValueError("format reuses an argument before one exists")
            index = previous
        elif explicit:
            index = int(explicit)
            if index < 1:
                raise ValueError("format argument indexes start at 1")
        else:
            implicit += 1
            index = implicit
        previous = index
        result[(index, conversion)] += 1
    return result


def technical_literals(value: str) -> Counter:
    result: Counter = Counter()
    for match in URL.finditer(value):
        result[match.group().rstrip(URL_TRAILING_PUNCTUATION)] += 1
    for literal in TECHNICAL_LITERALS:
        pattern = r"(?<![A-Za-z0-9_-])" + re.escape(literal) + r"(?![A-Za-z0-9_-])"
        for _ in re.finditer(pattern, value):
            result[literal] += 1
    return result


def android_escaping(value: str) -> list[str]:
    """Check Android escaping after XML entities have been decoded."""
    errors = []
    quoted = False
    index = 0
    while index < len(value):
        character = value[index]
        if character == "\\":
            index += 1
            if index == len(value):
                errors.append("ends with an incomplete Android escape")
                break
            if value[index] == "u":
                digits = value[index + 1:index + 5]
                if len(digits) != 4 or not re.fullmatch(r"[0-9a-fA-F]{4}", digits):
                    errors.append("has an invalid Android Unicode escape")
                index += 4
        elif character == '"':
            quoted = not quoted
        elif character == "'" and not quoted:
            errors.append("has an unescaped Android apostrophe")
        index += 1
    if quoted:
        errors.append("has an unclosed Android quoted region")
    return errors


def valid_format(value: str) -> bool:
    """A literal percent in a formatted string must be %%."""
    index = 0
    while index < len(value):
        if value[index] != "%":
            index += 1
            continue
        match = FORMAT.match(value, index)
        if match is None:
            return False
        conversion = match.group(5)
        if len(conversion) == 1 and conversion not in "bBhHsScCdoxXeEfgGaA%n":
            return False
        index = match.end()
    return True


def resources(directory: Path) -> tuple[dict[str, ET.Element], list[str]]:
    result = {}
    errors = []
    for file in sorted(directory.glob("*.xml")):
        try:
            root = ET.parse(file).getroot()
        except ET.ParseError as error:
            errors.append(f"{file}: {error}")
            continue
        for node in root:
            if node.tag not in KINDS:
                continue
            name = node.get("name")
            if not name:
                errors.append(f"{file}: unnamed {node.tag}")
                continue
            if name in result:
                errors.append(f"{file}: duplicate resource {name}")
            result[name] = node
            items = [node] if node.tag == "string" else node.findall("item")
            for item in items:
                for error in android_escaping(text(item)):
                    errors.append(f"{file}: {name} {error}")
    return result, errors


def validate(root: Path, locales: list[str]) -> list[str]:
    base, errors = resources(root / "values")
    if not base:
        errors.append("No English resources found in values.")
        return errors
    for name in sorted(base.keys() & LIBRARY_STRINGS.keys()):
        errors.append(f"English: {name} belongs to NativeUI; do not duplicate its default")
    required = {key: value for key, value in base.items()
                if value.get("translatable") != "false"}
    for locale in locales:
        directory = root / f"values-{locale}"
        translated, found_errors = resources(directory)
        errors.extend(found_errors)
        if not directory.is_dir():
            errors.append(f"{locale}: locale directory is missing")
            continue
        for name in sorted(required.keys() - translated.keys()):
            errors.append(f"{locale}: missing {name}")
        for name, value in translated.items():
            original = base.get(name)
            if original is None:
                if name in LIBRARY_STRINGS and locale in LIBRARY_OVERRIDE_LOCALES:
                    original = ET.Element("string", {"name": name})
                    original.text = LIBRARY_STRINGS[name]
                else:
                    errors.append(f"{locale}: unknown resource {name}")
                    continue
            if original.get("translatable") == "false":
                errors.append(f"{locale}: non-translatable resource {name} was translated")
                continue
            if value.tag != original.tag:
                errors.append(f"{locale}: {name} changes resource type")
                continue
            if value.tag == "string":
                pairs = [(original, value)]
            elif value.tag == "string-array":
                source_items = original.findall("item")
                target_items = value.findall("item")
                if len(source_items) != len(target_items):
                    errors.append(f"{locale}: {name} changes array length")
                pairs = list(zip(source_items, target_items))
            else:
                source_items = {item.get("quantity"): item for item in original.findall("item")}
                target_items = value.findall("item")
                quantities = [item.get("quantity") for item in target_items]
                if "other" not in quantities or len(quantities) != len(set(quantities)):
                    errors.append(f"{locale}: {name} needs one other quantity and no duplicates")
                if any(q not in {"zero", "one", "two", "few", "many", "other"} for q in quantities):
                    errors.append(f"{locale}: {name} has an invalid plural quantity")
                fallback = source_items.get("other")
                if fallback is None:
                    errors.append(f"English: {name} has no other plural quantity")
                    continue
                pairs = [(source_items.get(item.get("quantity"), fallback), item) for item in target_items]
            for source, target in pairs:
                translated_text = text(target)
                if technical_literals(text(source)) != technical_literals(translated_text):
                    errors.append(f"{locale}: {name} changes a technical literal or URL")
                if not translated_text.strip():
                    errors.append(f"{locale}: {name} has empty text")
                if original.get("formatted") == "false":
                    continue
                try:
                    expected_args = signature(text(source))
                    actual_args = signature(translated_text)
                    if expected_args and (not valid_format(text(source)) or not valid_format(translated_text)):
                        errors.append(f"{locale}: {name} has an invalid percent format")
                    # Singular/dual/zero words may express the quantity without digits.
                    # Android allows surplus formatting arguments. Preserve all other
                    # placeholders and reject introduced or changed argument types.
                    if value.tag == "plurals" and target.get("quantity") in {"zero", "one", "two"}:
                        missing = expected_args - actual_args
                        permitted_omissions = all(conversion == "d" for _, conversion in missing)
                        matches = not (actual_args - expected_args) and permitted_omissions
                    else:
                        matches = expected_args == actual_args
                    if not matches:
                        errors.append(f"{locale}: {name} changes format arguments")
                except ValueError as error:
                    errors.append(f"{locale}: {name}: {error}")
    return errors


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--res", type=Path, default=Path(__file__).resolve().parents[1] / "app/src/main/res")
    parser.add_argument("--locales", nargs="+", default=["ar", "de", "es", "fa", "fr", "hi", "in", "it", "ja", "ko", "pt", "pt-rBR", "ru", "tr", "zh-rCN", "zh-rTW", "vi", "pl", "pa-rIN"])
    args = parser.parse_args()
    errors = validate(args.res, args.locales)
    for error in errors:
        print(error, file=sys.stderr)
    if errors:
        print(f"{len(errors)} localization errors", file=sys.stderr)
        return 1
    print(f"Translation coverage and format arguments passed for {len(args.locales)} locales.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
