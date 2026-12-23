import java.nio.file.Files
import java.nio.file.Path
import LocaleValidator

/** Regression tests: XML fixtures live only in a temporary directory. */
class LocaleValidationTest {
    static List<String> validate(String english, String translated, String locale = 'de') {
        withResources { Path root ->
            write(root, 'values/strings.xml', "<resources>${english}</resources>")
            write(root, "values-${locale}/strings.xml", "<resources>${translated}</resources>")
            LocaleValidator.validate(root, [locale])
        }
    }

    static <T> T withResources(Closure<T> action) {
        Path root = Files.createTempDirectory('control-locales-test-')
        try {
            action(root)
        } finally {
            Files.walk(root).withCloseable { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
            }
        }
    }

    static void write(Path root, String file, String value) {
        Path path = root.resolve(file)
        Files.createDirectories(path.parent)
        Files.writeString(path, value)
    }

    static void rejects(List<String> errors, String message) {
        assert errors.any { it.contains(message) } : "Expected '${message}', got ${errors}"
    }

    static void run() {
        Map<String, Closure> tests = [
            indexed_arguments_may_be_reordered: {
                assert !validate('<string name="label">%1$s has %2$d tabs</string>',
                    '<string name="label">%2$d Tabs für %1$s</string>')
            },
            changed_argument_type_is_rejected: {
                rejects(validate('<string name="label">%1$d tabs</string>',
                    '<string name="label">%1$s Tabs</string>'), 'format arguments')
            },
            missing_and_unknown_keys_are_rejected: {
                def errors = validate('<string name="label">Tabs</string>', '<string name="other">Tabs</string>')
                rejects(errors, 'missing label')
                rejects(errors, 'unknown resource other')
            },
            brands_are_not_required_or_translated: {
                assert !validate('<string name="brand" translatable="false">control</string>', '')
                rejects(validate('<string name="brand" translatable="false">control</string>',
                    '<string name="brand">Kontrolle</string>'), 'non-translatable resource brand')
            },
            arabic_plural_categories_keep_argument: {
                String source = '<plurals name="tabs"><item quantity="one">%1$d tab</item><item quantity="other">%1$d tabs</item></plurals>'
                String target = '<plurals name="tabs">' + ['zero', 'one', 'two', 'few', 'many', 'other'].collect {
                    '<item quantity="' + it + '">%1$d</item>'
                }.join('') + '</plurals>'
                assert !validate(source, target, 'ar')
            },
            dual_can_express_count_without_digits: {
                String source = '<plurals name="tabs"><item quantity="other">%1$d tabs for %2$s</item></plurals>'
                String target = '<plurals name="tabs"><item quantity="two">علامتا تبويب لـ %2$s</item><item quantity="other">%1$d %2$s</item></plurals>'
                assert !validate(source, target, 'ar')
                rejects(validate(source, target.replace('%2$s', '%2$d'), 'ar'), 'format arguments')
            },
            plural_without_other_is_rejected: {
                rejects(validate('<plurals name="tabs"><item quantity="one">%1$d tab</item><item quantity="other">%1$d tabs</item></plurals>',
                    '<plurals name="tabs"><item quantity="one">%1$d Tab</item></plurals>'), 'other')
            },
            array_lengths_are_preserved: {
                rejects(validate('<string-array name="choices"><item>One</item><item>Two</item></string-array>',
                    '<string-array name="choices"><item>Eins</item></string-array>'), 'changes array length')
            },
            bad_xml_escaping_is_rejected: {
                assert validate('<string name="label">A &amp; B</string>', '<string name="label">A & B</string>')
            },
            android_apostrophes_need_more_than_xml_entities: {
                String source = '<string name="label">Do not stop</string>'
                rejects(validate(source, '<string name="label">Don&apos;t stop</string>'), 'unescaped Android apostrophe')
                assert !validate(source, '<string name="label">Don\\&apos;t stop</string>')
                assert !validate(source, '<string name="label">&quot;Don&apos;t stop&quot;</string>')
            },
            formatted_text_rejects_dangling_percent: {
                String source = '<string name="label">%1$s ready</string>'
                rejects(validate(source, '<string name="label">%1$s 100%</string>'), 'invalid percent format')
                assert !validate(source, '<string name="label">%1$s 100%%</string>')
            },
            configuration_key_must_remain_exact: {
                String source = '<string name="label">Enable allow-external-apps in Termux.</string>'
                assert !validate(source, '<string name="label">Aktivieren Sie allow-external-apps in Termux.</string>')
                rejects(validate(source, '<string name="label">Aktivieren Sie externe-apps-erlauben in Termux.</string>'), 'technical literal or URL')
            },
            command_syntax_must_remain_exact: {
                String source = '<string name="label">Use su -c to run the command.</string>'
                assert !validate(source, '<string name="label">Führen Sie den Befehl mit su -c aus.</string>')
                rejects(validate(source, '<string name="label">Führen Sie den Befehl mit su -C aus.</string>'), 'technical literal or URL')
            },
            url_must_remain_exact_with_local_punctuation: {
                String source = '<string name="label">Route to http://127.0.0.1:8766.</string>'
                assert !validate(source, '<string name="label">接続先: http://127.0.0.1:8766。次の手順へ</string>', 'ja')
                rejects(validate(source, '<string name="label">Mit http://127.0.0.1:8767 verbinden.</string>'), 'technical literal or URL')
            },
            known_shared_theme_override_is_optional_and_validated: {
                String source = '<string name="label">Tabs</string>'
                String normal = '<string name="label">Karty</string>'
                String override = '<string name="native_theme_title">Motyw</string>'
                assert !validate(source, normal, 'pl')
                assert !validate(source, normal + override, 'pl')
                rejects(validate(source, normal + override.replace('native_theme_title', 'native_unknown'), 'pl'), 'unknown resource')
                rejects(validate(source, normal + override.replace('Motyw', '%1$s'), 'pl'), 'format arguments')
                rejects(validate(source, normal + override, 'de'), 'unknown resource')
            },
            shared_theme_override_rejects_empty_and_wrong_type: {
                String source = '<string name="label">Tabs</string>'
                String normal = '<string name="label">Karty</string>'
                rejects(validate(source, normal + '<string name="native_theme_title"></string>', 'pl'), 'empty text')
                rejects(validate(source, normal + '<string-array name="native_theme_title"><item>Motyw</item></string-array>', 'pl'), 'changes resource type')
                rejects(validate(source + '<string name="native_theme_title">Theme</string>', normal, 'pl'), 'belongs to NativeUI')
            },
            japanese_postposition_is_not_part_of_setup_url: {
                String source = '<string name="label">Route to http://127.0.0.1:8766 and use https://your-hostname/mcp.</string>'
                String target = '<string name="label">http://127.0.0.1:8766に追加し、https://your-hostname/mcpに設定します。</string>'
                assert !validate(source, target, 'ja')
                rejects(validate(source, target.replace(':8766', ':8767'), 'ja'), 'technical literal or URL')
                rejects(validate(source, target.replace('/mcp', '/mcpx'), 'ja'), 'technical literal or URL')
            },
            percent_literals_are_not_arguments: {
                assert LocaleValidator.signature('100%% %1$d') == LocaleValidator.signature('%1$d 100%%')
            },
            duplicate_and_unnamed_resources_in_multiple_files: {
                withResources { Path root ->
                    write(root, 'values/a.xml', '<resources><string name="label">Tabs</string></resources>')
                    write(root, 'values/b.xml', '<resources><string name="label">More</string><string>No name</string></resources>')
                    def errors = LocaleValidator.validate(root, ['de'])
                    rejects(errors, 'duplicate resource label')
                    rejects(errors, 'unnamed string')
                    rejects(errors, 'locale directory is missing')
                }
            },
            missing_english_and_empty_locale: {
                withResources { Path root ->
                    rejects(LocaleValidator.validate(root, ['de']), 'No English resources')
                    write(root, 'values/strings.xml', '<resources><string name="label">Tabs</string></resources>')
                    Files.createDirectories(root.resolve('values-de'))
                    rejects(LocaleValidator.validate(root, ['de']), 'missing label')
                }
                rejects(validate('', ''), 'No English resources')
            },
            malformed_xml_does_not_skip_other_files: {
                withResources { Path root ->
                    write(root, 'values/a.xml', '<resources><string name="label">Tabs</string></resources>')
                    write(root, 'values-de/a.xml', '<resources><string name="label">Broken</resources>')
                    write(root, 'values-de/b.xml', '<resources><string name="extra">Mehr</string></resources>')
                    def errors = LocaleValidator.validate(root, ['de'])
                    rejects(errors, 'a.xml:')
                    rejects(errors, 'missing label')
                    rejects(errors, 'unknown resource extra')
                }
            },
            array_items_keep_placeholders: {
                rejects(validate('<string-array name="choices"><item>%1$d</item></string-array>',
                    '<string-array name="choices"><item>%1$s</item></string-array>'), 'format arguments')
            },
            plural_duplicates_invalid_and_missing_quantities: {
                String source = '<plurals name="tabs"><item quantity="other">%1$d tabs</item></plurals>'
                rejects(validate(source, '<plurals name="tabs"><item quantity="other">%1$d</item><item quantity="other">%1$d</item></plurals>'), 'no duplicates')
                for (String quantity : ['invalid', '']) {
                    rejects(validate(source, '<plurals name="tabs"><item quantity="' + quantity + '">%1$d</item><item quantity="other">%1$d</item></plurals>'), 'invalid plural quantity')
                }
                rejects(validate(source, '<plurals name="tabs"><item>%1$d</item><item quantity="other">%1$d</item></plurals>'), 'invalid plural quantity')
                rejects(validate('<plurals name="tabs"><item quantity="one">One</item></plurals>', source), 'English: tabs has no other')
            },
            only_zero_one_two_may_omit_decimal_counts: {
                String source = '<plurals name="tabs"><item quantity="other">%1$d %2$s</item></plurals>'
                for (String quantity : ['zero', 'one', 'two', 'few', 'many']) {
                    String target = '<plurals name="tabs"><item quantity="' + quantity + '">%2$s</item><item quantity="other">%1$d %2$s</item></plurals>'
                    if (quantity in ['zero', 'one', 'two']) assert !validate(source, target)
                    else rejects(validate(source, target), 'format arguments')
                    rejects(validate(source, target.replace('%2$s</item>', '</item>')), 'format arguments')
                    rejects(validate(source, target.replace('%2$s</item>', '%2$s %2$s</item>')), 'format arguments')
                }
            },
            explicit_plural_source_precedes_other_fallback: {
                String source = '<plurals name="tabs"><item quantity="one">%1$s</item><item quantity="other">%1$d</item></plurals>'
                assert !validate(source, source)
                rejects(validate(source, source.replace('quantity="one">%1$s', 'quantity="one">%1$d')), 'format arguments')
            },
            android_unicode_trailing_escape_and_unclosed_quotes: {
                String source = '<string name="label">Text</string>'
                rejects(validate(source, '<string name="label">Text\\</string>'), 'incomplete Android escape')
                rejects(validate(source, '<string name="label">\\u12xz</string>'), 'invalid Android Unicode escape')
                rejects(validate(source, '<string name="label">\\u12</string>'), 'invalid Android Unicode escape')
                rejects(validate(source, '<string name="label">&quot;Text</string>'), 'unclosed Android quoted region')
                assert !validate(source, '<string name="label">\\u0041</string>')
            },
            formatted_false_only_skips_format_checks: {
                String source = '<string name="label" formatted="false">%1$d allow-external-apps</string>'
                assert !validate(source, '<string name="label">%1$s 100% allow-external-apps</string>')
                rejects(validate(source, '<string name="label">%1$s</string>'), 'technical literal or URL')
                rejects(validate(source, '<string name="label"> </string>'), 'empty text')
                rejects(validate(source, '<string name="label">Don&apos;t allow-external-apps</string>'), 'Android apostrophe')
                rejects(validate('<string name="label">%1$d</string>', '<string name="label" formatted="false">%1$s</string>'), 'format arguments')
            },
            relative_implicit_and_explicit_arguments_keep_counts: {
                assert LocaleValidator.signature('%s %2$d %<d %s') == LocaleValidator.signature('%1$s %2$d %2$d %2$s')
                assert LocaleValidator.signature('%1$08.2f %2$tY %n %%') == LocaleValidator.signature('%2$tY %1$f')
                assert LocaleValidator.signature('%999999999999999999999$s') == LocaleValidator.signature('%999999999999999999999$s')
                rejects(validate('<string name="label">%1$d %1$d</string>', '<string name="label">%1$d</string>'), 'format arguments')
                rejects(validate('<string name="label">%1$d</string>', '<string name="label">%0$d</string>'), 'indexes start at 1')
                rejects(validate('<string name="label">%1$d</string>', '<string name="label">%&lt;d</string>'), 'reuses an argument before one exists')
                assert !validate('<string name="label">%1$d %1$d</string>', '<string name="label">%1$d %&lt;d</string>')
            },
            invalid_format_conversions_in_source_or_target: {
                for (String broken : ['%1$q', '%1$d %', '%1$d %!']) {
                    rejects(validate('<string name="label">%1$d</string>', '<string name="label">' + broken + '</string>'), 'invalid percent format')
                }
                rejects(validate('<string name="label">%1$d %</string>', '<string name="label">%1$d</string>'), 'invalid percent format')
                // Preserve the existing rule: plain percent text with no source arguments is allowed.
                assert !validate('<string name="label">100%</string>', '<string name="label">100%</string>')
            },
            literal_counts_and_token_boundaries: {
                assert !LocaleValidator.technicalLiterals('xallow-external-apps allow-external-apps-x xsu -c su -cx')
                assert LocaleValidator.technicalLiterals('(su -c), allow-external-apps.') == ['su -c': 1, 'allow-external-apps': 1]
                rejects(validate('<string name="label">su -c su -c</string>', '<string name="label">su -c</string>'), 'technical literal or URL')
                rejects(validate('<string name="label">https://example.test/mcp</string>', '<string name="label">https://example.test/mcp https://example.test/mcp</string>'), 'technical literal or URL')
            },
            markup_cdata_and_xml_entities_preserve_text: {
                assert !validate('<string name="label">A &amp; B <b>%1$s</b> tail</string>',
                    '<string name="label"><![CDATA[A & B ]]><b>%1$s</b> Ende</string>')
                rejects(validate('<string name="label">A <b>%1$s</b> %2$d</string>',
                    '<string name="label"><b>%1$s</b></string>'), 'format arguments')
                assert !validate('<string name="label">Text</string>', '<string name="label">Text<!-- %1$s --></string>')
            },
            irrelevant_resources_and_namespaced_elements_are_ignored: {
                String source = '<string name="label">Text</string><color name="red">#ff0000</color>'
                assert !validate(source, source + '<string xmlns="urn:other" name="unknown">Other</string>')
            },
            whitespace_only_translations_are_empty: {
                for (String whitespace : [' ', '\t\n', '\u00a0', '\u0085', '\u2007', '\u202f']) {
                    rejects(validate('<string name="label">Text</string>', '<string name="label">' + whitespace + '</string>'), 'empty text')
                }
            },
            every_library_override_locale_and_name_is_allowed: {
                for (String locale : LocaleValidator.LIBRARY_OVERRIDE_LOCALES) {
                    String source = '<string name="label">Text</string>'
                    String overrides = LocaleValidator.LIBRARY_STRINGS.collect { name, value ->
                        "<string name=\"${name}\">${value}</string>"
                    }.join('')
                    assert !validate(source, source + overrides, locale)
                }
            }
        ]
        int failures = 0
        tests.each { name, test ->
            try {
                test()
                println "PASS ${name}"
            } catch (Throwable failure) {
                failures++
                System.err.println("FAIL ${name}: ${failure}")
            }
        }
        println "${tests.size() - failures}/${tests.size()} locale validator tests passed."
        if (failures) System.exit(1)
    }
}

LocaleValidationTest.run()
