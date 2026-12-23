package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPermissionPromptSessionTest {
    @Test fun acceptedDecisionIsDeliveredOnceEvenWhenCallbacksReenter() {
        for (allow in listOf(true, false)) {
            val decisions = mutableListOf<Boolean>()
            var cancellations = 0
            lateinit var prompt: BrowserPermissionPromptSession
            prompt = BrowserPermissionPromptSession(
                ownsRequest = { true }, canAnswer = { true },
                onDecision = {
                    decisions += it
                    prompt.allow()
                    prompt.block()
                    prompt.cancel()
                },
                onCancel = { cancellations++ },
            )
            if (allow) prompt.allow() else prompt.block()
            prompt.allow()
            prompt.block()
            prompt.cancel()
            assertEquals(listOf(allow), decisions)
            assertEquals(0, cancellations)
        }
    }

    @Test fun stalePromptCannotConsumeOrAuthorizeTheNextQueuedRequest() {
        val oldRequest = Any()
        val nextRequest = Any()
        var current = oldRequest
        val decisions = mutableListOf<Pair<Any, Boolean>>()
        val cancellations = mutableListOf<Any>()
        fun prompt(owner: Any) = BrowserPermissionPromptSession(
            ownsRequest = { current === owner }, canAnswer = { true },
            onDecision = { decisions += owner to it }, onCancel = { cancellations += owner },
        )
        val old = prompt(oldRequest)
        current = nextRequest
        val next = prompt(nextRequest)
        old.cancel()
        old.allow()
        old.block()
        assertTrue(decisions.isEmpty())
        assertTrue(cancellations.isEmpty())
        next.allow()
        assertEquals(listOf(nextRequest to true), decisions)
        assertTrue(cancellations.isEmpty())
    }

    @Test fun documentReplacementDeniesTheRequestWithoutPersistingAChoiceForTheOldOrigin() {
        for (replaceOrigin in listOf(false, true)) for (allow in listOf(true, false)) {
            val promptOrigin = "https://original.example"
            val promptDocument = Any()
            var currentOrigin = promptOrigin
            var currentDocument = promptDocument
            val savedChoices = mutableListOf<Pair<String, Boolean>>()
            val replies = mutableListOf<Boolean>()
            val prompt = BrowserPermissionPromptSession(
                ownsRequest = { true },
                canAnswer = { currentOrigin == promptOrigin && currentDocument === promptDocument },
                onDecision = { savedChoices += promptOrigin to it; replies += it },
                onCancel = { replies += false },
            )
            // Both cross-origin replacement and a same-origin reload invalidate consent.
            if (replaceOrigin) currentOrigin = "https://replacement.example" else currentDocument = Any()
            if (allow) prompt.allow() else prompt.block()
            currentDocument = promptDocument
            currentOrigin = promptOrigin
            prompt.allow()
            prompt.cancel()
            assertEquals(listOf(false), replies)
            assertTrue(savedChoices.isEmpty())
        }
    }

    @Test fun requestReplacementDuringAdmissionCannotDeliverAnOldDecisionOrCancellation() {
        var current = true
        var decisions = 0
        var cancellations = 0
        val prompt = BrowserPermissionPromptSession(
            ownsRequest = { current }, canAnswer = { current = false; true },
            onDecision = { decisions++ }, onCancel = { cancellations++ },
        )
        prompt.allow()
        current = true
        prompt.allow()
        prompt.cancel()
        assertEquals(0, decisions)
        assertEquals(0, cancellations)
    }

    @Test fun retirementDuringAdmissionPreventsDeliveryEvenIfAdmissionReturnsTrue() {
        var callbacks = 0
        lateinit var prompt: BrowserPermissionPromptSession
        prompt = BrowserPermissionPromptSession(
            ownsRequest = { true }, canAnswer = { prompt.close(); true },
            onDecision = { callbacks++ }, onCancel = { callbacks++ },
        )
        prompt.allow()
        prompt.cancel()
        assertEquals(0, callbacks)
    }

    @Test fun userCancellationDeniesOnceButProgrammaticDismissalIsSilent() {
        for (programmatic in listOf(true, false)) {
            var cancellations = 0
            val prompt = BrowserPermissionPromptSession(
                ownsRequest = { true }, canAnswer = { error("Cancellation does not authorize a choice") },
                onDecision = { error("No Allow or Block was chosen") }, onCancel = { cancellations++ },
            )
            if (programmatic) prompt.close() else prompt.cancel()
            prompt.cancel()
            prompt.allow()
            prompt.block()
            prompt.close()
            assertEquals(if (programmatic) 0 else 1, cancellations)
        }
    }
}
