package dev.aicore.app.phone.browser

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptRepositoryTest {
    private val first = "codex-9d3201ff0cc42d4c2f6e0ed556be40cdfea5b578"
    private val second = "codex-059522a14676e86f366c3b250228e16511b03cf8"
    private val site = "https://example.org"
    private val factory = "(api) => ({load(){}, unload(){}})"

    private fun record(id: String = first, origin: String = if (id == second) "all-websites" else site) = JSONObject()
        .put("id", id)
        .put("enabled", true)
        .put("factory", factory)
        .put("assets", JSONObject().put("ui/settings.json", "{}").put("theme.css", "body{}"))
        .put("package", JSONObject().put("name", "Reader").put("namespace", "test")
            .put("origin", origin).put("runAt", "document_start").put("allFrames", true))

    private fun catalog(vararg records: JSONObject) = JSONObject()
        .put("version", 1).put("autoRun", true).put("scripts", JSONArray(records.toList()))

    @Test fun decodesCompiledScriptsAndPreservesOrderedSitesAndFramePolicy() {
        val sites = JSONArray().put(site).put("https://*.example.net")
        val row = record()
        row.getJSONObject("package").put("origins", sites)
        val scripts = ScriptRepository.decode(catalog(row, record(second, "all-websites")))
        val script = scripts.getValue(first)
        assertEquals(factory, script.getString("factory"))
        assertEquals("document_start", script.getString("runAt"))
        assertTrue(script.getBoolean("allFrames"))
        assertTrue(script.getBoolean("enabled"))
        assertEquals(sites.toString(), script.getJSONArray("origins").toString())
        val owners = script.getJSONObject("storageIds")
        assertEquals(first, owners.getString(site))
        assertEquals("codex-862099d8ae7ddae81feb745d8892aefb58f3b20a", owners.getString("https://*.example.net"))
        assertEquals("all-websites", scripts.getValue(second).getJSONArray("origins").getString(0))
    }

    @Test fun globalAndIndividualSwitchesBothControlExecution() {
        val disabled = record().put("enabled", false)
        val catalog = catalog(disabled, record(second))
        assertFalse(ScriptRepository.decode(catalog).getValue(first).getBoolean("enabled"))
        catalog.put("autoRun", false)
        assertTrue(ScriptRepository.decode(catalog).values.none { it.getBoolean("enabled") })
    }

    @Test fun dataOverlaysOnlyTheMatchingScriptsSettings() {
        val prefs = """{"theme":"moon"}"""
        val input = catalog(record(), record(second))
        input.put("data", JSONObject().put("settings", JSONObject().put(first, prefs)))
        val scripts = ScriptRepository.decode(input)
        val assets = scripts.getValue(first).getJSONObject("assets")
        assertEquals(prefs, assets.getString("ui/settings.json"))
        assertEquals("body{}", assets.getString("theme.css"))
        assertEquals("{}", scripts.getValue(second).getJSONObject("assets").getString("ui/settings.json"))
        assertEquals("{}", input.getJSONArray("scripts").getJSONObject(0).getJSONObject("assets").getString("ui/settings.json"))
    }

    @Test fun scriptsOnlyPullKeepsExistingSettingsAndIgnoresEmbeddedData() {
        val incoming = catalog(record()).put("data", JSONObject().put("settings", JSONObject().put(first, "untrusted")))
        val previous = JSONObject().put(first, """{"local":true}""").put(second, "{}")
        ScriptRepository.mergeSettings(incoming, null, previous)
        val settings = incoming.getJSONObject("data").getJSONObject("settings")
        assertEquals(previous.getString(first), settings.getString(first))
        assertFalse(settings.has(second))
        assertTrue(previous.has(second))
        ScriptRepository.mergeSettings(incoming, null, null)
        assertFalse(incoming.has("data"))
    }

    @Test fun wildcardStorageChecksSchemePortAndDomainBoundaries() {
        val wildcard = "https://*.example.org"
        assertTrue(ScriptRepository.matches(wildcard, site))
        assertTrue(ScriptRepository.matches(wildcard, "https://cdn.example.org"))
        assertTrue(ScriptRepository.matches("https://*.example.*", "https://cdn.example.org"))
        for (wrong in listOf("https://notexample.org", "https://example.org.evil", "http://example.org", "https://example.org:8888")) {
            assertFalse(ScriptRepository.matches(wildcard, wrong))
        }
        assertFalse(ScriptRepository.matches("all-websites", "file:///tmp/page"))
        assertFalse(ScriptRepository.matches("all-websites", "null"))
        assertFalse(ScriptRepository.matches(site, "https://cdn.example.org"))
    }

    @Test fun explicitSecondaryOriginHasItsOwnDesktopStorageIdentity() {
        val row = record()
        val secondary = "https://other.example"
        row.getJSONObject("package").put("origins", JSONArray().put(site).put(secondary))
        val owners = ScriptRepository.decode(catalog(row)).getValue(first).getJSONObject("storageIds")
        assertEquals("codex-9692e936953cd62f69f5d99d953770bc2c087e6f", owners.getString(secondary))
    }

    @Test fun rejectsUnsupportedVersionsAndAmbiguousIdentities() {
        for (input in listOf(catalog(record()).put("version", 2), catalog(record(), record()), catalog(record("../local")))) {
            assertThrows(IllegalArgumentException::class.java) { ScriptRepository.decode(input) }
        }
    }

    @Test fun rejectsUnsafeAndMismatchedOrigins() {
        for (origin in listOf("file:///tmp/page", "https://example.org/path", "https://user@example.org")) {
            assertThrows(IllegalArgumentException::class.java) { ScriptRepository.decode(catalog(record(origin = origin))) }
        }
        for (sites in listOf(JSONArray().put("https://other.example"), JSONArray().put(site).put("all-websites"))) {
            val row = record()
            row.getJSONObject("package").put("origins", sites)
            assertThrows(IllegalArgumentException::class.java) { ScriptRepository.decode(catalog(row)) }
        }
    }
}
