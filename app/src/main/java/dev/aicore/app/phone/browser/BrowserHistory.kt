package dev.aicore.app.phone.browser

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class BrowserHistory(private val preferences: SharedPreferences) {
    data class Entry(val url: String, val title: String) {
        val origin: String get() = checkNotNull(BrowserAddress.httpsOrigin(url))
        val label: String get() = title.ifBlank { origin }
    }

    fun recent(limit: Int = MAX_VISITS): List<Entry> = read().take(limit)

    fun record(url: String, title: String?) {
        val retained = BrowserAddress.historyUrl(url) ?: return
        val label = title.orEmpty().browserTitle()
        val entry = Entry(retained, label)
        // Other retained browser views share this store, including its clear-history action.
        val entries = read()
        if (entries.firstOrNull() == entry) return
        val updated = (listOf(entry) + entries.filterNot { it.url == retained }).take(MAX_VISITS)
        val json = JSONArray()
        updated.forEach { json.put(JSONObject().put("url", it.url).put("title", it.title)) }
        preferences.edit().putString(KEY, json.toString()).apply()
    }

    fun clear() {
        preferences.edit().remove(KEY).apply()
    }

    private fun read(): List<Entry> {
        val raw = preferences.getString(KEY, null) ?: return emptyList()
        val json = try { JSONArray(raw) } catch (_: JSONException) { return emptyList() }
        return (0 until minOf(json.length(), MAX_VISITS)).mapNotNull { index ->
            val item = json.optJSONObject(index) ?: return@mapNotNull null
            val url = BrowserAddress.historyUrl(item.optString("url")) ?: return@mapNotNull null
            Entry(url, item.optString("title").browserTitle())
        }
    }

    private companion object {
        const val KEY = "recent_visits"
        const val MAX_VISITS = 80
    }
}

private const val MAX_TITLE_LENGTH = 120

internal fun String.browserTitle(): String {
    val title = filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }.trim()
    if (title.length <= MAX_TITLE_LENGTH) return title
    val splitsPair = Character.isSurrogatePair(title[MAX_TITLE_LENGTH - 1], title[MAX_TITLE_LENGTH])
    return title.substring(0, if (splitsPair) MAX_TITLE_LENGTH - 1 else MAX_TITLE_LENGTH)
}
