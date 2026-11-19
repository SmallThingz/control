package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class McpBearerTest {
    private val bearer = "0123456789abcdef".repeat(4)

    @Test fun suppliedBearerIsExactAndCannotBeRevealed() {
        val editor = StringBuilder(bearer)
        val supplied = requireNotNull(McpBearer.supplied(editor))
        editor.setLength(0)

        assertEquals(bearer, supplied.value)
        assertNull(supplied.disclosure)
        assertEquals(bearer, McpBearer.generated(bearer).disclosure)
    }

    @Test fun rejectsMalformedOrUnsupportedInputWithoutNormalizingIt() {
        for (value in listOf("", bearer.dropLast(1), bearer + "0", " $bearer", bearer + "\n",
            "A" + bearer.drop(1), "٠" + bearer.drop(1), "g" + bearer.drop(1))) {
            assertNull(McpBearer.supplied(value))
        }
    }
}
