package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class PluginRuntimeStateTest {
    private fun state(status: String, revision: Long, enabled: Boolean = false, event: String = "enable") =
        PluginRuntimeState("plugin", "installation", enabled,
            PluginReceipt("request", "plugin", event, status, status, revision))

    @Test fun eligibleRestoreRequiresExistingApprovalBeforeDisableDispatch() {
        val selected = state("fail", 4).copy(restoreAvailable = true)
        val manifest = PluginManifest.parse("""{"id":"plugin","name":"Fixture","version":"1","description":"Fixture",
            "backend":"app","runtime":"shell","hooks":{"enable":"apply.sh","disable":"restore.sh"}}""")
        val plugin = InstalledPlugin(manifest, java.io.File("installation"), java.io.File("state"), false)
        val grants = mutableMapOf<String, String>()
        var reads = 0
        var dispatches = 0
        fun restore(current: InstalledPlugin = plugin) =
            selected.withRestoreApproval("installation", 4, current, { id -> reads++; grants[id] }) { dispatches++ }

        val error = assertThrows(IllegalStateException::class.java) { restore() }
        assertTrue(error.message.orEmpty().contains("requires execution approval"))
        assertTrue(grants.isEmpty())
        assertEquals(0, dispatches)
        grants["plugin"] = "another-grant"
        assertThrows(IllegalStateException::class.java) { restore() }
        assertEquals(mapOf("plugin" to "another-grant"), grants)
        grants["plugin"] = plugin.approvalId
        assertThrows(IllegalStateException::class.java) { restore(plugin.copy(directory = java.io.File("successor"))) }
        assertEquals(0, dispatches)
        restore()
        assertEquals(mapOf("plugin" to plugin.approvalId), grants)
        assertEquals(3, reads)
        assertEquals(1, dispatches)
    }

    @Test fun originalListenerAndObserverFollowWaitingThroughRootDispatchAndCompletion() {
        val queue = mutableListOf<() -> Unit>()
        val events = PluginRuntimeEvents { queue.add(it) }
        val receipts = mutableListOf<String>()
        val observed = mutableListOf<PluginRuntimeState>()
        events.request("request") { receipts.add(it.status) }
        events.observe("plugin", listOf(state("running", 1)), observed::add)
        events.emit(state("waiting", 2))
        // Probe completion adds its job callback without replacing the original listener.
        var jobFinished = 0
        events.request("request") { if (it.status !in setOf("running", "waiting")) jobFinished++ }
        events.emit(state("running", 3))
        events.emit(state("success", 4, enabled = true))
        queue.toList().forEach { it() }
        assertEquals(listOf("waiting", "running", "success"), receipts)
        assertEquals(listOf("running", "waiting", "running", "success"), observed.map { it.receipt!!.status })
        assertEquals(1, jobFinished)
        assertTrue(observed.last().enabled)
        assertFalse(observed.last().busy)
        assertFalse(observed.last().waiting)
    }

    @Test fun lifecycleCloseFencesAlreadyQueuedCallbacksAndReopenGetsCurrentState() {
        val queue = mutableListOf<() -> Unit>()
        val events = PluginRuntimeEvents { queue.add(it) }
        val closed = mutableListOf<PluginRuntimeState>()
        val subscription = events.observe("plugin", listOf(state("waiting", 1)), closed::add)
        events.emit(state("running", 2))
        subscription.close()
        val reopened = mutableListOf<PluginRuntimeState>()
        events.observe("plugin", listOf(state("success", 3, enabled = true)), reopened::add)
        queue.forEach { it() }
        assertTrue(closed.isEmpty())
        assertEquals(listOf("success"), reopened.map { it.receipt!!.status })
    }

    @Test fun failedDisableDistinguishesRequestedFromAppliedAndReportsError() {
        val result = state("fail", 2, enabled = true, event = "disable")
        assertTrue(result.enabled)
        assertEquals(false, result.requestedEnabled)
        assertTrue(result.error)
        assertFalse(result.busy)
        assertFalse(result.waiting)
    }

    @Test fun unknownIsAnErrorAndIsNeverConvertedToACompletion() {
        val queue = mutableListOf<() -> Unit>()
        val events = PluginRuntimeEvents { queue.add(it) }
        val receipts = mutableListOf<String>()
        events.request("request") { receipts.add(it.status) }
        events.emit(state("unknown", 2))
        events.emit(state("success", 3))
        queue.forEach { it() }
        assertEquals(listOf("unknown"), receipts)
        assertTrue(state("unknown", 2).error)
    }

    @Test fun cancellationNotifiesOriginalWaitingListenerWhileDisableIsRunning() {
        val events = PluginRuntimeEvents { it() }
        val original = mutableListOf<String>()
        val observed = mutableListOf<String>()
        events.request("request") { original.add(it.status) }
        events.observe(null, emptyList()) { observed.add(it.receipt!!.key) }
        val waiting = state("waiting", 1)
        events.emit(waiting)
        val disable = state("running", 2, event = "disable").copy(receipt =
            PluginReceipt("disable", "plugin", "disable", "running", "Submitted", 2))
        events.emit(disable, waiting.receipt!!.copy(status = "cancelled", revision = 3))
        assertEquals(listOf("waiting", "cancelled"), original)
        assertEquals(listOf("request", "disable"), observed)
    }

    @Test fun appliedStateNotificationsDoNotRepeatMutationCallbacks() {
        val events = PluginRuntimeEvents { it() }
        var callbacks = 0
        val applied = mutableListOf<Boolean>()
        events.request("request") { callbacks++ }
        events.observe(null, emptyList()) { applied.add(it.enabled) }
        events.emit(state("running", 1), request = null)
        events.emit(state("success", 2, enabled = true))
        events.emit(state("success", 2, enabled = false), request = null)
        assertEquals(1, callbacks)
        assertEquals(listOf(false, true, false), applied)
    }
}
