# Localization

control follows Android’s system language. There is no language selector or stored locale override. Unsupported languages fall back to English.

The translation set covers Hindi (`hi`), Spanish (`es`), French (`fr`), German (`de`), Brazilian Portuguese (`pt-rBR`), Arabic (`ar`), Simplified Chinese (`zh-rCN`), and Japanese (`ja`). Android selects the matching `values-*` resources. Shared NativeUI components use the library’s own translations.

Product names, package names, URLs, protocol keys, commands and command output stay unchanged. App labels, explanations, accessibility labels and app-owned status messages belong in string resources. Do not translate user content or machine-readable tool responses.

To add or update translations:

1. Add English text under `app/src/main/res/values`, then translate it in each supported locale directory.
2. Keep resource names and format argument types/indexes intact. Use indexed arguments such as `%1$s`; reorder them when grammar requires it.
3. Use Android plurals for counts. Include `other`; add the language’s relevant forms. Singular/dual forms may express a count in words without repeating digits.
4. Keep proper names marked `translatable="false"` out of translated files.
5. Run `python scripts/test_validate_locales.py` and `python scripts/validate-locales.py`, then the Android resource/build checks.
6. Check real rendered screens at narrow widths and larger font sizes, including Arabic RTL and language changes while the app is installed. Verify text, actions and accessibility labels.

The resource validator checks coverage, XML, types and placeholders. It does not certify translation quality or prove rendered layout, spoken accessibility output or device locale switching. Those require separate review and device checks.
