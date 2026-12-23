package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.math.BigDecimal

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
