package app.smallthingz.injector

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class ControlApplicationDetailsJournalTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val plugin = InstalledPlugin(PluginManifest.parse("""{
        "id":"sensor-blocker","name":"Fixture","version":"0.1.0","description":"Fixture",
        "backend":"app","runtime":"shell","hooks":{"enable":"hook","disable":"hook"}
    }"""), File("installation-a"), File("state"), false)

    @Test fun missingOrUnreadableJournalIsUnknownWithoutCreatingOrRepairingIt() {
        val file = app.getDatabasePath("plugin-receipts.db")
        app.deleteDatabase(file.name)
        assertNull(readControlApplicationState(app, plugin))
        assertFalse(file.exists())
        file.parentFile!!.mkdirs()
        val damaged = "Preserve this corrupt journal".toByteArray()
        file.writeBytes(damaged)
        try {
            assertNull(readControlApplicationState(app, plugin))
            assertArrayEquals(damaged, file.readBytes())
        } finally { app.deleteDatabase(file.name) }
    }

    @Test fun readKeepsRunningReceiptAndUsesApplicationContextWithoutRuntimeRecovery() {
        val file = app.getDatabasePath("plugin-receipts.db")
        app.deleteDatabase(file.name)
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE receipts (key TEXT,id TEXT,event TEXT,status TEXT,revision INTEGER,generation TEXT)")
            db.execSQL("INSERT INTO receipts VALUES ('saved','sensor-blocker','configure','success',7,'installation-a')")
            db.execSQL("INSERT INTO receipts VALUES ('active','sensor-blocker','configure','running',8,'installation-a')")
            db.execSQL("INSERT INTO receipts VALUES ('later','sensor-blocker','disable','success',9,'installation-a')")
        }
        val uiContext = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = app
            override fun getDatabasePath(name: String): File = error("UI context must not be used")
        }
        try {
            val state = requireNotNull(readControlApplicationState(uiContext, plugin))
            assertEquals("installation-a", state.installationId)
            assertEquals(7L, state.inputRevision)
            assertEquals("active", state.receipt?.key)
            assertEquals("running", state.receipt?.status)
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT status,revision FROM receipts WHERE key='active'", null).use { rows ->
                    assertTrue(rows.moveToFirst())
                    assertEquals("running", rows.getString(0))
                    assertEquals(8L, rows.getLong(1))
                }
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'android_%'", null).use { rows ->
                    assertEquals(1, rows.count)
                }
            }
        } finally { app.deleteDatabase(file.name) }
    }
}
