package dev.aicore.app.phone

import dev.aicore.app.phone.browser.BrowserAppStore
import dev.aicore.app.phone.browser.browserAppHost
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneSiteRequestTest {
    @get:Rule val temporary = TemporaryFolder()

    private val store by lazy { BrowserAppStore(temporary.newFolder()) }
    private val id = "eighteen-letters-x-more"
    private fun body(op: String, vararg fields: Pair<String, Any>) =
        JSONObject().put("op", op).apply { fields.forEach { (k, v) -> put(k, v) } }
    private fun call(op: String, vararg fields: Pair<String, Any>) =
        PhoneSiteRequest.parse(body(op, *fields)).execute(store)

    @Test fun storedOriginEditsAndRecreationAreVisibleThroughTheReadReceipt() {
        val first = call("put", "id" to id, "title" to "Demo", "html" to "<p>Hello</p>")
        assertEquals("put", first.getString("op"))
        fun origin() = call("read", "id" to id).getString("origin")
        val initial = origin()
        assertEquals("https://" + browserAppHost(store.read(id)!!.originId), initial)
        call("put", "id" to id, "title" to "Updated", "html" to "<h1>Hello</h1>")
        assertEquals(initial, origin())
        assertTrue(call("remove", "id" to id).getBoolean("removed"))
        assertFalse(call("remove", "id" to id).getBoolean("removed"))
        assertEquals("not_found", call("read", "id" to id).getString("error"))
        call("put", "id" to id, "title" to "Demo", "html" to "<p>Hello</p>")
        assertNotEquals(initial, origin())
    }

    @Test fun maximumWriteAndEscapedReadPagesFitPhoneEnvelopesAndRoundTripExactly() {
        val prefix = "\u0000".repeat(4095) + "😀"
        val html = prefix + "\n".repeat(PhoneSiteRequest.PUT_BYTES - prefix.toByteArray().size)
        val write = body("put", "id" to id, "title" to "\"".repeat(256), "html" to html)
        val action = JSONObject().put("id", "a".repeat(32)).put("target", "android")
            .put("action", "site_request").put("site_request", write)
        assertTrue(JSONObject().put("request", action).toString().toByteArray().size < 256 * 1024)
        PhoneSiteRequest.parse(write).execute(store)
        var offset = 0
        val combined = StringBuilder()
        val versions = mutableSetOf<String>()
        while (true) {
            val page = call("read", "id" to id, "offset" to offset)
            assertEquals(offset, page.getInt("offset"))
            assertEquals(PhoneSiteRequest.PUT_BYTES, page.getInt("total_bytes"))
            val chunk = page.getString("html")
            assertTrue(chunk.toByteArray().size in 1..PhoneSiteRequest.READ_BYTES)
            combined.append(chunk)
            versions += page.getString("sha256")
            val packet = JSONObject().put("session", "a".repeat(32)).put("id", "b".repeat(32))
                .put("outcome", "completed").put("site_result", page)
            assertTrue(packet.toString().toByteArray().size < 32 * 1024)
            if (page.isNull("next_offset")) break
            val next = page.getInt("next_offset")
            assertEquals(offset + chunk.toByteArray().size, next)
            offset = next
        }
        assertEquals(html, combined.toString())
        assertEquals(1, versions.size)
        assertEquals("invalid_offset", call("read", "id" to id, "offset" to 4096).getString("error"))
        assertEquals("invalid_offset", call("read", "id" to id, "offset" to 40000).getString("error"))
        store.put(id, "Store maximum", "x".repeat(BrowserAppStore.MAX_HTML_BYTES))
        val tail = call("read", "id" to id, "offset" to BrowserAppStore.MAX_HTML_BYTES - 1)
        assertEquals("x", tail.getString("html"))
        assertTrue(tail.isNull("next_offset"))
    }

    @Test fun listPagesRemainBoundedAndFullLibraryStillAllowsReplacement() {
        repeat(BrowserAppStore.MAX_APPS) { n ->
            call("put", "id" to "page-${n.toString().padStart(2, '0')}", "title" to "\\".repeat(256), "html" to "x")
        }
        var page = call("list")
        val seen = mutableListOf<String>()
        while (true) {
            val rows = page.getJSONArray("sites")
            assertEquals(16, rows.length())
            assertTrue(page.toString().toByteArray().size < 32 * 1024 - 256)
            for (i in 0 until rows.length()) seen += rows.getJSONObject(i).getString("id")
            if (page.isNull("next_after")) break
            assertEquals(seen.last(), page.getString("next_after"))
            page = call("list", "after" to seen.last())
        }
        assertEquals(store.list().map { it.id }, seen)
        assertEquals("library_full", call("put", "id" to "extra", "title" to "x", "html" to "x").getString("error"))
        assertEquals("put", call("put", "id" to seen.last(), "title" to "x", "html" to "y").getString("op"))
    }

    @Test fun rejectsInvalidInputsIncludingWrongTypesBeforeAccessingStore() {
        listOf(
            body("read", "id" to "../foo"), body("list", "after" to JSONObject.NULL),
            body("read", "id" to "a", "offset" to 0.5), body("read", "id" to "a", "offset" to -1),
            body("put", "id" to "a", "title" to "x", "html" to "é".repeat(16385)),
            body("put", "id" to "a", "title" to " ", "html" to "x"),
            body("put", "id" to "a", "title" to "x", "html" to "\uD800"),
            body("remove", "id" to "a", "path" to "/tmp/a"),
            body("fetch", "url" to "https://example.org"),
        ).forEach { input ->
            assertThrows(IllegalArgumentException::class.java) { PhoneSiteRequest.parse(input) }
        }
    }
}
