package dev.aicore.app.phone.browser

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class BrowserAppStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val directory get() = File(temporary.root, "sites")
    private fun store() = BrowserAppStore(directory)

    @Test fun independentInstancesSeeCommittedTitleAndExactMarkup() {
        val writer = store()
        val viewer = store()
        val html = "<style>p{color:blue}</style>\n<p>🍊</p><script>document.title='柑橘'</script>"
        assertTrue(viewer.list().isEmpty())
        assertNull(viewer.read("notes"))
        assertFalse(writer.remove("notes"))
        val summary = writer.put("notes", "私の notes", html)
        assertEquals(BrowserAppSummary("notes", "私の notes", requireNotNull(viewer.read("notes")).originId), summary)
        writer.put("a-2", "A", "<p>A</p>")
        assertEquals(listOf("a-2", "notes"), viewer.list().map { it.id })
        val origin = requireNotNull(viewer.read("notes")).originId
        assertEquals(BrowserApp("notes", "私の notes", html, origin), viewer.read("notes"))
        writer.put("notes", "Next", "<p>new</p>")
        assertEquals(BrowserApp("notes", "Next", "<p>new</p>", origin), viewer.read("notes"))
        assertTrue(viewer.remove("notes"))
        assertNull(writer.read("notes"))
    }

    @Test fun originSurvivesCrossStoreOverwriteAndRotatesOnRecreation() {
        val first = store()
        val second = store()
        first.put("notes", "Title", "HTML")
        val original = requireNotNull(second.read("notes")).originId
        assertTrue(original.matches(Regex("[0-9a-f]{32}")))
        second.put("notes", "New title", "New HTML")
        assertEquals(original, requireNotNull(first.read("notes")).originId)
        assertTrue(first.remove("notes"))
        second.put("notes", "Title", "HTML")
        val recreated = requireNotNull(first.read("notes")).originId
        assertNotEquals(original, recreated)
        assertEquals(recreated, requireNotNull(store().read("notes")).originId)
    }

    @Test fun changeNotificationSeesCommittedRowsAndDetectsSameSlugReplacement() {
        val viewer = store()
        val snapshots = mutableListOf<List<BrowserAppSummary>>()
        val writer = BrowserAppStore(directory) { snapshots.add(viewer.list()) }
        val first = writer.put("notes", "Notes", "one")
        assertEquals(first, writer.put("notes", "Notes", "two"))
        assertFalse(writer.remove("missing"))
        assertThrows(IllegalArgumentException::class.java) { writer.put("notes", "", "bad") }
        assertTrue(writer.remove("notes"))
        val replacement = writer.put("notes", "Notes", "two")
        assertEquals(listOf(listOf(first), listOf(first), emptyList(), listOf(replacement)), snapshots)
        assertNotEquals(first.originId, replacement.originId)
        assertEquals(replacement.originId, requireNotNull(viewer.read("notes")).originId)
    }

    @Test fun legacyRecordAcquiresOneDurableOriginOnRead() {
        assertTrue(directory.mkdirs())
        java.io.DataOutputStream(File(directory, "notes.site").outputStream()).use { out ->
            out.writeInt(1)
            for (value in listOf("Old title", "Old HTML")) {
                val bytes = value.toByteArray()
                out.writeInt(bytes.size)
                out.write(bytes)
            }
        }
        val listed = store().list().single()
        val original = requireNotNull(store().read("notes"))
        assertEquals(original.originId, listed.originId)
        assertEquals("Old HTML", original.html)
        assertEquals(original, store().read("notes"))
        store().put("notes", "Updated", "New HTML")
        assertEquals(original.originId, requireNotNull(store().read("notes")).originId)
    }

    @Test fun rejectsPathsMalformedSlugsAndInvalidTextBeforeChangingExistingRecord() {
        val store = store()
        for (id in listOf("", "../x", "a/b", "/x", "%2e", "A", "-a", "a-", "a--b", "a_b", "a".repeat(65))) {
            assertThrows(IllegalArgumentException::class.java) { store.put(id, "A", "B") }
            assertThrows(IllegalArgumentException::class.java) { store.read(id) }
            assertThrows(IllegalArgumentException::class.java) { store.remove(id) }
        }
        val id = "a".repeat(BrowserAppStore.MAX_ID_LENGTH)
        val title = "é".repeat(BrowserAppStore.MAX_TITLE_BYTES / 2)
        val html = "😀".repeat(BrowserAppStore.MAX_HTML_BYTES / 4)
        store.put(id, title, html)
        val original = requireNotNull(store.read(id))
        for (bad in listOf("", "  ", "a\nb", title + "x", "\uD800")) {
            assertThrows(IllegalArgumentException::class.java) { store.put(id, bad, "x") }
        }
        for (bad in listOf("", html + "x", "\uDC00")) {
            assertThrows(IllegalArgumentException::class.java) { store.put(id, "changed", bad) }
        }
        assertEquals(original, store.read(id))
    }

    @Test fun fullStoreCanReplaceAndRemoveAndIgnoresAbandonedWrite() {
        val store = store()
        repeat(BrowserAppStore.MAX_APPS) { store.put("site-$it", "Title", "HTML") }
        File(directory, ".pending").writeText("partial")
        assertEquals(BrowserAppStore.MAX_APPS, store.list().size)
        assertThrows(IllegalArgumentException::class.java) { store.put("extra", "Title", "HTML") }
        store.put("site-0", "Updated", "Next")
        assertTrue(store.remove("site-1"))
        store.put("extra", "Extra", "Extra")
        assertEquals(BrowserAppStore.MAX_APPS, store.list().size)
    }

    @Test fun simultaneousCallersSeeWholeVersions() {
        val store = store()
        store.put("shared", "seed", "seed")
        val workers = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..4).map { index -> Callable {
                val client = store()
                repeat(12) { revision ->
                    val tag = "writer-$index-$revision"
                    client.put("shared", tag, tag)
                    val seen = requireNotNull(client.read("shared"))
                    assertEquals(seen.title, seen.html)
                }
            } }
            workers.invokeAll(tasks).forEach { it.get() }
        } finally {
            workers.shutdownNow()
        }
    }
}
