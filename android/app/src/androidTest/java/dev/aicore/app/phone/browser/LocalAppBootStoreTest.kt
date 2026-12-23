package dev.aicore.app.phone.browser

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class LocalAppBootStoreTest {
    @Test fun lateOldRollbackReopensOnlyTheCurrentBootScan() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "app-boot-reconnect-").toFile()
        try {
            val store = LocalAppBootStore(directory)
            val approval = LocalAppBootApproval("notes", "a".repeat(32), "b".repeat(64))
            assertTrue(store.approve(approval))
            val scan = LocalAppBootScan()
            val old = requireNotNull(scan.begin(7) { false })
            val oldToken = requireNotNull(store.reserve(approval, 7))

            scan.stop()
            assertNull(scan.reopenAfterRelease(7)) // An explicit Stop alone has no scan to wake.
            val current = requireNotNull(scan.begin(7) { true })
            assertFalse(scan.isCurrent(old))
            assertNull(store.reserve(approval, 7)) // The new session's initial scan sees the old slot.

            assertTrue(store.releaseBeforeDispatch(approval.origin, 7, oldToken))
            assertNull(scan.reopenAfterRelease(8))
            val retry = requireNotNull(scan.reopenAfterRelease(7))
            assertSame(current, retry)
            assertTrue(retry.admitted())
            assertSame(current, scan.begin(retry.boot, retry.admitted))
            val token = requireNotNull(store.reserve(approval, 7))
            assertFalse(store.releaseBeforeDispatch(approval.origin, 7, oldToken))
            assertNotEquals(oldToken, token)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun staleApprovalRevocationReportsNoRemovalAndPreservesReplacement() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "app-boot-stale-").toFile()
        try {
            val viewer = LocalAppBootStore(directory)
            val writer = LocalAppBootStore(directory)
            val original = LocalAppBootApproval("notes", "a".repeat(32), "b".repeat(64))
            val replacement = original.copy(digest = "c".repeat(64))
            assertTrue(writer.approve(original))
            val stale = viewer.approvals().single()
            assertTrue(writer.approve(replacement))
            assertFalse(viewer.revoke(stale))
            assertEquals(listOf(replacement), writer.approvals())
            assertTrue(viewer.revoke(replacement))
            assertTrue(writer.approvals().isEmpty())
            assertFalse(viewer.revoke(replacement))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun competingStoresReserveOnceAndOnlyExactCancellationReleases() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "app-boot-race-").toFile()
        val workers = Executors.newFixedThreadPool(2)
        val go = CountDownLatch(1)
        try {
            val approval = LocalAppBootApproval("notes", "a".repeat(32), "b".repeat(64))
            assertTrue(LocalAppBootStore(directory).approve(approval))
            val ready = CountDownLatch(2)
            val contenders = List(2) {
                workers.submit<String?> {
                    val store = LocalAppBootStore(directory)
                    ready.countDown()
                    check(go.await(3, TimeUnit.SECONDS))
                    store.reserve(approval, 7)
                }
            }
            assertTrue(ready.await(3, TimeUnit.SECONDS))
            go.countDown()
            val tokens = contenders.mapNotNull { it.get(3, TimeUnit.SECONDS) }
            assertEquals(1, tokens.size)
            val store = LocalAppBootStore(directory)
            assertFalse(store.releaseBeforeDispatch(approval.origin, 8, tokens.single()))
            assertFalse(store.releaseBeforeDispatch(approval.origin, 7, "wrong"))
            assertTrue(store.releaseBeforeDispatch(approval.origin, 7, tokens.single()))
            val replacement = requireNotNull(store.reserve(approval, 7))
            assertNotEquals(tokens.single(), replacement)
            assertFalse(store.releaseBeforeDispatch(approval.origin, 7, tokens.single()))

            store.revoke(approval)
            assertNull(store.reserve(approval, 8))
            assertTrue(store.approve(approval))
            assertNull(store.reserve(approval, 7))
            assertNotNull(store.reserve(approval, 8))
        } finally {
            go.countDown()
            workers.shutdownNow()
            workers.awaitTermination(5, TimeUnit.SECONDS)
            directory.deleteRecursively()
        }
    }

    @Test fun interruptedDispatchConsumesOnlyThisInstallationsSlotForTheBoot() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "app-boot-store-").toFile()
        try {
            val writer = LocalAppBootStore(directory)
            val reader = LocalAppBootStore(directory)
            val first = LocalAppBootApproval("first", "a".repeat(32), "b".repeat(64))
            val second = LocalAppBootApproval("second", "c".repeat(32), "d".repeat(64))
            assertTrue(writer.approve(first))
            assertTrue(writer.approve(second))
            assertNull(reader.reserve(first.copy(digest = second.digest), 7))
            assertNull(reader.reserve(first.copy(origin = second.origin), 7))
            // Simulate interruption after reservation and before an outcome was recorded.
            assertNotNull(reader.reserve(first, 7))
            assertNull(LocalAppBootStore(directory).reserve(first, 7))
            assertNotNull(reader.reserve(second, 7))
            writer.revoke(first)
            assertNull(reader.reserve(first, 8))
            assertNotNull(reader.reserve(second, 8))
            assertNull(reader.reserve(second, 7))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun unreadableAppPreservesApprovalAndExplicitRevocationFreesCapacity() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "app-boot-consent-").toFile()
        try {
            val sites = File(directory, "sites").apply { mkdir() }
            val folder = File(sites, "notes").apply { mkdir() }
            File(folder, "index.html").writeText("<p>Notes</p>")
            File(folder, "start.sh").writeText("printf ready")
            val flag = File(folder, "autostart").apply { writeText("boot") }
            val apps = BrowserAppStore(sites)
            val approval = requireNotNull(LocalAppBootApproval.from(requireNotNull(apps.read("notes"))))
            val store = LocalAppBootStore(directory)
            assertTrue(store.approve(approval))
            flag.writeText("partial")
            assertNull(readApprovedLocalApp(apps, approval))
            assertEquals(listOf(approval), store.approvals())
            flag.writeText("boot")
            assertNotNull(readApprovedLocalApp(apps, approval))

            repeat(LocalAppBootStore.MAX_APPROVALS - 1) { i ->
                assertTrue(store.approve(LocalAppBootApproval("app-$i", "origin-$i", "digest-$i")))
            }
            val next = LocalAppBootApproval("next", "next-origin", "next-digest")
            assertFalse(store.approve(next))
            store.revoke(approval)
            assertTrue(store.approve(next))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun exactViewerCanReattachAndOwnerStopClosesAdmission() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val origin = UUID.randomUUID().toString().replace("-", "")
        val snapshot = BrowserAppSnapshot(BrowserApp("notes", "Notes", "<p>ready</p>", origin))
        val changed = BrowserAppSnapshot(BrowserApp("notes", "Notes", "<p>changed</p>", origin))
        LocalAppBootLink(context, snapshot).use { owner ->
            owner.observe()
            owner.markReady()
            val rejected = CountDownLatch(1)
            val wronglyReady = AtomicBoolean(false)
            requireNotNull(LocalAppBootLink.connect(context, changed)).use { wrong ->
                wrong.observe(ready = { wronglyReady.set(true) }, ended = { rejected.countDown() })
                assertTrue(rejected.await(3, TimeUnit.SECONDS))
                assertFalse(wronglyReady.get())
                assertFalse(wrong.isReady())
            }
            val firstReady = CountDownLatch(1)
            requireNotNull(LocalAppBootLink.connect(context, snapshot)).use { first ->
                first.observe(ready = { firstReady.countDown() }, ended = {})
                assertTrue(firstReady.await(3, TimeUnit.SECONDS))
                assertTrue(first.isReady())
            }
            val reopened = CountDownLatch(1)
            val stopped = CountDownLatch(1)
            val completed = AtomicBoolean(true)
            requireNotNull(LocalAppBootLink.connect(context, snapshot)).use { second ->
                second.observe(ready = { reopened.countDown() }, ended = {
                    completed.set(it)
                    stopped.countDown()
                })
                assertTrue(reopened.await(3, TimeUnit.SECONDS))
                owner.close()
                assertTrue(stopped.await(3, TimeUnit.SECONDS))
                assertFalse(completed.get())
                assertFalse(second.isReady())
            }
        }
    }

    @Test fun cleanOneShotCompletionIsDistinctFromOwnerStop() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val origin = UUID.randomUUID().toString().replace("-", "")
        val snapshot = BrowserAppSnapshot(BrowserApp("notes", "Notes", "<p>ready</p>", origin))
        LocalAppBootLink(context, snapshot).use { owner ->
            owner.observe()
            val ready = CountDownLatch(1)
            val ended = CountDownLatch(1)
            val completed = AtomicBoolean(false)
            requireNotNull(LocalAppBootLink.connect(context, snapshot)).use { viewer ->
                viewer.observe(ready = { ready.countDown() }, ended = {
                    completed.set(it)
                    ended.countDown()
                })
                owner.markReady()
                assertTrue(ready.await(3, TimeUnit.SECONDS))
                owner.finish(completed = true)
                assertTrue(ended.await(3, TimeUnit.SECONDS))
                assertTrue(completed.get())
                assertFalse(viewer.isReady())
            }
        }
    }
}
