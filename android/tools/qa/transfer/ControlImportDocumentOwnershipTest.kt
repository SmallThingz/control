package dev.aicore.app.phone

import android.app.Application
import android.content.ContentProvider
import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.JUnitCore
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowContentResolver

/** HOST_RESOURCE_OWNERSHIP: actual helper, framework client/AFD and a local test
 * provider. Resolver shadow ONLY observes the actual acquired client and offers
 * cancellation at that boundary; it delegates acquisition to the existing shadow.
 * No claim of Binder cancellation/provider-unblock qualification. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = Application::class,
    shadows = [ControlImportDocumentOwnershipTest.ObservedResolver::class])
class ControlImportDocumentOwnershipTest {
    private val uri = Uri.parse("content://control.import.ownership/document/a")
    private lateinit var provider: TestProvider
    private val resolver get() = RuntimeEnvironment.getApplication().contentResolver
    private val client get() = requireNotNull(ObservedResolver.client)

    @Before fun prepare() {
        listOf("ControlExportArchiveKt", "ControlExportArchiveKt\$openControlImportDocument\$1", "ControlImportRead", "ControlImportRead\$OwnedInput", "IdleSerialWorkerKt", "ControlImportDocumentOwnershipTest").forEach { name ->
            val type = javaClass.classLoader.loadClass("dev.aicore.app.phone." + name)
            val resource = requireNotNull(type.getResource("/" + type.name.replace('.', '/') + ".class"))
            println("LOADED_RESOURCE ${type.name} $resource")
        }
        ObservedResolver.client = null; ObservedResolver.afterAcquire = {}
        provider = Robolectric.buildContentProvider(TestProvider::class.java)
            .create(ProviderInfo().apply { authority = uri.authority; exported = true }).get()
    }

    @Test fun cancellationAroundAcquisitionAndOpenFailureReleaseClient() {
        val early = CancellationSignal().apply { cancel() }
        assertThrows(OperationCanceledException::class.java) { openControlImportDocument(resolver, uri, early) }
        assertNull(ObservedResolver.client); assertEquals(0, provider.opens)
        val after = CancellationSignal()
        ObservedResolver.afterAcquire = { after.cancel() }
        assertThrows(OperationCanceledException::class.java) { openControlImportDocument(resolver, uri, after) }
        assertTrue(shadowOf(client).isReleased); assertEquals(0, provider.opens)
        ObservedResolver.afterAcquire = {}
        val failure = IOException("open failed")
        provider.open = { throw failure }
        assertSame(failure, assertThrows(IOException::class.java) { openControlImportDocument(resolver, uri, CancellationSignal()) })
        assertTrue(shadowOf(client).isReleased); assertEquals(1, provider.opens)
        provider.open = { null }
        assertThrows(IllegalArgumentException::class.java) { openControlImportDocument(resolver, uri, CancellationSignal()) }
        assertTrue(shadowOf(client).isReleased); assertEquals(2, provider.opens)
    }

    @Test fun streamConstructionFailureClosesDescriptorAndClientWithSuppression() {
        val failure = IOException("create stream failed"); val cleanup = IOException("descriptor close failed")
        val afd = tracked()
        afd.createFailure = failure; afd.descriptorFailure = cleanup
        provider.open = { afd }
        assertSame(failure, assertThrows(IOException::class.java) { openControlImportDocument(resolver, uri, CancellationSignal()) })
        assertEquals(1, afd.descriptorCloses); assertEquals(0, afd.streamCloses)
        assertArrayEquals(arrayOf(cleanup), failure.suppressed)
        assertTrue(shadowOf(client).isReleased)
    }

    @Test fun boundedAssetAndClientRetainedThroughNormalOnceClose() {
        val afd = tracked(); provider.open = { afd }
        val owner = ControlImportRead({}, Executor { it.run() }, Executor { it.run() })
        val input = owner.open { openControlImportDocument(resolver, uri, CancellationSignal()) }
        assertFalse(shadowOf(client).isStable); assertFalse(shadowOf(client).isReleased)
        assertEquals(20, input.read()); assertEquals(30, input.read()); assertEquals(-1, input.read())
        input.close(); owner.cancel(); input.close()
        assertEquals(1, afd.streamCloses); assertTrue(afd.closedWhileClientHeld)
        assertTrue(shadowOf(client).isReleased)
    }

    @Test fun failedNormalCloseDiscardsStagedDraftAndReleasesClient() {
        val afd = tracked(); val failure = IOException("stream close failed")
        afd.streamFailure = failure; provider.open = { afd }
        val owner = ControlImportRead({}, Executor { it.run() }, Executor { it.run() })
        var discarded: String? = null
        assertSame(failure, assertThrows(IOException::class.java) {
            readControlImportFile<String>(open = { owner.open { openControlImportDocument(resolver, uri, CancellationSignal()) } },
                discard = { discarded = it }) { "completed draft" }
        })
        owner.cancel()
        assertEquals("completed draft", discarded); assertEquals(1, afd.streamCloses)
        assertTrue(afd.closedWhileClientHeld); assertTrue(shadowOf(client).isReleased)
    }

    @Test fun lateAcquisitionRetainsUntilQueuedCloseAndClosesOnce() {
        val queued = ArrayDeque<Runnable>(); val lane = Executor { queued.add(it) }
        val signal = CancellationSignal(); val owner = ControlImportRead(signal::cancel, lane, lane)
        val afd = tracked()
        provider.open = { owner.cancel(); afd }
        assertThrows(CancellationException::class.java) { owner.open { openControlImportDocument(resolver, uri, signal) } }
        assertFalse(shadowOf(client).isReleased); assertEquals(0, afd.streamCloses)
        while (queued.isNotEmpty()) queued.remove().run()
        owner.cancel()
        assertEquals(1, afd.streamCloses); assertTrue(afd.closedWhileClientHeld)
        assertTrue(shadowOf(client).isReleased)
    }

    @Test fun concurrentCancelAndNormalCloseRetainClientUntilCloseReturns() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val afd = tracked(); provider.open = { afd }
        afd.beforeClose = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        val closing = newIdleSerialWorker()
        val owner = ControlImportRead({}, Executor { it.run() }, closing)
        val input = owner.open { openControlImportDocument(resolver, uri, CancellationSignal()) }
        try {
            owner.cancel(); assertTrue(entered.await(5, TimeUnit.SECONDS))
            input.close()
            assertFalse(shadowOf(client).isReleased); assertEquals(1, afd.streamCloses)
        } finally {
            release.countDown(); closing.shutdown()
            assertTrue(closing.awaitTermination(5, TimeUnit.SECONDS))
        }
        assertTrue(afd.closedWhileClientHeld); assertTrue(shadowOf(client).isReleased)
        assertEquals(1, afd.streamCloses)
    }

    private fun tracked(): TrackedAsset {
        val file = File.createTempFile("document-owner-", ".bin", RuntimeEnvironment.getApplication().cacheDir)
        file.writeBytes(byteArrayOf(9, 20, 30, 8))
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        check(file.delete())
        return TrackedAsset(pfd) { !shadowOf(client).isReleased }
    }

    class TrackedAsset(pfd: ParcelFileDescriptor, private val held: () -> Boolean) : AssetFileDescriptor(pfd, 1, 2) {
        var createFailure: IOException? = null; var descriptorFailure: IOException? = null
        var streamFailure: IOException? = null; var beforeClose: () -> Unit = {}
        var descriptorCloses = 0
        private val outerCloseCalls = java.util.concurrent.atomic.AtomicInteger()
        val streamCloses get() = outerCloseCalls.get()
        private val closeDepth = ThreadLocal.withInitial { 0 }
        @Volatile var closedWhileClientHeld = false
        override fun createInputStream(): FileInputStream {
            createFailure?.let { throw it }
            return object : AutoCloseInputStream(this) {
                override fun close() {
                    val depth = closeDepth.get()
                    closeDepth.set(depth + 1)
                    try {
                        if (depth == 0) {
                            outerCloseCalls.incrementAndGet()
                            beforeClose(); closedWhileClientHeld = held()
                        } else {
                            val stack = Thread.currentThread().stackTrace
                            check(stack.any { it.className == "java.io.FileDescriptor" && it.methodName == "closeAll" })
                            println("FRAMEWORK_REENTRANT_CLOSE " + stack.joinToString(" <- "))
                        }
                        super.close()
                        if (depth == 0) streamFailure?.let { throw it }
                    } finally {
                        if (depth == 0) closeDepth.remove() else closeDepth.set(depth)
                    }
                }
            }
        }
        override fun close() { descriptorCloses++; super.close(); descriptorFailure?.let { throw it } }
    }

    class TestProvider : ContentProvider() {
        var opens = 0; var open: () -> AssetFileDescriptor? = { error("unexpected open") }
        override fun onCreate() = true
        override fun openAssetFile(uri: Uri, mode: String, signal: CancellationSignal?): AssetFileDescriptor? {
            check(mode == "r" && signal != null); opens++; return open()
        }
        override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
        override fun getType(u: Uri) = "application/octet-stream"
        override fun insert(u: Uri, v: ContentValues?): Uri? = error("unused")
        override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = error("unused")
        override fun delete(u: Uri, s: String?, a: Array<out String>?) = error("unused")
    }

    @Implements(ContentResolver::class)
    class ObservedResolver : ShadowContentResolver() {
        @Implementation override fun acquireUnstableContentProviderClient(uri: Uri): ContentProviderClient? =
            super.acquireUnstableContentProviderClient(uri).also { client = it; afterAcquire() }
        companion object {
            var client: ContentProviderClient? = null
            var afterAcquire: () -> Unit = {}
        }
    }

    companion object {
        @JvmStatic fun main(args: Array<String>) {
            check(args.isEmpty() || args.contentEquals(arrayOf("double-close-mutant")))
            val core = JUnitCore()
            val result = if (args.isEmpty()) core.run(ControlImportDocumentOwnershipTest::class.java)
                else core.run(org.junit.runner.Request.method(ControlImportDocumentOwnershipTest::class.java, "boundedAssetAndClientRetainedThroughNormalOnceClose"))
            result.failures.forEach { System.err.println(it.trace) }
            println("HOST_RESOURCE_OWNERSHIP tests=${result.runCount} failures=${result.failureCount} ignored=${result.ignoreCount} assumptions=${result.assumptionFailureCount}")
            val expectedCount = if (args.isEmpty()) 6 else 1
            kotlin.system.exitProcess(if (result.runCount == expectedCount && result.ignoreCount == 0 && result.assumptionFailureCount == 0 && result.wasSuccessful()) 0 else 1)
        }
    }
}
