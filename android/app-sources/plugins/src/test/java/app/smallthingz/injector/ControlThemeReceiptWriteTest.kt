package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class ControlThemeReceiptWriteTest {
    @Test fun successfulWritePublishesTerminalReceipt() {
        val writer = ControlThemeReceiptWrite()
        var stored = "unknown"
        assertTrue(writer.save("one", stored, "succeeded") { stored = it; true })
        assertEquals("succeeded", writer.read("one") { stored })
    }

    @Test fun throwingCommitAfterMemoryChangeAndThrowingRepairKeepUnknown() {
        val writer = ControlThemeReceiptWrite()
        var stored = "unknown"
        var calls = 0
        assertFalse(writer.save("one", stored, "succeeded") {
            if (calls++ == 0) stored = it
            throw IllegalStateException("Storage unavailable")
        })
        assertEquals("succeeded", stored) // Simulated unconfirmed preference memory.
        assertEquals("unknown", writer.read("one") { stored })
        assertEquals("unrelated", writer.read("two") { "unrelated" })
        assertEquals(2, calls)
    }

    @Test fun failedCommitRepairsUnknownAndLaterConfirmedCompletionCanReplaceIt() {
        val writer = ControlThemeReceiptWrite()
        var stored = "unknown"
        var calls = 0
        assertFalse(writer.save("one", stored, "succeeded") { stored = it; ++calls > 1 })
        assertEquals("unknown", stored)
        assertEquals("unknown", writer.read("one") { stored })
        assertTrue(writer.save("one", stored, "succeeded") { stored = it; true })
        assertEquals("succeeded", writer.read("one") { stored })
    }
}
