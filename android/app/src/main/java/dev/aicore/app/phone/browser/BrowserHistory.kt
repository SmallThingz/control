package dev.aicore.app.phone.browser

import android.content.SharedPreferences
import java.util.Collections
import java.lang.ref.WeakReference
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class BrowserHistory(private val preferences: SharedPreferences) {
    data class Entry(val url: String, val title: String) {
        val origin: String get() = checkNotNull(BrowserAddress.httpsOrigin(url))
        val label: String get() = title.ifBlank { origin }
    }

    private data class Snapshot(val owner: WeakReference<SharedPreferences>, val raw: String, val entries: List<Entry>)

    fun recent(limit: Int = MAX_VISITS): List<Entry> = synchronized(historyLock) {
        require(limit >= 0)
        val entries = read()
        when {
            limit == 0 -> emptyList()
            limit >= entries.size -> entries
            else -> entries.subList(0, limit)
        }
    }

    fun record(url: String, title: String?) {
        val retained = BrowserAddress.historyUrl(url) ?: return
        val label = title.orEmpty().browserTitle()
        val entry = Entry(retained, label)
        synchronized(historyLock) {
            // Read the authoritative in-memory preference on every action.
            // Exact unchanged raw data reuses its validated immutable list.
            val entries = read()
            if (entries.firstOrNull() == entry) return
            val updated = ArrayList<Entry>(minOf(MAX_VISITS, entries.size + 1))
            updated.add(entry)
            for (old in entries) {
                if (old.url != retained) updated.add(old)
                if (updated.size == MAX_VISITS) break
            }
            val json = JSONArray()
            updated.forEach { json.put(JSONObject().put("url", it.url).put("title", it.title)) }
            val raw = json.toString()
            preferences.edit().putString(KEY, raw).apply()
            publishSnapshot(preferences, raw, Collections.unmodifiableList(updated))
        }
    }

    fun clear() = synchronized(historyLock) {
        preferences.edit().remove(KEY).apply()
        clearSnapshotFor(preferences)
    }

    private fun read(): List<Entry> {
        val raw = currentRaw(preferences)
        if (raw == null) {
            clearSnapshotFor(preferences)
            return emptyList()
        }
        snapshot?.let { if (it.owner.get() === preferences && it.raw == raw) return it.entries }
        val json = try { JSONArray(raw) } catch (_: JSONException) {
            publishSnapshot(preferences, raw, emptyList())
            return emptyList()
        }
        val entries = ArrayList<Entry>(minOf(json.length(), MAX_VISITS))
        for (index in 0 until minOf(json.length(), MAX_VISITS)) {
            val item = json.optJSONObject(index) ?: continue
            val url = BrowserAddress.historyUrl(item.optString("url")) ?: continue
            entries.add(Entry(url, item.optString("title").browserTitle()))
        }
        val immutable = Collections.unmodifiableList(entries)
        publishSnapshot(preferences, raw, immutable)
        return immutable
    }

    private companion object {
        // At most one process-wide parsed snapshot for the exact persistent
        // browser preference identity. No Activity or strong preference
        // reference, and identical bytes in another store never share it.
        val historyLock = Any()
        var snapshot: Snapshot? = null
        const val KEY = "recent_visits"
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changed, key ->
            if (key == KEY || key == null) synchronized(historyLock) {
                val old = snapshot
                if (old != null && old.owner.get() === changed && currentRaw(changed) != old.raw) {
                    clearSnapshot()
                }
            }
        }

        fun currentRaw(owner: SharedPreferences): String? =
            try { owner.getString(KEY, null) } catch (_: ClassCastException) { null }

        fun clearSnapshot() {
            val old = snapshot
            snapshot = null
            old?.owner?.get()?.unregisterOnSharedPreferenceChangeListener(listener)
        }

        fun clearSnapshotFor(owner: SharedPreferences) {
            val current = snapshot?.owner?.get()
            if (current == null || current === owner) clearSnapshot()
        }

        fun publishSnapshot(owner: SharedPreferences, raw: String, entries: List<Entry>) {
            if (snapshot?.owner?.get() !== owner) {
                clearSnapshot()
                owner.registerOnSharedPreferenceChangeListener(listener)
            }
            snapshot = Snapshot(WeakReference(owner), raw, entries)
            // A concurrent import or clear can happen before registration.
            // Never retain old bytes if that already replaced this store.
            if (currentRaw(owner) != raw) clearSnapshot()
        }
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
