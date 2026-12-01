package dev.aicore.app.phone

import dev.aicore.app.phone.browser.BrowserApp
import dev.aicore.app.phone.browser.BrowserAppStore
import dev.aicore.app.phone.browser.browserAppHost
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Opaque documents in the user's Apps library. Operations run on the session's worker. */
internal sealed interface PhoneSiteRequest {
    data class ListSites(val after: String?) : PhoneSiteRequest
    data class Read(val id: String, val offset: Int) : PhoneSiteRequest
    data class Put(val id: String, val title: String, val html: String) : PhoneSiteRequest
    data class Remove(val id: String) : PhoneSiteRequest

    val mutates: Boolean get() = this is Put || this is Remove

    fun execute(store: BrowserAppStore): JSONObject = when (this) {
        is ListSites -> {
            val remaining = store.list().filter { after == null || it.id > after }
            val page = remaining.take(LIST_SIZE)
            val rows = JSONArray()
            page.forEach { rows.put(JSONObject().put("id", it.id).put("title", it.title)) }
            JSONObject().put("op", "list").put("sites", rows)
                .put("next_after", if (remaining.size > page.size) page.last().id else JSONObject.NULL)
        }
        is Read -> store.read(id)?.let { readPage(it, offset) } ?: errorResult("not_found")
        is Put -> {
            // Every store field has already passed its validation. put enforces the library count
            // under its cross-process lock, so a check of list().size here would race.
            try {
                val saved = store.put(id, title, html)
                JSONObject().put("op", "put").put("id", saved.id).put("title", saved.title)
            } catch (_: IllegalArgumentException) {
                errorResult("library_full")
            }
        }
        is Remove -> JSONObject().put("op", "remove").put("id", id).put("removed", store.remove(id))
    }

    companion object {
        const val PUT_BYTES = 32 * 1024
        const val READ_BYTES = 4096
        private const val LIST_SIZE = 16
        private val slug = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")

        fun parse(body: JSONObject): PhoneSiteRequest {
            val keys = body.keys().asSequence().toSet()
            fun text(key: String) = requireNotNull(body.opt(key) as? String) { "Expected text for $key" }
            fun id(key: String) = text(key).also {
                require(it.length in 1..BrowserAppStore.MAX_ID_LENGTH && slug.matches(it)) { "Invalid mini-site ID" }
            }
            return when (text("op")) {
                "list" -> {
                    require(keys == setOf("op") || keys == setOf("op", "after"))
                    ListSites(if (body.has("after")) id("after") else null)
                }
                "read" -> {
                    require(keys == setOf("op", "id") || keys == setOf("op", "id", "offset"))
                    val offset = when (val raw = body.opt("offset")) {
                        null -> 0L
                        is Int -> raw.toLong()
                        is Long -> raw
                        else -> throw IllegalArgumentException("Expected integer byte offset")
                    }
                    require(offset in 0L..BrowserAppStore.MAX_HTML_BYTES.toLong()) { "Invalid UTF-8 byte offset" }
                    Read(id("id"), offset.toInt())
                }
                "put" -> {
                    require(keys == setOf("op", "id", "title", "html"))
                    val title = text("title")
                    require(title.isNotBlank() && title.none { it.isISOControl() } &&
                        validText(title, BrowserAppStore.MAX_TITLE_BYTES)) { "Invalid mini-site title" }
                    val html = text("html")
                    require(validText(html, PUT_BYTES)) { "HTML must be 1–32768 UTF-8 bytes" }
                    Put(id("id"), title, html)
                }
                "remove" -> {
                    require(keys == setOf("op", "id"))
                    Remove(id("id"))
                }
                else -> throw IllegalArgumentException("Unknown mini-site operation")
            }
        }

        private fun validText(text: String, max: Int): Boolean =
            text.length in 1..max && Charsets.UTF_8.newEncoder().canEncode(text) &&
                text.toByteArray(Charsets.UTF_8).size <= max

        private fun errorResult(code: String) = JSONObject().put("op", "error").put("error", code)

        private fun readPage(site: BrowserApp, offset: Int): JSONObject {
            val bytes = site.html.toByteArray(Charsets.UTF_8)
            fun boundary(at: Int) = at == bytes.size || (bytes[at].toInt() and 0xc0) != 0x80
            if (offset > bytes.size || !boundary(offset)) return errorResult("invalid_offset")
            var end = minOf(offset + READ_BYTES, bytes.size)
            while (!boundary(end)) end--
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
            return JSONObject().put("op", "read").put("id", site.id).put("title", site.title)
                .put("html", bytes.decodeToString(offset, end)).put("sha256", digest)
                .put("origin", "https://" + browserAppHost(site.originId))
                .put("offset", offset).put("total_bytes", bytes.size)
                .put("next_offset", if (end == bytes.size) JSONObject.NULL else end)
        }
    }
}
