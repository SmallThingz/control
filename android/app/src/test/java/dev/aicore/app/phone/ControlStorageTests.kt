package dev.aicore.app.phone

import dev.aicore.app.phone.browser.BrowserPermissionChoice
import dev.aicore.app.phone.browser.BrowserProtectedMedia
import dev.aicore.app.phone.browser.BrowserSitePermission
import dev.aicore.app.phone.browser.browserSitePermissionKey
import dev.aicore.app.phone.browser.maxBrowserSitePermissions
import dev.aicore.app.phone.browser.planBrowserSitePermissionChange
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ControlBrowserArchiveTest {
    @Test fun unpacksBrowserFilesAndManifest() = withDirectory { directory ->
        val bytes = byteArrayOf(1, 2, 3)
        val archive = archive(directory, "app_webview/Default/data" to bytes, "browser-settings.json" to "{}".toByteArray())
        val output = File(directory, "output").apply { mkdir() }
        unpackControlBrowserArchive(archive, output) {}
        assertArrayEquals(bytes, File(output, "app_webview/Default/data").readBytes())
    }

    @Test fun rejectsUnexpectedEntriesTraversalAndMissingManifest() = withDirectory { directory ->
        for (entry in listOf("/absolute", "../outside", "app_webview/../../outside", "app_webview/./value", "other/file", "app_webview/a\\b")) {
            assertFalse(safeProfileEntry(entry))
        }
        val archive = archive(directory, "app_webview/missing-manifest" to byteArrayOf(0))
        val output = File(directory, "output").apply { mkdir() }
        assertThrows(IllegalArgumentException::class.java) { unpackControlBrowserArchive(archive, output) {} }
    }

    @Test fun requiresCompleteZipAndBoundsExpandedBytes() = withDirectory { directory ->
        val file = archive(directory, "browser-settings.json" to ByteArray(4))
        java.io.RandomAccessFile(file, "rw").use { it.setLength(it.length() - 8) }
        val output = File(directory, "output").apply { mkdir() }
        assertThrows(Exception::class.java) { unpackControlBrowserArchive(file, output) {} }
        assertThrows(IllegalArgumentException::class.java) {
            copyControlBytes(ByteArray(5).inputStream(), ByteArrayOutputStream(), 4, {})
        }
    }

    @Test fun rejectsDuplicatesAndHonorsCancellationDuringStaging() = withDirectory { directory ->
        val first = "app_webview/first"
        val second = "app_webview/other"
        val file = archive(directory, first to byteArrayOf(1), second to byteArrayOf(2),
            "browser-settings.json" to "{}".toByteArray())
        val zip = file.readBytes()
        for (index in 0..zip.size - second.length) {
            if (second.indices.all { zip[index + it] == second[it].code.toByte() }) {
                first.toByteArray().copyInto(zip, index)
            }
        }
        file.writeBytes(zip)
        val output = File(directory, "out").apply { mkdir() }
        assertThrows(Exception::class.java) { unpackControlBrowserArchive(file, output) {} }
        val valid = archive(directory, first to byteArrayOf(3), "browser-settings.json" to "{}".toByteArray())
        val cancelled = File(directory, "cancelled").apply { mkdir() }
        assertThrows(InterruptedException::class.java) {
            unpackControlBrowserArchive(valid, cancelled) { throw InterruptedException() }
        }
        assertFalse(File(cancelled, first).exists())
    }

    @Test fun resumesDirectorySwapAndRetainsOriginalAfterPreferenceWriteFailure() = withDirectory { directory ->
        val pending = File(directory, "pending").apply { mkdir() }
        val incoming = File(pending, "app_webview").apply { mkdir() }
        File(incoming, "value").writeText("new")
        val live = File(directory, "live").apply { mkdir() }
        File(live, "value").writeText("old")
        // Reproduce process death between the two atomic directory renames.
        Files.move(live.toPath(), File(pending, "previous").toPath())
        assertThrows(java.io.IOException::class.java) {
            installControlProfile(pending, live) { throw java.io.IOException("synthetic write failure") }
        }
        org.junit.Assert.assertEquals("old", File(pending, "previous/value").readText())
        var applied = false
        installControlProfile(pending, live) { applied = true }
        org.junit.Assert.assertTrue(applied)
        org.junit.Assert.assertEquals("new", File(live, "value").readText())
    }

    @Test fun restoresAllSiteChoicesAndReplacesStaleGrants() {
        val camera = browserSitePermissionKey("https://camera.example", BrowserSitePermission.CAMERA)
        val location = browserSitePermissionKey("https://map.example", BrowserSitePermission.LOCATION)
        val media = browserSitePermissionKey("https://media.example:444", BrowserSitePermission.PROTECTED_MEDIA)
        val stale = browserSitePermissionKey("https://stale.example", BrowserSitePermission.CAMERA)
        val choices = mapOf(camera to "ALLOW", location to "BLOCK", media to "BLOCK")
        val encoded = JSONObject()
            .put("schemaVersion", browserSettingsSchemaVersion)
            .put("sitePermissions", exportBrowserSitePermissions(choices + ("block_ads" to false)))
            .toString()
        val decoded = readBrowserSitePermissions(JSONObject(encoded))
        assertEquals(choices, decoded)
        val current = mutableMapOf<String, Any>(stale to "ALLOW", camera to "BLOCK", "block_ads" to true)
        for ((key, value) in browserSitePermissionChanges(current.keys, decoded)) {
            if (value == null) current.remove(key) else current[key] = value
        }
        assertEquals(choices + ("block_ads" to true), current)
        val defaultAsk = JSONObject().put("schemaVersion", browserSettingsSchemaVersion)
            .put("sitePermissions", exportBrowserSitePermissions(mapOf(media to "ASK")))
        assertTrue(readBrowserSitePermissions(defaultAsk).isEmpty())
    }

    @Test fun oldBrowserArchiveClearsExplicitChoicesAndRetainsUnrelatedPreferences() {
        val stored = browserSitePermissionKey("https://old.example", BrowserSitePermission.PROTECTED_MEDIA)
        val old = JSONObject().put("schemaVersion", 1)
        assertEquals(mapOf(stored to null),
            browserSitePermissionChanges(setOf(stored, BrowserProtectedMedia.ALLOWED_ORIGINS, "cookies_allowed"), readBrowserSitePermissions(old)))
    }

    @Test fun rejectsDuplicateSiteChoicesAndNonCanonicalOrigins() {
        fun settings(vararg entries: JSONObject) = JSONObject()
            .put("schemaVersion", browserSettingsSchemaVersion)
            .put("sitePermissions", JSONArray(entries.toList()))
        val choice = JSONObject()
            .put("origin", "https://camera.example")
            .put("permission", "CAMERA")
            .put("choice", "ALLOW")
        assertThrows(IllegalArgumentException::class.java) {
            readBrowserSitePermissions(settings(choice, JSONObject(choice.toString()).put("choice", "BLOCK")))
        }
        for (origin in listOf("http://camera.example", "https://camera.example/path", "https://camera.example:443")) {
            assertThrows(IllegalArgumentException::class.java) {
                readBrowserSitePermissions(settings(JSONObject(choice.toString()).put("origin", origin)))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            readBrowserSitePermissions(settings(JSONObject(choice.toString()).put("choice", "PROMPT")))
        }
    }

    @Test fun liveChoiceLimitRoundTripsAndStillAllowsRevocation() {
        val camera = BrowserSitePermission.CAMERA
        val microphone = BrowserSitePermission.MICROPHONE
        val last = "https://last.example"
        val choices = (1 until maxBrowserSitePermissions).associate { index ->
            browserSitePermissionKey("https://site$index.example", camera) to "ALLOW"
        }.toMutableMap()
        assertNull(planBrowserSitePermissionChange(choices.keys, last, setOf(camera, microphone),
            BrowserPermissionChoice.ALLOW, false))
        fun change(origin: String, choice: BrowserPermissionChoice) {
            val changes = requireNotNull(planBrowserSitePermissionChange(choices.keys, origin, setOf(camera), choice, false))
            for ((key, value) in changes.overrides) {
                if (value == null) choices.remove(key) else choices[key] = value
            }
        }
        change(last, BrowserPermissionChoice.ALLOW)
        assertEquals(maxBrowserSitePermissions, choices.size)
        val saved = JSONObject()
            .put("schemaVersion", browserSettingsSchemaVersion)
            .put(browserSitePermissionsField, exportBrowserSitePermissions(choices))
        assertEquals(choices, readBrowserSitePermissions(JSONObject(saved.toString())))
        assertNull(planBrowserSitePermissionChange(choices.keys, "https://another.example", setOf(camera),
            BrowserPermissionChoice.BLOCK, false))
        change(last, BrowserPermissionChoice.BLOCK)
        assertEquals("BLOCK", choices[browserSitePermissionKey(last, camera)])
        change(last, BrowserPermissionChoice.ASK)
        change("https://another.example", BrowserPermissionChoice.BLOCK)
        assertEquals(maxBrowserSitePermissions, choices.size)
    }

    @Test fun revokesImplicitLegacyMediaAllowToAskAtCapacity() {
        val media = BrowserSitePermission.PROTECTED_MEDIA
        val origin = "https://legacy.example"
        val full = (1..maxBrowserSitePermissions).mapTo(mutableSetOf()) { index ->
            browserSitePermissionKey("https://site$index.example", BrowserSitePermission.CAMERA)
        }
        val key = browserSitePermissionKey(origin, media)
        for (choice in listOf(BrowserPermissionChoice.ASK, BrowserPermissionChoice.BLOCK)) {
            val plan = requireNotNull(planBrowserSitePermissionChange(full, origin, setOf(media), choice, true))
            assertTrue(plan.revokeLegacyProtectedMedia)
            assertEquals(BrowserPermissionChoice.ASK, plan.appliedChoice)
            assertEquals(mapOf(key to null), plan.overrides)
        }
        val freedSlot = full - full.first()
        val ask = requireNotNull(planBrowserSitePermissionChange(freedSlot, origin, setOf(media), BrowserPermissionChoice.ASK, true))
        assertTrue(ask.revokeLegacyProtectedMedia)
        assertEquals(BrowserPermissionChoice.ASK, ask.appliedChoice)
        assertEquals(mapOf(key to null), ask.overrides)
        val block = requireNotNull(planBrowserSitePermissionChange(freedSlot, origin, setOf(media),
            BrowserPermissionChoice.BLOCK, true))
        assertTrue(block.revokeLegacyProtectedMedia)
        assertEquals(BrowserPermissionChoice.BLOCK, block.appliedChoice)
        assertEquals(mapOf(key to "BLOCK"), block.overrides)
    }

    @Test fun normalizesRedundantDefaultsAndAllowsNonIncreasingChangesAboveTheLimit() {
        val camera = BrowserSitePermission.CAMERA
        val origin = "https://redundant.example"
        val key = browserSitePermissionKey(origin, camera)
        val overLimit = (1..maxBrowserSitePermissions).mapTo(mutableSetOf()) { index ->
            browserSitePermissionKey("https://site$index.example", camera)
        }.apply { add(key) }
        val unchangedSize = requireNotNull(planBrowserSitePermissionChange(overLimit, origin, setOf(camera),
            BrowserPermissionChoice.BLOCK, false))
        assertEquals(mapOf(key to "BLOCK"), unchangedSize.overrides)
        val defaultChoice = requireNotNull(planBrowserSitePermissionChange(overLimit, origin, setOf(camera),
            BrowserPermissionChoice.ASK, false))
        assertEquals(mapOf(key to null), defaultChoice.overrides)
        assertNull(planBrowserSitePermissionChange(overLimit, "https://new.example", setOf(camera),
            BrowserPermissionChoice.ALLOW, false))

        val media = browserSitePermissionKey(origin, BrowserSitePermission.PROTECTED_MEDIA)
        val settings = JSONObject()
            .put("schemaVersion", browserSettingsSchemaVersion)
            .put(browserSitePermissionsField, exportBrowserSitePermissions(mapOf(key to "ASK", media to "ALLOW")))
        assertTrue(readBrowserSitePermissions(settings, setOf(origin)).isEmpty())
        assertEquals(mapOf(media to "ALLOW"), readBrowserSitePermissions(settings))
    }

    @Test fun rejectsOverflowInsteadOfDroppingSiteChoices() {
        val choices = (0..maxBrowserSitePermissions).associate { index ->
            browserSitePermissionKey("https://site$index.example", BrowserSitePermission.CAMERA) to "BLOCK"
        }
        assertThrows(IllegalArgumentException::class.java) { exportBrowserSitePermissions(choices) }
        val manifest = JSONObject()
            .put("schemaVersion", browserSettingsSchemaVersion)
            .put(browserSitePermissionsField, JSONArray(List(maxBrowserSitePermissions + 1) { JSONObject() }))
        assertThrows(IllegalArgumentException::class.java) { readBrowserSitePermissions(manifest) }
    }

    private fun withDirectory(test: (File) -> Unit) {
        val directory = Files.createTempDirectory("control-browser-test").toFile()
        try { test(directory) } finally { directory.deleteRecursively() }
    }

    private fun archive(directory: File, vararg entries: Pair<String, ByteArray>): File {
        val archive = File(directory, "fixture.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            for ((name, contents) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(contents)
                zip.closeEntry()
            }
        }
        return archive
    }
}

class ControlExportArchiveTest {
    @Test fun successfulArchiveHasReadableEntryAndDoesNotRemoveDocument() {
        val document = ByteArrayOutputStream()
        val result = writeControlExportArchive({ document }, { throw AssertionError("Unexpected removal") }) {
            writeFixture(it)
            "complete"
        }
        assertEquals(ControlExportArchiveResult.Saved("complete"), result)
        ZipInputStream(document.toByteArray().inputStream()).use { zip ->
            assertEquals("fixture.txt", zip.nextEntry.name)
            assertEquals("synthetic contents", zip.readBytes().toString(Charsets.UTF_8))
            assertNull(zip.nextEntry)
        }
    }

    @Test fun failedArchiveOpenAttemptsToRemoveEmptyDocument() {
        var removals = 0
        val result = writeControlExportArchive(
            open = { throw IOException("open failed") },
            removeIncomplete = { removals++; true },
            write = { throw AssertionError("Unexpected write") },
        )
        assertEquals(ControlExportArchiveResult.Failed(removed = true, interrupted = false), result)
        assertEquals(1, removals)
    }

    @Test fun failedWriteReportsWhetherRemovalSucceeded() {
        var removals = 0
        var closed = false
        val destination = object : OutputStream() {
            override fun write(value: Int) { throw IOException("write failed") }
            override fun close() { closed = true }
        }
        val result = writeControlExportArchive({ destination }, {
            assertTrue(closed)
            removals++
            false
        }, ::writeFixture)
        assertEquals(ControlExportArchiveResult.Failed(removed = false, interrupted = false), result)
        assertEquals(1, removals)
    }

    @Test fun closeFailureStillRemovesIncompleteDocument() {
        var removals = 0
        val destination = object : ByteArrayOutputStream() {
            override fun close() { throw IOException("close failed") }
        }
        val result = writeControlExportArchive({ destination }, { removals++; true }, ::writeFixture)
        assertEquals(ControlExportArchiveResult.Failed(removed = true, interrupted = false), result)
        assertEquals(1, removals)
    }

    @Test fun interruptedWriteGivesCleanupAChanceAndRestoresInterrupt() {
        try {
            val document = ByteArrayOutputStream()
            val result = writeControlExportArchive({ document }, {
                assertFalse(Thread.currentThread().isInterrupted)
                document.reset()
                true
            }) {
                writeFixture(it)
                Thread.currentThread().interrupt()
            }
            assertEquals(ControlExportArchiveResult.Failed(removed = true, interrupted = true), result)
            assertTrue(Thread.currentThread().isInterrupted)
            assertEquals(0, document.size())
        } finally {
            Thread.interrupted()
        }
    }

    private fun writeFixture(zip: ZipOutputStream) {
        zip.putNextEntry(ZipEntry("fixture.txt"))
        zip.write("synthetic contents".toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }
}

class ControlImportFileTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun successfulReadTransfersStagedArchiveOnlyAfterStreamCloses() {
        val staging = File(temporary.root, "staging")
        var closed = false
        val source = object : ByteArrayInputStream(archive()) {
            override fun close() { closed = true }
        }
        val result = readControlImportFile(
            open = { source },
            discard = { _: File -> throw AssertionError("Successful draft discarded") },
        ) {
            assertFalse(closed)
            extract(it.readBytes(), staging)
        }
        assertTrue(closed)
        assertSame(staging, result)
        assertEquals("synthetic backup", File(result, "settings.txt").readText())
    }

    @Test fun closeFailureRemovesSuccessfullyExtractedArchiveWithoutDeliveringDraft() {
        val staging = File(temporary.root, "staging")
        val closeFailure = IOException("provider close failed")
        var removals = 0
        var delivered = false
        val source = object : ByteArrayInputStream(archive()) {
            override fun close() {
                assertTrue(File(staging, "settings.txt").isFile)
                throw closeFailure
            }
        }
        val actual = assertThrows(IOException::class.java) {
            readControlImportFile(
                open = { source },
                discard = { directory: File -> removals++; check(directory.deleteRecursively()) },
            ) { extract(it.readBytes(), staging) }
            delivered = true
        }
        assertSame(closeFailure, actual)
        assertEquals(1, removals)
        assertFalse(staging.exists())
        assertFalse(delivered)
    }

    @Test fun failedReadKeepsOriginalFailureAndDoesNotDiscardUnreturnedDraft() {
        val readFailure = IOException("invalid archive")
        val closeFailure = IOException("provider close failed")
        val source = object : ByteArrayInputStream(byteArrayOf()) {
            override fun close() { throw closeFailure }
        }
        val actual = assertThrows(IOException::class.java) {
            readControlImportFile<File>(
                open = { source },
                discard = { throw AssertionError("No draft was returned") },
            ) { throw readFailure }
        }
        assertSame(readFailure, actual)
        assertEquals(listOf(closeFailure), actual.suppressed.toList())
    }

    @Test fun failedOpenDoesNotReadOrDiscard() {
        val openFailure = IOException("provider unavailable")
        val actual = assertThrows(IOException::class.java) {
            readControlImportFile<File>(
                open = { throw openFailure },
                discard = { throw AssertionError("No draft was returned") },
            ) { throw AssertionError("No stream was opened") }
        }
        assertSame(openFailure, actual)
    }

    @Test fun cleanupFailureDoesNotReplaceProviderCloseFailure() {
        val closeFailure = IOException("provider close failed")
        val cleanupFailure = IOException("cleanup failed")
        var removals = 0
        val source = object : ByteArrayInputStream(byteArrayOf()) {
            override fun close() { throw closeFailure }
        }
        val actual = assertThrows(IOException::class.java) {
            readControlImportFile(
                open = { source },
                discard = { _: String -> removals++; throw cleanupFailure },
            ) { "staged draft" }
        }
        assertSame(closeFailure, actual)
        assertEquals(1, removals)
        assertEquals(listOf(cleanupFailure), actual.suppressed.toList())
    }

    private fun archive(): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("settings.txt"))
            zip.write("synthetic backup".toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()

    private fun extract(bytes: ByteArray, directory: File): File {
        check(directory.mkdir())
        ZipInputStream(bytes.inputStream()).use { zip ->
            check(zip.nextEntry.name == "settings.txt")
            File(directory, "settings.txt").writeBytes(zip.readBytes())
        }
        return directory
    }
}
