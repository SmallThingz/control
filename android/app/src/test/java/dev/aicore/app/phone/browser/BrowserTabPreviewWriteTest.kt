package dev.aicore.app.phone.browser

import android.graphics.Bitmap
import android.graphics.Color
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowserTabPreviewWriteTest {
    private val context = RuntimeEnvironment.getApplication()
    private val folder = File(context.noBackupFilesDir, "browser_previews")
    private val work = ArrayDeque<Runnable>()
    private val worker = Executor { work.addLast(it) }
    private fun store() = BrowserTabStore(context, worker)
    private fun image(color: Int = Color.RED, height: Int = 32) =
        Bitmap.createBitmap(256, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    private fun save(store: BrowserTabStore, id: String?) = store.save(BrowserTabSession(listOf(
        BrowserTabSession.Entry("https://fixture.invalid/page", "Fixture", id)), 0))
    private fun drain() { while (work.isNotEmpty()) work.removeFirst().run() }

    @Test fun exactCachedCaptureKeepsOneFileAndSameSessionId() {
        val store = store()
        val first = image()
        val capture = store.capture(first)
        save(store, capture.id)
        drain()
        val path = File(folder, capture.id)
        assertTrue(path.length() > 0)
        val initialBytes = path.readBytes()
        val identical = image()
        val repeat = store.capture(identical, capture.id, first, capture)
        assertSame(capture, repeat)
        save(store, repeat.id)
        assertTrue(work.isEmpty()) // neither encode nor prune queued
        assertEquals(listOf(capture.id), folder.list()!!.toList())
        assertArrayEquals(initialBytes, path.readBytes())
        assertEquals(capture.id, store.read()!!.tabs.single().preview)

        val differentPixel = image().apply { setPixel(42, 16, Color.BLUE) }
        val changed = store.capture(differentPixel, capture.id, first, capture)
        assertNotEquals(capture.id, changed.id)
        save(store, changed.id)
        assertEquals(2, work.size) // new image plus old-ID cleanup
        drain()
        assertEquals(listOf(changed.id), folder.list()!!.toList())
        assertEquals(changed.id, store.read()!!.tabs.single().preview)
    }

    @Test fun pendingFailedOrUnownedRasterCannotProveARepeat() {
        val store = store()
        val first = image()
        val pending = store.capture(first)
        save(store, pending.id)
        val identical = image()
        // No successful write yet: use ordinary capture, even with exact raster.
        val second = store.capture(identical, pending.id, first, pending)
        assertNotEquals(pending.id, second.id)
        assertEquals(3, work.size) // capture, retention prune, distinct capture
        // A fixture file blocks this store's private image directory; no successful image.
        assertFalse(folder.exists())
        check(folder.parentFile!!.isDirectory || folder.parentFile!!.mkdirs())
        folder.writeText("synthetic blocker")
        drain()
        assertTrue(folder.delete())
        val retry = store.capture(image(), pending.id, first, pending)
        assertNotEquals(pending.id, retry.id)
        drain()
        assertTrue(File(folder, retry.id).length() > 0)

        // Never treat a different pointer, changed generation or ID as the written source.
        val prior = image()
        val good = store.capture(prior)
        save(store, good.id)
        drain()
        assertSame(good, store.capture(image(), good.id, prior, good))
        assertTrue(work.isEmpty())
        val mismatch = store.capture(image(), "wrong", prior, good)
        val missing = store.capture(image(), good.id, null, good)
        val foreign = store.capture(image(), good.id, image(), good)
        val geometry = store.capture(image(height = 33), good.id, prior, good)
        prior.setPixel(4, 4, Color.BLUE)
        val mutated = store.capture(image().apply { setPixel(4, 4, Color.BLUE) }, good.id, prior, good)
        listOf(mismatch, missing, foreign, geometry, mutated).forEach { assertNotEquals(good.id, it.id) }
        assertEquals(5, work.size)
        drain()
    }

    @Test fun anotherStoresPruneCannotBeMistakenForAStillWrittenPreview() {
        val a = store()
        val raster = image()
        val original = a.capture(raster)
        save(a, original.id)
        drain()
        val b = store()
        save(b, null) // shared directory prune removes a's file
        drain()
        assertFalse(File(folder, original.id).exists())
        // a may take over again with an unrelated edit; this cannot renew the old receipt.
        save(a, null)
        drain()
        val next = a.capture(image(), original.id, raster, original)
        assertNotEquals(original.id, next.id)
        drain()
        assertTrue(File(folder, next.id).length() > 0)
    }

    @Test fun sameStoreRemovalCannotRenewADeletedReceiptAndKeptIdsRemainReusable() {
        val store = store()
        val first = image()
        val removed = store.capture(first)
        save(store, removed.id)
        drain()
        val survivor = image(Color.BLUE)
        val kept = store.capture(survivor)
        fun saveBoth(firstId: String?, secondId: String?) = store.save(BrowserTabSession(
            listOf(BrowserTabSession.Entry("https://fixture.invalid/first", "First", firstId),
                BrowserTabSession.Entry("https://fixture.invalid/second", "Second", secondId)), 0))
        saveBoth(removed.id, kept.id)
        drain()
        assertSame(removed, store.capture(image(), removed.id, first, removed))
        assertSame(kept, store.capture(image(Color.BLUE), kept.id, survivor, kept))
        assertTrue(work.isEmpty())

        // The same owner's queued pruning retires the removed ID already,
        // even if an older session re-adds its name before the worker runs.
        saveBoth(null, kept.id)
        saveBoth(removed.id, kept.id)
        assertTrue(File(folder, removed.id).isFile)
        assertSame(kept, store.capture(image(Color.BLUE), kept.id, survivor, kept))
        val replacementPixels = image()
        val replacement = store.capture(replacementPixels, removed.id, first, removed)
        assertNotEquals(removed.id, replacement.id)
        saveBoth(replacement.id, kept.id)
        drain()
        assertFalse(File(folder, removed.id).exists())
        assertTrue(File(folder, replacement.id).length() > 0)
        assertTrue(File(folder, kept.id).length() > 0)
        assertSame(replacement, store.capture(image(), replacement.id, replacementPixels, replacement))
        assertSame(kept, store.capture(image(Color.BLUE), kept.id, survivor, kept))
        assertEquals(listOf(replacement.id, kept.id), store.read()!!.tabs.map { it.preview })
        assertTrue(work.isEmpty())
    }
}
