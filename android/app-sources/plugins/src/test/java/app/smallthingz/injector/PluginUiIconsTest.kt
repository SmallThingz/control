package app.smallthingz.injector

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PluginUiIconsTest {
    @Test fun everyBundledPluginDeclaresItsIdentityIcon() {
        val root = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .first { File(it, "plugins").isDirectory }
        val manifests = File(root, "plugins").listFiles().orEmpty()
            .map { File(it, "plugin.json") }.filter { it.isFile }
        assertTrue("Bundled plugin inventory must not be empty", manifests.isNotEmpty())
        for (file in manifests) {
            val plugin = PluginManifest.parse(file.readText())
            assertNotNull("${plugin.id} must declare its icon", plugin.presentation)
            assertNotEquals("${plugin.id} must have its own glyph", R.drawable.ic_plugin_generic, pluginIcon(plugin))
        }
    }

    private fun manifest(id: String, icon: String? = "plugin") = PluginManifest.parse(JSONObject()
        .put("id", id).put("name", id).put("version", "0.1.0").put("description", "Test")
        .put("backend", "app").put("runtime", "shell").put("hooks", JSONObject().put("run", "run.sh"))
        .apply { if (icon != null) put("ui", JSONObject().put("presentation", JSONObject().put("icon", icon))) }
        .toString())

    private fun catalog(id: String, icon: String) = CatalogDocument.parse(JSONObject()
        .put("name", "Test").put("description", "Test")
        .put("plugins", JSONArray().put(JSONObject().put("name", id).put("description", "Test").put("icon", icon)
            .put("release", GithubReleasePin("https://github.com/example/plugins", "a".repeat(40), "initial",
                "$id.zip", "b".repeat(64), "plugins/$id/plugin.json").toJson()))).toString()).entries.single()

    @Test fun oldInstalledManifestsGetDistinctBundledIconsWithoutReplacement() {
        val ids = listOf("caffeine", "internet-blocker", "sensor-blocker", "battery-charge-limit", "cpu-control",
            "miui-activity-retention", "animation-speed", "display-timeout", "system-summary")
        val icons = ids.map { pluginIcon(manifest(it)) }
        assertEquals(ids.size, icons.toSet().size)
        assertFalse(icons.contains(R.drawable.ic_plugin_generic))
        for (id in ids) assertEquals(pluginIcon(manifest(id)), pluginIcon(manifest(id, null)))
        assertEquals(R.drawable.ic_plugin_animation, pluginIcon(manifest("animation-speed", "windows")))
    }

    @Test fun catalogHomeAndTilesAcceptTheSameGlyphVocabulary() {
        for (glyph in PluginPresentationIcon.entries) {
            val wire = glyph.name.lowercase()
            val plugin = manifest("custom-plugin", wire)
            assertEquals(glyph, plugin.presentation!!.icon)
            assertEquals(glyph, PluginIconSpec.parse(wire))
            assertEquals(pluginIcon(plugin), catalogPluginIcon(catalog("custom-plugin", wire)))
            assertEquals(glyph, plugin.resolvedTileIcon())
        }
    }

    @Test fun oldGenericCatalogEntriesUseTheirStableManifestIdentity() {
        for (id in listOf("caffeine", "internet-blocker", "sensor-blocker", "system-summary")) {
            assertEquals(pluginIcon(manifest(id)), catalogPluginIcon(catalog(id, "plugin")))
        }
        assertEquals(R.drawable.ic_plugin_generic, catalogPluginIcon(catalog("unknown-plugin", "plugin")))
    }

    @Test fun explicitCustomGlyphAndTileImageAreNotReplacedByIdentityFallback() {
        val plugin = manifest("sensor-blocker", "coffee")
        assertEquals(R.drawable.ic_tile_coffee, pluginIcon(plugin))
        assertEquals(R.drawable.ic_tile_coffee, catalogPluginIcon(catalog("sensor-blocker", "coffee")))
        val image = PluginIconSpec.LocalPng("art/icon.png")
        assertEquals(image, plugin.copy(quickSettings = PluginTileSpec(image)).resolvedTileIcon())
    }
}
