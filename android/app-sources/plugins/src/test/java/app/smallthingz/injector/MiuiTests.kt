package app.smallthingz.injector

import java.io.File
import java.math.BigDecimal
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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

class MiuiRefreshRecoveryTest {
    @get:Rule val folder = TemporaryFolder()
    private val generation = "d64ad818-984f-4c7b-a32e-7b24ad2e51d0"
    private val boot = "acbd415d-9d85-4211-aa18-d18f808dd405"
    private val request = MiuiRefreshRecovery(generation, "1".repeat(64), 13, boot, "2".repeat(64))
    private val activeHash = "3".repeat(64)

    @Test fun proofRequestIsStrictAndChangesTheFingerprintForEveryField() {
        val args = JSONObject().put("installation_id", generation).put("package_sha256", request.packageSha256)
            .put("failed_receipt_revision", BigDecimal(13)).put("boot_id", boot).put("journal_sha256", request.journalSha256)
        assertEquals(request, MiuiRefreshRecovery.parse(args))
        assertEquals(listOf("miui-recovery", generation, request.packageSha256, "13", boot, request.journalSha256)
            .joinToString("\u0000"), request.fingerprint())
        assertEquals(request, MiuiRefreshRecovery.parse(args.put("settled_active", false)))
        val settled = MiuiRefreshRecovery.parse(args.put("settled_active", true))
        assertEquals(request.copy(settledActive = true), settled)
        assertFalse(request.fingerprint() == settled.fingerprint())
        assertThrows(Exception::class.java) { MiuiRefreshRecovery.parse(args.put("settled_active", "true")) }
        args.remove("settled_active")
        val changes = listOf(request.copy(installationId = boot), request.copy(packageSha256 = activeHash),
            request.copy(failedReceiptRevision = 14), request.copy(bootId = generation),
            request.copy(journalSha256 = activeHash))
        assertEquals(6, (changes + request).map(MiuiRefreshRecovery::fingerprint).toSet().size)
        for (value in listOf(BigDecimal(0), BigDecimal("13.5"), BigDecimal("9223372036854775808"), "13", true)) {
            args.put("failed_receipt_revision", value)
            assertThrows(Exception::class.java) { MiuiRefreshRecovery.parse(args) }
        }
    }

    @Test fun recoveryRequiresExactlyTheReviewedPackageAndLaterPeriodicFailures() {
        val primary = MiuiRefreshFailure("@job/$generation/packages/first", 13, "interval", "fail")
        val periodic = MiuiRefreshFailure("@job/$generation/interval/123", 15, "interval", "fail")
        val later = MiuiRefreshFailure("@job/$generation/interval/124", 16, "interval", "fail")
        val reviewed = request.copy(additionalPeriodicReceiptRevisions = listOf(15))
        assertEquals(listOf(primary.key, periodic.key), reviewed.reviewedFailureKeys(listOf(periodic, primary)))
        assertEquals(listOf(primary.key), request.reviewedFailureKeys(listOf(primary)))
        for (rows in listOf(listOf(primary), listOf(periodic), listOf(primary, periodic, later),
            listOf(primary, periodic.copy(key = "@job/$generation/packages/other")),
            listOf(primary, periodic.copy(key = "@job/$boot/interval/123")),
            listOf(primary, periodic.copy(key = "@job/$generation/interval/fake")),
            listOf(primary, periodic.copy(event = "boot")), listOf(primary, periodic.copy(status = "unknown")),
            listOf(primary, periodic.copy(revision = 13)))) {
            assertEquals(null, reviewed.reviewedFailureKeys(rows))
        }
        assertEquals(null, request.reviewedFailureKeys(listOf(primary, periodic)))
        assertThrows(IllegalArgumentException::class.java) {
            request.copy(additionalPeriodicReceiptRevisions = listOf(15, 15))
        }
        assertThrows(IllegalArgumentException::class.java) {
            request.copy(additionalPeriodicReceiptRevisions = listOf(12))
        }
        assertFalse(request.fingerprint() == reviewed.fingerprint())
        assertEquals(request.copy(additionalPeriodicReceiptRevisions = listOf(15, 16)).fingerprint(),
            request.copy(additionalPeriodicReceiptRevisions = listOf(16, 15)).fingerprint())
    }

    @Test fun admitsOnlyTheReviewedEnabledCatalogInstallation() {
        val manifest = PluginManifest.parse("""{"id":"$MIUI_RETENTION_ID","name":"MIUI","version":"0.1.0",
            "description":"Fixture","backend":"root","runtime":"shell",
            "hooks":{"run":"hook.sh","enable":"hook.sh","disable":"hook.sh","configure":"hook.sh"},
            "liveUpdate":{"fromSha256":"$activeHash","inspect":"hook.sh"},"triggers":{"packageChanges":true,"intervalMinutes":15}}""")
        val pin = GithubReleasePin(PluginCatalog.DEFAULT_CATALOG.url, "a".repeat(40),
            "release", "fixture.zip", request.packageSha256, "plugins/$MIUI_RETENTION_ID/plugin.json")
        val current = InstalledPlugin(manifest, File(generation), File(boot), true, sourcePin = pin)
        assertTrue(request.matches(current))
        for (stale in listOf(current.copy(directory = File(boot)), current.copy(enabled = false),
            current.copy(refreshSuppressed = true), current.copy(sourcePin = null),
            current.copy(sourcePin = pin.copy(sha256 = activeHash)),
            current.copy(sourcePin = pin.copy(repository = "https://github.com/other/plugins")))) {
            assertFalse(request.matches(stale))
        }
    }

    @Test fun knownRejectionAndWorkerPreimageDoNotCallTheInspector() {
        val rejected = assertThrows(IllegalStateException::class.java) {
            verifyMiuiRefresh(request, { output(125, "$MIUI_REFRESH_NOT_DISPATCHED\n") },
                { throw AssertionError("rejected launch must not inspect") }, {})
        }
        assertEquals(MIUI_REFRESH_NOT_DISPATCHED, rejected.message)
        var log = ""
        val preimage = "Awaiting confirmed afterimage for hide_self\n"
        assertThrows(PluginUnknown::class.java) {
            verifyMiuiRefresh(request, { output(1, preimage) }, { throw AssertionError("failed worker must not inspect") }, { log = it })
        }
        assertEquals(preimage, log)
    }

    @Test fun successfulWorkerRequiresFreshSameBootActiveProof() {
        val prior = "Verified both lists\n"
        var successLog = ""
        verifyMiuiRefresh(request, { output(0, prior) }, { challenge ->
            output(0, "MIUI_STATE $challenge $boot ACTIVE $activeHash 7\n")
        }, { successLog = it })
        assertTrue(successLog.startsWith(prior + "MIUI_STATE "))
        val rejectedProofs = listOf<(String) -> PluginOutput>(
            { c -> output(1, "MIUI_STATE $c $boot ACTIVE $activeHash 7\n") },
            { c -> output(0, "MIUI_STATE $c $generation ACTIVE $activeHash 7\n") },
            { _ -> output(0, "MIUI_STATE $generation $boot ACTIVE $activeHash 7\n") },
            { c -> output(0, "MIUI_STATE $c $boot TARGET $activeHash 7\n") },
            { c -> output(0, "MIUI_STATE $c $boot ACTIVE ${request.journalSha256} 7\n") },
            { c -> output(0, "MIUI_STATE $c $boot ACTIVE $activeHash 7\nextra\n") },
        )
        for (proof in rejectedProofs) {
            assertThrows(PluginUnknown::class.java) { verifyMiuiRefresh(request, { output(0, prior) }, proof, {}) }
        }
        val settled = request.copy(settledActive = true)
        for (digest in listOf(request.journalSha256, activeHash)) {
            verifyMiuiRefresh(settled, { output(0, prior) }, { c -> output(0, "MIUI_STATE $c $boot ACTIVE $digest 0\n") }, {})
        }
        assertThrows(PluginUnknown::class.java) {
            verifyMiuiRefresh(settled, { output(0, prior) }, { c -> output(0, "MIUI_STATE $c $generation ACTIVE ${request.journalSha256} 0\n") }, {})
        }
    }

    @Test fun digestIsCheckedUnderControllerLockAndWorkerInheritsIt() {
        val base = folder.newFolder("backend")
        val stateToken = "c3840f11-5892-4d16-9e7b-11cdfdb3c378"
        val home = File(base, "injector-$stateToken")
        val state = File(home, "state").apply { mkdirs() }
        val staged = File(home, generation).apply { mkdirs() }
        val journal = File(state, "txn.journal").apply { writeText("TXN3xx${boot}fixture") }
        val lock = File(state, "activity-retention.lock").apply { createNewFile() }
        val framework = File(base, "framework.jar").apply { writeText("framework") }
        val jar = File(staged, "activity-lists.jar").apply { writeText("payload") }
        val payload = File(staged, "payload.sha256").apply { writeText("${digest(jar)}  ${jar.name}\n") }
        val hook = File(staged, "hook.sh").apply { writeText("echo '${digest(framework)}  /system/framework/framework.jar' | sha256sum -c - >/dev/null") }
        val fakeWorker = File(base, "app_process").apply {
            writeText("""#!/bin/sh
                set -eu
                [ "${'$'}{INJECTOR_EXPLICIT_ENABLE_ID-unset}" = unset ]
                [ -e /proc/self/fd/9 ]
                if flock -n "$lock" -c true; then exit 99; fi
                [ "$*" = "/system/bin ActivityLists ${'$'}INJECTOR_EVENT $state " ]
                if [ "$3" = inspect-state ]; then
                    digest=$(sha256sum "$journal" | cut -d ' ' -f 1)
                    prefix="MIUI_STATE ${'$'}INJECTOR_INSPECT_ID $boot ACTIVE ${'$'}digest"
                    case "${'$'}PROOF_MODE" in
                        good) printf '%s 7\n' "${'$'}prefix" ;;
                        stale) printf 'MIUI_STATE $generation $boot ACTIVE %s 7\n' "${'$'}digest" ;;
                        boot) printf 'MIUI_STATE %s $generation ACTIVE %s 7\n' "${'$'}INJECTOR_INSPECT_ID" "${'$'}digest" ;;
                        inactive) printf 'MIUI_STATE %s $boot INACTIVE %s 7\n' "${'$'}INJECTOR_INSPECT_ID" "${'$'}digest" ;;
                        digest) printf 'MIUI_STATE %s $boot ACTIVE $activeHash 7\n' "${'$'}INJECTOR_INSPECT_ID" ;;
                        extra) printf '%s 7\n\n' "${'$'}prefix" ;;
                        partial) printf '%s 7' "${'$'}prefix" ;;
                        failed) printf '%s 7\n' "${'$'}prefix"; exit 1 ;;
                    esac
                    exit 0
                fi
                [ "$3" = enable ]
                [ "${'$'}{INJECTOR_INSPECT_ID-unset}" = unset ]
                echo enable >> "$base/dispatches"
                printf '%s\n' ran
            """.trimIndent() + "\n")
            setExecutable(true)
        }
        val checked = request.copy(journalSha256 = digest(journal))
        val fingerprints = listOf(hook, payload, jar).joinToString("\n") { "${digest(it)}  ${it.name}" }
        val firmwarePin = PluginProcess.miuiFrameworkFingerprint(hook.readText())
        fun launch(proof: MiuiRefreshRecovery = checked, kernelBoot: String = boot, mode: String = "good"): PluginOutput {
            val script = PluginProcess.miuiRefreshScript(stateToken, proof, fingerprints, firmwarePin, null)
                .replace("/data/local", base.path).replace("$(id -u)", "0")
                .replace("$(cat /proc/sys/kernel/random/boot_id)", kernelBoot)
                .replace("/system/framework/framework.jar", framework.path)
                .replace("/system/bin/app_process", fakeWorker.path)
            return PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", script).apply {
                environment()["INJECTOR_EXPLICIT_ENABLE_ID"] = "inherited"
                environment()["PROOF_MODE"] = mode
            })
        }
        val success = launch()
        assertEquals(success.text, 0, success.code)
        assertTrue(success.text.endsWith("ran\n"))
        assertTrue(state.list().orEmpty().none { it.startsWith("retention.") })
        assertEquals(125, launch(proof = checked.copy(journalSha256 = activeHash)).code)
        assertEquals(125, launch(kernelBoot = generation).code)
        assertEquals(125, launch(proof = checked.copy(bootId = generation), kernelBoot = generation).code)
        assertEquals(125, launch(checked.copy(settledActive = true)).code)
        journal.writeText("TXN2xx${boot}fixture")
        val settled = checked.copy(journalSha256 = digest(journal), settledActive = true)
        assertEquals(125, launch(settled.copy(settledActive = false)).code)
        assertEquals(125, launch(settled.copy(journalSha256 = activeHash)).code)
        for (mode in listOf("stale", "boot", "inactive", "digest", "extra", "partial", "failed")) {
            val rejected = launch(settled, mode = mode)
            assertEquals(mode, 125, rejected.code)
            assertEquals(mode, "$MIUI_REFRESH_NOT_DISPATCHED\n", rejected.text)
        }
        assertEquals(listOf("enable"), File(base, "dispatches").readLines())
        val settledRun = launch(settled)
        assertEquals(settledRun.text, 0, settledRun.code)
        assertEquals(listOf("enable", "enable"), File(base, "dispatches").readLines())
        assertTrue(state.list().orEmpty().none { it.startsWith("retention.") })
        jar.writeText("different staged payload")
        assertEquals(125, launch(settled).code)
        assertEquals(listOf("enable", "enable"), File(base, "dispatches").readLines())
    }

    @Test fun grantRevokedAfterPreparingTheRootCommandPreventsProcessStart() {
        val dir = folder.newFolder("prepared")
        File(dir, "hook.sh").writeText("echo '$activeHash  /system/framework/framework.jar' | sha256sum -c - >/dev/null")
        File(dir, "payload.sha256").writeText("fixture manifest")
        File(dir, "activity-lists.jar").writeText("fixture worker")
        val manifest = PluginManifest.parse("""{"id":"$MIUI_RETENTION_ID","name":"MIUI","version":"0.1.0",
            "description":"Fixture","backend":"root","runtime":"shell","hooks":{"enable":"hook.sh"}}""")
        val plugin = InstalledPlugin(manifest, dir, File(boot), true)
        var admitted = false
        assertThrows(PluginInstallCancelled::class.java) {
            PluginProcess.miuiRefresh(plugin, request, launch = { builder ->
                assertEquals(listOf("su", "-c"), builder.command().take(2))
                admitted = true
                ControlAccess.dispatchManagement({ null }) {
                    throw AssertionError("revoked management grant must not start su")
                } ?: throw PluginInstallCancelled()
            })
        }
        assertTrue(admitted)
    }

    @Test fun packageGateSettlesOnlyLinkedFailureAfterVerifiedSuccessAndKeepsTheOriginalRow() {
        val failedKey = "@job/$generation/packages/fixture"
        val otherKey = "@job/$generation/packages/other"
        val periodicKey = "@job/$generation/interval/123"
        val unresolved = PACKAGE_REFRESH_UNRESTORED.replace("\n", " ")
        val active = MIUI_REFRESH_ACTIVE_WORK.replace("\n", " ")
        val sql = """
            CREATE TABLE receipts(key TEXT UNIQUE,id TEXT,generation TEXT,event TEXT,status TEXT,message TEXT,log TEXT,revision INTEGER);
            CREATE TABLE configure_dispatch(key TEXT,superseded_by TEXT);
            CREATE TABLE verified_session_receipts(key TEXT PRIMARY KEY,verification TEXT);
            .parameter set ?1 '$MIUI_RETENTION_ID'
            .parameter set ?2 '$generation'
            INSERT INTO receipts VALUES('$failedKey',?1,?2,'interval','fail','Hook exited with code 137. Side effects may have occurred.','Killed',13);
            INSERT INTO receipts VALUES('fresh',?1,?2,'enable','success','Completed enable','worker',15);
            SELECT 'ordinary', revision FROM ($unresolved);
            INSERT INTO verified_session_receipts VALUES('$failedKey','fresh');
            SELECT 'unverified', revision FROM ($unresolved);
            UPDATE receipts SET status='unknown', message='$MIUI_REFRESH_VERIFIED', log='partial inspector output' WHERE key='fresh';
            SELECT 'unknown', group_concat(revision, ',') FROM (SELECT revision FROM ($unresolved) ORDER BY revision);
            UPDATE receipts SET status='success', log='worker and ACTIVE challenge proof' WHERE key='fresh';
            INSERT INTO receipts VALUES('$periodicKey',?1,?2,'interval','fail','Hook exited with code 7. Side effects may have occurred.','Periodic log',14);
            SELECT 'unlisted-periodic', revision FROM ($unresolved);
            INSERT INTO verified_session_receipts VALUES('$periodicKey','fresh');
            SELECT 'verified', count(*) FROM ($unresolved);
            SELECT 'original', status, revision, log FROM receipts WHERE key='$failedKey';
            SELECT 'original-periodic', status, revision, log FROM receipts WHERE key='$periodicKey';
            INSERT INTO receipts VALUES('$otherKey',?1,?2,'interval','fail','Hook exited with code 7. Side effects may have occurred.','',16);
            SELECT 'other', revision FROM ($unresolved);
            INSERT INTO receipts VALUES('old-unknown',?1,'other','run','unknown','Unconfirmed','',17);
            .parameter set ?2 fresh
            SELECT 'active-work', EXISTS($active);
        """.trimIndent() + "\n"
        val proc = ProcessBuilder("sqlite3", "-batch", "-bail", ":memory:").redirectErrorStream(true).start()
        proc.outputStream.bufferedWriter().use { it.write(sql) }
        val rows = proc.inputStream.bufferedReader().readText()
        assertEquals(rows, 0, proc.waitFor())
        assertEquals(listOf("ordinary|13", "unverified|13", "unknown|13,15", "unlisted-periodic|14", "verified|0",
            "original|fail|13|Killed", "original-periodic|fail|14|Periodic log", "other|16", "active-work|1"), rows.trim().lines())
    }

    @Test fun activeWorkIgnoresOnlyCurrentPackageUnknownOlderThanAConfirmedDisable() {
        val active = MIUI_REFRESH_ACTIVE_WORK.replace("\n", " ")
        val key = "@job/$generation/packages/older"
        val sql = """
            CREATE TABLE receipts(key TEXT UNIQUE,id TEXT,generation TEXT,event TEXT,status TEXT,message TEXT,revision INTEGER);
            CREATE TABLE configure_dispatch(key TEXT,superseded_by TEXT);
            CREATE TABLE verified_session_receipts(key TEXT PRIMARY KEY,verification TEXT);
            .parameter set ?1 '$MIUI_RETENTION_ID'
            .parameter set ?2 'recovery'
            .parameter set ?3 '$generation'
            INSERT INTO receipts VALUES('$key',?1,?3,'interval','unknown','Unconfirmed',641);
            INSERT INTO receipts VALUES('disable',?1,?3,'disable','fail','Completed disable',676);
            SELECT 'failed-disable', EXISTS($active);
            UPDATE receipts SET status='success', message='Other result' WHERE key='disable';
            SELECT 'wrong-summary', EXISTS($active);
            UPDATE receipts SET message='Completed disable', id='different-plugin' WHERE key='disable';
            SELECT 'other-plugin-disable', EXISTS($active);
            UPDATE receipts SET id=?1, generation='$boot' WHERE key='disable';
            SELECT 'other-generation-disable', EXISTS($active);
            UPDATE receipts SET generation=NULL WHERE key IN ('$key','disable');
            SELECT 'null-generation', EXISTS($active);
            UPDATE receipts SET generation=?3 WHERE key IN ('$key','disable');
            SELECT 'restored', EXISTS($active);
            UPDATE receipts SET status='running' WHERE key='$key';
            SELECT 'running', EXISTS($active);
            UPDATE receipts SET status='waiting' WHERE key='$key';
            SELECT 'waiting', EXISTS($active);
            UPDATE receipts SET status='unknown', event='run' WHERE key='$key';
            SELECT 'wrong-event', EXISTS($active);
            UPDATE receipts SET event='interval', key='@job/$generation/interval/123' WHERE key='$key';
            SELECT 'periodic', EXISTS($active);
            UPDATE receipts SET key='$key' WHERE event='interval';
            UPDATE receipts SET generation='$boot', key=replace(key,?3,'$boot');
            SELECT 'stale-generation', EXISTS($active);
            UPDATE receipts SET generation=?3, key=replace(key,'$boot',?3);
            INSERT INTO receipts VALUES('@job/$generation/packages/fresh',?1,?3,'interval','unknown','Unconfirmed',754);
            INSERT INTO receipts VALUES('later-disable',?1,?3,'disable','success','Completed disable',753);
            SELECT 'fresh-unknown', EXISTS($active);
            DELETE FROM receipts WHERE key='@job/$generation/packages/fresh';
            UPDATE receipts SET id='different-plugin';
            .parameter set ?1 'different-plugin'
            SELECT 'other-plugin', EXISTS($active);
        """.trimIndent() + "\n"
        val proc = ProcessBuilder("sqlite3", "-batch", "-bail", ":memory:").redirectErrorStream(true).start()
        proc.outputStream.bufferedWriter().use { it.write(sql) }
        val rows = proc.inputStream.bufferedReader().readText()
        assertEquals(rows, 0, proc.waitFor())
        assertEquals(listOf("failed-disable|1", "wrong-summary|1", "other-plugin-disable|1",
            "other-generation-disable|1", "null-generation|1", "restored|0", "running|1", "waiting|1",
            "wrong-event|1", "periodic|1", "stale-generation|1", "fresh-unknown|1", "other-plugin|1"),
            rows.trim().lines())
    }

    private fun output(code: Int, log: String) = PluginOutput(code, log.toByteArray())
    private fun digest(file: File) = catalogDigest(file.readBytes())
}
