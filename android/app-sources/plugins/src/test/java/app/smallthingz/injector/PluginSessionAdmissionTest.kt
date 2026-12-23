package app.smallthingz.injector

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.Lifecycle
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import sun.misc.Unsafe

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class PluginSessionAdmissionTest {
    @get:Rule val folder = TemporaryFolder()
    private val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let {
        it.isAccessible = true
        it.get(null) as Unsafe
    }

    @Test fun approvedForegroundRunOnlyEnableReturnsFailedBeforeWorkerAdmission() {
        val manifest = """{"id":"run-session","name":"Session","version":"0.1.0","description":"Fixture",
            "backend":"root","runtime":"shell","hooks":{"run":"hook.sh","disable":"hook.sh"},
            "session":{"protocol":"stdin-lease-v1","hook":"hook.sh"},
            "ui":{"inputs":[{"id":"note","label":"Note","type":"text","default":""}]}}"""
        val archive = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                for ((name, text) in listOf("plugin.json" to manifest, "hook.sh" to "exit 0")) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
                }
            }
        }.toByteArray()
        val store = PluginStore(folder.newFolder())
        val plugin = store.install(archive.inputStream())
        PluginInputs.save(store, plugin, mapOf("note" to "offline edit"))
        var approvalReads = 0
        val approvals = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString" -> {
                    assertEquals(plugin.manifest.id, args!![0])
                    approvalReads++
                    plugin.approvalId
                }
                else -> error("Unexpected approval operation: ${method.name}")
            }
        } as SharedPreferences
        // Exercise the production admission method without constructing Android services or a DB.
        // Its failure sink is the only substituted runtime operation.
        val app = RuntimeEnvironment.getApplication()
        // Ordinary app-owned requests have no integration receipt; keep the real lookup path.
        assertTrue(app.getSharedPreferences("integration_receipts", Context.MODE_PRIVATE).edit().clear().commit())
        val runtime = unsafe.allocateInstance(PluginRuntime::class.java) as PluginRuntime
        for ((name, value) in listOf("app" to app, "store" to store, "approvals" to approvals)) {
            PluginRuntime::class.java.getDeclaredField(name).apply { isAccessible = true }.set(runtime, value)
        }
        assertTrue(sessionWindowAllowsStart(Lifecycle.State.RESUMED, false, true, true, 0,
            true, true, false))
        val activity = unsafe.allocateInstance(Activity::class.java) as Activity
        val receipt = PluginReceipt("enable", plugin.manifest.id, "enable", "running", "Submitted")
        var failures = 0
        val reject: (String) -> PluginReceipt = { message ->
            failures++
            receipt.copy(status = "fail", message = message)
        }
        val submit = PluginRuntime::class.java.declaredMethods.single { it.name == "submitSession" }
            .apply { isAccessible = true }
        val result = submit.invoke(runtime, plugin, receipt, null, WeakReference(activity), null, null, null, reject) as PluginReceipt
        assertEquals(1, approvalReads)
        assertEquals(1, failures)
        assertEquals("fail", result.status)
        assertTrue(result.message.contains("require a live settings handler"))
        assertFalse(requireNotNull(store.get(plugin.manifest.id)).enabled)
        assertEquals("offline edit", PluginInputs.loadValues(plugin)["note"])
        val sessions = PluginRuntime::class.java.getDeclaredField("sessions").apply { isAccessible = true }.get(null) as Map<*, *>
        assertFalse(sessions.containsKey(plugin.manifest.id))
    }
}
