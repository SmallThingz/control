package dev.aicore.app.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentRequestCommandTest {
    private fun question() = JSONObject().put("op", "show").put("title", "Question")
        .put("message", "Choose or write an answer").put("kind", "question")
        .put("delivery", "overlay").put("timeout_seconds", 300)
    private fun option(id: String = "keep", label: String = "Keep draft") = JSONObject().put("id", id).put("label", label)
    private fun reject(value: JSONObject) {
        try { AgentRequestCommand.parse(value); fail(value.toString()) } catch (_: RuntimeException) { }
    }

    @Test fun omittedAndEmptyOptionsBothProduceTextOnlyQuestion() {
        val omitted = AgentRequestCommand.parse(question()) as AgentRequestCommand.Show
        val empty = AgentRequestCommand.parse(question().put("options", JSONArray())) as AgentRequestCommand.Show
        assertEquals(omitted.spec, empty.spec)
        assertTrue(empty.spec.options.isEmpty())
    }

    @Test fun normalizedOverlayAndExplicitNotificationRemainDistinct() {
        for (delivery in listOf("overlay", "notification")) {
            val command = AgentRequestCommand.parse(question().put("delivery", delivery)) as AgentRequestCommand.Show
            assertEquals(delivery, command.spec.delivery)
            var sequence = 0
            val store = AgentRequestStore({ 0L }, { (++sequence).toString(16).padStart(32, '0') })
            // Delivery is the host's actual admitted route, not a rewrite of the requested route.
            val delivered = store.show("owner", "job", command.spec, "notification")
            assertEquals("notification", delivered.result("show").getJSONObject("value").getString("delivery"))
            assertEquals(delivery, delivered.spec.delivery)
        }
    }

    @Test fun optionIdentityBoundsAndUnicodeLabelsAreStrict() {
        val accepted = question().put("options", JSONArray().put(option("A_-09", "🧪".repeat(200))))
        val spec = (AgentRequestCommand.parse(accepted) as AgentRequestCommand.Show).spec
        assertEquals("A_-09", spec.options.single().id)
        for (bad in listOf(option(""), option("with space"), option("x".repeat(65)), option(label = " "),
            option(label = "x".repeat(201)), option(label = "two\nlines"), option(label = "bad\u202Etext"),
            option().put("unknown", true), option().put("id", JSONObject.NULL), option().put("label", 12))) {
            reject(question().put("options", JSONArray().put(bad)))
        }
        reject(question().put("options", JSONArray().put(option()).put(option())))
        reject(question().put("options", JSONArray((0..8).map { option("option$it") })))
    }

    @Test fun nullsWrongTypesLegacyOptionsAndUnknownFieldsAreRejected() {
        for (options in listOf(JSONObject.NULL, "no", JSONObject(), JSONArray().put("not an object"))) {
            reject(question().put("options", options))
        }
        for (kind in listOf("message", "approval")) {
            assertNotNull(AgentRequestCommand.parse(question().put("kind", kind)))
            reject(question().put("kind", kind).put("options", JSONArray()))
        }
        reject(question().put("allow_free_text", false))
        reject(question().put("timeout_seconds", 300.0))
        reject(question().put("message", JSONObject.NULL))
    }

    @Test fun aggregateWireBudgetIncludesOptionsAndUnicode() {
        reject(question().put("message", "🧪".repeat(2100)))
        val options = JSONArray((0..7).map { option("option$it", "🧪".repeat(200)) })
        reject(question().put("message", "m".repeat(4000)).put("options", options))
    }

    @Test fun responseAndEditorBudgetMeasureTheActualEscapedUtf8Envelope() {
        val spec = (AgentRequestCommand.parse(question()) as AgentRequestCommand.Show).spec
        val snapshot = AgentRequestSnapshot("0".repeat(32), "owner", spec, "overlay", 30_000, "pending")
        assertTrue(snapshot.fitsAnswerBudget(AgentRequestAnswer(text = " ")))
        assertFalse(snapshot.accepts(AgentRequestAnswer(text = " ")))
        assertTrue(snapshot.accepts(AgentRequestAnswer(text = "x".repeat(4000))))
        assertFalse(snapshot.fitsAnswerBudget(AgentRequestAnswer(text = "x".repeat(4001))))
        assertFalse(snapshot.fitsAnswerBudget(AgentRequestAnswer(text = "🧪".repeat(2100))))
        assertTrue(snapshot.accepts(AgentRequestAnswer(text = "\n".repeat(3999) + "x")))
    }
}

class AgentRequestEditBudgetTest {
    companion object {
        @JvmStatic fun main(args: Array<String>) {
            val request = if (args.singleOrNull() == "boundary") org.junit.runner.Request.method(
                AgentRequestEditBudgetTest::class.java, "selectingChoiceAtTextBudgetStillAllowsIncrementalBackspace")
            else org.junit.runner.Request.aClass(AgentRequestEditBudgetTest::class.java)
            val result = org.junit.runner.JUnitCore().run(request)
            result.failures.forEach { System.err.println(it.trace) }
            println("RESULT run=${result.runCount} failures=${result.failureCount} ignored=${result.ignoreCount} assumptions=${result.assumptionFailureCount}")
            check(result.wasSuccessful() && result.runCount == if (args.singleOrNull() == "boundary") 1 else 2)
            check(result.ignoreCount == 0 && result.assumptionFailureCount == 0)
        }
    }
    @Test fun selectingChoiceAtTextBudgetStillAllowsIncrementalBackspace() {
        val option = AgentRequestOption("a".repeat(64), "Choice")
        val spec = AgentRequestSpec("Question", "Choose or type", "question", "overlay", 300, listOf(option))
        val item = AgentRequestSnapshot("0".repeat(32), "fixture", spec, "overlay", 30_000, "pending")
        var text = "🙂".repeat(1900)
        while (item.fitsAnswerBudget(AgentRequestAnswer(text = text + "🙂"))) text += "🙂"
        assertTrue(item.accepts(AgentRequestAnswer(text = text)))
        var selected = AgentRequestAnswer(option.id, text)
        assertFalse("Choice adds bytes beyond the envelope budget", item.accepts(selected))
        val firstDeletion = selected.copy(text = text.dropLast(2))
        assertFalse("First deletion intentionally remains over budget", item.fitsAnswerBudget(firstDeletion))
        assertTrue("One ordinary backspace must be admitted", item.permitsAnswerEdit(selected, firstDeletion))
        while (!item.fitsAnswerBudget(selected)) {
            val reduced = selected.copy(text = requireNotNull(selected.text).dropLast(2))
            assertTrue(item.permitsAnswerEdit(selected, reduced))
            selected = reduced
        }
        assertTrue("Submission becomes valid only after enough deletions", item.accepts(selected))
        assertEquals(option.id, selected.optionId)
    }

    @Test fun overBudgetRecoveryDoesNotAdmitGrowthUnsafeTextOrFinalCommit() {
        val spec = AgentRequestSpec("Question", "Choose or type", "question", "overlay", 300)
        val item = AgentRequestSnapshot("0".repeat(32), "fixture", spec, "overlay", 30_000, "pending")
        val oversized = AgentRequestAnswer(text = "🙂".repeat(2100))
        assertFalse(item.permitsAnswerEdit(oversized, oversized.copy(text = oversized.text + "x")))
        assertFalse(item.permitsAnswerEdit(oversized, AgentRequestAnswer(text = "bad\u202Etext")))
        assertFalse(item.permitsAnswerEdit(oversized, AgentRequestAnswer(text = "x".repeat(4001))))
        val smaller = oversized.copy(text = "🙂".repeat(2099))
        assertTrue(item.permitsAnswerEdit(oversized, smaller))
        assertFalse("Edit admission never relaxes submit validation", item.accepts(smaller))
    }
}

class AgentRequestAppearanceTest {
    private data class Config(var night: Boolean, var fontScale: Int)
    @Test fun settledMonitorDoesNotCopyConfigurationAndAllInputsStillInvalidate() {
        val live = Config(false, 100)
        var copies = 0
        fun copy(c: Config) = c.copy().also { copies++ }
        var snapshot = AgentRequestAppearance("system", copy(live), 1080, 3f)
        repeat(512) {
            assertNull(snapshot.replacement("system", live, 1080, 3f, ::copy))
        }
        assertEquals(1, copies) // initial snapshot only
        live.night = true
        snapshot = checkNotNull(snapshot.replacement("system", live, 1080, 3f, ::copy))
        assertEquals(2, copies)
        live.fontScale = 125
        assertEquals(100, snapshot.configuration.fontScale) // never retain live config
        snapshot = checkNotNull(snapshot.replacement("system", live, 1080, 3f, ::copy))
        snapshot = checkNotNull(snapshot.replacement("dark", live, 1080, 3f, ::copy))
        snapshot = checkNotNull(snapshot.replacement("dark", live, 720, 3f, ::copy))
        snapshot = checkNotNull(snapshot.replacement("dark", live, 720, 2f, ::copy))
        assertEquals(6, copies)
        repeat(512) { assertNull(snapshot.replacement("dark", live, 720, 2f, ::copy)) }
        assertEquals(6, copies)
    }

    @Test fun comparisonMatchesDataClassFloatEquality() {
        val configuration = Config(false, 100)
        val nan = AgentRequestAppearance("system", configuration, 1, Float.NaN)
        assertNull(nan.replacement("system", configuration, 1, Float.NaN) { error("unchanged") })
        val zero = AgentRequestAppearance("system", configuration, 1, -0f)
        assertNotNull(zero.replacement("system", configuration, 1, 0f) { it.copy() })
    }
}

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

/** Synthetic pipe fixture: real parser/store, no Android UI or permission claim. */
object AgentRequestPipe {
    @JvmStatic fun main(args: Array<String>) {
        generateSequence(::readLine).forEach { line ->
            val input = JSONObject(line)
            val wire = input.getJSONObject("request")
            val show = AgentRequestCommand.parse(wire) as AgentRequestCommand.Show
            var sequence = 0
            val store = AgentRequestStore({ 1000L }, { (++sequence).toString(16).padStart(32, '0') })
            val actualDelivery = input.optString("actual_delivery", show.spec.delivery)
            val created = store.show("fixture-owner", "fixture-job", show.spec, actualDelivery)
            val receipt = created.result("show")
            store.rememberCreationReceipt(created.owner, "fixture-job", receipt.toString())
            val answer = if (input.has("answer")) {
                val value = input.getJSONObject("answer")
                require(value.keys().asSequence().toSet().all { it in setOf("option_id", "text") })
                fun optional(key: String): String? = if (!value.has(key)) null
                    else value.get(key) as? String ?: error("Synthetic answer field must be a string")
                AgentRequestAnswer(optional("option_id"), optional("text"))
            } else null
            val token = requireNotNull(store.responseToken(created.id))
            val response = input.getString("response")
            val statusWire = JSONObject().put("op", "status").put("request_id", created.id)
            val cancelWire = JSONObject().put("op", "cancel").put("request_id", created.id)
            val status = AgentRequestCommand.parse(statusWire) as AgentRequestCommand.Status
            val cancel = AgentRequestCommand.parse(cancelWire) as AgentRequestCommand.Cancel
            if (input.optBoolean("cancel_first", false)) store.cancel(created.owner, cancel.id)
            val committed = store.respond(created.owner, created.id, token, response, answer)
            val observed = store.get(created.owner, status.id).result(status.op)
            val afterCancel = store.cancel(created.owner, cancel.id).result(cancel.op)
            println(JSONObject().put("request", wire).put("show", receipt).put("committed", committed)
                .put("status_request", statusWire).put("status", observed)
                .put("cancel_request", cancelWire).put("cancel", afterCancel)
                .put("show_replay", JSONObject(requireNotNull(store.creationReceipt(created.owner, "fixture-job", show.spec)))))
        }
    }
}
