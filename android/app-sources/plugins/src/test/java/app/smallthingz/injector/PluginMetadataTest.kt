package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PluginMetadataTest {
    private fun source() = JSONObject("""{"id":"info","name":"Info","version":"0.1","description":"Example","backend":"app","runtime":"shell","hooks":{"run":"run.sh"}}""")

    @Test fun absentAttributionIsNotInvented() {
        val manifest = PluginManifest.parse(source().toString())
        assertNull(manifest.author)
        assertNull(manifest.homepage)
    }

    @Test fun preservesDeclaredAttribution() {
        val manifest = PluginManifest.parse(source().put("author", "Example team")
            .put("homepage", "https://example.org/plugin").toString())
        assertEquals("Example team", manifest.author)
        assertEquals("https://example.org/plugin", manifest.homepage)
    }

    @Test fun rejectsNonWebActionsAndBrokenAttribution() {
        for (url in listOf("javascript:alert(1)", "file:///data/local", "https://user:password@example.org")) {
            assertThrows(IllegalArgumentException::class.java) {
                PluginManifest.parse(source().put("homepage", url).toString())
            }
        }
        for (author in listOf<Any>(true, "", "Name\nStatus: enabled")) {
            assertThrows(IllegalArgumentException::class.java) {
                PluginManifest.parse(source().put("author", author).toString())
            }
        }
    }
}
