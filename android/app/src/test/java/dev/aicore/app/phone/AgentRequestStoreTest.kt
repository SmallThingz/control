package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test

class AgentRequestStoreTest {
    private var clock = 1000L
    private var sequence = 0
    private fun store() = AgentRequestStore({ clock }, { (++sequence).toString(16).padStart(32, '0') })
    private fun spec(kind: String = "approval") = AgentRequestSpec("Publish draft?", "Review this exact draft.", kind, "notification", 30)
    private fun question(vararg options: AgentRequestOption) = spec("question").copy(options = options.toList())

    @Test fun zeroOptionsRequiresTextAndPreservesItExactly() {
        val store = store()
        val request = store.show("owner", "job", question(), "notification")
        val token = requireNotNull(store.responseToken(request.id))
        val blank = AgentRequestAnswer(text = " \n\t")
        assertTrue(store.saveDraft("owner", request.id, token, blank))
        assertFalse(store.respond("owner", request.id, token, "answered", blank))
        assertEquals("pending", store.get("owner", request.id).state)
        assertEquals(blank, store.draft("owner", request.id, token))
        val answer = AgentRequestAnswer(text = "  Keep this\nexact text 🧪\t ")
        assertTrue(store.respond("owner", request.id, token, "answered", answer))
        assertEquals(answer, store.get("owner", request.id).answer)
        assertEquals(answer.text, store.get("owner", request.id).result("status")
            .getJSONObject("value").getJSONObject("answer").getString("text"))
    }

    @Test fun choiceAndTextAreIndependentAndCommitTogether() {
        val option = AgentRequestOption("keep", "Keep draft")
        for (answer in listOf(AgentRequestAnswer("keep"), AgentRequestAnswer(text = "Something else"),
            AgentRequestAnswer("keep", "  Also retain the attachment\n"), AgentRequestAnswer("keep", ""))) {
            val store = store()
            val request = store.show("owner", "job", question(option), "overlay")
            val token = requireNotNull(store.responseToken(request.id))
            assertTrue(store.respond("owner", request.id, token, "answered", answer))
            val result = store.get("owner", request.id)
            assertEquals("answered", result.state)
            assertEquals(answer, result.answer)
            assertEquals(answer, store.cancel("owner", request.id).answer)
            assertFalse(store.respond("owner", request.id, token, "dismissed"))
        }
    }

    @Test fun unknownChoiceAndInvalidTextDoNotConsumeThePendingRequest() {
        val store = store()
        val request = store.show("owner", "job", question(AgentRequestOption("a", "A")), "overlay")
        val token = requireNotNull(store.responseToken(request.id))
        for (answer in listOf(AgentRequestAnswer(), AgentRequestAnswer("not-offered", "explanation"),
            AgentRequestAnswer(text = "x".repeat(4001)), AgentRequestAnswer(text = "bad\u0000text"),
            AgentRequestAnswer(text = "bad\u202Etext"), AgentRequestAnswer(text = "🧪".repeat(3000)))) {
            assertFalse(store.respond("owner", request.id, token, "answered", answer))
            assertEquals("pending", store.get("owner", request.id).state)
            assertNull(store.get("owner", request.id).answer)
        }
        assertTrue(store.respond("owner", request.id, token, "answered", AgentRequestAnswer("a")))
    }

    @Test fun draftDoesNotChangeOverlayIdentityAndCannotCrossCapabilities() {
        val store = store()
        val request = store.show("owner", "job", question(AgentRequestOption("a", "A")), "overlay")
        val token = requireNotNull(store.responseToken(request.id))
        val draft = AgentRequestAnswer("a", "Unsent exact text")
        assertFalse(store.saveDraft("other", request.id, token, draft))
        assertFalse(store.saveDraft("owner", request.id, "wrong", draft))
        assertTrue(store.saveDraft("owner", request.id, token, draft))
        assertEquals(request, store.pending(request.id))
        assertTrue(agentRequestOverlayMatches(request, store.pending(request.id), token, store.responseToken(request.id)))
        assertEquals(draft, store.draft("owner", request.id, token))
        assertFalse(store.get("owner", request.id).result("status").getJSONObject("value").has("answer"))
    }

    @Test fun cancelOrNotificationDismissBeforeSubmitNeverPublishesDraft() {
        for (dismiss in listOf(false, true)) {
            val store = store()
            val request = store.show("owner", "job", question(), "notification")
            val token = requireNotNull(store.responseToken(request.id))
            val draft = AgentRequestAnswer(text = "Unsent answer")
            store.saveDraft("owner", request.id, token, draft)
            if (dismiss) assertTrue(store.respond("owner", request.id, token, "dismissed"))
            else store.cancel("owner", request.id)
            assertFalse(store.respond("owner", request.id, token, "answered", draft))
            assertNull(store.draft("owner", request.id, token))
            assertNull(store.get("owner", request.id).answer)
            assertFalse(store.get("owner", request.id).result("status").getJSONObject("value").has("answer"))
        }
    }

    @Test fun questionAtExactDeadlineExpiresWithoutAnswer() {
        val store = store()
        val request = store.show("owner", "job", question(), "notification")
        val token = requireNotNull(store.responseToken(request.id))
        clock = request.expiresAt
        assertFalse(store.respond("owner", request.id, token, "answered", AgentRequestAnswer(text = "Too late")))
        assertEquals("expired", store.get("owner", request.id).state)
        assertNull(store.get("owner", request.id).answer)
    }

    @Test fun repeatedStatusAndShowReplayKeepAnswerAndOriginalReceiptSeparate() {
        val store = store()
        val spec = question()
        val original = store.show("owner", "job", spec, "notification")
        val receipt = original.result("show").toString()
        store.rememberCreationReceipt("owner", "job", receipt)
        val answer = AgentRequestAnswer(text = "Chosen answer")
        assertTrue(store.respond("owner", original.id, requireNotNull(store.responseToken(original.id)), "answered", answer))
        repeat(3) {
            assertEquals(answer, store.get("owner", original.id).answer)
            assertEquals(receipt, store.creationReceipt("owner", "job", spec))
            assertEquals(answer, store.show("owner", "job", spec, "notification").answer)
        }
    }

    @Test fun answerCannotBeAttachedToLegacyOrNonAnswerStates() {
        val answer = AgentRequestAnswer(text = "Text")
        for ((spec, state) in listOf(spec() to "accepted", spec("message") to "acknowledged", question() to "dismissed")) {
            val store = store()
            val request = store.show("owner", "job", spec, "notification")
            val token = requireNotNull(store.responseToken(request.id))
            assertFalse(store.respond("owner", request.id, token, state, answer))
            assertTrue(store.respond("owner", request.id, token, state))
            assertFalse(store.get("owner", request.id).result("status").getJSONObject("value").has("answer"))
        }
    }

    @Test fun answeredHistoryIsBoundedAndProcessLocalRatherThanGuaranteedDelivery() {
        val store = store()
        val first = store.show("owner", "job", question(), "notification")
        assertTrue(store.respond("owner", first.id, requireNotNull(store.responseToken(first.id)),
            "answered", AgentRequestAnswer(text = "Unpolled")))
        repeat(64) {
            clock += 2000
            val next = store.show("owner", "next$it", question(), "notification")
            store.cancel("owner", next.id)
        }
        for (source in listOf(store, store())) {
            try { source.get("owner", first.id); fail("Answer is not durable") }
            catch (failure: AgentRequestFailure) { assertEquals("not_found", failure.code) }
        }
    }

    @Test fun replayDoesNotCreateAnotherConsent() {
        val store = store()
        val first = store.show("owner", "job", spec(), "notification")
        val duplicate = store.show("owner", "job", spec(), "notification")
        assertEquals(first, duplicate)
        assertEquals(listOf(first.id), store.pendingIds())
    }

    @Test fun responseRequiresExactOwnerAndPrivateCapability() {
        val store = store()
        val request = store.show("owner", "job", spec(), "notification")
        val token = requireNotNull(store.responseToken(request.id))
        assertFalse(store.respond("other", request.id, token, "accepted"))
        assertFalse(store.respond("owner", request.id, "wrong", "accepted"))
        assertEquals("pending", store.get("owner", request.id).state)
        assertTrue(store.respond("owner", request.id, token, "accepted"))
        assertFalse(store.respond("owner", request.id, token, "rejected"))
        assertEquals("accepted", store.get("owner", request.id).state)
    }

    @Test fun staleResponseAfterDisableDoesNotResolveNextRequest() {
        val store = store()
        val first = store.show("owner", "a", spec(), "notification")
        val token = requireNotNull(store.responseToken(first.id))
        assertEquals(listOf(first.id), store.cancelAll())
        clock += 2000
        val second = store.show("owner", "b", spec(), "notification")
        assertFalse(store.respond("owner", first.id, token, "accepted"))
        assertEquals("cancelled", store.get("owner", first.id).state)
        assertEquals("pending", store.get("owner", second.id).state)
    }

    @Test fun sessionEndCancelsOnlyItsRequestsAndDeniesForeignStatus() {
        val store = store()
        val a = store.show("first", "job", spec(), "notification")
        val b = store.show("second", "job", spec(), "notification")
        assertEquals(listOf(a.id), store.cancelOwner("first"))
        assertEquals("pending", store.get("second", b.id).state)
        try { store.get("second", a.id); fail() } catch (failure: AgentRequestFailure) {
            assertEquals("not_found", failure.code)
        }
    }

    @Test fun expiredRequestCannotApproveAndCancellationIsIdempotent() {
        val store = store()
        val request = store.show("owner", "job", spec(), "notification")
        val token = requireNotNull(store.responseToken(request.id))
        clock += 30_000
        assertFalse(store.respond("owner", request.id, token, "accepted"))
        assertEquals("expired", store.get("owner", request.id).state)
        assertEquals("expired", store.cancel("owner", request.id).state)
    }

    @Test fun noticesCannotClaimApproval() {
        val store = store()
        val request = store.show("owner", "job", spec("message"), "notification")
        val token = requireNotNull(store.responseToken(request.id))
        assertFalse(store.respond("owner", request.id, token, "accepted"))
        assertTrue(store.respond("owner", request.id, token, "acknowledged"))
    }

    @Test fun queueAndRateAreBoundedWithoutEvictingPendingRequests() {
        val store = store()
        val first = store.show("owner", "0", spec(), "notification")
        try { store.show("owner", "rate", spec(), "notification"); fail() }
        catch (failure: AgentRequestFailure) { assertEquals("busy", failure.code) }
        repeat(7) {
            clock += 2000
            store.show("owner", "${it + 1}", spec(), "notification")
        }
        clock += 2000
        try { store.show("owner", "overflow", spec(), "notification"); fail() }
        catch (failure: AgentRequestFailure) { assertEquals("busy", failure.code) }
        assertEquals("pending", store.get("owner", first.id).state)
        assertEquals(8, store.pendingIds().size)
    }

    @Test fun terminalHistoryIsBounded() {
        val store = store()
        val first = store.show("owner", "first", spec(), "notification")
        store.cancel("owner", first.id)
        repeat(70) {
            clock += 2000
            val request = store.show("owner", "job$it", spec(), "notification")
            store.cancel("owner", request.id)
        }
        try { store.get("owner", first.id); fail() }
        catch (failure: AgentRequestFailure) { assertEquals("not_found", failure.code) }
    }

    @Test fun rejectSpoofingControlTextAndBadBounds() {
        for (title in listOf("", "x".repeat(121), "\u202Eoverride", "a\nb")) {
            try { AgentRequestSpec(title, "Message", "approval", "notification", 30); fail(title) }
            catch (_: IllegalArgumentException) {}
        }
        try { AgentRequestSpec("T", "M", "approval", "notification", 29); fail() }
        catch (_: IllegalArgumentException) {}
    }
    @Test fun overlayGrantRevocationRejectsStaleUserAction() {
        assertTrue(agentRequestResponseAllowed(AgentRequestResponseSurface.OVERLAY,
            true, true, true, true, false, true))
        assertFalse(agentRequestResponseAllowed(AgentRequestResponseSurface.OVERLAY,
            true, true, false, true, false, true))
        assertFalse(agentRequestResponseAllowed(AgentRequestResponseSurface.OVERLAY,
            true, false, true, true, false, true))
        assertFalse(agentRequestResponseAllowed(AgentRequestResponseSurface.OVERLAY,
            true, true, true, false, false, true))
    }

    @Test fun visibleDialogHasItsOwnUserRouteButNoBackgroundApproval() {
        assertTrue(agentRequestResponseAllowed(AgentRequestResponseSurface.DIALOG,
            true, false, false, false, true, true))
        assertFalse(agentRequestResponseAllowed(AgentRequestResponseSurface.DIALOG,
            true, false, false, false, false, true))
        assertFalse(agentRequestResponseAllowed(AgentRequestResponseSurface.DIALOG,
            true, false, false, false, true, false))
        assertFalse(agentRequestResponseAllowed(AgentRequestResponseSurface.DIALOG,
            false, false, false, false, true, true))
        assertTrue(agentRequestResponseAllowed(AgentRequestResponseSurface.NOTIFICATION_DISMISS,
            true, false, false, false, false, false))
    }

    @Test fun expiryDiscoveredByReadNotifiesPresentationExactlyOnce() {
        val expired = mutableListOf<String>()
        val store = AgentRequestStore({ clock }, { (++sequence).toString(16).padStart(32, '0') }, expired::add)
        val request = store.show("owner", "job", spec(), "notification")
        clock += 30_000
        assertNull(store.pending(request.id))
        assertEquals(listOf(request.id), expired)
        store.expire()
        assertEquals(listOf(request.id), expired)
    }

    @Test fun fallbackReportsItsCurrentRouteAndDoesNotResurrectExpiry() {
        val store = store()
        val request = store.show("owner", "job", spec(), "overlay")
        assertEquals("notification", store.delivery("owner", request.id, "notification").delivery)
        assertEquals("notification", store.get("owner", request.id).delivery)
        clock += 30_000
        val expired = store.delivery("owner", request.id, "overlay")
        assertEquals("expired", expired.state)
        assertEquals("notification", expired.delivery)
    }

    @Test fun androidOptionalSlashEscapesDoNotChangeWireBudget() {
        val raw = "\"/" + "/".repeat(4000) + "\""
        val android = raw.replace("/", "\\/")
        assertEquals(raw.toByteArray(Charsets.UTF_8).size, agentRequestEncodedSize(android))
        val backslashBeforeSlash = "\"\\\\/\""
        val androidBackslashBeforeSlash = backslashBeforeSlash.replace("/", "\\/")
        assertEquals(backslashBeforeSlash.toByteArray(Charsets.UTF_8).size,
            agentRequestEncodedSize(androidBackslashBeforeSlash))
    }

    @Test fun replayPreservesCreationReceiptWhileStatusChanges() {
        val store = store()
        val receipts = AgentRequestCreationReceipts()
        val created = store.show("owner", "job", spec(), "overlay")
        val original = created.id + ":pending:overlay"
        assertTrue(store.rememberCreationReceipt("owner", "job", original))
        repeat(65) { receipts.remember("owner", "failure$it", spec(), "busy") }
        store.delivery("owner", created.id, "notification")
        assertTrue(store.respond("owner", created.id, requireNotNull(store.responseToken(created.id)), "accepted"))
        assertEquals(original, store.creationReceipt("owner", "job", spec()))
        assertEquals("accepted", store.get("owner", created.id).state)
        assertEquals("notification", store.get("owner", created.id).delivery)
        assertTrue(store.pendingIds().isEmpty())
    }

    @Test fun replayKeepsOriginalDeliveryFailureAndRejectsChangedContent() {
        val receipts = AgentRequestCreationReceipts()
        receipts.remember("owner", "job", spec(), "notification_denied")
        assertEquals("notification_denied", receipts.find("owner", "job", spec()))
        assertNull(receipts.find("another-owner", "job", spec()))
        try { receipts.find("owner", "job", spec("message")); fail() }
        catch (_: IllegalArgumentException) {}
        try { receipts.remember("owner", "job", spec(), "pending"); fail() }
        catch (_: IllegalArgumentException) {}
        assertEquals("notification_denied", receipts.find("owner", "job", spec()))
    }

    @Test fun creationReceiptHistoryIsBounded() {
        val receipts = AgentRequestCreationReceipts()
        repeat(65) { receipts.remember("owner", "job$it", spec(), "pending$it") }
        assertNull(receipts.find("owner", "job0", spec()))
        assertEquals("pending64", receipts.find("owner", "job64", spec()))
    }
}
