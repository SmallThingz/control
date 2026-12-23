package dev.aicore.app.phone

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import dev.aicore.app.phone.browser.BrowserAppStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

open class ControlUnifiedImportTest {
    private val settings = """{"format":"control-settings","schemaVersion":1,"theme":"LIGHT","tunnelProvider":"CHATGPT","rootSelected":false,"localAppsEnabled":false}"""

    private fun withCache(action: (Context, File) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "unified-test-").toFile().canonicalFile
        val context = FixtureContext(app, root)
        try { action(context, root) } finally {
            context.cleanup()
            removeControlTree(root)
        }
    }

    private class FixtureContext(val app: Context, val root: File) : ContextWrapper(app) {
        private val prefix = root.name + "-"
        private val names = mutableSetOf<String>()
        override fun getApplicationContext(): Context = this
        override fun createDeviceProtectedStorageContext(): Context = this
        override fun getDataDir() = root
        override fun getFilesDir() = File(root, "files").apply { mkdir() }
        override fun getNoBackupFilesDir() = File(root, "no-backup").apply { mkdir() }
        override fun getCacheDir() = root
        var beforePreferenceRead: (String) -> Unit = {}
        override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
            beforePreferenceRead(name)
            names.add(name)
            return app.getSharedPreferences(prefix + name, mode)
        }
        override fun deleteSharedPreferences(name: String) = app.deleteSharedPreferences(prefix + name)
        override fun sendBroadcast(intent: Intent) = Unit
        fun cleanup() { names.forEach(::deleteSharedPreferences) }
    }

    private fun archive(context: Context, root: File, apps: String = "populated"): ByteArray {
        val files = File(root, "source").apply { mkdir() }
        File(files, "skills/test").mkdirs()
        File(files, "skills/test/SKILL.md").writeText("skill")
        File(files, "memory.json").writeText("""{"fact":"memory"}""")
        when (apps) {
            "populated" -> {
                File(files, "apps/demo").mkdirs()
                File(files, "apps/demo/index.html").writeText("demo")
            }
            "empty" -> check(File(files, "apps").mkdir())
            "missing" -> check(!File(files, "apps").exists())
            else -> error("Unknown test case")
        }
        val db = File(files, topicsDatabase)
        PhoneTopics(db).use {
            it.dispatch("a", PhoneTopics.json("action" to "create", "topic" to "unified", "description" to "roundtrip"))
        }
        val data = File(root, "data")
        File(data, "app_webview/Default").mkdirs()
        File(data, "app_webview/Default/state").writeText("profile")
        val output = File(root, "backup.zip")
        val name = "unified-test-" + UUID.randomUUID()
        try {
            assertTrue(ControlExports.writeUnifiedArchive(output, root, files, data, BrowserAppStore(File(root, "legacy")),
                context.getSharedPreferences(name, Context.MODE_PRIVATE), { JSONObject(settings) }, PhoneTopicsArchive::snapshot, {}))
            return output.readBytes()
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @Test fun readsBothComponentsAndRejectsInvalidBrowserBeforePublishingDraft() = withCache { context, root ->
        val draft = readControlImport(context, archive(context, root).inputStream()) {} as ControlImport.Unified
        val payload = File(draft.directory, toolDataPayload)
        assertEquals("skill", File(payload, "skills/test/SKILL.md").readText())
        assertEquals("memory", JSONObject(File(payload, "memory.json").readText()).getString("fact"))
        assertEquals("demo", File(payload, "apps/demo/index.html").readText())
        PhoneTopicsDatabase.open(File(payload, topicsDatabase), readonly = true).use {
            assertEquals("roundtrip", it.topicRows("SELECT description FROM topics").single()["description"])
        }
        assertFalse(JSONObject(File(draft.directory, "settings.json").readText()).getBoolean("localAppsEnabled"))
        assertEquals("profile", File(draft.directory, "app_webview/Default/state").readText())
        removeControlTree(draft.directory)
        val malformed = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                for ((name, value) in mapOf(toolDataSettingsEntry to settings, "browser-settings.json" to "{}")) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(value.toByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        assertThrows(Exception::class.java) { readControlImport(context, malformed.inputStream()) {} }
        assertTrue(File(root, "control-import").listFiles()!!.isEmpty())
    }

    @Test fun transactionRestoresProfileAndToolDataAfterExceptionOrProcessDeath() = withCache { context, root ->
        val encoded = archive(context, root)
        for (crash in listOf(false, true)) {
            val pending = (readControlImport(context, encoded.inputStream()) {} as ControlImport.Unified).directory
            val files = File(root, "live-$crash").apply { mkdir() }
            val profile = File(context.dataDir, "app_webview").apply { mkdir() }
            val preferences = browserContentPreferences(context)
            check(preferences.edit().clear().putString("recent_visits", "original history").commit())
            File(profile, "original").writeText("old profile")
            File(files, "memory.json").writeText("old memory")
            val cache = File(root, "retired")
            var interruptRollback = crash
            fun activate() = transactControlSettings(pending, cache, {
                captureOriginalToolData(pending, files)
                captureUnifiedBrowser(context, pending)
                JSONObject().put("localAppsEnabled", LocalApps.isEnabled(context)).toString().toByteArray()
            }, {
                restoreLocalAppsPreference(context, JSONObject(File(pending, "settings.json").readText()))
                assertFalse(LocalApps.isEnabled(context))
                applyControlToolData(pending, files)
                applyUnifiedBrowser(context, pending)
                assertEquals("profile", File(profile, "Default/state").readText())
                assertTrue(File(files, "apps/demo/index.html").isFile)
                assertEquals("[]", preferences.getString("recent_visits", null))
                if (crash) throw SimulatedDeath()
                throw IOException("post-apply failure")
            }, {
                restoreLocalAppsPreference(context, JSONObject(it.toString(Charsets.UTF_8)))
                rollbackControlToolData(pending, files)
                if (interruptRollback) {
                    interruptRollback = false
                    throw IOException("interrupted rollback after restoring tool data")
                }
                rollbackUnifiedBrowser(context, pending)
            })
            if (crash) {
                assertThrows(SimulatedDeath::class.java) { activate() }
                assertTrue(File(pending, "rollback").isFile)
                assertThrows(IOException::class.java) { activate() }
                assertTrue(File(pending, "rollback").isFile)
                assertEquals("old memory", File(files, "memory.json").readText())
                assertEquals("profile", File(profile, "Default/state").readText())
            }
            assertThrows(IOException::class.java) { activate() }
            assertEquals(mapOf("recent_visits" to "original history"), preferences.all)
            assertEquals("old profile", File(profile, "original").readText())
            assertEquals("old memory", File(files, "memory.json").readText())
            assertFalse(File(files, "apps").exists())
            assertFalse(File(files, topicsDatabase).exists())
            assertFalse(pending.exists())
            assertTrue(LocalApps.isEnabled(context))
        }
    }

    @Test fun productionActivationRollsBackFailedBrowserWriteAndRecoversInterruptedRollback() {
        for (crash in listOf(false, true)) withCache { context, root ->
            context as FixtureContext
            val profile = File(context.dataDir, "app_webview").apply { mkdir() }
            File(profile, "old").writeText("original")
            File(context.filesDir, "memory.json").writeText("""{"old":true}""")
            val appearance = context.getSharedPreferences("rc.appearance", Context.MODE_PRIVATE)
            assertTrue(appearance.edit().putString("theme", "DARK").commit())
            assertTrue(browserContentPreferences(context).edit().putString("recent_visits", "original visits").commit())
            confirmRestartFixture(context, root, "populated")
            val pending = pendingSettingsImport(context)
            context.beforePreferenceRead = { name ->
                if (name == "phone_browser" && File(pending, "rollback").isFile) {
                    context.beforePreferenceRead = {}
                    assertEquals("profile", File(profile, "Default/state").readText())
                    assertEquals("LIGHT", appearance.getString("theme", null))
                    assertFalse(LocalApps.isEnabled(context))
                    assertTrue(File(context.filesDir, "apps/demo/index.html").isFile)
                    if (crash) throw SimulatedDeath() else throw IOException("injected browser write fault")
                }
            }
            if (crash) {
                assertThrows(SimulatedDeath::class.java) { activateSettingsImport(context) }
                assertTrue(File(pending, "rollback").isFile)
                context.beforePreferenceRead = { name ->
                    if (name == "phone_browser") {
                        context.beforePreferenceRead = {}
                        throw IOException("injected rollback fault")
                    }
                }
                assertThrows(IOException::class.java) { activateSettingsImport(context) }
                assertTrue(File(pending, "rollback").isFile)
                assertEquals("old", File(context.filesDir, "apps/old/index.html").readText())
            }
            assertThrows(IOException::class.java) { activateSettingsImport(context) }
            assertFalse(pending.exists())
            assertEquals("DARK", appearance.getString("theme", null))
            assertEquals("original", File(profile, "old").readText())
            assertFalse(File(profile, "Default/state").exists())
            assertEquals("original visits", browserContentPreferences(context).getString("recent_visits", null))
            assertTrue(LocalApps.isEnabled(context))
            assertEquals("old", File(context.filesDir, "apps/old/index.html").readText())
            assertFalse(File(context.filesDir, "apps/demo").exists())
            assertFalse(File(context.filesDir, topicsDatabase).exists())
            assertEquals("""{"old":true}""", File(context.filesDir, "memory.json").readText())
        }
    }

    @Test fun activateConfirmedJobFromFreshContextReplacesAppsAndRecoversAllData() {
        for (apps in listOf("populated", "missing", "empty")) withCache { context, root ->
            confirmRestartFixture(context, root, apps)
            val fresh = FixtureContext((context as FixtureContext).app, root)
            try {
                activateRestartFixture(fresh, apps)
            } finally { fresh.cleanup() }
        }
    }

    // The host launcher can invoke these phases in separate JVMs over the same disposable directory.
    fun runRestartPhase(root: File, apps: String, activate: Boolean) {
        val context = FixtureContext(ApplicationProvider.getApplicationContext(), root)
        try {
            if (activate) activateRestartFixture(context, apps) else confirmRestartFixture(context, root, apps)
        } finally { context.cleanup() }
    }

    private fun confirmRestartFixture(context: Context, root: File, apps: String) {
        File(context.filesDir, "apps/old").mkdirs()
        File(context.filesDir, "apps/old/index.html").writeText("old")
        val draft = readControlImport(context, archive(context, root, apps).inputStream()) {} as ControlImport.Unified
        stageAppDataImport(context, draft.directory)
        assertTrue(isPendingUnifiedImport(context))
        assertEquals("old", File(context.filesDir, "apps/old/index.html").readText())
        assertTrue(LocalApps.isEnabled(context))
    }

    private fun activateRestartFixture(context: Context, apps: String) {
        assertTrue(isPendingUnifiedImport(context))
        activateSettingsImport(context)
        assertFalse(pendingSettingsImport(context).exists())
        assertEquals("LIGHT", context.getSharedPreferences("rc.appearance", Context.MODE_PRIVATE).getString("theme", null))
        assertFalse(LocalApps.isEnabled(context))
        assertEquals("[]", browserContentPreferences(context).getString("recent_visits", null))
        assertEquals("profile", File(context.dataDir, "app_webview/Default/state").readText())
        assertEquals("skill", File(context.filesDir, "skills/test/SKILL.md").readText())
        assertEquals("memory", JSONObject(File(context.filesDir, "memory.json").readText()).getString("fact"))
        PhoneTopicsDatabase.open(File(context.filesDir, topicsDatabase), readonly = true).use {
            assertEquals("roundtrip", it.topicRows("SELECT description FROM topics").single()["description"])
        }
        val restored = File(context.filesDir, "apps")
        assertFalse(File(restored, "old").exists())
        if (apps == "populated") assertEquals("demo", File(restored, "demo/index.html").readText())
        else assertTrue(restored.listFiles()!!.isEmpty())
    }

    @Test fun legacyAppArchiveWithoutAppsCoveragePreservesInstalledAppAndToggle() = withCache { context, _ ->
        File(context.filesDir, "apps/old").mkdirs()
        File(context.filesDir, "apps/old/index.html").writeText("existing")
        LocalApps.setEnabled(context, false)
        val legacy = JSONObject(settings).apply { remove("localAppsEnabled") }
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            for ((name, contents) in mapOf(toolDataSettingsEntry to legacy.toString(), "memory.json" to """{"legacy":true}""")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(contents.toByteArray())
                zip.closeEntry()
            }
        }
        val draft = readControlImport(context, archive.toByteArray().inputStream()) {} as ControlImport.AppData
        stageAppDataImport(context, draft.directory)
        activateSettingsImport(context)
        assertFalse(pendingSettingsImport(context).exists())
        assertEquals("""{"legacy":true}""", File(context.filesDir, "memory.json").readText())
        assertEquals("existing", File(context.filesDir, "apps/old/index.html").readText())
        assertFalse(LocalApps.isEnabled(context))
    }

    @Test fun legacySettingsPreserveDisabledLocalApps() = withCache { context, _ ->
        LocalApps.setEnabled(context, false)
        val legacy = JSONObject(settings).apply { remove("localAppsEnabled") }
        val draft = readControlImport(context, legacy.toString().byteInputStream()) {} as ControlImport.Settings
        restoreLocalAppsPreference(context, draft.data)
        assertFalse(LocalApps.isEnabled(context))
        legacy.put("localAppsEnabled", "true")
        assertThrows(Exception::class.java) { readControlImport(context, legacy.toString().byteInputStream()) {} }
    }

    private class SimulatedDeath : Error()
}
