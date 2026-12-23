package dev.aicore.app.phone

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import dev.aicore.app.phone.browser.BrowserAppStore
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ControlUnifiedWriterTest {
    @Test fun writesOnePortableArchiveAndSignalsAnUnavailableProfileFile() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.canonicalFile.toPath(), "writer-test-").toFile()
        val prefs = context.getSharedPreferences(root.name, Context.MODE_PRIVATE)
        try {
            val files = File(root, "files")
            fun fixture(path: String, value: String) = File(root, path).apply {
                parentFile!!.mkdirs()
                writeText(value)
            }
            fixture("files/memory.json", "{}")
            fixture("files/skills/demo/SKILL.md", "demo")
            fixture("files/apps/demo/index.html", "app")
            fixture("app_webview/Default/Cookies", "synthetic cookie")
            fixture("app_webview_browser_apps/Local Storage/private", "installation-specific")
            PhoneTopics(File(files, topicsDatabase)).use {
                it.dispatch("fixture", PhoneTopics.json("action" to "create", "topic" to "sample", "description" to "fixture"))
            }
            prefs.edit().putString("recent_visits", """[{"url":"https://example.test/","title":"sample"}]""").commit()
            val archive = File(root, "backup.zip")
            val apps = BrowserAppStore(File(root, "legacy"))
            fun write(enabled: Boolean) = ControlExports.writeUnifiedArchive(
                archive, Files.createTempDirectory(root.toPath(), "stage-").toFile(), files, root, apps, prefs,
                settingsBackup = { JSONObject().put("localAppsEnabled", enabled) },
                snapshotTopics = PhoneAppTools::snapshotTopics, flushCookies = {},
            )
            assertTrue(write(true))
            Files.createSymbolicLink(File(root, "app_webview/unavailable").toPath(), File(root, "missing").toPath())
            assertFalse(write(false))
            ZipFile(archive).use { zip ->
                fun entry(name: String) = zip.getInputStream(requireNotNull(zip.getEntry(name))).bufferedReader().use { it.readText() }
                assertFalse(JSONObject(entry(toolDataSettingsEntry)).getBoolean("localAppsEnabled"))
                assertEquals("{}", entry("memory.json"))
                assertEquals("app", entry("apps/demo/index.html"))
                assertEquals("demo", entry("skills/demo/SKILL.md"))
                assertTrue(zip.getEntry(topicsDatabase).size > 0)
                val browser = JSONObject(entry("browser-settings.json"))
                assertEquals("sample", browser.getJSONArray("recentVisits").getJSONObject(0).getString("title"))
                assertEquals("synthetic cookie", entry("app_webview/Default/Cookies"))
                assertNull(zip.getEntry("app_webview/unavailable"))
                assertFalse(zip.entries().asSequence().any { it.name.startsWith("app_webview_browser_apps") })
            }
        } finally {
            context.deleteSharedPreferences(root.name)
            removeControlTree(root)
        }
    }
}
