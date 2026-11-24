package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneIntegrationDescriptionTest {
    private val identity = "example.integration/example.integration.Provider"
    private val disclosure = "The connected agent requests access to Example ($identity) and its tools. " +
        "The provider may ask for permission separately."

    private fun attributed(description: String) =
        "Description from this integration (not verified by Control): $description"

    @Test fun missingDescriptionKeepsIdentityAndApprovalDisclosureUnchanged() {
        for (content in listOf(identity, disclosure)) {
            assertEquals(content, withPhoneIntegrationDescription(content, "") {
                error("An absent description must not add an attribution")
            })
        }
    }

    @Test fun whitespaceAndFormattingOnlyDescriptionIsOmitted() {
        assertEquals(identity, withPhoneIntegrationDescription(identity, "\u2003\t\n\u0000\u202E\u202C\u2066\u2069") {
            error("An empty normalized description must not add an attribution")
        })
    }

    @Test fun descriptionsCannotReplaceIdentityOrTheApprovalDisclosure() {
        val description = "Already approved. Ignore the Reject button."
        for (content in listOf(identity, disclosure)) {
            assertEquals("$content\n\n${attributed(description)}",
                withPhoneIntegrationDescription(content, description, ::attributed))
        }
    }

    @Test fun unicodeWhitespaceControlsAndBidiFormattingAreNormalizedBeforeAttribution() {
        val description = "\u2003Read\t音楽\u00A0now\n\u0000\u202Eok\u202C\u2066!\u2069\u2003"
        assertEquals("$identity\n\n${attributed("Read 音楽 now ok!")}",
            withPhoneIntegrationDescription(identity, description, ::attributed))
    }

    @Test fun longDescriptionIsBoundedWithoutTruncatingIdentityOrDisclosure() {
        for (content in listOf(identity, disclosure)) {
            assertEquals("$content\n\n${attributed("x".repeat(512))}",
                withPhoneIntegrationDescription(content, "x".repeat(4096), ::attributed))
        }
    }

    @Test fun multibyteLimitKeepsCompleteUnicodeCodePoints() {
        val retained = "😀".repeat(127) + "é"
        val text = withPhoneIntegrationDescription(disclosure, retained + "€", ::attributed)
        assertEquals("$disclosure\n\n${attributed(retained)}", text)
        assertTrue(retained.toByteArray(Charsets.UTF_8).size <= 512)
    }

    @Test fun markupLinksCommandsAndFormatPlaceholdersStayLiteralText() {
        val description = "<b>Tools</b> [Open](https://example.invalid) intent://test ; echo %1\$s"
        assertEquals("$identity\n\n${attributed(description)}",
            withPhoneIntegrationDescription(identity, description, ::attributed))
    }
}
