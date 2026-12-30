package dev.aicore.app.phone.browser

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Test

class BrowserHistoryTest {
    @Test
    fun unchangedHistoryReusesOneImmutableSnapshotAcrossOmniboxEdits() {
        val store=Preferences()
        val writer=BrowserHistory(store.value)
        repeat(80) { writer.record("https://example.org/$it", "Page $it") }
        val reader=BrowserHistory(store.value)
        val first=reader.recent()
        val writes=store.applied
        repeat(120) {
            assertSame(first, reader.recent())
            assertSame(first, writer.recent())
            assertSame(first[0], reader.recent(4)[0])
        }
        assertEquals(writes,store.applied)
        assertTrue(runCatching { (first as MutableList<*>).clear() }.isFailure)
        writer.record("https://example.org/next","Next")
        val changed=reader.recent()
        assertNotSame(first,changed)
        assertEquals("https://example.org/next",changed.first().url)
        assertSame(changed,writer.recent())
        writer.clear()
        assertTrue(reader.recent().isEmpty())
        assertEquals(80,first.size)
    }

    @Test
    fun exactPreferenceBytesPreventCrossStoreReuseAndObserveExternalReplacement() {
        val first=Preferences()
        val second=Preferences()
        val a=BrowserHistory(first.value)
        val b=BrowserHistory(second.value)
        a.record("https://example.org/a","A")
        val firstSnapshot=a.recent()
        b.record("https://example.org/a","A")
        assertEquals(firstSnapshot,b.recent())
        assertNotSame(firstSnapshot,b.recent())
        assertEquals(0,first.listenerCount)
        b.record("https://example.org/b","B")
        assertEquals(listOf("https://example.org/a"),a.recent().map { it.url })
        assertEquals(listOf("https://example.org/b","https://example.org/a"),b.recent().map { it.url })
        first.value.edit().putString("recent_visits","""[{"url":"https://example.org/c","title":"C"}]""").apply()
        assertEquals(listOf("https://example.org/c"),a.recent().map { it.url })
        assertEquals(1,first.listenerCount)
        first.value.edit().putString("recent_visits","bad-json").apply()
        assertEquals(0,first.listenerCount)
        assertTrue(a.recent().isEmpty())
        assertTrue(a.recent().isEmpty())
        assertEquals(listOf("https://example.org/b","https://example.org/a"),b.recent().map { it.url })
    }

    @Test
    fun existingBrowserSeesVisitsRecordedByAnotherBrowser() {
        val store = Preferences()
        val first = BrowserHistory(store.value)
        val second = BrowserHistory(store.value)

        second.record("https://example.org/second", "Second page")

        assertEquals(listOf(BrowserHistory.Entry("https://example.org/second", "Second page")), first.recent())
    }

    @Test
    fun alternatingBrowsersDoNotOverwriteEachOthersVisits() {
        val store = Preferences()
        val first = BrowserHistory(store.value)
        val second = BrowserHistory(store.value)

        first.record("https://example.org/first", "First page")
        second.record("https://example.org/second", "Second page")
        first.record("https://example.org/third", "Third page")

        val expected = listOf("third", "second", "first").map { "https://example.org/$it" }
        assertEquals(expected, BrowserHistory(store.value).recent().map { it.url })
        assertEquals(expected, second.recent().map { it.url })
    }

    @Test
    fun clearingHistoryInAnotherBrowserCannotBeUndoneByAStaleWriter() {
        val store = Preferences()
        val first = BrowserHistory(store.value)
        first.record("https://example.org/private", "Old page")
        val second = BrowserHistory(store.value)

        second.clear()
        assertTrue(first.recent().isEmpty())
        first.record("https://example.org/new", "New page")

        assertEquals(listOf("https://example.org/new"), BrowserHistory(store.value).recent().map { it.url })
        assertEquals(first.recent(), second.recent())
    }

    @Test
    fun recordingAfterAnotherBrowserClearsDoesNotResurrectOldVisits() {
        val store = Preferences()
        val first = BrowserHistory(store.value)
        first.record("https://example.org/old", "Old page")
        BrowserHistory(store.value).clear()

        // No intervening recent() call: the write itself must read the current store.
        first.record("https://example.org/new", "New page")

        assertEquals(listOf("https://example.org/new"), BrowserHistory(store.value).recent().map { it.url })
    }

    @Test
    fun unchangedHeadAfterAnotherBrowserClearsReaddsOnlyTheCurrentVisit() {
        val store = Preferences()
        val first = BrowserHistory(store.value)
        first.record("https://example.org/older", "Older page")
        first.record("https://example.org/current", "Current page")
        val second = BrowserHistory(store.value)
        second.clear()

        // Exact URL/title retry of A's cached head, with no intervening recent() call.
        first.record("https://example.org/current", "Current page")

        val expected = listOf(BrowserHistory.Entry("https://example.org/current", "Current page"))
        assertEquals(expected, BrowserHistory(store.value).recent())
        assertEquals(expected, second.recent())
    }

    @Test
    fun revisitingAFormerFirstEntryUsesCurrentOrderRatherThanStaleDuplicateShortcut() {
        val store = Preferences()
        val first = BrowserHistory(store.value)
        first.record("https://example.org/first", "First")
        val second = BrowserHistory(store.value)
        second.record("https://example.org/second", "Second")

        first.record("https://example.org/first", "First")

        assertEquals(listOf("https://example.org/first", "https://example.org/second"),
            BrowserHistory(store.value).recent().map { it.url })
    }

    @Test
    fun sharedHistoryRetainsOnlyTheLatestEightyUniqueVisits() {
        val store = Preferences()
        val browsers = listOf(BrowserHistory(store.value), BrowserHistory(store.value))
        repeat(100) { index -> browsers[index % 2].record("https://example.org/$index", "Page $index") }

        val expected = (99 downTo 20).map { "https://example.org/$it" }
        assertEquals(expected, BrowserHistory(store.value).recent().map { it.url })
        for (browser in browsers) assertEquals(expected.take(4), browser.recent(4).map { it.url })
    }

    @Test
    fun validVisitsKeepTitleSanitizingDeduplicationAndPrivacyFiltering() {
        val store = Preferences()
        val browser = BrowserHistory(store.value)
        val url = "https://example.org/page"
        browser.record(url, "  Café\n\u202e page  ")
        assertEquals(listOf(BrowserHistory.Entry(url, "Café page")), BrowserHistory(store.value).recent())
        val applied = store.applied
        browser.record(url, "Café page")
        assertEquals(applied, store.applied)
        for (invalid in listOf("http://example.org/", "$url?private=query", "$url#private", "about:blank")) {
            browser.record(invalid, "Do not save")
        }
        assertEquals(applied, store.applied)
        browser.record(url, "t".repeat(300))
        assertEquals(listOf(BrowserHistory.Entry(url, "t".repeat(120))), BrowserHistory(store.value).recent())
    }

    /** Models SharedPreferences' synchronous in-memory apply; JSON parsing remains production code. */
    private class Preferences {
        private val values = mutableMapOf<String, String>()
        private val listeners = linkedSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
        val listenerCount: Int get() = listeners.size
        var applied = 0
            private set

        val value = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString" -> values[args!![0] as String] ?: args[1]
                "edit" -> editor()
                "registerOnSharedPreferenceChangeListener" -> {
                    listeners.add(args!![0] as SharedPreferences.OnSharedPreferenceChangeListener); null
                }
                "unregisterOnSharedPreferenceChangeListener" -> {
                    listeners.remove(args!![0] as SharedPreferences.OnSharedPreferenceChangeListener); null
                }
                else -> error("Unexpected preferences call: ${method.name}")
            }
        } as SharedPreferences

        private fun editor(): SharedPreferences.Editor {
            val changes = mutableMapOf<String, String?>()
            return Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java)) { self, method, args ->
                when (method.name) {
                    "putString" -> self.also { changes[args!![0] as String] = args[1] as String? }
                    "remove" -> self.also { changes[args!![0] as String] = null }
                    "apply" -> {
                        changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
                        applied++
                        for (key in changes.keys) listeners.toList().forEach { it.onSharedPreferenceChanged(value,key) }
                        null
                    }
                    else -> error("Unexpected preferences edit: ${method.name}")
                }
            } as SharedPreferences.Editor
        }
    }
}
