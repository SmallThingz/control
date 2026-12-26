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
        val identical = image()
        // No successful write yet: use ordinary capture, even with exact raster.
        val second = store.capture(identical, pending.id, first, pending)
        assertNotEquals(pending.id, second.id)
        assertEquals(2, work.size)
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
        drain()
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
}
