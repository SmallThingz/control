package dev.aicore.app.phone.browser

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserHistoryTest {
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
        var applied = 0
            private set

        val value = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString" -> values[args!![0] as String] ?: args[1]
                "edit" -> editor()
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
                        null
                    }
                    else -> error("Unexpected preferences edit: ${method.name}")
                }
            } as SharedPreferences.Editor
        }
    }
}
