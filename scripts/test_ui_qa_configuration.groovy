import java.nio.file.Files
import java.nio.file.Path
import java.util.regex.Pattern
import org.w3c.dom.Element
import LocaleValidator

/**
 * Source isolation guards; the assembled APK credential audit remains authoritative.
 * bash scripts/run-jvm-check.sh scripts/test_ui_qa_configuration.groovy
 */
class UiQaConfigurationTest {
    static final Path ROOT = Path.of(System.getProperty('control.locales.repo', '.'))
    static final String GRADLE = Files.readString(ROOT.resolve('app/build.gradle.kts'))
    static final String ANDROID = 'http://schemas.android.com/apk/res/android'

    /** Read a Kotlin DSL block, ignoring braces in strings and comments. */
    static String block(String source, String marker) {
        int markerIndex = source.indexOf(marker)
        assert markerIndex >= 0 : "Missing block: ${marker}"
        int start = source.indexOf('{', markerIndex)
        assert start >= 0 : "Missing opening brace: ${marker}"
        def tokens = Pattern.compile(/"(?:\\.|[^"\\])*"|\/\/[^\n]*|\/\*[\s\S]*?\*\/|[{}]/).matcher(source.substring(start))
        int depth = 0
        while (tokens.find()) {
            if (tokens.group() == '{') depth++
            else if (tokens.group() == '}' && --depth == 0) {
                return source.substring(start + 1, start + tokens.start())
            }
        }
        throw new AssertionError("Unclosed block: ${marker}".toString())
    }

    static List<String> callbacks(String buildType) {
        String marker = "androidComponents.onVariants(androidComponents.selector().withBuildType(\"${buildType}\"))"
        def matches = Pattern.compile(Pattern.quote(marker)).matcher(GRADLE)
        List<String> result = []
        while (matches.find()) result.add(block(GRADLE.substring(matches.start()), marker))
        result
    }

    static Element xml(Path path) {
        LocaleValidator.xmlFactory().newDocumentBuilder().parse(path.toFile()).documentElement
    }

    static List<Element> children(Element root, String name) {
        LocaleValidator.children(root, [name] as Set)
    }

    static void run(String[] args) {
        if (args.length != 0) {
            System.err.println('Usage: test_ui_qa_configuration.groovy')
            System.exit(2)
        }
        def tests = [
            runner_selection_is_an_exact_enum_with_private_default: {
                String selection = block(GRADLE, 'val rcUiQaRunnerClass = when')
                assert GRADLE.contains('when (rcUiQaRunner.getOrElse("private"))')
                assert (selection =~ /"([^"\n]+)"\s*->\s*"([^"\n]+)"/).collect { [it[1], it[2]] } == [
                    ['private', 'dev.aicore.app.phone.qa.ControlPrivateDisplayRunner'],
                    ['physical', 'dev.aicore.app.phone.qa.ControlPhysicalRunner']
                ]
                assert selection.contains('else -> error(')
                assert GRADLE.contains('val rcUiQaRunner = providers.gradleProperty("rcUiQaRunner")')
                assert (GRADLE =~ /testInstrumentationRunner\s*=\s*([^\n]+)/).collect { it[1] } == ['rcUiQaRunnerClass']
            },
            runner_property_and_test_apk_require_isolated_instrumentation: {
                String guard = 'check(rcUiQaInstrumentation || !rcUiQaRunner.isPresent)'
                assert GRADLE.contains(guard)
                assert GRADLE.indexOf(guard) < GRADLE.indexOf('val rcUiQaRunnerClass')
                String defaults = block(block(GRADLE, '\nandroid {'), '    defaultConfig {')
                String optIn = block(defaults, 'if (rcUiQaInstrumentation)')
                assert optIn.contains('testInstrumentationRunner = rcUiQaRunnerClass')
                assert optIn.contains('testApplicationId = "app.smallthingz.control.uiqa.cloud.test"')
                assert (GRADLE =~ /variant.enableAndroidTest\s*=\s*([^\n]+)/).collect { it[1] } == [
                    'rcUiQaInstrumentation && variant.buildType == "uiQa"'
                ]
                assert GRADLE.contains('if (rcUiQaInstrumentation) testBuildType = "uiQa"')
            },
            runner_manifest_is_generated_by_agp: {
                // AGP may overwrite a source runner: assembled manifest inspection is still required.
                assert !Files.exists(ROOT.resolve('app/src/androidTest/AndroidManifest.xml'))
                Files.newDirectoryStream(ROOT.resolve('app/src')).withCloseable { dirs ->
                    for (Path directory : dirs) {
                        Path manifest = directory.resolve('AndroidManifest.xml')
                        if (Files.exists(manifest)) assert !children(xml(manifest), 'instrumentation') : manifest
                    }
                }
            },
            private_and_ui_qa_are_siblings_with_independent_bootstrap_flags: {
                for (entry in [uiQa: 'false', privateQa: 'true']) {
                    String variant = block(GRADLE, "create(\"${entry.key}\")")
                    assert (variant =~ /initWith\(getByName\("([^"]+)"\)\)/).collect { it[1] } == ['release']
                    assert variant.contains('matchingFallbacks += listOf("release")')
                    assert variant.contains("buildConfigField(\"boolean\", \"PRIVATE_CHATGPT_BOOTSTRAP\", \"${entry.value}\")")
                }
                assert GRADLE.contains('if (privateChatGptFile != null) create("privateQa")')
            },
            private_generated_assets_are_attached_only_to_private_qa: {
                String privateCallbacks = callbacks('privateQa').join('\n')
                String privateAttachment = 'variant.sources.assets?.addGeneratedSourceDirectory(privateTunnel)'
                assert GRADLE.count(privateAttachment) == 1
                assert privateCallbacks.contains(privateAttachment)
                for (String name : ['uiQa', 'release']) {
                    String sources = callbacks(name).join('\n')
                    assert !sources.contains('privateTunnel')
                    assert !sources.contains('privateClients')
                    assert sources.contains('variant.sources.assets?.addGeneratedSourceDirectory(releaseClients)')
                }
                assert GRADLE.contains('assetDirectory.set(layout.buildDirectory.dir("generated/private-chatgpt/assets"))')
                assert GRADLE.contains('licenseDirectory.set(layout.buildDirectory.dir("generated/tunnel-clients/$outputName/licenses"))')
            },
            qa_and_release_share_required_payloads_and_credential_rejection: {
                assert GRADLE.contains('registerAndroidClientPackaging("packageAndroidTunnelClients", "release", requireBoth = true)')
                String verifier = block(GRADLE, 'abstract class VerifyReleaseTunnelApk')
                for (String asset : ['control-mcp', 'control-chatgpt-tunnel']) {
                    assert verifier.contains("archive.getEntry(\"assets/${asset}\") == null")
                }
                for (entry in [uiQa: 'UiQa', release: 'Release']) {
                    String source = callbacks(entry.key).join('\n')
                    assert source.contains('variant.sources.jniLibs?.addGeneratedSourceDirectory(releaseClients)')
                    assert source.contains("tasks.register<VerifyReleaseTunnelApk>(\"verify${entry.value}TunnelApk\")")
                    assert source.contains("it.name == \"assemble${entry.value}\"")
                    assert source.contains("dependsOn(verify${entry.value}TunnelApk)")
                }
            },
            ui_qa_keeps_release_optimization_and_owns_profileable_overlay: {
                String release = block(GRADLE, '        release {')
                assert release.contains('isMinifyEnabled = true')
                assert release.contains('isShrinkResources = true')
                String qa = block(GRADLE, 'create("uiQa")')
                assert qa.contains('applicationIdSuffix = ".uiqa.cloud"')
                assert qa.contains('isDebuggable = false')
                Element main = xml(ROOT.resolve('app/src/main/AndroidManifest.xml'))
                Element overlay = xml(ROOT.resolve('app/src/uiQa/AndroidManifest.xml'))
                assert children(main, 'application').every { !children(it, 'profileable') }
                def profileable = children(overlay, 'application').collectMany { children(it, 'profileable') }
                assert profileable && profileable.first().getAttributeNS(ANDROID, 'shell') == 'true'
                for (Element app : children(main, 'application')) {
                    for (Element provider : children(app, 'provider')) {
                        assert provider.getAttributeNS(ANDROID, 'authorities').contains('${applicationId}')
                    }
                }
            },
            every_localized_route_formats_the_compiled_mcp_origin: {
                Set<String> found = [] as Set
                Files.newDirectoryStream(ROOT.resolve('app/src/main/res'), 'values*').withCloseable { dirs ->
                    for (Path directory : dirs) {
                        if (!Files.isDirectory(directory)) continue
                        Files.newDirectoryStream(directory, '*.xml').withCloseable { paths ->
                            for (Path path : paths) {
                                for (Element node : children(xml(path), 'string')) {
                                    if (node.getAttribute('name') != 'rc_tunnel_guide_cloudflare_route') continue
                                    String value = node.textContent
                                    assert value.count('%1$s') == 1 : path
                                    assert !value.contains('127.0.0.1') : path
                                    assert found.add(directory.fileName.toString()) : path
                                }
                            }
                        }
                    }
                }
                assert found.contains('values')
                String guide = Files.readString(ROOT.resolve('app/src/main/java/dev/aicore/app/phone/PhoneTunnelProviderGuide.kt'))
                // The current guide supplies both the service origin and HTTP Host Header.
                // Keep the compiled-origin guard and verify the second argument too.
                assert (guide =~ /context\.getString\(step\.instructions,\s*PhoneRuntimeEndpoints\.current\.mcpOrigin,\s*PhoneRuntimeEndpoints\.current\.mcpOrigin\.removePrefix\("http:\/\/"\)\)/).find()
            },
            kotlin_block_reader_ignores_braces_in_strings_and_comments: {
                assert block('marker { "}" /* } */ // }\n nested { "\\\"{" } done } tail', 'marker') ==
                    ' "}" /* } */ // }\n nested { "\\\"{" } done '
                boolean rejected = false
                try { block('marker { nested { }', 'marker') }
                catch (AssertionError expected) { rejected = true }
                assert rejected
            }
        ]
        int failures = 0
        tests.each { name, test ->
            try {
                test()
                println "PASS ${name}"
            } catch (Throwable error) {
                failures++
                System.err.println("FAIL ${name}: ${error}")
            }
        }
        println "${tests.size() - failures}/${tests.size()} UI QA source contracts passed; assembled APK credential audit remains authoritative."
        if (failures) System.exit(1)
    }
}

UiQaConfigurationTest.run(args)
