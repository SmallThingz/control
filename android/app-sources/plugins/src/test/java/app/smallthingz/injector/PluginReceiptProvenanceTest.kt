package app.smallthingz.injector

import android.database.Cursor
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test
import sun.misc.Unsafe

/** Exercise the existing production cursor mapper without a database, services or runtime admission. */
class PluginReceiptProvenanceTest {
    private fun read(generation: String?): PluginReceipt {
        val columns = listOf("key", "id", "event", "status", "message", "log", "generation", "boot", "revision")
        val row = listOf("request", "plugin", "enable", "fail", "Original failure", "Original log", generation, 7, 23L)
        val cursor = Proxy.newProxyInstance(Cursor::class.java.classLoader, arrayOf(Cursor::class.java)) { _, method, args ->
            when (method.name) {
                "getColumnIndexOrThrow" -> columns.indexOf(args!![0]).also { check(it >= 0) }
                "getString" -> row[args!![0] as Int] as String?
                "getLong" -> row[args!![0] as Int] as Long
                else -> error("Unexpected cursor operation: ${method.name}")
            }
        } as Cursor
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let {
            it.isAccessible = true
            it.get(null) as Unsafe
        }
        val runtime = unsafe.allocateInstance(PluginRuntime::class.java) as PluginRuntime
        return PluginRuntime::class.java.getDeclaredMethod("receipt", Cursor::class.java)
            .apply { isAccessible = true }.invoke(runtime, cursor) as PluginReceipt
    }

    @Test fun existingCursorGenerationReachesReceiptWithoutChangingOriginalFields() {
        val receipt = read("recorded-generation")
        assertEquals("recorded-generation", receipt.generation)
        assertEquals("request", receipt.key)
        assertEquals("plugin", receipt.id)
        assertEquals("enable", receipt.event)
        assertEquals("fail", receipt.status)
        assertEquals("Original failure\nOriginal log", receipt.message)
        assertEquals(23L, receipt.revision)
        assertEquals("recorded-generation", receipt.copy(message = "Updated message").generation)
    }

    @Test fun legacyAndSyntheticReceiptsDoNotInventProvenance() {
        assertNull(read(null).generation)
        assertNull(PluginReceipt("request", "plugin", "enable", "fail", "Original failure").generation)
    }
}
