package app.smallthingz.injector

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MiuiInventoryDeferralTest {
    private val challenge = "21e961d7-27d7-40b2-9fb7-f18e5894aca8"
    private val generation = "1aa5c79c-f824-4392-8b87-c99dd214a14c"
    private val boot = "dac16002-aabd-405f-a24f-8d58874e68a0"
    private val journal = "a".repeat(64)
    private val start = "INJECTOR_REFRESH_BOOT $challenge $boot\n"
    private val stages = "MIUI stage: starting worker (interval)\nMIUI inventory package sets differ; rescanning (3/3)\n"
    private val proof = "MIUI_INVENTORY_DEFERRED $challenge $generation $boot $journal\n"

    private fun verified(text: String, code: Int = 75) =
        verifiedMiuiInventoryDeferral(PluginOutput(code, text.toByteArray()), challenge, generation)

    @Test fun onlyCompletedBoundProofAtTheEndOfAnUntruncatedTranscriptIsAccepted() {
        val text = start + stages + proof
        assertTrue(verified(text))
        for (code in listOf(0, 1, 125, 137)) assertFalse(verified(text, code))
        for (invalid in listOf(proof, start, start + proof + proof, start + start + proof,
                text.trimEnd(), text + "late output\n", start + proof.replace(boot, generation),
                start + proof.replace(generation, boot), start + proof.replace(challenge, boot),
                start + proof.replace(journal, "g".repeat(64)), start + proof.replace(journal, journal.drop(1)),
                start + "a".repeat(PluginProcess.LOG_LIMIT) + "\n" + proof))
            assertFalse(verified(invalid))
    }

    private fun plugin(): InstalledPlugin {
        val manifest = PluginManifest.parse("""{"id":"miui-activity-retention","name":"MIUI","version":"0.1.0",
            "description":"fixture","backend":"root","runtime":"shell",
            "hooks":{"run":"hook.sh"},"triggers":{"intervalMinutes":15,"packageChanges":true}}""")
        return InstalledPlugin(manifest, File(generation), File("state"), true, sourcePin = GithubReleasePin(
            PluginCatalog.DEFAULT_CATALOG.url, "1".repeat(40), "test", "plugin.zip", MIUI_INVENTORY_PACKAGE,
            "plugins/$MIUI_RETENTION_ID/plugin.json"))
    }

    @Test fun onlyTheReviewedEnabledGenerationOnAutomaticIntervalRoutesReceivesAChallenge() {
        val p = plugin()
        val pin = requireNotNull(p.sourcePin)
        val key = "@job/$generation/packages/$challenge"
        assertTrue(acceptsMiuiInventoryProtocol(p, "interval", key))
        assertTrue(acceptsMiuiInventoryProtocol(p, "interval", "@job/$generation/interval/12"))
        for (other in listOf(p.copy(sourcePin = null), p.copy(sourcePin = pin.copy(sha256 = journal)),
                p.copy(sourcePin = pin.copy(manifestPath = "other/plugin.json")),
                p.copy(sourcePin = pin.copy(repository = "https://github.com/another/repository")),
                p.copy(enabled = false), p.copy(refreshSuppressed = true), p.copy(directory = File(boot))))
            assertFalse(acceptsMiuiInventoryProtocol(other, "interval", key))
        assertFalse(acceptsMiuiInventoryProtocol(p, "run", key))
        assertFalse(acceptsMiuiInventoryProtocol(p, "interval", challenge))
        assertFalse(acceptsMiuiInventoryProtocol(p, "boot", "@job/$generation/boot/12"))
    }

    @Test fun historicalStoredRepositoryIdentitySurvivesCatalogTransportRename() {
        val installed = plugin()
        // Persisted identity must not be derived from the current catalog constant: doing so
        // would hide a metadata rename that silently changes the existing acceptance check.
        val historical = installed.copy(sourcePin = requireNotNull(installed.sourcePin).copy(
            repository = "https://github.com/SmallThingz/injector-plugins"))
        val key = "@job/$generation/interval/12"
        assertTrue("Keep accepting the literal historical stored identity",
            acceptsMiuiInventoryProtocol(historical, "interval", key))
        assertFalse("A canonical transport URL must not become an identity alias",
            acceptsMiuiInventoryProtocol(historical.copy(sourcePin = historical.sourcePin!!.copy(
                repository = "https://github.com/ItsMeSamey/control-apps")), "interval", key))
    }

    @Test fun reviewedLocalGenerationKeepsItsOwnPayloadCheckAndDeferredInventoryHandling() {
        val local = LocalPackageProvenance(LOCAL_MIUI_ZIP_SHA256, LOCAL_MIUI_SOURCE_COMMIT, boot,
            MIUI_INVENTORY_PACKAGE, "c".repeat(64), boot, journal)
        val plugin = plugin().copy(sourcePin = null, localProvenance = local)
        val key = "@job/$generation/packages/$challenge"
        assertTrue(acceptsMiuiInventoryProtocol(plugin, "interval", key))
        assertFalse(acceptsMiuiInventoryProtocol(plugin.copy(refreshSuppressed = true), "interval", key))
        val script = PluginProcess.stageScript(generation, boot, "hook.sh", "shell", "interval", true,
            refreshChallenge = challenge, localMiuiPackage = local.reviewedPackage())
        assertTrue(script.contains("$LOCAL_MIUI_PAYLOAD_DIGEST  payload.sha256"))
        assertFalse(script.contains(MIUI_INVENTORY_PAYLOAD_DIGEST))
        val released = PluginProcess.stageScript(generation, boot, "hook.sh", "shell", "interval", true,
            refreshChallenge = challenge)
        assertTrue(released.contains("$MIUI_INVENTORY_PAYLOAD_DIGEST  payload.sha256"))
    }

    @Test fun publishedLocalPointerRequiresItsOwnIntervalForReceiptReconciliation() {
        val key = "c".repeat(64)
        val local = LocalPackageProvenance(LOCAL_MIUI_ZIP_SHA256, LOCAL_MIUI_SOURCE_COMMIT, boot,
            MIUI_INVENTORY_PACKAGE, key, boot, journal)
        val current = plugin().copy(sourcePin = null, localProvenance = local)
        var scheduledGeneration = local.predecessorGeneration
        var repairs = 0
        val ready = { scheduledGeneration == current.installationId }
        val repair = { repairs++; scheduledGeneration = current.installationId }

        // Process died after atomic pointer publication and before scheduling the new interval.
        assertNull(confirmLocalMiuiSchedule(current, key, ready, null))
        assertNull(confirmLocalMiuiSchedule(current, "other-request", ready, repair))
        assertNull(confirmLocalMiuiSchedule(current.copy(refreshSuppressed = true), key, ready, repair))
        assertEquals(0, repairs)
        assertNull(confirmLocalMiuiSchedule(current, key, ready) { /* scheduler did not install the job */ })
        assertEquals(current, confirmLocalMiuiSchedule(current, key, ready, repair))
        assertEquals(current, confirmLocalMiuiSchedule(current, key, ready, null))
        assertEquals(current, confirmLocalMiuiSchedule(current, key, ready, repair))
        assertEquals(1, repairs)
    }

    @Test fun stagedShellObtainsItsOwnBootAndClearsInheritedChallengesOnOtherRuns() {
        val script = PluginProcess.stageScript(generation, boot, "hook.sh", "shell", "interval", true,
            refreshChallenge = challenge)
        assertTrue(script.contains("export INJECTOR_REFRESH_CHALLENGE='$challenge'"))
        assertTrue(script.contains("read -r refresh_boot < /proc/sys/kernel/random/boot_id"))
        assertTrue(script.contains("printf 'INJECTOR_REFRESH_BOOT %s %s\\n' \"\$INJECTOR_REFRESH_CHALLENGE\" \"\$refresh_boot\""))
        assertTrue(PluginProcess.stageScript(generation, boot, "hook.sh", "shell", "run", true)
            .contains("unset INJECTOR_REFRESH_CHALLENGE"))
        assertThrows(IllegalArgumentException::class.java) {
            PluginProcess.stageScript(generation, boot, "hook.sh", "shell", "run", true, refreshChallenge = challenge)
        }
    }

    @Test fun exhaustedBurstGetsOnePersistedFreshScanEvenWithoutANewerHint() {
        for (hintCount in listOf(0, 10)) {
            val jobs = mutableListOf<PackageRefreshBatch>()
            val queue = PackageRefreshQueue(jobs::add)
            queue.changed(MIUI_RETENTION_ID, generation)
            val first = jobs.single()
            assertTrue(queue.started(first))
            repeat(hintCount) { queue.changed(first.id, first.generation) }
            val installed = (1..10).map { "example.app$it" }.toSet()
            var applied = emptySet<String>()
            if (verified(start + stages + proof)) queue.inventoryDeferred(first.id, generation, first.key)
            val next = jobs.last()
            assertFalse(queue.started(next))
            assertTrue(queue.waitingForActive(next))
            queue.finished(first, false)
            assertEquals(2, jobs.size)
            assertNotEquals(first.key, next.key)
            assertNotEquals(first.slot, next.slot)
            assertEquals(30_000L, next.minimumLatencyMs)
            assertTrue(applied.isEmpty())
            // Android retained this one-shot across process death. Startup and subsequent hints coalesce.
            val restarted = PackageRefreshQueue(jobs::add, restore = { next })
            repeat(10) { restarted.changed(first.id, generation) }
            assertFalse(restarted.started(first))
            assertTrue(restarted.started(next))
            applied = installed.toSet()
            restarted.finished(next, true)
            assertEquals(installed, applied)
            assertEquals(2, jobs.size)
        }
    }

    @Test fun aCommittedDeferralReconstructsOneSuccessorAcrossEitherSchedulingCrashWindow() {
        val key = "@job/$generation/packages/$challenge"
        fun create(scheduled: MutableList<PackageRefreshBatch>, restored: PackageRefreshBatch? = null) =
            PackageRefreshQueue(scheduled::add, restore = { restored })
        val firstProcess = mutableListOf<PackageRefreshBatch>()
        create(firstProcess).inventoryDeferred(MIUI_RETENTION_ID, generation, key)
        val expected = firstProcess.single()

        // If the process died before schedule, recovery derives the identical job from the receipt alone.
        val recovered = mutableListOf<PackageRefreshBatch>()
        create(recovered).inventoryDeferred(MIUI_RETENTION_ID, generation, key)
        assertEquals(expected, recovered.single())
        recovered.clear()
        // If schedule succeeded, a durable pending job or a retry already starting is sufficient.
        val queue = create(recovered, expected)
        queue.inventoryDeferred(MIUI_RETENTION_ID, generation, key)
        assertTrue(queue.started(expected))
        queue.inventoryDeferred(MIUI_RETENTION_ID, generation, key)
        assertTrue(recovered.isEmpty())
    }

    @Test fun onlyAnUnconsumedDeferralOfTheCurrentGenerationIsDurableIntent() {
        val query = PENDING_MIUI_INVENTORY_RETRY.trim().lines().joinToString(" ")
        val sql = """
            CREATE TABLE receipts(key TEXT,id TEXT,generation TEXT,event TEXT,status TEXT,revision INTEGER);
            .parameter set ?1 '$MIUI_RETENTION_ID'
            .parameter set ?2 '$generation'
            INSERT INTO receipts VALUES('source',?1,?2,'interval','$MIUI_INVENTORY_STATUS',1);
            SELECT COALESCE(($query),'none');
            INSERT INTO receipts VALUES('other',?1,'old','interval','unknown',2);
            SELECT COALESCE(($query),'none');
            INSERT INTO receipts VALUES('@job/$generation/packages/retry/$challenge',?1,?2,'interval','running',3);
            SELECT COALESCE(($query),'none');
            UPDATE receipts SET status='$MIUI_INVENTORY_STATUS' WHERE revision=3;
            SELECT COALESCE(($query),'none');
            INSERT INTO receipts VALUES('source2',?1,?2,'interval','$MIUI_INVENTORY_STATUS',4);
            INSERT INTO receipts VALUES('stop',?1,?2,'disable','unknown',5);
            SELECT COALESCE(($query),'none');
        """.trimIndent()
        val sqlite = ProcessBuilder("sqlite3", "-bail", "-batch", ":memory:").redirectErrorStream(true).start()
        sqlite.outputStream.bufferedWriter().use { it.write(sql) }
        val rows = sqlite.inputStream.bufferedReader().readText()
        assertEquals(rows, 0, sqlite.waitFor())
        assertEquals(listOf("source", "source", "none", "none", "none"), rows.trim().lines())
    }

    @Test fun repeatDeferralStopsAtPeriodicFallbackAndOldGenerationCannotReplaceANewerBatch() {
        val jobs = mutableListOf<PackageRefreshBatch>()
        val queue = PackageRefreshQueue(jobs::add)
        queue.changed(MIUI_RETENTION_ID, generation)
        val initial = jobs.single()
        // A periodic deferral upgrades a pending package hint to the bounded retry in the same slot.
        queue.inventoryDeferred(initial.id, generation, "@job/$generation/interval/11")
        val next = jobs.last()
        assertEquals(initial.slot, next.slot)
        assertTrue(next.isInventoryRetry)
        queue.inventoryDeferred(initial.id, generation, "@job/$generation/interval/11")
        assertTrue(queue.started(next))
        repeat(10) { queue.changed(next.id, generation) }
        queue.inventoryDeferred(next.id, generation, next.key)
        queue.finished(next, false)
        assertEquals(2, jobs.size)
        queue.changed(next.id, boot)
        queue.inventoryDeferred(next.id, generation, initial.key)
        assertEquals(3, jobs.size)
        assertEquals(boot, jobs.last().generation)
    }
}
