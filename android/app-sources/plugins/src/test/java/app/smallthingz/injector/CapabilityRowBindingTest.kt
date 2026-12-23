package app.smallthingz.injector

import org.junit.Assert.assertEquals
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
