package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneProviderConsentRequestCodesTest {
    @Test fun settingsLaunch9217PassesTheApprovalFirstResultGate() {
        // The zero-based sequence formerly allocated 0x6400, which approval
        // consumed even without a matching pending approval attempt.
        val requestCode = PhoneProviderConsentRequestCodes.settings(9_216)
        assertEquals(0xa400, requestCode)
        assertFalse(PhoneProviderConsentRequestCodes.isApproval(requestCode))
        assertTrue(PhoneProviderConsentRequestCodes.isSettings(requestCode))
        assertEquals(0x6400, PhoneProviderConsentRequestCodes.approval(0))
    }

    @Test fun everyAllocatedCodeRoutesOnlyToItsOwnerThroughoutBothCycles() {
        val settings = (0 until 16_384).map(PhoneProviderConsentRequestCodes::settings)
        val approvals = (0 until 1_024).map(PhoneProviderConsentRequestCodes::approval)
        assertEquals((0x8000..0xbfff).toSet(), settings.toSet())
        assertEquals((0x6400..0x67ff).toSet(), approvals.toSet())
        for (code in settings) {
            assertTrue(PhoneProviderConsentRequestCodes.isSettings(code))
            assertFalse(PhoneProviderConsentRequestCodes.isApproval(code))
        }
        for (code in approvals) {
            assertTrue(PhoneProviderConsentRequestCodes.isApproval(code))
            assertFalse(PhoneProviderConsentRequestCodes.isSettings(code))
        }
    }

    @Test fun rangeBoundariesAndHighBitAliasesCannotClaimAnotherResult() {
        for (code in listOf(0x6400, 0x67ff)) {
            assertTrue(PhoneProviderConsentRequestCodes.isApproval(code))
            assertFalse(PhoneProviderConsentRequestCodes.isSettings(code))
        }
        for (code in listOf(0x8000, 0xbfff)) {
            assertTrue(PhoneProviderConsentRequestCodes.isSettings(code))
            assertFalse(PhoneProviderConsentRequestCodes.isApproval(code))
        }
        for (code in listOf(-1, Int.MIN_VALUE, Int.MAX_VALUE, 0x3fff, 0x4000,
            0x63ff, 0x6800, 0x7fff, 0xc000, 0xffff, 0x16400, 0x18000)) {
            assertFalse(PhoneProviderConsentRequestCodes.isApproval(code))
            assertFalse(PhoneProviderConsentRequestCodes.isSettings(code))
        }
    }

    @Test fun allOtherActivityResultAndPermissionConsumersRemainOutsideConsentRanges() {
        // PhoneActivity browser file picker, BrowserDownloads directory picker,
        // ControlExports export/import, and PhoneActivity permission callbacks.
        val otherCodes = (0x2000..0x3fff).toList() + listOf(5826, 42, 43, 11, 12, 13)
        for (code in otherCodes) {
            assertFalse(PhoneProviderConsentRequestCodes.isApproval(code))
            assertFalse(PhoneProviderConsentRequestCodes.isSettings(code))
        }
    }

    @Test fun wrapAndSignedCounterOverflowPreserveDisjointCycleSizes() {
        assertEquals(0xbfff, PhoneProviderConsentRequestCodes.settings(16_383))
        assertEquals(0x8000, PhoneProviderConsentRequestCodes.settings(16_384))
        assertEquals(0x67ff, PhoneProviderConsentRequestCodes.approval(1_023))
        assertEquals(0x6400, PhoneProviderConsentRequestCodes.approval(1_024))
        for (sequence in listOf(-1, Int.MAX_VALUE)) {
            assertEquals(0xbfff, PhoneProviderConsentRequestCodes.settings(sequence))
            assertEquals(0x67ff, PhoneProviderConsentRequestCodes.approval(sequence))
        }
        assertEquals(0x8000, PhoneProviderConsentRequestCodes.settings(Int.MIN_VALUE))
        assertEquals(0x6400, PhoneProviderConsentRequestCodes.approval(Int.MIN_VALUE))
    }
}
