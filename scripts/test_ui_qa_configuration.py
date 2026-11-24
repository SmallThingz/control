"""Source isolation guards; the assembled APK credential audit remains authoritative."""
import re
import unittest
from pathlib import Path
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
GRADLE = (ROOT / "app/build.gradle.kts").read_text()
ANDROID = "{http://schemas.android.com/apk/res/android}"


def block(source, marker):
    """Read a Kotlin DSL block, ignoring braces in strings and comments."""
    start = source.index("{", source.index(marker))
    tokens = re.finditer(r'"(?:\\.|[^"\\])*"|//[^\n]*|/\*[\s\S]*?\*/|[{}]', source[start:])
    depth = 0
    for token in tokens:
        if token[0] == "{":
            depth += 1
        elif token[0] == "}":
            depth -= 1
            if depth == 0:
                return source[start + 1:start + token.start()]
    raise AssertionError(f"Unclosed block: {marker}")


def callbacks(build_type):
    marker = f'androidComponents.onVariants(androidComponents.selector().withBuildType("{build_type}"))'
    return [block(GRADLE[match.start():], marker) for match in re.finditer(re.escape(marker), GRADLE)]


class UiQaConfigurationTest(unittest.TestCase):
    def test_runner_selection_is_an_exact_enum_with_private_default(self):
        selection = block(GRADLE, 'val rcUiQaRunnerClass = when')
        self.assertIn('when (rcUiQaRunner.getOrElse("private"))', GRADLE)
        self.assertEqual(re.findall(r'"([^"\n]+)"\s*->\s*"([^"\n]+)"', selection), [
            ('private', 'dev.aicore.app.phone.qa.ControlPrivateDisplayRunner'),
            ('physical', 'dev.aicore.app.phone.qa.ControlPhysicalRunner'),
        ])
        self.assertIn('else -> error(', selection)
        self.assertIn('val rcUiQaRunner = providers.gradleProperty("rcUiQaRunner")', GRADLE)
        self.assertEqual(re.findall(r'testInstrumentationRunner\s*=\s*([^\n]+)', GRADLE),
                         ['rcUiQaRunnerClass'])

    def test_runner_property_and_test_apk_require_isolated_instrumentation(self):
        guard = 'check(rcUiQaInstrumentation || !rcUiQaRunner.isPresent)'
        self.assertIn(guard, GRADLE)
        self.assertLess(GRADLE.index(guard), GRADLE.index('val rcUiQaRunnerClass'))
        default = block(block(GRADLE, '\nandroid {'), '    defaultConfig {')
        opt_in = block(default, 'if (rcUiQaInstrumentation)')
        self.assertIn('testInstrumentationRunner = rcUiQaRunnerClass', opt_in)
        self.assertIn('testApplicationId = "app.smallthingz.control.uiqa.cloud.test"', opt_in)
        self.assertEqual(re.findall(r'variant.enableAndroidTest\s*=\s*([^\n]+)', GRADLE),
                         ['rcUiQaInstrumentation && variant.buildType == "uiQa"'])
        self.assertIn('if (rcUiQaInstrumentation) testBuildType = "uiQa"', GRADLE)

    def test_runner_manifest_is_generated_by_agp(self):
        # AGP can overwrite a source manifest runner name with the DSL choice.
        # Source guards cannot replace inspecting each assembled APK manifest.
        self.assertFalse((ROOT / 'app/src/androidTest/AndroidManifest.xml').exists())
        for manifest in (ROOT / 'app/src').glob('*/AndroidManifest.xml'):
            self.assertEqual(ET.parse(manifest).getroot().findall('instrumentation'), [], manifest)

    def test_private_and_ui_qa_are_siblings_with_independent_bootstrap_flags(self):
        for name, bootstrap in (("uiQa", "false"), ("privateQa", "true")):
            variant = block(GRADLE, f'create("{name}")')
            self.assertEqual(re.findall(r'initWith\(getByName\("([^"]+)"\)\)', variant), ["release"])
            self.assertIn('matchingFallbacks += listOf("release")', variant)
            self.assertIn(f'buildConfigField("boolean", "PRIVATE_CHATGPT_BOOTSTRAP", "{bootstrap}")', variant)
        self.assertIn('if (privateChatGptFile != null) create("privateQa")', GRADLE)

    def test_private_generated_assets_are_attached_only_to_private_qa(self):
        private_callbacks = "\n".join(callbacks("privateQa"))
        private_attachment = 'variant.sources.assets?.addGeneratedSourceDirectory(privateTunnel)'
        self.assertEqual(GRADLE.count(private_attachment), 1)
        self.assertIn(private_attachment, private_callbacks)
        for name in ("uiQa", "release"):
            sources = "\n".join(callbacks(name))
            self.assertNotIn("privateTunnel", sources)
            self.assertNotIn("privateClients", sources)
            self.assertIn('variant.sources.assets?.addGeneratedSourceDirectory(releaseClients)', sources)
        self.assertIn('assetDirectory.set(layout.buildDirectory.dir("generated/private-chatgpt/assets"))', GRADLE)
        self.assertIn('licenseDirectory.set(layout.buildDirectory.dir("generated/tunnel-clients/$outputName/licenses"))', GRADLE)

    def test_qa_and_release_share_required_payloads_and_credential_rejection(self):
        self.assertIn('registerAndroidClientPackaging("packageAndroidTunnelClients", "release", requireBoth = true)', GRADLE)
        verifier = block(GRADLE, 'abstract class VerifyReleaseTunnelApk')
        for asset in ("control-mcp", "control-chatgpt-tunnel"):
            self.assertIn(f'archive.getEntry("assets/{asset}") == null', verifier)
        for name, task in (("uiQa", "UiQa"), ("release", "Release")):
            source = "\n".join(callbacks(name))
            self.assertIn('variant.sources.jniLibs?.addGeneratedSourceDirectory(releaseClients)', source)
            self.assertIn(f'tasks.register<VerifyReleaseTunnelApk>("verify{task}TunnelApk")', source)
            self.assertIn(f'it.name == "assemble{task}"', source)
            self.assertIn(f'dependsOn(verify{task}TunnelApk)', source)

    def test_ui_qa_keeps_release_optimization_and_owns_profileable_overlay(self):
        release = block(GRADLE, '        release {')
        self.assertIn('isMinifyEnabled = true', release)
        self.assertIn('isShrinkResources = true', release)
        qa = block(GRADLE, 'create("uiQa")')
        self.assertIn('applicationIdSuffix = ".uiqa.cloud"', qa)
        self.assertIn('isDebuggable = false', qa)
        main = ET.parse(ROOT / 'app/src/main/AndroidManifest.xml').getroot()
        overlay = ET.parse(ROOT / 'app/src/uiQa/AndroidManifest.xml').getroot()
        self.assertIsNone(main.find('application/profileable'))
        self.assertEqual(overlay.find('application/profileable').get(ANDROID + 'shell'), 'true')
        for provider in main.findall('application/provider'):
            self.assertIn('${applicationId}', provider.get(ANDROID + 'authorities'))

    def test_every_localized_route_formats_the_compiled_mcp_origin(self):
        found = set()
        for path in (ROOT / 'app/src/main/res').glob('values*/*.xml'):
            for node in ET.parse(path).getroot().findall('string'):
                if node.get('name') != 'rc_tunnel_guide_cloudflare_route':
                    continue
                value = ''.join(node.itertext())
                self.assertEqual(value.count('%1$s'), 1, path)
                self.assertNotIn('127.0.0.1', value, path)
                self.assertNotIn(path.parent.name, found)
                found.add(path.parent.name)
        self.assertIn('values', found)
        guide = (ROOT / 'app/src/main/java/dev/aicore/app/phone/PhoneTunnelProviderGuide.kt').read_text()
        self.assertIn('context.getString(step.instructions, PhoneRuntimeEndpoints.current.mcpOrigin)', guide)


if __name__ == '__main__':
    unittest.main()
