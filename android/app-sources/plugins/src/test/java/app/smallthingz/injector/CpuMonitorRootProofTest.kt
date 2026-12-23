package app.smallthingz.injector

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CpuMonitorRootProofTest {
    private fun plugin(backend: String = "root", enabled: Boolean = true, generation: String = "current") =
        InstalledPlugin(PluginManifest.parse("""{
            "id":"cpu-review","name":"CPU review","description":"CPU review fixture","version":"1","backend":"$backend","runtime":"shell",
            "hooks":{"enable":"hook.sh"}
        }"""), File(generation), File("state"), enabled)

    private fun receipt(revision: Long, status: String, event: String = "enable") =
        PluginReceipt("cpu/$revision", "cpu-review", event, status, "", revision)

    @Test fun proofRequiresEnabledApprovedRootInstallationAndGenerationTaggedSuccess() {
        assertTrue(matchesCpuMonitorInstallation(plugin(), "current", "current"))
        assertFalse(matchesCpuMonitorInstallation(plugin(enabled = false), "current", "current"))
        assertFalse(matchesCpuMonitorInstallation(plugin(backend = "app"), "current", "current"))
        assertFalse(matchesCpuMonitorInstallation(plugin(generation = "replacement"), "current", "current"))
        assertFalse(matchesCpuMonitorInstallation(plugin(generation = "replacement"), "replacement", "current"))
        assertTrue(isConfirmedCpuEnable("current", "current", "enable", "success"))
        assertFalse(isConfirmedCpuEnable("current", "previous", "enable", "success"))
        assertFalse(isConfirmedCpuEnable("current", null, "enable", "success"))
        assertFalse(isConfirmedCpuEnable("current", "current", "enable", "fail"))
        assertFalse(isConfirmedCpuEnable("current", "current", "disable", "unknown"))
    }

    @Test fun cachedDenialShortCircuitsAndUnknownRequiresDurableProof() {
        assertFalse(allowCpuMonitorRoot(CapabilityState.DENIED) { error("Denied must skip proof") })
        assertFalse(allowCpuMonitorRoot(CapabilityState.UNAVAILABLE) { error("Unavailable must skip proof") })
        assertTrue(allowCpuMonitorRoot(CapabilityState.UNKNOWN) { true })
        assertFalse(allowCpuMonitorRoot(CapabilityState.UNKNOWN) { false })
        assertTrue(allowCpuMonitorRoot(CapabilityState.GRANTED) { error("Granted must skip proof") })
    }

    @Test fun flagAndReceiptMayArriveSeparatelyAndRestartOnlyOnce() {
        val transition = CpuMonitorEnableTransition(initiallyEnabled = false)
        assertFalse(transition.update(false, receipt(1, "success")))
        assertFalse(transition.update(true, receipt(1, "success")))
        assertFalse(transition.update(true, receipt(2, "running")))
        assertFalse(transition.update(true, receipt(3, "fail")))
        assertTrue(transition.update(true, receipt(4, "success")))
        assertFalse(transition.update(true, receipt(4, "success")))
        assertFalse(transition.update(true, receipt(5, "success", "run")))
        assertTrue(transition.update(false, receipt(6, "success", "disable")))
        assertFalse(transition.update(false, receipt(6, "success", "disable")))
        assertTrue(transition.update(true, receipt(7, "success")))
    }

    @Test fun mountingAnAlreadyEnabledEditorDoesNotRestartItsFirstSession() {
        val transition = CpuMonitorEnableTransition(initiallyEnabled = true)
        assertFalse(transition.update(true, receipt(1, "success")))
        assertFalse(transition.update(true, receipt(2, "running")))
        assertTrue(transition.update(true, receipt(3, "success")))
    }
}
