package dev.aicore.app.phone

import dev.aicore.app.phone.browser.BrowserAppSnapshot
import dev.aicore.app.phone.browser.BrowserAppStore
import java.io.File
import java.util.Properties
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonalAppsRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val files by lazy { temporary.newFolder("files") }
    private val privateRoot by lazy { temporary.newFolder("private") }
    private val repository by lazy { PersonalAppsRepository(files, privateRoot) }
    private fun selection() = PersonalAppsSelection.create("owner", "", true, "/termux/home")

    private fun generation(text: String): String {
        val id = UUID.randomUUID().toString()
        val folder = File(repository.previews, "$id/notes").apply { mkdirs() }
        File(folder, "index.html").writeText(text)
        File(folder.parentFile, ".control-preview").writeText("1")
        return id
    }

    @Test fun selectionUsesOneNonsecretDiscoverableCheckoutAndRejectsStaleSave() {
        val selected = selection()
        assertEquals("https://github.com/owner/control-apps.git", selected.remote)
        repository.save(selected, null)
        val metadata = Properties().apply { File(files, "apps-repository.properties").inputStream().use(::load) }
        assertEquals(selected.checkout, metadata.getProperty("checkout"))
        assertEquals("github-cli", metadata.getProperty("authentication"))
        val changed = PersonalAppsSelection.create("owner", "git@example.test:owner/my-apps.git", false, "/termux/home")
        assertThrows(IllegalStateException::class.java) { repository.save(changed, null) }
        assertEquals(selected, repository.read())
        repository.save(changed, selected)
        assertEquals(changed, repository.read())
    }

    @Test fun credentialsAndExecutableRemoteTransportsAreRejected() {
        for (remote in listOf("https://owner:secret@example.test/apps.git", "ext::command", "-option",
            "https://example.test/apps.git?token=secret", "ssh://owner:secret@example.test/apps.git")) {
            assertThrows(IllegalArgumentException::class.java) {
                PersonalAppsSelection.create("owner", remote, false, "/termux/home")
            }
        }
        assertEquals("ssh://git@example.test/owner/apps.git", PersonalAppsSelection.create("owner",
            "ssh://git@example.test/owner/apps.git", false, "/termux/home").remote)
    }

    @Test fun previewsHaveIndependentOriginsAndPinnedReadsSurviveRepeatedPublication() {
        val first = generation("first")
        repository.save(selection().copy(preview = first), null)
        val store = BrowserAppStore(File(privateRoot, "browser-apps"), File(files, "apps")) { revision ->
            if (revision == null) repository.previewDirectory() else repository.generationDirectory(revision)
        }
        val row = store.list().single()
        assertEquals(first, row.repositoryGeneration)
        val original = BrowserAppSnapshot(requireNotNull(store.read("notes", first)))
        val lease = repository.pin(first)
        var previous = first
        repeat(3) { index ->
            val next = generation("revision $index")
            repository.save(selection().copy(preview = next), repository.read())
            repository.cleanupPreviews(previous)
            assertNotEquals(original.app.originId, store.list().single().originId)
            assertEquals(original.revision, BrowserAppSnapshot(requireNotNull(store.read("notes", first))).revision)
            previous = next
        }
        assertEquals(lease, repository.pin(first, lease))
        repository.release(lease)
        repository.cleanupPreviews(previous)
        assertFalse(File(repository.previews, first).exists())
    }

    @Test fun localAndLegacyAppsWinWithoutReplacingRepositorySource() {
        val id = generation("repository")
        repository.save(selection().copy(preview = id), null)
        val local = File(files, "apps")
        val store = BrowserAppStore(File(privateRoot, "browser-apps"), local) { revision ->
            if (revision == null) repository.previewDirectory() else repository.generationDirectory(revision)
        }
        store.put("notes", "Legacy", "legacy")
        assertEquals("legacy", store.read("notes")?.html)
        assertNull(store.list().single().repositoryGeneration)
        val folder = File(local, "notes").apply { mkdirs() }
        File(folder, "index.html").writeText("local edit")
        assertEquals("local edit", store.read("notes")?.html)
        assertEquals("repository", store.read("notes", id)?.html)
        assertEquals("local edit", File(folder, "index.html").readText())
    }

    @Test fun cleanupPreservesUnknownOwnershipAndRemovesOnlyOwnedUnreferencedPreviews() {
        val discarded = generation("old")
        val previous = generation("previous")
        val current = generation("current")
        val unknown = File(repository.previews, UUID.randomUUID().toString()).apply { mkdirs() }
        val stage = File(repository.previews, ".receiving-abandoned").apply { mkdirs() }
        repository.save(selection().copy(preview = current), null)
        repository.cleanupPreviews(previous)
        assertFalse(File(repository.previews, discarded).exists())
        assertTrue(File(repository.previews, previous).exists())
        assertTrue(File(repository.previews, current).exists())
        assertTrue(unknown.exists())
        assertFalse(stage.exists())
        val preserved = generation("unknown lease")
        File(privateRoot, "apps-repository/viewers").mkdirs()
        File(privateRoot, "apps-repository/viewers/unknown").writeText("unreadable ownership")
        repository.cleanupPreviews(null)
        assertTrue(File(repository.previews, preserved).exists())
    }

    @Test fun failedLeaseEnumerationRetainsPreviewsAndOnlyRemovedTasksLoseTheirLease() {
        val current = generation("current")
        val removed = generation("removed task")
        val restored = generation("restorable task")
        val unknown = generation("unknown task")
        val state = PersonalAppsRepository(files, privateRoot) { setOf(22) }
        state.save(selection().copy(preview = current), null)
        state.pin(removed, taskId = 11)
        val retained = state.pin(restored, taskId = 22)
        state.pin(unknown)
        state.cleanupPreviews(null)
        assertFalse(File(state.previews, removed).exists())
        assertTrue(File(state.previews, restored).exists())
        assertTrue(File(state.previews, unknown).exists())
        assertEquals(retained, state.pin(restored, retained, 22))
        removeControlTree(File(privateRoot, "apps-repository/viewers"))
        File(privateRoot, "apps-repository/viewers").writeText("Cannot enumerate as a directory")
        state.cleanupPreviews(null)
        assertTrue(File(state.previews, restored).exists())
    }
}
