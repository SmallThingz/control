import java.nio.file.Files
import java.nio.file.Path
import org.xml.sax.InputSource
import LocaleValidator

/**
 * Synthetic guide copy/resource contract: no Android rendering, network or device.
 * Models default resource fallback and positional string substitution only.
 * bash scripts/run-jvm-check.sh scripts/qa/test_temporary_cloudflare_guide.groovy [--revision HEAD]
 */
class TemporaryCloudflareGuideTest {
    static final Path ROOT = Path.of(System.getProperty('control.locales.repo', '.'))
    static final String GUIDE = 'app/src/main/java/dev/aicore/app/phone/PhoneTunnelProviderGuide.kt'
    static final String PREFIX = 'rc_tunnel_guide_cloudflare_'
    static String revision

    static String read(String path) {
        if (!revision) return Files.readString(ROOT.resolve(path))
        def process = new ProcessBuilder('git', 'show', "${revision}:${path}".toString())
            .directory(ROOT.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        String result = process.inputStream.getText('UTF-8')
        assert process.waitFor() == 0 : "Cannot read ${path} at requested revision"
        result
    }

    static Map<String, String> strings(String qualifier, String file = 'phone_tunnel_provider_guide.xml') {
        def root = LocaleValidator.xmlFactory().newDocumentBuilder().parse(new InputSource(new StringReader(
            read("app/src/main/res/${qualifier}/${file}")))).documentElement
        LocaleValidator.children(root, LocaleValidator.KINDS).collectEntries { item ->
            assert item.hasAttribute('name')
            [(item.getAttribute('name')): item.textContent]
        }
    }

    static List<String> steps() {
        String source = read(GUIDE)
        String start = 'private val cloudflareGuide = listOf('
        String end = source.contains('private val cloudflareQuickGuide') ?
            'private fun TunnelProvider.guideSteps' : 'private val TunnelProvider.guideSteps'
        assert source.contains(start) && source.contains(end)
        String section = source.substring(source.indexOf(start) + start.length(), source.indexOf(end))
        (section =~ /GuideStep\(R.string.(\w+)/).collect { it[1] }
    }

    static List<String> copyFor(String qualifier, Object port) {
        def resolved = strings('values')
        if (qualifier != 'values') resolved.putAll(strings(qualifier))
        String origin = "http://127.0.0.1:${port}"
        String host = origin.substring('http://'.length())
        steps().collect { key ->
            assert resolved.containsKey(key) : "Missing guide step ${key}"
            resolved[key].replace('%1$s', origin).replace('%2$s', host)
        }
    }

    static void run(String[] args) {
        if (args.length == 2 && args[0] == '--revision') revision = args[1]
        else if (args.length != 0) {
            System.err.println('Usage: test_temporary_cloudflare_guide.groovy [--revision REVISION]')
            System.exit(2)
        }
        def tests = read(GUIDE).contains('private val cloudflareQuickGuide') ? [
            named_and_quick_show_their_own_setup_steps: {
                assert steps() == [
                    'rc_cloudflare_sign_in_hint', 'rc_cloudflare_setup_choose_help',
                    'rc_cloudflare_setup_apply_help', 'rc_cloudflare_setup_connect_help',
                    'rc_cloudflare_setup_cleanup_help', 'rc_cloudflare_quick_help', 'rc_cloudflare_quick_connect',
                ]
                String source = read(GUIDE)
                assert source.contains('if (mode == CloudflareConnectionMode.QUICK) cloudflareQuickGuide else cloudflareGuide')
                assert !(source =~ /GuideStep\(R.string.rc_tunnel_guide_cloudflare_/).find()
                def named = strings('values', 'cloudflare_setup.xml')
                assert named.rc_cloudflare_sign_in_hint.contains('Sign in to Cloudflare')
                assert named.rc_cloudflare_setup_choose_help.contains('existing connection or create a new one')
                assert named.rc_cloudflare_setup_apply_help.contains('Control fills in the connection details')
                assert strings('values', 'cloudflare_connection.xml').rc_cloudflare_quick_help.contains('without an account or domain')
            },
            inline_and_scrollable_sheet_use_the_selected_mode: {
                String source = read(GUIDE)
                String activity = read('app/src/main/java/dev/aicore/app/phone/PhoneActivity.kt')
                assert activity.contains('providerGuide.bind(provider, selectedCloudflareMode())')
                assert activity.contains('showPhoneTunnelProviderHelp(tunnelProviderChoice, selectedTunnelProvider(), selectedCloudflareMode())')
                assert source.contains('guide.bind(provider, mode)')
                assert source.contains('content.bind(provider.guideSteps(mode).map')
                assert source.contains('scrollable = true')
            }
        ] : [
            trial_scope_and_cleanup_are_in_the_shared_step_order: {
                def order = steps()
                assert order.first() == PREFIX + 'temporary'
                assert order.last() == PREFIX + 'cleanup'
                assert order.indexOf(PREFIX + 'plugin') >= 0
                assert order.indexOf(PREFIX + 'plugin') < order.indexOf(PREFIX + 'cleanup')
                String text = copyFor('values', 18766).join('\n')
                for (String requirement : ['dedicated named tunnel', 'unused hostname', 'domain on Cloudflare',
                    'do not expire automatically', 'does not create accountless Quick Tunnel URLs',
                    'Stop the session', 'trial plugin', 'trial DNS record',
                    'Remove saved Cloudflare connection', 'Local removal does not delete',
                    'revoke the connector token', 'Remove only resources created for this trial']) {
                    assert text.contains(requirement) : "Missing copy requirement: ${requirement}"
                }
            },
            existing_setup_stays_complete_without_new_fields: {
                String text = copyFor('values', 18766).join('\n')
                for (String requirement : ['remotely managed', 'copy only the token', 'leave Path empty',
                    'HTTP Host Header', '/mcp', '/.well-known', '/oauth',
                    'Never route the device pairing port', 'Public HTTPS origin',
                    'Owner login key', 'draft until Apply', 'applied MCP server URL',
                    'advanced client ID and secret unset', 'approve the connection', 'select it in your chat']) {
                    assert text.contains(requirement) : "Missing copy requirement: ${requirement}"
                }
            },
            qa_route_uses_existing_parameter_source_not_pair_or_production_port: {
                String build = read('app/build.gradle.kts')
                assert build.contains('create("uiQa")') && build.contains('create("privateQa")')
                String qa = build.substring(build.indexOf('create("uiQa")'), build.indexOf('create("privateQa")'))
                def ports = (qa =~ /buildConfigField\("int", "(PHONE_\w+_PORT)", "(\d+)"\)/)
                    .collect { [it[1], it[2]] }.collectEntries()
                String mcp = ports['PHONE_MCP_PORT']
                String pair = ports['PHONE_PAIR_PORT']
                assert mcp && pair
                String route = strings('values')[PREFIX + 'route']
                assert route.contains('%1$s') && route.contains('%2$s')
                assert !(route =~ /127\.0\.0\.1:\d+/).find()
                String source = read(GUIDE)
                assert source.contains('PhoneRuntimeEndpoints.current.mcpOrigin,')
                assert source.contains('PhoneRuntimeEndpoints.current.mcpOrigin.removePrefix("http://")')
                assert !source.contains('PhoneRuntimeEndpoints.current.pairOrigin')
                String text = copyFor('values', mcp).join('\n')
                assert text.contains("Service URL http://127.0.0.1:${mcp}")
                assert text.contains("HTTP Host Header to 127.0.0.1:${mcp}")
                assert !text.contains("127.0.0.1:${pair}")
                assert !text.contains('127.0.0.1:8766')
            },
            existing_translations_resolve_new_steps_through_default_fallback: {
                def defaults = strings('values')
                for (String qualifier : ['values-ar', 'values-ja', 'values-zh-rCN', 'values-zh-rTW']) {
                    def local = strings(qualifier)
                    def copy = copyFor(qualifier, 18766)
                    for (String suffix : ['temporary', 'cleanup']) {
                        String key = PREFIX + suffix
                        assert steps().contains(key)
                        assert copy.contains(local.getOrDefault(key, defaults[key])) : qualifier
                    }
                    assert copy.join('\n').contains('127.0.0.1:18766') : qualifier
                    assert !(copy.join('\n') =~ /%[12][$]s/).find() : qualifier
                }
            },
            inline_and_scrollable_sheet_keep_the_same_guide: {
                String source = read(GUIDE)
                String activity = read('app/src/main/java/dev/aicore/app/phone/PhoneActivity.kt')
                assert activity.contains('providerGuide = PhoneTunnelProviderGuide(this, style)')
                assert source.contains('PhoneTunnelProviderGuide(anchor.context, style, dialog.contentContext)')
                assert source.contains('content.bind(provider.guideSteps.map')
                assert source.contains('guide.bind(provider)')
                assert source.contains('scrollable = true')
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
        println "${tests.size() - failures}/${tests.size()} synthetic guide copy/resource tests passed; no Android rendering, network or device validation."
        if (failures) System.exit(1)
    }
}

TemporaryCloudflareGuideTest.run(args)
