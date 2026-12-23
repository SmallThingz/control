package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test

class AgentRequestOverlayLifetimeTest {
    private fun shown() = AgentRequestOverlayLifetime("light").apply {
        addingWindow()
        windowAdded()
    }

    @Test fun equalAppearanceKeepsTheInputOwnerAndWindow() {
        val lifetime = shown()
        repeat(3) { lifetime.refresh("light", { fail("retired unchanged content") }, { fail("installed unchanged content") }) }
        assertEquals(0L, lifetime.generation)
        assertTrue(lifetime.active)
        assertFalse(lifetime.windowReleased)
    }

    @Test fun replacementRetiresOldInputBeforeInstallationAndRejectsInFlightCallbacks() {
        val lifetime = shown()
        val oldGeneration = lifetime.generation
        val order = mutableListOf<String>()
        var responses = 0
        lifetime.refresh("dark", retire = {
            assertFalse(lifetime.canRespond)
            lifetime.respond(oldGeneration) { responses++ }
            order += "close old panel"
        }, install = { generation ->
            assertEquals(listOf("close old panel"), order)
            lifetime.respond(generation) { responses++ }
            order += "install new panel in retained window"
        })
        lifetime.respond(oldGeneration) { responses++ }
        assertEquals(0, responses)
        assertEquals("dark", lifetime.appearance)
        assertFalse(lifetime.windowReleased)
        lifetime.respond(lifetime.generation) {
            assertTrue(lifetime.canRespond)
            responses++
        }
        assertEquals(1, responses)
        assertFalse(lifetime.canRespond)
    }

    @Test fun repeatedRethemesPreserveTheStoreCapabilityExpiryAndCreationReceipt() {
        var now = 1000L
        var sequence = 0
        var expirations = 0
        val store = AgentRequestStore({ now }, { (++sequence).toString(16).padStart(32, '0') }, { expirations++ })
        val spec = AgentRequestSpec("Approve?", "Original message", "approval", "overlay", 30)
        val original = store.show("owner", "source", spec, "overlay")
        val token = requireNotNull(store.responseToken(original.id))
        store.rememberCreationReceipt("owner", "source", "original receipt")
        val lifetime = shown()
        for (appearance in listOf("dark", "light", "system night", "system day", "large font", "new density", "new locale")) {
            now += 1000
            assertTrue(agentRequestOverlayMatches(original, store.pending(original.id), token, store.responseToken(original.id)))
            lifetime.refresh(appearance, {}, {})
            assertEquals(original, store.pending(original.id))
            assertEquals(token, store.responseToken(original.id))
            assertEquals("original receipt", store.creationReceipt("owner", "source", spec))
        }
        assertEquals(2, sequence) // One request ID and one capability, no replacement request.
        assertEquals(0, expirations)
        now = original.expiresAt
        assertFalse(agentRequestOverlayMatches(original, store.pending(original.id), token, store.responseToken(original.id)))
        assertEquals(1, expirations)
        assertFalse(store.respond(original.owner, original.id, token, "accepted"))
    }

    @Test fun freshPanelResponseStillUsesTheOriginalStoreValidation() {
        var sequence = 0
        val store = AgentRequestStore({ 1000L }, { (++sequence).toString(16).padStart(32, '0') })
        val original = store.show("owner", "source", AgentRequestSpec("Approve?", "Body", "approval", "overlay", 30), "overlay")
        val token = requireNotNull(store.responseToken(original.id))
        val lifetime = shown()
        lifetime.refresh("dark", {}, {})
        assertFalse(store.respond("other owner", original.id, token, "accepted"))
        assertFalse(store.respond(original.owner, original.id, "stale token", "accepted"))
        assertEquals("pending", store.pending(original.id)?.state)
        lifetime.respond(lifetime.generation) {
            assertTrue(store.respond(original.owner, original.id, token, "accepted"))
            lifetime.close({}, { true })
        }
        lifetime.refresh("light", { fail("reactivated answered request") }, { fail() })
        lifetime.respond(lifetime.generation) { fail("second response") }
        assertEquals("accepted", store.get(original.owner, original.id).state)
        assertTrue(lifetime.windowReleased)
    }

    @Test fun rejectedResponseCannotBeReactivatedByRetheme() {
        val lifetime = shown()
        lifetime.respond(lifetime.generation) { /* Validation rejected this response. */ }
        lifetime.refresh("dark", { fail("retired answered panel again") }, { fail("reactivated panel") })
        lifetime.respond(lifetime.generation) { fail("second response") }
        assertFalse(lifetime.active)
        assertFalse(lifetime.canRespond)
    }

    @Test fun explicitRetryableRejectionKeepsDraftAndAllowsOneLaterCommit() {
        var sequence = 0
        val store = AgentRequestStore({ 1000L }, { (++sequence).toString(16).padStart(32, '0') })
        val original = store.show("owner", "job", AgentRequestSpec("Question", "Body", "question", "overlay", 30), "overlay")
        val token = requireNotNull(store.responseToken(original.id))
        val lifetime = shown()
        val blank = AgentRequestAnswer(text = "   ")
        store.saveDraft("owner", original.id, token, blank)
        lifetime.submit(lifetime.generation) {
            lifetime.submit(lifetime.generation) { fail("reentrant submission"); AgentRequestCommit.COMMITTED }
            assertFalse(store.respond("owner", original.id, token, "answered", blank))
            AgentRequestCommit.RETRYABLE
        }
        assertTrue(lifetime.active)
        assertEquals(blank, store.draft("owner", original.id, token))
        val previousGeneration = lifetime.generation
        lifetime.refresh("dark", {}, {})
        lifetime.submit(previousGeneration) { fail("retired callback"); AgentRequestCommit.COMMITTED }
        val answer = AgentRequestAnswer(text = "Final answer")
        lifetime.submit(lifetime.generation) {
            assertTrue(store.respond("owner", original.id, token, "answered", answer))
            AgentRequestCommit.COMMITTED
        }
        assertEquals(answer, store.get("owner", original.id).answer)
        assertFalse(lifetime.active)
        lifetime.submit(lifetime.generation) { fail("duplicate response"); AgentRequestCommit.COMMITTED }
    }

    @Test fun retryDispositionNeverReopensAnOwnerClosedDuringTheCallback() {
        val lifetime = shown()
        lifetime.submit(lifetime.generation) {
            lifetime.close({}, { true })
            AgentRequestCommit.RETRYABLE
        }
        assertFalse(lifetime.active)
        assertTrue(lifetime.windowReleased)
        lifetime.refresh("dark", { fail("closed owner restored") }, { fail() })
    }

    @Test fun unavailableDispositionRemainsRetiredAcrossAppearanceChanges() {
        val lifetime = shown()
        lifetime.submit(lifetime.generation) { AgentRequestCommit.UNAVAILABLE }
        assertFalse(lifetime.active)
        lifetime.refresh("dark", { fail("unavailable response reactivated") }, { fail() })
    }

    @Test fun retirementFailureNeverInstallsReplacementAndKeepsTheWindowAccountedFor() {
        val lifetime = shown()
        try {
            lifetime.refresh("dark", { throw IllegalStateException("close failed") }, { fail("new panel installed") })
            fail("failure swallowed")
        } catch (_: IllegalStateException) { }
        assertFalse(lifetime.active)
        assertFalse(lifetime.canRespond)
        assertFalse(lifetime.windowReleased)
        lifetime.refresh("light", { fail() }, { fail() })
        lifetime.respond(lifetime.generation) { fail("retired panel responded") }
    }

    @Test fun installationFailureDoesNotClaimRemovalOrReenableOldInput() {
        val lifetime = shown()
        var retired = false
        try {
            lifetime.refresh("dark", { retired = true }, {
                assertTrue(retired)
                throw IllegalStateException("layout update or construction failed")
            })
            fail("failure swallowed")
        } catch (_: IllegalStateException) { }
        assertFalse(lifetime.active)
        assertFalse(lifetime.windowReleased)
        lifetime.close({}, { false })
        assertFalse(lifetime.windowReleased)
        lifetime.refresh("light", { fail() }, { fail() })
        lifetime.close({}, { true })
        assertTrue(lifetime.windowReleased)
    }

    @Test fun closeDisablesResponsesBeforeCleanupAndRemovalAndCanRetryFailedRemoval() {
        val lifetime = shown()
        var removals = 0
        lifetime.close(retire = {
            assertFalse(lifetime.canRespond)
            lifetime.respond(lifetime.generation) { fail("response during close") }
        }, removeWindow = {
            assertFalse(lifetime.active)
            removals++
            false
        })
        assertFalse(lifetime.windowReleased)
        lifetime.refresh("dark", { fail() }, { fail() })
        lifetime.close({}, { removals++; true })
        lifetime.close({}, { fail("removed a released window again"); true })
        assertTrue(lifetime.windowReleased)
        assertEquals(2, removals)
    }

    @Test fun partiallyAddedWindowRemainsReservedAfterFailedRemoval() {
        val lifetime = AgentRequestOverlayLifetime("light")
        lifetime.addingWindow()
        lifetime.respond(0L) { fail("responded before confirmed show") }
        lifetime.close({}, { false })
        assertFalse(lifetime.windowReleased)
        try { lifetime.addingWindow(); fail("stacked a new window") } catch (_: IllegalStateException) { }
        try { lifetime.windowAdded(); fail("reactivated partial window") } catch (_: IllegalStateException) { }
        lifetime.close({}, { true })
        assertTrue(lifetime.windowReleased)
    }

    @Test fun closingDuringReconstructionCannotResurrectThePresentation() {
        for (closeInRetirement in listOf(true, false)) {
            val lifetime = shown()
            lifetime.refresh("dark", retire = {
                if (closeInRetirement) lifetime.close({}, { true })
            }, install = {
                assertFalse(closeInRetirement)
                lifetime.close({}, { true })
            })
            assertFalse(lifetime.active)
            assertTrue(lifetime.windowReleased)
            lifetime.respond(lifetime.generation) { fail("closed replacement responded") }
        }
    }

    @Test fun cleanupFailureStillAttemptsImmediateWindowRemoval() {
        val lifetime = shown()
        try {
            lifetime.close({ throw IllegalStateException("retire failed") }, { true })
            fail()
        } catch (_: IllegalStateException) { }
        assertTrue(lifetime.windowReleased)
        assertFalse(lifetime.active)
    }

    @Test fun onlyExactPendingOverlayAndCapabilityMatch() {
        val original = AgentRequestSnapshot("id", "owner",
            AgentRequestSpec("Approve?", "Body", "approval", "overlay", 30), "overlay", 31_000, "pending")
        val token = "private capability"
        assertTrue(agentRequestOverlayMatches(original, original.copy(), token, token))
        for (changed in listOf(null, original.copy(id = "another"), original.copy(owner = "another"),
            original.copy(expiresAt = 32_000), original.copy(delivery = "notification"),
            original.copy(spec = original.spec.copy(message = "changed"))) +
            listOf("accepted", "rejected", "dismissed", "cancelled", "expired").map { original.copy(state = it) }) {
            assertFalse(agentRequestOverlayMatches(original, changed, token, token))
        }
        assertFalse(agentRequestOverlayMatches(original, original, token, null))
        assertFalse(agentRequestOverlayMatches(original, original, token, "replacement capability"))
        val hidden = original.copy(delivery = "notification")
        assertFalse(agentRequestOverlayMatches(hidden, hidden, token, token))
        val terminal = original.copy(state = "accepted")
        assertFalse(agentRequestOverlayMatches(terminal, terminal, token, token))
    }

    @Test fun overlayAdmissionStillRequiresAllExistingLiveGuards() {
        // These are the same response policy inputs used before reconstruction in AgentRequests.
        for (enabled in listOf(false, true)) for (overlayEnabled in listOf(false, true))
            for (granted in listOf(false, true)) for (owner in listOf(false, true))
                for (unlocked in listOf(false, true)) {
                    assertEquals(enabled && overlayEnabled && granted && owner && unlocked,
                        agentRequestResponseAllowed(AgentRequestResponseSurface.OVERLAY,
                            enabled, overlayEnabled, granted, owner, false, unlocked))
                }
    }
}
