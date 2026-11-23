# Localization

control follows Android’s system language. There is no language selector or stored locale override. Unsupported languages fall back to English.

The translation set has 19 locale variants covering 17 languages, plus English:

| Language | Android resource qualifier |
|---|---|
| Arabic | `ar` |
| German | `de` |
| Spanish | `es` |
| Persian | `fa` |
| French | `fr` |
| Hindi | `hi` |
| Indonesian | `in` (Android’s legacy resource code for `id`) |
| Italian | `it` |
| Japanese | `ja` |
| Korean | `ko` |
| Portuguese; Brazilian Portuguese | `pt`; `pt-rBR` |
| Russian | `ru` |
| Turkish | `tr` |
| Simplified Chinese; Traditional Chinese | `zh-rCN`; `zh-rTW` |
| Vietnamese | `vi` |
| Polish | `pl` |
| Punjabi (India, Gurmukhi) | `pa-rIN` |

Android selects the best matching `values-*` resources from the system language preferences, including regional variants. The base `values` resources provide the English fallback when no translated resource matches. Shared NativeUI components use the library’s own translations. Four theme labels have app-local overrides for Polish, Punjabi (India), Vietnamese and Traditional Chinese to fill gaps in the pinned library; their default English definitions remain owned by NativeUI.

Product names, package names, URLs, protocol keys, commands and command output stay unchanged. App labels, explanations, accessibility labels and app-owned status messages belong in string resources. Do not translate user content or machine-readable tool responses.

To add or update translations:

1. Add English text under `app/src/main/res/values`, then translate it in each supported locale directory.
2. Keep resource names and format argument types/indexes intact. Use indexed arguments such as `%1$s`; reorder them when grammar requires it.
3. Use Android plurals for counts. Include `other`; add the language’s relevant forms. Singular/dual forms may express a count in words without repeating digits.
4. Keep proper names marked `translatable="false"` out of translated files.
5. Run `python scripts/test_validate_locales.py` and `python scripts/validate-locales.py`, then the Android resource/build checks.
6. Check real rendered screens at narrow widths and larger font sizes, including Arabic RTL and language changes while the app is installed. Verify text, actions and accessibility labels.

The resource validator checks coverage, XML, types and placeholders. It does not certify translation quality or prove rendered layout, spoken accessibility output or device locale switching. Those require separate review and device checks.
