package app.smallthingz.injector

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PackageRefreshTest {
    private fun source() = JSONObject("""{"id":"refresh","name":"Refresh","version":"0.1.0",
        "description":"Fixture","backend":"root","runtime":"shell",
        "hooks":{"enable":"hook","disable":"hook","run":"hook"},
        "triggers":{"intervalMinutes":15,"packageChanges":true}}""")
    private fun plugin() = InstalledPlugin(PluginManifest.parse(source().toString()),
        File("generation-one"), File("state"), true)

    @Test fun manifestOptInRequiresRunAndPeriodicFallbackAndRejectsSessions() {
        assertTrue(PluginManifest.parse(source().toString()).triggers.packageChanges)
        assertFalse(PluginManifest.parse(source().apply { remove("triggers") }.toString()).triggers.packageChanges)
        val invalid = listOf(
            source().apply { getJSONObject("hooks").remove("run") },
            source().apply { getJSONObject("triggers").remove("intervalMinutes") },
            source().put("session", JSONObject().put("protocol", "stdin-lease-v1").put("hook", "hook")),
            source().put("runtime", "native").put("backend", "app"),
            source().apply { getJSONObject("triggers").put("packageChanges", "yes") },
        )
        invalid.forEach { assertThrows(Exception::class.java) { PluginManifest.parse(it.toString()) } }
    }

    @Test fun updatePairProducesOnlyCompletedReplacementHintAndRequiresPackageUri() {
        fun hint(action: String, replacing: Boolean = false) =
            acceptsPackageHint("android.intent.action.$action", "package", "example.app", replacing)
        assertTrue(hint("PACKAGE_ADDED"))
        assertTrue(hint("PACKAGE_REMOVED"))
        assertFalse(hint("PACKAGE_REMOVED", true))
        assertFalse(hint("PACKAGE_ADDED", true))
        assertTrue(hint("PACKAGE_REPLACED", true))
        assertTrue(hint("PACKAGE_CHANGED"))
        assertFalse(acceptsPackageHint("android.intent.action.PACKAGE_ADDED", "https", "example.app", false))
        assertFalse(acceptsPackageHint("android.intent.action.PACKAGE_ADDED", "package", "", false))
        assertFalse(hint("BOOT_COMPLETED"))
    }

    @Test fun startupCatchesMissedEventsAndBurstKeepsOneStableBatchDistinctFromPeriodicBucket() {
        val jobs = mutableListOf<PackageRefreshBatch>()
        val queue = PackageRefreshQueue(jobs::add)
        // Startup uses the same offer even when the dead process saw no broadcast.
        queue.changed("refresh", "generation-one")
        repeat(20) { queue.changed("refresh", "generation-one") }
        assertEquals(1, jobs.size)
        val first = jobs.single()
        assertTrue(isPackageRefresh(first.key, "generation-one"))
        assertFalse(isPackageRefresh("@job/generation-one/interval/123", "generation-one"))
        assertTrue(queue.started(first))
        queue.finished(first, true)
        queue.changed("refresh", "generation-one") // Another install in the same interval bucket.
        assertEquals(2, jobs.size)
        assertNotEquals(first.key, jobs.last().key)
    }

    @Test fun onlyMiuiPackageCapableScheduledJobsShareThePackageBarrier() {
        val other = plugin()
        val miui = other.copy(manifest = other.manifest.copy(id = MIUI_RETENTION_ID))
        val periodic = "@job/${miui.installationId}/interval/123"
        val packageEvent = "@job/${miui.installationId}/packages/batch"

        assertTrue(usesPackageRefreshBarrier(miui, "interval", periodic))
        assertTrue(usesPackageRefreshBarrier(miui, "interval", packageEvent))
        assertTrue(usesPackageRefreshBarrier(other, "interval", packageEvent))
        assertFalse(usesPackageRefreshBarrier(other, "interval", periodic))
        assertFalse(usesPackageRefreshBarrier(miui.copy(directory = File("replacement")), "interval", periodic))
        assertFalse(usesPackageRefreshBarrier(miui, "interval", "manual"))
        assertTrue(usesPackageRefreshBarrier(miui, "boot", "@job/${miui.installationId}/boot/123"))
        assertFalse(usesPackageRefreshBarrier(other, "boot", "@job/${miui.installationId}/boot/123"))
        assertFalse(usesPackageRefreshBarrier(miui, "boot", periodic))
        val legacy = miui.copy(manifest = miui.manifest.copy(triggers = miui.manifest.triggers.copy(packageChanges = false)))
        assertFalse(usesPackageRefreshBarrier(legacy, "interval", periodic))
    }

    @Test fun unresolvedPeriodicFallbackStopsBeforeRootOrWorkerLaunch() {
        val current = plugin().let { it.copy(manifest = it.manifest.copy(id = MIUI_RETENTION_ID)) }
        val key = "@job/${current.installationId}/interval/123"
        assertTrue(usesPackageRefreshBarrier(current, "interval", key))
        assertThrows(IllegalStateException::class.java) {
            dispatchPackageRefresh(
                validate = { check(packageRefreshEligible(current, current.installationId, approved = true, blocked = true)) },
                rootReady = { throw AssertionError("root check must not run") },
                dispatch = { throw AssertionError("controller worker must not launch") },
            )
        }
    }

    @Test fun persistedPendingBatchIsReusedOnStartupRatherThanReissued() {
        val saved = PackageRefreshBatch("refresh", "generation-one", "@job/generation-one/packages/saved", 8)
        val jobs = mutableListOf<PackageRefreshBatch>()
        val queue = PackageRefreshQueue(jobs::add, restore = { saved })
        queue.changed(saved.id, saved.generation)
        assertTrue(jobs.isEmpty())
        assertTrue(queue.started(saved))
        queue.finished(saved, false)
        assertTrue(jobs.isEmpty())
    }

    @Test fun packageAddedAfterFirstInventoryScanGetsExactlyOneSuccessorWithFreshInventory() {
        val jobs = mutableListOf<PackageRefreshBatch>()
        val queue = PackageRefreshQueue(jobs::add)
        val installed = mutableSetOf("first.app")
        queue.changed("refresh", "generation-one")
        val first = jobs.single()
        assertTrue(queue.started(first))
        val firstInventory = installed.toSet()
        installed += "new.app"
        repeat(12) { queue.changed("refresh", "generation-one") }
        assertEquals(1, jobs.size) // Never cancel or replace the active JobScheduler slot.
        queue.finished(first, true)
        assertEquals(2, jobs.size)
        val next = jobs.last()
        assertNotEquals(first.key, next.key)
        assertNotEquals(first.slot, next.slot)
        assertTrue(queue.started(next))
        assertFalse("new.app" in firstInventory)
        assertTrue("new.app" in installed.toSet())
        queue.finished(first, true) // A late duplicate completion must not settle the successor.
        queue.finished(next, true)
        assertEquals(2, jobs.size)
    }

    @Test fun disableAndUnknownCompletionDiscardDirtySuccessor() {
        for (disable in listOf(false, true)) {
            val jobs = mutableListOf<PackageRefreshBatch>()
            val queue = PackageRefreshQueue(jobs::add)
            queue.changed("refresh", "generation-one")
            val first = jobs.single()
            assertTrue(queue.started(first))
            queue.changed(first.id, first.generation)
            if (disable) queue.cancel(first.id)
            queue.finished(first, success = disable) // Otherwise the controller outcome was unknown.
            assertEquals(1, jobs.size)
        }
    }

    @Test fun replacementRejectsOldQueuedBatchAndLateOldCompletion() {
        val jobs = mutableListOf<PackageRefreshBatch>()
        val queue = PackageRefreshQueue(jobs::add)
        queue.changed("refresh", "generation-one")
        val old = jobs.single()
        queue.changed("refresh", "generation-two")
        val next = jobs.last()
        assertFalse(queue.started(old))
        assertTrue(queue.started(next))
        queue.finished(old, true)
        queue.changed(next.id, next.generation)
        queue.finished(next, true)
        assertEquals(3, jobs.size)
        assertEquals("generation-two", jobs.last().generation)
    }

    @Test fun disableReplacementApprovalAndUnknownDuringRootCheckPreventDispatch() {
        val original = plugin()
        val denied = listOf(original.copy(enabled = false), original.copy(refreshSuppressed = true),
            original.copy(directory = File("generation-two")), original, original, original)
        for ((index, changed) in denied.withIndex()) {
            var current = original
            var approved = true
            var blocked = false
            var stopped = false
            var writes = 0
            val checking = CountDownLatch(1)
            val resume = CountDownLatch(1)
            val worker = Executors.newSingleThreadExecutor()
            try {
                val result = worker.submit<Boolean> {
                    try {
                        dispatchPackageRefresh(validate = {
                            check(!stopped)
                            check(packageRefreshEligible(current, original.installationId, approved, blocked))
                        }, rootReady = {
                            checking.countDown()
                            check(resume.await(5, SECONDS))
                            true
                        }, dispatch = { writes++ })
                        true
                    } catch (_: IllegalStateException) { false }
                }
                assertTrue(checking.await(5, SECONDS))
                current = changed
                if (index == 3) approved = false
                if (index == 4) blocked = true
                if (index == 5) stopped = true
                resume.countDown()
                assertFalse(result.get(5, SECONDS))
                assertEquals(0, writes)
            } finally { resume.countDown(); worker.shutdownNow() }
        }
    }

    @Test fun unavailablePriorRootNeverDispatchesAndStableAdmissionDispatchesOnce() {
        var writes = 0
        var validations = 0
        assertThrows(IllegalStateException::class.java) {
            dispatchPackageRefresh({ validations++ }, { false }, { writes++ })
        }
        assertEquals(0, writes)
        assertEquals(1, validations)
        dispatchPackageRefresh({ validations++ }, { true }, { writes++ })
        assertEquals(1, writes)
        assertEquals(3, validations)
    }

    @Test fun onePluginSchedulingFailureStillAttemptsItsFallbackAndOtherPlugins() {
        val first = plugin()
        val second = first.copy(manifest = first.manifest.copy(id = "second"))
        val calls = mutableListOf<String>()
        var failures = 0
        schedulePackageRefreshes(listOf(first, second), oneShot = {
            calls += "hint/${it.manifest.id}"
            if (it === first) error("JobScheduler rejected the one-shot")
        }, periodic = {
            calls += "periodic/${it.manifest.id}"
            if (it === first) error("Periodic scheduling also failed")
        }, failed = { failures++ })
        assertEquals(listOf("hint/refresh", "periodic/refresh", "hint/second", "periodic/second"), calls)
        assertEquals(2, failures)
    }

    @Test fun productionSqlAllowsRestoredHistoryButBlocksCurrentUnrestoredAndActiveWork() {
        val sql = StringBuilder("""
            CREATE TABLE receipts(key TEXT,id TEXT,generation TEXT,event TEXT,status TEXT,message TEXT);
            CREATE TABLE configure_dispatch(key TEXT,superseded_by TEXT);
            .parameter set ?1 'refresh'
            .parameter set ?2 'current'
            .parameter set ?3 'own'
            INSERT INTO receipts VALUES('own','refresh','current','interval','running','');
        """.trimIndent()).appendLine()
        fun sample(name: String) { sql.appendLine("SELECT '$name', EXISTS($PACKAGE_REFRESH_ACTIVE_WORK), EXISTS($UNRESTORED_ACTION);") }
        sample("clean")
        sql.appendLine("INSERT INTO receipts VALUES('old','refresh','previous','interval','unknown','');")
        sql.appendLine("INSERT INTO receipts VALUES('old-active','refresh','previous','interval','running','');")
        sample("old-generation")
        sql.appendLine("INSERT INTO receipts VALUES('exhausted','refresh','current','interval','$MIUI_INVENTORY_STATUS','$MIUI_INVENTORY_REASON');")
        sample("deferred")
        sql.appendLine("INSERT INTO receipts VALUES('lost','refresh','current','interval','unknown','');")
        sample("unrestored")
        sql.appendLine("INSERT INTO receipts VALUES('stop','refresh','current','disable','success','Completed disable');")
        sql.appendLine("INSERT INTO receipts VALUES('start','refresh','current','enable','success','Completed enable');")
        sample("restored-reenabled")
        sql.appendLine("INSERT INTO receipts VALUES('again','refresh','current','configure','unknown','');")
        sample("new-unknown")
        sql.appendLine("INSERT INTO configure_dispatch VALUES('again','confirmed-successor');")
        sample("superseded")
        sql.appendLine("INSERT INTO receipts VALUES('partial','refresh','current','interval','fail','Hook exited with code 1. Side effects may have occurred.');")
        sample("partial-failure")
        sql.appendLine("INSERT INTO receipts VALUES('another','refresh','current','interval','$MIUI_INVENTORY_STATUS','$MIUI_INVENTORY_REASON');")
        sample("deferred-after-ambiguous-exit")
        sql.appendLine("INSERT INTO receipts VALUES('stop2','refresh','current','disable','success','Completed disable');")
        sql.appendLine("INSERT INTO receipts VALUES('wait','refresh','current','interval','waiting','');")
        sample("waiting")
        val process = ProcessBuilder("sqlite3", "-batch", "-bail", ":memory:").redirectErrorStream(true).start()
        process.outputStream.bufferedWriter().use { it.append(sql) }
        val result = process.inputStream.bufferedReader().readText()
        assertEquals(result, 0, process.waitFor())
        assertEquals(listOf("clean|0|0", "old-generation|0|0", "deferred|0|0", "unrestored|0|1", "restored-reenabled|0|0",
            "new-unknown|0|1", "superseded|0|0", "partial-failure|0|1", "deferred-after-ambiguous-exit|0|1", "waiting|1|0"), result.trim().lines())
    }
}
