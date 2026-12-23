package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginDetailToggleStateTest {
    private fun receipt(event: String, status: String) = PluginReceipt("request", "plugin", event, status, "", 1)

    @Test fun failedEnableDoesNotOverrideAppliedStateDuringUnrelatedLoading() {
        for (loading in listOf("Loading plugin…", "Saving…", "Replacing…")) {
            val state = PluginDetailState(receipt = receipt("enable", "fail"), loading = loading)
            assertTrue("Regression requires an unrelated busy state", state.busy)
            assertNull("$loading must not display old Enable intent", state.requestedEnabled)
        }
    }

    @Test fun pendingEnableAndDisableExposeIntentWhileRunningOrWaiting() {
        for (status in listOf("running", "waiting")) {
            for (loading in listOf(null, "Enabling…", "Disabling…", "Loading plugin…")) {
                assertEquals("enable/$status/$loading", true,
                    PluginDetailState(receipt = receipt("enable", status), loading = loading).requestedEnabled)
                assertEquals("disable/$status/$loading", false,
                    PluginDetailState(receipt = receipt("disable", status), loading = loading).requestedEnabled)
            }
        }
    }

    @Test fun terminalReceiptsNeverOverrideAppliedEnablement() {
        for (status in listOf("success", "fail", "unknown", "cancelled")) {
            for (event in listOf("enable", "disable")) {
                for (loading in listOf(null, "Saving…", "Replacing…")) {
                    assertNull("$event/$status/$loading",
                        PluginDetailState(receipt = receipt(event, status), loading = loading).requestedEnabled)
                }
            }
        }
    }

    @Test fun applicationRefreshRequiresTheEnabledMiuiPackageChangeHook() {
        val state = applicationRefreshState()
        val plugin = requireNotNull(state.installed)
        assertTrue(state.showsApplicationRefresh)
        assertTrue(state.canRefreshApplications(hasUnsettledInputs = false))
        val manifest = plugin.manifest
        val ineligiblePlugins = listOf(
            null,
            plugin.copy(enabled = false),
            plugin.copy(refreshSuppressed = true),
            plugin.copy(manifest = manifest.copy(id = "another-plugin")),
            plugin.copy(manifest = manifest.copy(triggers = manifest.triggers.copy(packageChanges = false))),
            plugin.copy(manifest = manifest.copy(hooks = manifest.hooks.copy(run = null))),
        )
        for (ineligible in ineligiblePlugins) {
            val hidden = state.copy(installed = ineligible)
            assertFalse(hidden.showsApplicationRefresh)
            assertFalse(hidden.canRefreshApplications(hasUnsettledInputs = false))
        }
    }

    @Test fun applicationRefreshWaitsForActionAndSettingsStateToSettle() {
        val state = applicationRefreshState()
        val blocked = listOf(
            state.copy(loading = "Saving…"),
            state.copy(receipt = receipt("run", "running")),
            state.copy(receipt = receipt("run", "waiting")),
            state.copy(receipt = receipt("configure", "unknown")),
            state.copy(replacing = true),
            state.copy(staleUpdateOffer = true),
            state.copy(corruptInputs = true),
            state.copy(inputError = "Could not read settings"),
        )
        blocked.forEach { assertFalse(it.toString(), it.canRefreshApplications(hasUnsettledInputs = false)) }
        assertFalse(state.canRefreshApplications(hasUnsettledInputs = true))
        assertTrue(state.copy(receipt = receipt("run", "fail")).canRefreshApplications(hasUnsettledInputs = false))
    }

    private fun applicationRefreshState(): PluginDetailState {
        val manifest = PluginManifest.parse("""{
            "id":"miui-activity-retention","name":"Refresh","version":"0.1.0","description":"Fixture",
            "backend":"root","runtime":"shell","hooks":{"enable":"hook","disable":"hook","run":"hook"},
            "triggers":{"intervalMinutes":15,"packageChanges":true}
        }""")
        return PluginDetailState(manifest = manifest,
            installed = InstalledPlugin(manifest, File("installation"), File("state"), enabled = true))
    }

    @Test fun MissingReceiptAndOtherPendingEventsHaveNoEnableIntent() {
        assertNull(PluginDetailState(loading = "Loading plugin…").requestedEnabled)
        for (status in listOf("running", "waiting")) {
            for (event in listOf("run", "boot", "interval")) {
                assertNull(PluginDetailState(receipt = receipt(event, status)).requestedEnabled)
            }
        }
    }
}

class PluginStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val raw = """{"id":"custom.task","name":"Task","version":"1","description":"Example","backend":"app","runtime":"binary","hooks":{"run":"bin/task"}}"""
    private val payload = byteArrayOf(0, -1, 10, 42)
    private fun archive(manifest: String = raw, path: String = "bin/task"): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, data) in listOf("plugin.json" to manifest.toByteArray(), path to payload)) {
                zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test fun explicitReplacementAndRunExclusion() {
        val root = temp.newFolder()
        val store = PluginStore(root)
        val id = "custom.task"
        val first = store.install(archive().inputStream())
        assertFalse(first.enabled)
        assertArrayEquals(payload, File(first.directory, "bin/task").readBytes())
        assertEquals(first, PluginStore(root).get(id))
        File(first.stateDirectory, "prior").writeText("saved")
        assertThrows(IllegalStateException::class.java) { store.install(archive().inputStream()) }
        store.setEnabled(id, true)
        assertThrows(IllegalStateException::class.java) { store.install(archive().inputStream(), true) }
        assertThrows(IllegalStateException::class.java) { store.remove(id) }
        store.setEnabled(id, false)
        store.claimRun(id).use {
            assertThrows(IllegalStateException::class.java) { PluginStore(root).remove(id) }
        }
        val next = store.install(archive(raw.replace("\"1\"", "\"2\"")).inputStream(), true)
        assertNotEquals(first.installationId, next.installationId)
        assertEquals("saved", File(next.stateDirectory, "prior").readText())
        assertEquals(listOf(next), store.list())
        store.remove(id)
        assertTrue(store.list().isEmpty())
        assertFalse(next.stateDirectory.exists())
    }

    @Test fun uncertainControllerRemovalRetainsEvidenceUntilFencedDisable() {
        val root = temp.newFolder("registry")
        val store = PluginStore(root)
        val pkg = archive("""{"id":"custom.task","name":"Controller","version":"1","description":"Fixture",
            "backend":"root","runtime":"binary","hooks":{"run":"bin/task","disable":"bin/task",
            "configure":"bin/task","inspect":"bin/task"}}""")
        val old = store.install(pkg.inputStream())
        val id = old.manifest.id
        val generation = old.installationId
        val pointer = File(root, "installed/$id")
        val savedPointer = pointer.readText()
        val evidence = File(old.stateDirectory, "evidence").apply { writeText("original") }
        val db = temp.newFile("receipts.db")
        fun sql(command: String): String {
            val process = ProcessBuilder("sqlite3", "-batch", "-bail", db.path).redirectErrorStream(true).start()
            process.outputStream.bufferedWriter().use { it.appendLine(command) }
            val result = process.inputStream.bufferedReader().readText()
            assertEquals(result, 0, process.waitFor())
            return result.trim()
        }
        sql("CREATE TABLE receipts(key TEXT,id TEXT,generation TEXT,event TEXT,status TEXT);" +
            "CREATE TABLE configure_dispatch(key TEXT,superseded_by TEXT);")
        fun record(key: String, event: String, status: String) {
            sql("INSERT INTO receipts VALUES('$key','$id','$generation','$event','$status');")
        }
        fun remove() = store.removeChecked(id, generation) {
            assertThrows(PluginBusy::class.java) { store.claimRun(id).close() }
            sql(".parameter set ?1 '$id'\n.parameter set ?2 '$generation'\n$BLOCK_CONTROLLER_REMOVAL;").isEmpty()
        }
        val base = temp.newFolder("backend")
        val state = old.stateDirectory.name
        val staged = File(base, "injector-$state/$generation").apply { mkdirs() }
        File(staged, "plugin.json").writeText("{}")
        File(staged, "bin").mkdir()
        val writes = File(base, "writes")
        File(staged, "bin/task").writeText("""#!/bin/sh
            set -eu
            if [ "${'$'}{INJECTOR_INPUT_hold:-no}" = yes ]; then echo admitted; read release < gate; fi
            echo "${'$'}INJECTOR_EVENT" >> "${writes.path}"
        """.trimIndent())
        val gate = File(staged, "gate")
        assertEquals(0, ProcessBuilder("mkfifo", gate.path).start().waitFor())
        fun script(event: String, permit: File, inputs: String = "{}") = PluginProcess.stageScript(generation, state,
            "bin/task", "binary", event, true, inputs, permit).replace("/data/local", base.path).replace("$(id -u)", "0")
        val latePermit = temp.newFile("late")
        val enteredPermit = temp.newFile("entered")
        val delayed = ProcessBuilder("/bin/sh", "-c", "echo waiting; read release\n" + script("run", latePermit)).start()
        val entered = ProcessBuilder("/bin/sh", "-c", script("run", enteredPermit, """{"hold":"yes"}""")).start()
        try {
            assertEquals("waiting", delayed.inputStream.bufferedReader().readLine())
            assertEquals("admitted", entered.inputStream.bufferedReader().readLine())
            record("late", "run", "unknown")
            record("entered", "run", "unknown")
            assertThrows(ControllerRemovalBlocked::class.java) { store.remove(id) }
            assertThrows(ControllerRemovalBlocked::class.java) { remove() }
            check(latePermit.delete() && enteredPermit.delete())
            fun disable(key: String): Int {
                val result = PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", script("disable", temp.newFile(key))))
                record(key, "disable", if (result.code == 0) "success" else "fail")
                return result.code
            }
            assertNotEquals(0, disable("busy-stop"))
            assertThrows(ControllerRemovalBlocked::class.java) { remove() }
            assertEquals(savedPointer, pointer.readText())
            assertEquals("original", evidence.readText())
            gate.writeText("release\n")
            assertEquals(0, entered.waitFor())
            assertEquals(0, disable("confirmed-stop"))
            remove()
            assertNull(store.get(id))
            val successor = store.install(pkg.inputStream())
            assertNotEquals(generation, successor.installationId)
            assertNotEquals(state, successor.stateDirectory.name)
            delayed.outputStream.bufferedWriter().use { it.appendLine("release") }
            assertNotEquals(0, delayed.waitFor())
            assertEquals(listOf("run", "disable"), writes.readLines())
            assertEquals("2", sql("SELECT COUNT(*) FROM receipts WHERE event='run' AND status='unknown';"))
        } finally {
            delayed.destroyForcibly()
            entered.destroyForcibly()
        }
    }

    @Test fun malformedImportsLeaveInstalledVersionIntact() {
        val store = PluginStore(temp.newFolder())
        val first = store.install(archive().inputStream())
        val link = archive()
        val header = (0 until link.size - 46).last { i -> link[i] == 80.toByte() && link[i+1] == 75.toByte() && link[i+2] == 1.toByte() && link[i+3] == 2.toByte() }
        link[header + 41] = 0xa0.toByte()
        for (bad in listOf(archive(path = "../outside"), archive(path = "/outside"), archive(path = "other"), link, archive().copyOf(20))) {
            assertThrows(Exception::class.java) { store.install(bad.inputStream(), true) }
            assertEquals(first, store.get(first.manifest.id))
        }
    }

    @Test fun rejectsInvalidSchedulesAndHookPaths() {
        val scheduled = raw.dropLast(1) + ""","triggers":{"intervalMinutes":15,"boot":true}}"""
        assertEquals(PluginTriggers(true, 15, false), PluginManifest.parse(scheduled).triggers)
        for (bad in listOf(scheduled.replace("15", "14"), raw.replace("bin/task", "../task"), raw.replace("custom.task", "../id"))) {
            assertThrows(IllegalArgumentException::class.java) { PluginManifest.parse(bad) }
        }
    }

    @Test fun installsAndRemovesNativeToolSizedPayload() {
        val archive = temp.newFile("native-tool.zip")
        val length = 84_714_304L
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("plugin.json")); zip.write(raw.toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("bin/task"))
            val block = ByteArray(8192) { 90 }
            var left = length
            while (left > 0) {
                val count = minOf(left, block.size.toLong()).toInt()
                zip.write(block, 0, count)
                left -= count
            }
            zip.closeEntry()
        }
        val store = PluginStore(temp.newFolder())
        val plugin = archive.inputStream().use { store.install(it) }
        val binary = File(plugin.directory, "bin/task")
        assertEquals(length, binary.length())
        RandomAccessFile(binary, "r").use { file ->
            assertEquals(90, file.read())
            file.seek(length - 1)
            assertEquals(90, file.read())
        }
        store.remove(plugin.manifest.id)
        assertFalse(binary.exists())
    }
}

class PluginZipImportTest {
    @get:Rule val temp = TemporaryFolder()
    private val raw = """{"id":"zip-plugin","name":"ZIP plugin","version":"0.1.0","description":"Fixture",
        "backend":"root","runtime":"binary","hooks":{"enable":"worker","disable":"worker","configure":"worker"},
        "session":{"protocol":"stdin-lease-v1","hook":"worker"},
        "ui":{"inputs":[{"id":"limit","label":"Limit","type":"slider","min":0,"max":100,"default":80}]}}"""
    private fun archive(hook: String = "old", manifest: String = raw) = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            for ((name, text) in listOf("plugin.json" to manifest, "worker" to hook)) {
                zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
            }
        }
    }.toByteArray()

    private class Fixture(val store: PluginStore, val importer: PluginZipImport, val old: InstalledPlugin, val cache: File)
    private fun fixture(): Fixture {
        val store = PluginStore(temp.newFolder())
        val bytes = archive()
        val pin = GithubReleasePin("https://github.com/example/plugins", "a".repeat(40), "fixture", "fixture.zip",
            catalogDigest(bytes), "plugin.json")
        val old = store.installChecked(bytes.inputStream(), false, PluginManifest.parse(raw), null, null, pin)
        PluginInputs.save(store, old, mapOf("limit" to 73))
        val cache = temp.newFolder()
        return Fixture(store, PluginZipImport(store, cache), old, cache)
    }

    @Test fun duplicateSelectionOnlyReviewsThenExplicitReplacementKeepsInputsAndDropsCatalogPin() {
        val f = fixture()
        val bytes = archive("new")
        val selection = f.importer.select(bytes.inputStream())
        val review = requireNotNull(selection.review)
        assertEquals(f.old.installationId, review.installationId)
        assertEquals(f.old.installationId, f.store.get("zip-plugin")!!.installationId)
        assertEquals(f.old.sourcePin, f.store.get("zip-plugin")!!.sourcePin)
        assertEquals("old", File(f.old.directory, "worker").readText())
        assertEquals(73, PluginInputs.loadValues(requireNotNull(selection.plugin))["limit"])
        assertEquals(0, f.cache.listFiles()!!.size)
        var publications = 0
        val next = f.importer.replace(review, bytes.inputStream()) { publish ->
            f.store.claimRun("zip-plugin").use { publications++; publish() }
        }
        assertEquals(1, publications)
        assertNotEquals(f.old.installationId, next.installationId)
        assertEquals(f.old.stateDirectory, next.stateDirectory)
        assertEquals(73, PluginInputs.loadValues(next)["limit"])
        assertEquals("new", File(next.directory, "worker").readText())
        assertFalse(next.enabled)
        assertNull(next.sourcePin)
        assertFalse(next.approvedBy(f.old.approvalId))
        assertEquals("worker", next.manifest.hooks.configure)
        assertEquals(0, f.cache.listFiles()!!.size)
    }

    @Test fun changedHookBytesWithSameManifestRejectBeforePublication() {
        val f = fixture()
        val review = requireNotNull(f.importer.select(archive("reviewed").inputStream()).review)
        var publications = 0
        assertThrows(IllegalStateException::class.java) {
            f.importer.replace(review, archive("different").inputStream()) { publications++; it() }
        }
        assertEquals(0, publications)
        assertEquals(f.old.installationId, f.store.get("zip-plugin")!!.installationId)
        assertEquals(73, PluginInputs.loadValues(f.old)["limit"])
        assertEquals(0, f.cache.listFiles()!!.size)
    }

    @Test fun staleGenerationCannotOverwriteAReplacementEvenWithIdenticalReviewedBytes() {
        val f = fixture()
        val bytes = archive("reviewed")
        val review = requireNotNull(f.importer.select(bytes.inputStream()).review)
        val newer = f.store.install(archive("concurrent").inputStream(), replace = true)
        assertThrows(IllegalStateException::class.java) {
            f.importer.replace(review, bytes.inputStream()) { publish -> f.store.claimRun("zip-plugin").use { publish() } }
        }
        assertEquals(newer.installationId, f.store.get("zip-plugin")!!.installationId)
        assertEquals("concurrent", File(newer.directory, "worker").readText())
        assertEquals(73, PluginInputs.loadValues(newer)["limit"])
    }

    @Test fun publicationRechecksReceiptAdmissionAndDoesNotEraseOldStateOnFailure() {
        val f = fixture()
        val bytes = archive("reviewed")
        val review = requireNotNull(f.importer.select(bytes.inputStream()).review)
        for (status in listOf("unknown", "running", "waiting")) {
            val history = listOf(PluginReceipt("pending", "zip-plugin", "disable", status, "", 2))
            assertThrows(IllegalStateException::class.java) {
                f.importer.replace(review, bytes.inputStream()) { publish ->
                    f.store.claimRun("zip-plugin").use {
                        replacementReceiptBlock(history, restorationManaged = true)?.let { error(it) }
                        publish()
                    }
                }
            }
            assertEquals(f.old.installationId, f.store.get("zip-plugin")!!.installationId)
            assertEquals(73, PluginInputs.loadValues(f.old)["limit"])
        }
        val failedAfterUnknown = listOf(PluginReceipt("uncertain", "zip-plugin", "disable", "unknown", "", 2),
            PluginReceipt("failed", "zip-plugin", "disable", "fail", "", 3))
        assertNotNull(replacementReceiptBlock(failedAfterUnknown, restorationManaged = true))
        // A definite pre-dispatch failure alone is not an uncertain side effect.
        assertNull(replacementReceiptBlock(failedAfterUnknown.takeLast(1), restorationManaged = true))
    }

    @Test fun enabledManualReplacementIsUnavailableAndStoreRejectsEvenIfCalledDirectly() {
        val f = fixture()
        f.store.setEnabled("zip-plugin", true)
        val bytes = archive("new")
        val selection = f.importer.select(bytes.inputStream())
        val state = PluginDetailState(installed = selection.plugin, replacement = selection.review!!.manifest,
            replacementIsZip = true)
        assertFalse(state.canReviewReplacement)
        assertThrows(IllegalStateException::class.java) {
            f.importer.replace(selection.review, bytes.inputStream()) { it() }
        }
        assertEquals(f.old.installationId, f.store.get("zip-plugin")!!.installationId)
    }

    @Test fun newZipStillInstallsWithoutInventingAReplacementOrCatalogPin() {
        val store = PluginStore(temp.newFolder())
        val cache = temp.newFolder()
        val selection = PluginZipImport(store, cache).select(archive().inputStream())
        val plugin = requireNotNull(selection.plugin)
        assertNull(selection.review)
        assertNull(plugin.sourcePin)
        assertFalse(plugin.enabled)
        assertEquals(plugin.installationId, store.get("zip-plugin")!!.installationId)
        assertEquals(0, cache.listFiles()!!.size)
    }

    private class FreshFixture(val root: File, val cache: File) {
        val store = PluginStore(root)
        val importer = PluginZipImport(store, cache)
        fun detachedReview(bytes: ByteArray): PluginZipReview =
            importer.select(bytes.inputStream(), reviewNew = true).use { requireNotNull(it.review) }
        fun snapshot(): Map<String, List<Byte>?> = root.walkTopDown().associate {
            it.relativeTo(root).path to if (it.isFile) it.readBytes().toList() else null
        }
    }

    private fun freshFixture() = FreshFixture(temp.newFolder(), temp.newFolder())

    @Test fun hostedFreshReviewOwnsOnlyOneSnapshotUntilDiscardWithoutWritingStore() {
        val f = freshFixture()
        val before = f.snapshot()
        val bytes = archive("reviewed")
        val selection = f.importer.select(bytes.inputStream(), reviewNew = true)
        val review = requireNotNull(selection.review)
        assertNull(selection.plugin)
        assertNull(review.installationId)
        assertEquals(PluginManifest.parse(raw), review.manifest)
        assertEquals(catalogDigest(bytes), review.sha256)
        assertEquals(before, f.snapshot())
        assertArrayEquals(bytes, f.cache.listFiles()!!.single().readBytes())
        selection.close()
        assertTrue(f.cache.listFiles()!!.isEmpty())
        // Closing an abandoned review only releases its snapshot; a new importer sees absence.
        assertNull(PluginStore(f.root).get(review.manifest.id))
        assertEquals(before, f.snapshot())
    }

    @Test fun explicitFreshInstallPublishesOnlyTheReviewedDisabledPackage() {
        val f = freshFixture()
        val bytes = archive("reviewed")
        val review = f.detachedReview(bytes)
        val installed = f.importer.install(review, bytes.inputStream())
        assertEquals(review.manifest, installed.manifest)
        assertEquals("reviewed", File(installed.directory, "worker").readText())
        assertFalse(installed.enabled)
        assertNull(installed.sourcePin)
        assertEquals(installed, PluginStore(f.root).get(review.manifest.id))
        assertTrue(f.cache.listFiles()!!.isEmpty())
    }

    @Test fun changedSuppliedArchiveOrManifestFailsWithoutWritingStore() {
        val f = freshFixture()
        val bytes = archive("reviewed")
        val review = f.detachedReview(bytes)
        val before = f.snapshot()
        for (changed in listOf(archive("different"), archive("reviewed", raw.replace("0.1.0", "0.2.0")))) {
            assertThrows(IllegalStateException::class.java) { f.importer.install(review, changed.inputStream()) }
            assertEquals(before, f.snapshot())
            assertTrue(f.cache.listFiles()!!.isEmpty())
        }
        // Independently exercise the reviewed-manifest check even with the correct archive digest.
        val inconsistent = review.copy(manifest = PluginManifest.parse(raw.replace("0.1.0", "0.2.0")))
        assertThrows(IllegalStateException::class.java) { f.importer.install(inconsistent, bytes.inputStream()) }
        assertEquals(before, f.snapshot())
    }

    @Test fun installAppearingDuringConfirmationReadCannotBeReplacedOrLoseItsInputs() {
        val f = freshFixture()
        val bytes = archive("reviewed")
        val review = f.detachedReview(bytes)
        var competing: InstalledPlugin? = null
        // Real store publication interleaves with the confirming URI read, after review has returned.
        // No publication/admission gate is mocked and the importer may never convert this to Replace.
        val input = object : java.io.ByteArrayInputStream(bytes) {
            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                if (competing == null) {
                    competing = f.store.install(archive("concurrent").inputStream()).also {
                        PluginInputs.save(f.store, it, mapOf("limit" to 61))
                    }
                }
                return super.read(target, offset, length)
            }
        }
        assertThrows(IllegalStateException::class.java) { f.importer.install(review, input) }
        val current = requireNotNull(f.store.get("zip-plugin"))
        assertEquals(requireNotNull(competing).installationId, current.installationId)
        assertEquals("concurrent", File(current.directory, "worker").readText())
        assertEquals(61, PluginInputs.loadValues(current)["limit"])
        assertFalse(current.enabled)
        assertTrue(f.cache.listFiles()!!.isEmpty())
        assertEquals(1, File(f.root, "objects").listFiles()!!.size)
    }

    @Test fun freshReviewCannotAuthorizeReplacementAndReplacementReviewCannotAuthorizeFreshInstall() {
        val fresh = freshFixture()
        val bytes = archive()
        val review = fresh.detachedReview(bytes)
        var publications = 0
        assertThrows(IllegalStateException::class.java) {
            fresh.importer.replace(review, bytes.inputStream()) { publications++; it() }
        }
        assertEquals(0, publications)
        assertTrue(fresh.store.list().isEmpty())
        val existing = fixture()
        val duplicate = existing.importer.select(bytes.inputStream(), reviewNew = true)
        assertEquals(existing.old, duplicate.plugin)
        assertEquals(existing.old.installationId, duplicate.review!!.installationId)
        assertThrows(IllegalStateException::class.java) {
            existing.importer.install(duplicate.review, bytes.inputStream())
        }
        assertEquals(existing.old, existing.store.get("zip-plugin"))
        assertEquals(73, PluginInputs.loadValues(existing.old)["limit"])
        duplicate.close()
        assertTrue(existing.cache.listFiles()!!.isEmpty())
    }

    @Test fun nonReplacingPublicationRechecksAbsenceEvenAfterStoreStagingStarts() {
        val f = freshFixture()
        val bytes = archive("reviewed")
        val review = f.detachedReview(bytes)
        assertNull(f.store.get(review.manifest.id))
        var competing: InstalledPlugin? = null
        val input = object : java.io.ByteArrayInputStream(bytes) {
            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                if (competing == null) {
                    competing = f.store.install(archive("winner").inputStream()).also {
                        PluginInputs.save(f.store, it, mapOf("limit" to 64))
                    }
                }
                return super.read(target, offset, length)
            }
        }
        // Exercise the actual final Store primitive used by importer.install, with publication
        // interleaved after the early absence check. No substitute lock or publication callback.
        assertThrows(IllegalStateException::class.java) {
            f.store.installChecked(input, false, review.manifest)
        }
        val current = requireNotNull(f.store.get(review.manifest.id))
        assertEquals(requireNotNull(competing).installationId, current.installationId)
        assertEquals("winner", File(current.directory, "worker").readText())
        assertEquals(64, PluginInputs.loadValues(current)["limit"])
        assertEquals(1, File(f.root, "objects").listFiles()!!.size)
        assertFalse(f.root.listFiles()!!.any { it.name.endsWith(".zip") })
    }

    @Test fun acceptedSnapshotLeasesOutliveReviewAndLastReleaseDeletesWithoutAnotherCopy() {
        val f = freshFixture()
        val bytes = archive("snapshot")
        val selection = f.importer.select(bytes.inputStream(), reviewNew = true)
        val owner = requireNotNull(selection.archive)
        val first = owner.acquire()
        val second = owner.acquire()
        try {
            val path = f.cache.listFiles()!!.single()
            selection.close()
            selection.close()
            assertThrows(IllegalStateException::class.java) { owner.acquire() }
            assertArrayEquals(bytes, path.readBytes())
            val installed = f.importer.install(requireNotNull(selection.review), first)
            assertEquals("snapshot", File(installed.directory, "worker").readText())
            assertFalse(installed.enabled)
            first.close()
            first.close()
            assertEquals(listOf(path), f.cache.listFiles()!!.toList())
            second.close()
            assertFalse(path.exists())
        } finally { first.close(); second.close(); selection.close() }
    }

    @Test fun corruptedRetainedSnapshotRejectsWithoutStoreWritesAndStillReleases() {
        val f = freshFixture()
        val before = f.snapshot()
        f.importer.select(archive("reviewed").inputStream(), reviewNew = true).use { selection ->
            requireNotNull(selection.archive).acquire().use { lease ->
                f.cache.listFiles()!!.single().writeBytes(archive("corrupted"))
                assertThrows(IllegalStateException::class.java) {
                    f.importer.install(requireNotNull(selection.review), lease)
                }
            }
            assertEquals(before, f.snapshot())
        }
        assertTrue(f.cache.listFiles()!!.isEmpty())
    }

    @Test fun retainedDuplicateUsesOriginalSnapshotAndKeepsGenerationAndInputGuards() {
        val f = fixture()
        f.importer.select(archive("replacement").inputStream(), reviewNew = true).use { selection ->
            val review = requireNotNull(selection.review)
            requireNotNull(selection.archive).acquire().use { lease ->
                selection.close()
                val next = f.importer.replace(review, lease) { publish ->
                    f.store.claimRun("zip-plugin").use { publish() }
                }
                assertEquals("replacement", File(next.directory, "worker").readText())
                assertEquals(73, PluginInputs.loadValues(next)["limit"])
                assertEquals(f.old.stateDirectory, next.stateDirectory)
                assertFalse(next.enabled)
                assertNull(next.sourcePin)
                assertThrows(IllegalStateException::class.java) {
                    f.importer.replace(review, lease) { publish ->
                        f.store.claimRun("zip-plugin").use { publish() }
                    }
                }
                assertEquals(next, f.store.get("zip-plugin"))
            }
        }
        assertTrue(f.cache.listFiles()!!.isEmpty())
    }

    @Test fun externalStreamCloseFailureCannotStrandAnUndeliveredSnapshot() {
        val f = freshFixture()
        val before = f.snapshot()
        val input = object : java.io.ByteArrayInputStream(archive()) {
            override fun close() { throw java.io.IOException("Source close failed") }
        }
        assertThrows(java.io.IOException::class.java) { f.importer.select(input, reviewNew = true) }
        assertTrue(f.cache.listFiles()!!.isEmpty())
        assertEquals(before, f.snapshot())
    }

    @Test fun cleanupFailureCannotMaskOperationResultAndReleaseRemainsIdempotent() {
        val f = freshFixture()
        val bytes = archive("committed")
        val review = f.detachedReview(bytes)
        val path = File(f.cache, "cleanup-failure.zip").apply { writeBytes(bytes) }
        var attempts = 0
        val owner = PluginZipArchive(object : File(path.path) {
            override fun delete(): Boolean { attempts++; throw SecurityException("Fixture cleanup failure") }
        })
        val lease = owner.acquire()
        owner.close()
        assertEquals(0, attempts)
        val result = lease.use { f.importer.install(review, it) }
        assertEquals(result, f.store.get("zip-plugin"))
        assertEquals("committed", File(result.directory, "worker").readText())
        assertFalse(result.enabled)
        lease.close(); owner.close()
        assertEquals(1, attempts)
        assertThrows(IllegalStateException::class.java) { owner.acquire() }
    }
}
