package app.smallthingz.injector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityRowBindingTest {
    @Test fun unchangedObservationKeepsInstalledActionFreshWithoutRepublishing() {
        val binding = CapabilityRowBinding()
        var publications = 0
        var installedAction: (() -> Unit)? = null
        val requests = mutableListOf<String>()
        val publish = {
            publications++
            installedAction = binding.request
        }
        binding.bind(CapabilityState.DENIED, false, true, { requests += "old" }, publish)
        binding.bind(CapabilityState.DENIED, false, true, { requests += "latest" }, publish)

        assertEquals(1, publications)
        requireNotNull(installedAction).invoke()
        assertEquals(listOf("latest"), requests)
    }

    @Test fun eachChangedPresentationInputPublishesAndCanReturnToAnEarlierState() {
        val binding = CapabilityRowBinding()
        val published = mutableListOf<Triple<CapabilityState, Boolean, Boolean>>()
        val observations = listOf(
            Triple(CapabilityState.DENIED, false, true),
            Triple(CapabilityState.DENIED, true, true),
            Triple(CapabilityState.DENIED, true, false),
            Triple(CapabilityState.GRANTED, true, false),
            Triple(CapabilityState.DENIED, false, true),
        )
        for (observation in observations) {
            repeat(2) {
                binding.bind(observation.first, observation.second, observation.third, {}) {
                    published += observation
                }
            }
        }
        assertEquals(observations, published)
    }
}

class CapabilityRowPresentationTest {
    @Test fun unknownObservationNeverAnnouncesPermissionDenial() {
        for (capability in Capability.entries) {
            val unknown = capabilityRowPresentation(capability, CapabilityState.UNKNOWN, busy = false)
            assertEquals("$capability observation is indeterminate", "Not verified", unknown.status)
            assertTrue("$capability must visibly distinguish an unknown observation from an unchecked denial", unknown.showStatus)
            for (deniedState in listOf(CapabilityState.NEEDS_CONSENT, CapabilityState.DENIED)) {
                val denied = capabilityRowPresentation(capability, deniedState, busy = false)
                assertEquals("$capability $deniedState", "Not allowed", denied.status)
            }
            assertEquals("Allowed", capabilityRowPresentation(capability, CapabilityState.GRANTED, false).status)
            assertEquals("Unavailable", capabilityRowPresentation(capability, CapabilityState.UNAVAILABLE, false).status)
            assertEquals("Waiting…", capabilityRowPresentation(capability, CapabilityState.UNKNOWN, true).status)
            // Observation uncertainty changes the announcement, not the existing request routing.
            assertEquals(if (capability == Capability.ROOT) "Check root access" else "Allow ${capability.shortTitle}",
                unknown.requestLabel)
        }
    }

    @Test fun rootStatusDistinguishesAnUncheckedSessionFromDenial() {
        val unchecked = capabilityRowPresentation(Capability.ROOT, CapabilityState.UNKNOWN, busy = false)
        assertEquals("Not verified", unchecked.status)
        assertEquals("Check root access", unchecked.requestLabel)
        assertTrue(unchecked.showStatus)

        val denied = capabilityRowPresentation(Capability.ROOT, CapabilityState.DENIED, busy = false)
        assertEquals("Not allowed", denied.status)
        assertFalse(denied.showStatus)

        val checking = capabilityRowPresentation(Capability.ROOT, CapabilityState.UNKNOWN, busy = true)
        assertEquals("Waiting…", checking.status)
        assertTrue(checking.showStatus)
    }
}
