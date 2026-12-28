package dev.aicore.app.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlFileReadbackMetadataTest {
    private val before = ControlFileReadbackIdentity(7, 10, 4, 11, 120, 12, 240)

    @Test fun matchingDescriptorAndNameAtBothEndsAcceptExactReadLength() {
        assertTrue(controlFileReadbackStable(before, before, before, before, 4))
        assertFalse(controlFileReadbackStable(before, before, before, before, 3))
    }

    @Test fun allOrdinaryIdentityAndNanosecondMutationsRejectAtAnyObservation() {
        val changed = listOf(
            before.copy(device = 8), before.copy(inode = 11), before.copy(size = 5),
            before.copy(modifiedSeconds = 12), before.copy(modifiedNanos = 121),
            before.copy(changedSeconds = 13), before.copy(changedNanos = 241),
        )
        for (different in changed) {
            assertFalse(controlFileReadbackStable(before, different, before, before, 4))
            assertFalse(controlFileReadbackStable(before, before, different, before, 4))
            assertFalse(controlFileReadbackStable(before, before, before, different, 4))
        }
    }
}
