package dev.aicore.app.phone.browser

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteScriptTest {
    private val origin = "https://news.example.org"
    private val other = "https://docs.example.org"
    private val script = JSONObject().put("factory", "factory").put("name", "Reader")
        .put("origins", JSONArray().put("https://example.net").put("https://*.example.org"))
        .put("assets", JSONObject().put("ui/settings.json", """{"theme":"sync"}"""))
    private var saved = "{}"

    private fun site(url: String = origin, writable: Boolean = true): SiteScript {
        val files = JSONArray()
        fun file(path: String, source: String) {
            files.put(JSONObject().put("path", "ui/$path").put("source", source))
        }
        file("popup.html", "<button>Read</button>")
        file("settings.mjs", "shared")
        file("popup.mjs", "popup")
        file("layout.json", """{"popup":{"header":false}}""")
        if (writable) file("settings.json", "{}")
        return SiteScript("reader", url, script, JSONObject().put("files", files), JSONObject(saved), true)
    }

    private fun SiteScript.read(surface: String = "popup") =
        request("siteUI", JSONObject().put("op", "read").put("surface", surface)) { error("Unexpected write") }
            .getJSONObject("value")

    private fun save(read: JSONObject, theme: String) = JSONObject().put("op", "save")
        .put("sha256", read.getString("sha256")).put("binding", read.getJSONObject("binding"))
        .put("settings", JSONObject().put("theme", theme))

    @Test fun wildcardOverridesAreExactAndIndependentOfSharedDefaults() {
        assertTrue(SiteScript.matches(script, origin))
        assertTrue(SiteScript.matches(script, other))
        assertFalse(SiteScript.matches(script, "https://notexample.org"))
        val initial = site().read()
        assertEquals("shared\npopup", initial.getString("js"))
        assertFalse(initial.getJSONObject("layout").getBoolean("header"))
        assertEquals(initial.getString("html"), site().read("page").getString("html"))
        val toggle = JSONObject().put("enabled", false).put("sha256", initial.getString("sha256"))
        site().request("siteEnable", toggle) { saved = it.toString() }
        val result = site().request("siteUI", save(initial, "night")) { saved = it.toString() }.getJSONObject("value")
        assertTrue(result.getBoolean("changed"))
        assertNotEquals(initial.getString("sha256"), result.getString("sha256"))
        assertEquals(result.getString("sha256"), site().read().getString("sha256"))
        assertFalse(site().summary(true).getBoolean("enabled"))
        assertTrue(site().summary(true).getBoolean("running"))
        assertEquals("night", site().read().getJSONObject("settings").getString("theme"))
        assertTrue(site(other).summary(false).getBoolean("enabled"))
        assertEquals("sync", site(other).read().getJSONObject("settings").getString("theme"))
        assertThrows(IllegalStateException::class.java) {
            site().request("siteUI", save(initial, "stale")) { error("Unexpected write") }
        }
    }

    @Test fun packageManagedSitesPreserveGlobalAndLocalScopes() {
        val request = save(site().read(), "night")
        request.getJSONObject("settings").put("sites", JSONObject().put(origin, "day"))
        site().request("siteUI", request) { saved = it.toString() }
        val fromOther = site(other).read().getJSONObject("settings")
        assertEquals("night", fromOther.getString("theme"))
        assertEquals("day", fromOther.getJSONObject("sites").getString(origin))
        assertFalse(fromOther.getJSONObject("sites").has(other))
    }

    @Test fun rejectsForeignBindingReadOnlyAndOversizedSaves() {
        val foreign = save(site().read(), "new")
        foreign.getJSONObject("binding").put("origin", other)
        for ((target, request) in listOf(
            site() to foreign,
            site(writable = false) to save(site(writable = false).read(), "new"),
            site() to save(site().read(), "é".repeat(65536))
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                target.request("siteUI", request) { error("Unexpected write") }
            }
        }
    }
}
