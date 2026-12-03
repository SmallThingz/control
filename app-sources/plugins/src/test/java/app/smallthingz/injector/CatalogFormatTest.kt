package app.smallthingz.injector

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogFormatTest {
    private val pin = JSONObject().put("repository", "https://github.com/example/plugins")
        .put("commit", "a".repeat(40)).put("tag", "initial").put("asset", "plugin.zip")
        .put("sha256", "b".repeat(64)).put("manifestPath", "plugin.json")
    private fun entry() = JSONObject().put("name", "Example").put("description", "A plugin.")
        .put("icon", "battery").put("release", JSONObject(pin.toString()))
    private fun document(vararg entries: JSONObject) = JSONObject().put("name", "Examples")
        .put("description", "Example catalog.").put("plugins", JSONArray(entries.toList())).toString()
    private val default = CatalogSource("https://github.com/example/default", "https://example.org/default.json", "a".repeat(64), true)

    @Test fun parsesReleaseIdentityAndBothIconKinds() {
        val parsed = CatalogDocument.parse(document(entry()))
        assertEquals("battery", parsed.entries.single().icon.builtin)
        assertEquals("initial", parsed.entries.single().release.tag)
        val custom = entry().put("icon", JSONObject().put("path", "art/icon.png").put("sha256", "C".repeat(64)))
        assertEquals("c".repeat(64), CatalogDocument.parse(document(custom)).entries.single().icon.sha256)
    }

    @Test fun missingArtifactPinAndUnpinnedImagesAreRejected() {
        val missing = entry().apply { getJSONObject("release").remove("sha256") }
        assertThrows(IllegalArgumentException::class.java) { CatalogDocument.parse(document(missing)) }
        for (icon in listOf<Any>("https://example.org/icon.png", JSONObject().put("path", "icon.png"))) {
            assertThrows(Exception::class.java) { CatalogDocument.parse(document(entry().put("icon", icon))) }
        }
    }

    @Test fun duplicateReleaseWithChangedNameDoesNotBecomeAnotherPlugin() {
        assertThrows(IllegalArgumentException::class.java) {
            CatalogDocument.parse(document(entry(), entry().put("name", "Another name")))
        }
    }

    @Test fun modifiedCatalogCannotChangeAStoredArtifactPin() {
        val original = document(entry()).toByteArray()
        val pinned = catalogDigest(original)
        verifyCatalogBytes(original, pinned)
        val changed = entry().apply { getJSONObject("release").put("sha256", "f".repeat(64)) }
        assertThrows(IllegalArgumentException::class.java) { verifyCatalogBytes(document(changed).toByteArray(), pinned) }
    }

    @Test fun defaultAlwaysExistsAndCannotBeReplacedOrDeleted() {
        assertEquals(listOf(default), decodeCatalogSources(default, "[]"))
        val forged = JSONObject().put("url", default.url).put("documentUrl", "https://other.example/catalog.json")
            .put("sha256", "f".repeat(64)).put("builtin", false)
        assertEquals(listOf(default), decodeCatalogSources(default, JSONArray().put(forged).toString()))
        assertThrows(IllegalArgumentException::class.java) { removeCatalogSource(default, listOf(default), default.url) }
    }

    @Test fun deletingCustomSourceKeepsDefaultAndRemainingPins() {
        val a = CatalogSource("https://example.org/a.json", "https://example.org/a.json", "b".repeat(64))
        val b = CatalogSource("https://example.org/b.json", "https://example.org/b.json", "c".repeat(64))
        assertEquals(listOf(default, b), removeCatalogSource(default, listOf(default, a, b), a.url))
    }
}
