package dev.aicore.app.phone.browser.cdp

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.nio.charset.CharacterCodingException
import org.junit.Assert.*
import org.junit.Test

class DirectCdpTransportTest {
    @Test fun onlyRootOrShellWithMatchingPrimaryGroupCanUseDirectTransport() {
        assertTrue(isCdpProcessIdentity(0, 0))
        assertTrue(isCdpProcessIdentity(2000, 2000))
        assertFalse(isCdpProcessIdentity(2000, 0))
        assertFalse(isCdpProcessIdentity(0, 2000))
        assertFalse(isCdpProcessIdentity(10382, 10382))
        assertFalse(isCdpProcessIdentity(-1, -1))
    }

    @Test fun rootSelectionAloneAndProofWithoutOptInAreBothInsufficient() {
        assertFalse(directCdpRootAllowed(true, null))
        assertFalse(directCdpRootAllowed(true, ""))
        assertFalse(directCdpRootAllowed(false, "/system/bin/su"))
        assertTrue(directCdpRootAllowed(true, "/system/bin/su"))
    }

    @Test fun pipeFramesAreCompleteBoundedAndKeepUtf8Content() {
        val input = ByteArrayInputStream("{\"text\":\"你好\"}\n{}\n".encodeToByteArray())
        assertEquals("{\"text\":\"你好\"}", readCdpPipeLine(input))
        assertEquals("{}", readCdpPipeLine(input))
        assertNull(readCdpPipeLine(input))
        assertEquals("123", readCdpPipeLine(ByteArrayInputStream("123\n".encodeToByteArray()), 3))
    }

    @Test fun truncatedOrOversizedResponsesCannotBeAcceptedAsSuccess() {
        assertThrows(EOFException::class.java) {
            readCdpPipeLine(ByteArrayInputStream("{\"ready\":true}".encodeToByteArray()))
        }
        assertThrows(IllegalStateException::class.java) {
            readCdpPipeLine(ByteArrayInputStream("1234\n".encodeToByteArray()), 3)
        }
        assertThrows(CharacterCodingException::class.java) {
            readCdpPipeLine(ByteArrayInputStream(byteArrayOf(0xc3.toByte(), 0x28, 0x0a)))
        }
    }

    @Test fun chromiumFallbackSocketNamesStillRequirePeerVerification() {
        val names = InstalledCdpEndpoint.sockets("com.android.chrome", sequenceOf(
            "0 0 0 0 0 0 @chrome_devtools_remote_123",
            "0 0 0 0 0 0 @unrelated_socket",
            "0 0 0 0 0 0 @webview_devtools_remote_1234",
            "0 0 0 0 0 0 @evil/devtools_remote_123",
        ))
        assertTrue(names.contains("chrome_devtools_remote_123"))
        assertFalse(names.contains("unrelated_socket"))
        assertFalse(names.contains("webview_devtools_remote_1234"))
        assertFalse(names.any { '/' in it })
        assertFalse(verifiedCdpPeer(10001, 123, 10002, 123))
        assertFalse(verifiedCdpPeer(10001, 123, 10001, 124))
    }
}
