package app.smallthingz.injector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PresetTest {
    @Test
    fun parsesOnlyTypedDisplayAndHapticValues() {
        assertEquals(mapOf(Tweak.Timeout to "15000", Tweak.Haptics to "0"),
            read("""{"screen_timeout_seconds":15,"haptics":false}"""))
        assertEquals(mapOf(Tweak.Haptics to "1"), read("""{"haptics":true}"""))
    }

    @Test
    fun rejectsUnknownKeysInvalidTypesAndOutOfRangeValues() {
        for (source in listOf("{}", "[]", """{"command":"noop"}""", """{"haptics":"false"}""",
            """{"screen_timeout_seconds":14}""", """{"screen_timeout_seconds":601}""",
            """{"screen_timeout_seconds":20.5}""", """{"haptics":true} {}""")) {
            assertThrows(source, IllegalArgumentException::class.java) { read(source) }
        }
    }

    @Test
    fun rejectsOversizedInputBeforeParsing() {
        assertThrows(IllegalArgumentException::class.java) { read(" ".repeat(4097)) }
    }

    private fun read(source: String) = source.byteInputStream().use(::readPreset)
}
