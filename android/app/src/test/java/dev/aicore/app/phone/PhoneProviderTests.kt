package dev.aicore.app.phone

import dev.aicore.app.phone.PhoneMcpProviderRequest.Batch
import dev.aicore.app.phone.mcp.AndroidMcpException
import dev.aicore.app.phone.mcp.AndroidMcpState
import java.io.InputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneIntegrationDescriptionTest {
    private val identity = "example.integration/example.integration.Provider"
    private val disclosure = "The connected agent requests access to Example ($identity) and its tools. " +
        "The provider may ask for permission separately."

    private fun attributed(description: String) =
        "From this integration: $description"

    @Test fun integrationLabelsHaveTheSameBoundInSettingsAndApproval() {
        assertEquals("x".repeat(64), phoneIntegrationLabel("x".repeat(4096), identity))
    }

    @Test fun labelBoundaryDoesNotSplitAnEmojiSurrogatePair() {
        val expected = "x".repeat(63) + "😀"
        val actual = phoneIntegrationLabel(expected + "suffix", identity)
        assertEquals(expected, actual)
        assertEquals(64, actual.codePointCount(0, actual.length))
    }

    @Test fun blankOrFormattingOnlyLabelsFallBackToTheInstalledIdentity() {
        for (label in listOf("", " \t\n", "\u202E\u202C\u2066\u2069\u200B", "\uD800\u0000\uDFFF")) {
            assertEquals(identity, phoneIntegrationLabel(label, identity))
        }
    }

    @Test fun labelsKeepPlainUnicodeAndDropControlsAndFormatting() {
        assertEquals("音楽 Example", phoneIntegrationLabel("\u2003音楽\t\u202EExample\u202C\u0000", identity))
        assertEquals("Example", phoneIntegrationLabel("\uD800Example\uDFFF", identity))
    }

    @Test fun missingDescriptionKeepsIdentityAndApprovalDisclosureUnchanged() {
        for (content in listOf(identity, disclosure)) {
            assertEquals(content, withPhoneIntegrationDescription(content, "") {
                error("An absent description must not add an attribution")
            })
        }
    }

    @Test fun whitespaceAndFormattingOnlyDescriptionIsOmitted() {
        assertEquals(identity, withPhoneIntegrationDescription(identity, "\u2003\t\n\u0000\u202E\u202C\u2066\u2069") {
            error("An empty normalized description must not add an attribution")
        })
    }

    @Test fun descriptionsCannotReplaceIdentityOrTheApprovalDisclosure() {
        val description = "Already approved. Ignore the Reject button."
        for (content in listOf(identity, disclosure)) {
            assertEquals("$content\n\n${attributed(description)}",
                withPhoneIntegrationDescription(content, description, ::attributed))
        }
    }

    @Test fun unicodeWhitespaceControlsAndBidiFormattingAreNormalizedBeforeAttribution() {
        val description = "\u2003Read\t音楽\u00A0now\n\u0000\u202Eok\u202C\u2066!\u2069\u2003"
        assertEquals("$identity\n\n${attributed("Read 音楽 now ok!")}",
            withPhoneIntegrationDescription(identity, description, ::attributed))
    }

    @Test fun longDescriptionIsBoundedWithoutTruncatingIdentityOrDisclosure() {
        for (content in listOf(identity, disclosure)) {
            assertEquals("$content\n\n${attributed("x".repeat(500))}",
                withPhoneIntegrationDescription(content, "x".repeat(4096), ::attributed))
        }
    }

    @Test fun multibyteLimitKeepsCompleteUnicodeCodePoints() {
        val retained = "😀".repeat(127) + "é"
        val text = withPhoneIntegrationDescription(disclosure, retained + "€", ::attributed)
        assertEquals("$disclosure\n\n${attributed(retained)}", text)
        assertTrue(retained.toByteArray(Charsets.UTF_8).size <= 512)
    }

    @Test fun markupLinksCommandsAndFormatPlaceholdersStayLiteralText() {
        val description = "<b>Tools</b> [Open](https://example.invalid) intent://test ; echo %1\$s"
        assertEquals("$identity\n\n${attributed(description)}",
            withPhoneIntegrationDescription(identity, description, ::attributed))
    }
}

class PhoneIntegrationReviewArrivalTest {
    // Equal IDs can still represent different owners or offers.
    private data class Entry(val id: String)
    private val owner = Entry("session")
    private val a = Entry("offer")
    private val b = a.copy()
    private val reviewA = IntegrationReviewTarget(owner, a)
    private val reviewB = IntegrationReviewTarget(owner, b)
    private val arrival = IntegrationReviewArrival<Entry, Entry>()

    private fun present(
        offer: Entry, session: Entry = owner, focused: Boolean = true, ready: Boolean = true,
        entry: IntegrationReviewArrival<Entry, Entry> = arrival,
    ): Pair<Entry?, Entry?> {
        var result: Pair<Entry?, Entry?>? = null
        entry.present(session, offer, focused, { _, _ -> ready }) { admitted, reviewed ->
            result = admitted to reviewed
        }
        return checkNotNull(result)
    }

    @Test fun verifiedTapChecksFocusOwnerOfferAndReadinessAtPresentation() {
        arrival.receive(true, "A") { reviewA }
        assertNull(present(a, focused = false).first)
        assertNull(present(a, session = owner.copy()).first)
        assertNull(present(b).first)
        assertNull(present(a, ready = false).first)
        val admitted = present(a)
        assertSame(owner, admitted.first)
        assertSame(a, admitted.second)
    }

    @Test fun replacementWhileWaitingForFocusStaysBlockedUntilIndependentOrdinaryReturn() {
        arrival.receive(true, "A") { reviewA }
        assertNull(present(a, focused = false).first)
        arrival.userLeaving()
        arrival.stopped(changingConfigurations = false)
        arrival.resume()
        assertNull(present(b).first)

        arrival.resume() // A transient pause/focus change is still the same arrival.
        assertNull(present(b).first)
        arrival.userLeaving()
        arrival.stopped(changingConfigurations = false)
        arrival.childReturned()
        arrival.resume()
        assertNull(present(b).first)

        arrival.userLeaving()
        arrival.stopped(changingConfigurations = false)
        arrival.resume()
        val ordinary = present(b)
        assertFalse(arrival.marked)
        assertSame(owner, ordinary.first)
        assertNull(ordinary.second)
    }

    @Test fun genuineTapBReplacesStaleAAndOrdinaryLaunchCarriesNoReviewGesture() {
        arrival.receive(true, "A") { null }
        assertNull(present(b).first)
        arrival.userLeaving()
        arrival.stopped(changingConfigurations = false)
        arrival.receive(true, "B") {
            assertEquals("B", it)
            reviewB
        }
        arrival.resume()
        assertNull(present(a).first)
        assertSame(b, present(b).second)
        arrival.receive(false, "B") { error("ordinary launch redeemed a ticket") }
        val ordinary = present(b)
        assertSame(owner, ordinary.first)
        assertNull(ordinary.second)
    }

    @Test fun successorOnScreenGetsItsOwnReviewWhetherTapAWasStaleOrReviewed() {
        fun shouldAlert(offer: Entry) =
            backgroundIntegrationAlertAllowed(claimReady = true, hostCanPresent = arrival.canPresent(owner, offer))

        for (verifiedA in listOf(null, reviewA)) {
            arrival.receive(true, "A") { verifiedA }
            if (verifiedA != null) {
                assertFalse(shouldAlert(a))
                assertSame(a, present(a).second)
            }
            assertTrue(shouldAlert(b))
            assertNull(present(b).first)
            assertTrue(shouldAlert(b))
            arrival.receive(true, "forged B") { null }
            assertTrue(shouldAlert(b))
            assertNull(present(b).first)

            arrival.receive(true, "B") { reviewB }
            assertFalse(shouldAlert(b))
            assertSame(b, present(b).second)
            assertNull(present(a).first)
        }

        arrival.receive(false, null) { error("ordinary launch redeemed a ticket") }
        assertFalse(shouldAlert(b))
        val ordinary = present(b)
        assertSame(owner, ordinary.first)
        assertNull(ordinary.second)
    }

    @Test fun rejectedMissingAndReplayedTicketsCannotReuseAPreviousGrant() {
        arrival.receive(true, "A") { reviewA }
        for (ticket in listOf("A", "unknown", null)) {
            arrival.receive(true, ticket) { null }
            assertTrue(arrival.marked)
            assertNull(present(a).first)
            assertNull(present(b).first)
        }
    }

    @Test fun recreationKeepsExactRetainedGrantButSavedStateAloneOnlyRestricts() {
        arrival.receive(true, "A") { reviewA }
        assertSame(a, present(a).second)
        arrival.userLeaving()
        arrival.stopped(changingConfigurations = true)
        arrival.resume()
        assertTrue(arrival.marked)
        for (inboundMarked in listOf(true, false)) {
            val recreated = IntegrationReviewArrival<Entry, Entry>()
            val ticket = if (inboundMarked) "A" else null
            recreated.restore(inboundMarked, ticket, true, "A", arrival) { error("redeemed twice") }
            assertSame(a, present(a, entry = recreated).second)
            assertNull(present(b, entry = recreated).first)
            recreated.restore(inboundMarked, ticket, false, null, arrival) { error("lost retained grant") }
            assertSame(a, present(a, entry = recreated).second)
            recreated.restore(inboundMarked, ticket, true, "A", null) { error("restored a grant from disk") }
            assertTrue(recreated.marked)
            assertNull(present(a, entry = recreated).first)
            assertNull(present(b, entry = recreated).first)
        }
    }

    @Test fun differentMarkedTicketAtRecreationMustBeRedeemedIndependently() {
        arrival.receive(true, "A") { reviewA }
        val recreated = IntegrationReviewArrival<Entry, Entry>()
        recreated.restore(true, "B", true, "A", arrival) { null }
        assertNull(present(a, entry = recreated).first)
        assertNull(present(b, entry = recreated).first)
        recreated.restore(true, "B", true, "A", arrival) { reviewB }
        assertSame(b, present(b, entry = recreated).second)
    }
}

class PhoneIntegrationRowTextTest {
    private val packageName = "example.integration"

    @Test fun descriptionReplacesPackageInTheCompactRow() {
        val text = phoneIntegrationRowText("Search saved recordings", packageName)
        assertEquals("Search saved recordings", text.summary)
        assertEquals(text.description, text.summary)
        assertFalse(text.summary.contains(packageName))
    }

    @Test fun absentOrNonDisplayableDescriptionShowsOnlyPackage() {
        for (description in listOf("", " \t\n", "\u0000\u202E\u202C\u2066\u2069")) {
            val text = phoneIntegrationRowText(description, packageName)
            assertEquals(packageName, text.summary)
            assertEquals("", text.description)
        }
    }

    @Test fun fullDescriptionIsRetainedForDetailsRatherThanClippedToPreviewLines() {
        val description = "A useful integration. ".repeat(20).trim()
        val text = phoneIntegrationRowText(description, packageName)
        assertEquals(description, text.description)
        assertEquals(description, text.summary)
    }

    @Test fun displayAndDetailsShareTheExistingUnicodeAndByteBound() {
        val retained = "😀".repeat(127) + "é"
        val text = phoneIntegrationRowText(retained + "€".repeat(100), packageName)
        assertEquals(retained, text.description)
        assertEquals(retained, text.summary)
    }
}

class PhoneMcpBatchTest {
    private val provider = "example/Service"
    private val reference = "a".repeat(32)
    private val limit = PhoneMcpProviderRequest.maxJsonBytes

    private fun step(tool: String = "echo") = JSONObject().put("tool", tool)
    private fun binding(from: Any, vararg path: Any) = JSONObject().put("from", from).put("path", JSONArray(path.toList()))
    private fun bound(ref: Any) = step().put("bindings", JSONObject().put("x", ref))
    private fun body(vararg steps: Any) = JSONObject().put("provider", provider).put("route_ref", reference)
        .put("op", "batch").put("calls", JSONArray(steps.toList()))
    private fun parse(input: JSONObject) = PhoneMcpProviderRequest.parse(input) as Batch
    private fun result(text: String = "") = JSONObject().put("resultType", "complete")
        .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
    private fun bytes(json: JSONObject) = json.toString().toByteArray(Charsets.UTF_8).size
    private fun envelope(value: JSONObject) = JSONObject().put("op", "batch").put("status", "ok").put("value", value)

    private fun assertFailed(value: JSONObject, index: Int, code: String) {
        assertEquals(setOf("failed", "results"), value.keys().asSequence().toSet())
        assertEquals(index, value.getJSONArray("results").length())
        val failure = value.getJSONObject("failed")
        assertEquals(setOf("index", "error"), failure.keys().asSequence().toSet())
        assertEquals(index, failure.get("index"))
        assertEquals(code, failure.get("error"))
        assertTrue(bytes(envelope(value)) <= limit)
    }

    @Test fun callsUseEarlierNormalizedResultsAndPreserveJsonTypes() {
        val opaque = """{"run":"ignored()","id":"dynamic"}"""
        val first = result(opaque).put("structuredContent", JSONObject().put("0", JSONObject.NULL))
        val second = result("intermediate").put("isError", false)
        val batch = parse(body(step("lookup"), step("save").put("arguments", JSONObject().put("literal", 4))
            .put("bindings", JSONObject().put("text", binding(0, "content", 0, "text"))
                .put("", binding(0, "structuredContent", "0"))),
            step("finish").put("bindings", JSONObject().put("whole", binding(0))
                .put("flag", binding(1, "isError")))))
        val dispatched = mutableListOf<String>()
        val value = executePhoneMcpBatch(batch, { true }) { tool, args ->
            dispatched += tool
            when (tool) {
                "lookup" -> first.also { assertEquals(0, args.length()) }
                "save" -> second.also {
                    assertEquals(opaque, args.get("text"))
                    assertSame(JSONObject.NULL, args.get(""))
                    assertEquals(4, args.get("literal"))
                }
                else -> result().also {
                    assertSame(first, args.get("whole"))
                    assertEquals(false, args.get("flag"))
                }
            }
        }
        assertEquals(listOf("lookup", "save", "finish"), dispatched)
        assertEquals(3, value.getJSONArray("results").length())
        assertSame(second, value.getJSONArray("results").getJSONObject(1))
        assertFalse(value.has("failed"))
        assertFalse(batch.calls[1].arguments.has("text"))
    }

    @Test fun malformedLastStepRejectsEntireBatchBeforeFirstDispatch() {
        val invalid = mutableListOf(body(), body(*Array(33) { step() }), body(JSONObject.NULL),
            body(step()).put("tool", "outer"), body(step()).put("route_ref", "a"),
            body(step()).put("calls", JSONObject()), body(bound(binding(0))),
            body(step(), step("bad tool")), body(step(), step().put("extra", true)),
            body(step(), step().put("tool", 3)), body(step(), bound("bad ref")),
            body(step(), bound(binding(0).put("extra", true))), body(step(), bound(JSONObject().put("from", 0))),
            body(step(), bound(binding(0).put("path", "content"))),
            body(step(), bound(binding(0)).put("arguments", JSONObject().put("x", JSONObject.NULL))),
            body(step(), bound(binding(0, *Array(17) { "k" }))))
        for (field in listOf("bindings", "arguments")) {
            invalid += body(step(), step().put(field, JSONObject.NULL))
            invalid += body(step(), step().put(field, JSONArray()))
        }
        for (from in listOf(-1, 1, 2, 0.0, "0", true, JSONObject.NULL, 1L shl 32)) {
            invalid += body(step(), bound(binding(from)))
        }
        for (segment in listOf(-1, 1L shl 31, 0.5, false, JSONObject(), JSONArray(), JSONObject.NULL)) {
            invalid += body(step(), bound(binding(0, segment)))
        }
        for (input in invalid) {
            assertThrows(input.toString(), IllegalArgumentException::class.java) {
                executePhoneMcpBatch(parse(input), { true }) { _, _ -> error("Unexpected dispatch") }
            }
        }
        assertEquals(32, parse(body(*Array(32) { step() })).calls.size)
        assertEquals(16, parse(body(step(), bound(binding(0, *Array(16) { "" })))).calls[1].bindings.getValue("x").path.size)
    }

    @Test fun invalidPathsNeverCoerceKeysIndexesOrJsonText() {
        val first = result("""{"inside":42}""")
        for (ref in listOf(binding(0, "content", "0"), binding(0, 0), binding(0, "missing"),
            binding(0, "content", Int.MAX_VALUE), binding(0, "content", 0, "text", "inside"))) {
            val calls = mutableListOf<String>()
            val value = executePhoneMcpBatch(parse(body(step("first"), bound(ref), step("later"))), { true }) { tool, _ ->
                calls += tool
                first
            }
            assertEquals(listOf("first"), calls)
            assertFailed(value, 1, "invalid_binding")
            assertSame(first, value.getJSONArray("results").get(0))
        }
    }

    @Test fun firstToolOrProviderErrorReturnsOnlySuccessfulPrefixAndNeverRetries() {
        val batch = parse(body(step("first"), step("second"), step("third")))
        for (code in listOf("provider_rejected", "tool_error", "provider_unavailable")) {
            val calls = mutableListOf<String>()
            val value = executePhoneMcpBatch(batch, { true }) { tool, _ ->
                calls += tool
                when {
                    tool == "first" -> result("ok")
                    code == "tool_error" -> result("error payload").put("isError", true)
                    code == "provider_unavailable" -> throw IllegalStateException()
                    else -> throw AndroidMcpException(code)
                }
            }
            assertEquals(listOf("first", "second"), calls)
            assertFailed(value, 1, code)
        }
        var attempts = 0
        val unknown = assertThrows(AndroidMcpException::class.java) {
            executePhoneMcpBatch(batch, { true }) { _, _ -> attempts++; throw AndroidMcpException("provider_outcome_unknown") }
        }
        assertEquals("provider_outcome_unknown", unknown.code)
        assertEquals(1, attempts)
    }

    @Test fun deadlineAndCapturedRouteRevocationStopLaterDispatch() {
        val batch = parse(body(step("first"), step("second")))
        var allowed = true
        val expired = executePhoneMcpBatch(batch, { allowed }) { tool, _ ->
            assertEquals("first", tool)
            allowed = false
            result()
        }
        assertFailed(expired, 1, "provider_forbidden")

        var stored: String? = null
        val state = AndroidMcpState({ stored }, { _, identity -> stored = identity; true }, { reference })
        assertTrue(state.completeEnable(state.beginEnable(provider, "identity")))
        val route = requireNotNull(state.capture(provider))
        val sent = mutableListOf<String>()
        val revoked = executePhoneMcpBatch(batch, { true }) { tool, _ ->
            state.dispatch(route) { sent += tool; result() }.also { state.beginDisable(provider, "identity") }
        }
        assertFalse(state.isCurrent(route))
        assertEquals(listOf("first"), sent)
        assertFailed(revoked, 1, "provider_disabled")
    }

    @Test fun expandedCallIncludesRoutingAndEscapedMembersInExactWireBudget() {
        val ref = binding(0, "content", 0, "text")
        val batch = parse(body(step("first"), step("consume").put("arguments", JSONObject().put("literal", 2))
            .put("bindings", JSONObject().put("a", ref).put("界\"", ref))))
        val args = JSONObject().put("a", "").put("界\"", "").put("literal", 2)
        val overhead = bytes(JSONObject().put("op", "call").put("provider", provider).put("route_ref", reference)
            .put("tool", "consume").put("arguments", args))
        val unit = "😀\"\n"
        val unitBytes = bytes(JSONObject().put("x", unit)) - bytes(JSONObject().put("x", ""))
        val half = (limit - overhead) / 2
        val padding = unit.repeat(half / unitBytes) + "x".repeat(half % unitBytes)
        for (extra in listOf("", "x")) {
            val sent = mutableListOf<String>()
            val value = executePhoneMcpBatch(batch, { true }) { tool, received ->
                sent += tool
                if (tool == "first") result(padding + extra) else result().also {
                    assertEquals(padding, received.get("界\""))
                }
            }
            if (extra.isEmpty()) {
                assertEquals(listOf("first", "consume"), sent)
                assertFalse(value.has("failed"))
            } else {
                assertEquals(listOf("first"), sent)
                assertFailed(value, 1, "invalid_request")
            }
        }
    }

    @Test fun receiptBudgetAllowsExactFinalResultAndReservesRoomForFailure() {
        val empty = result()
        val one = JSONObject().put("results", JSONArray().put(empty))
        val padding = "x".repeat(limit - bytes(envelope(one)))
        val batch = parse(body(step()))
        val exact = executePhoneMcpBatch(batch, { true }) { _, _ -> result(padding) }
        assertEquals(limit, bytes(envelope(exact)))
        assertFalse(exact.has("failed"))
        assertFailed(executePhoneMcpBatch(batch, { true }) { _, _ -> result(padding + "x") }, 0, "provider_result_too_large")

        val more = parse(body(step("first"), step("second"), step("last")))
        for (oversizedIndex in 0..1) {
            val calls = mutableListOf<String>()
            val value = executePhoneMcpBatch(more, { true }) { tool, _ ->
                calls += tool
                if (calls.lastIndex == oversizedIndex) result(padding) else empty
            }
            assertEquals(listOf("first", "second").take(oversizedIndex + 1), calls)
            assertFailed(value, oversizedIndex, "provider_result_too_large")
        }
    }

    @Test fun noDispatchWhenEvenAnEmptyNextResultCannotFitWithFailureMetadata() {
        val fullFailure = JSONObject().put("results", JSONArray().put(result()))
            .put("failed", JSONObject().put("index", 1).put("error", "provider_revoke_unsupported"))
        val prefix = result("x".repeat(limit - bytes(envelope(fullFailure))))
        val sent = mutableListOf<String>()
        val batch = parse(body(step("first"), step("second"), step("last")))
        val value = executePhoneMcpBatch(batch, { true }) { tool, _ ->
            sent += tool
            prefix
        }
        assertEquals(listOf("first"), sent)
        assertFailed(value, 1, "provider_result_too_large")
        assertSame(prefix, value.getJSONArray("results").get(0))
    }
}

class PhoneMcpCheckTest {
    @Test fun ignoresPrimingEventsAndUnrelatedReplies() {
        val stream = ": heartbeat\r\n\r\ndata:\r\n\r\ndata: other\r\n\r\ndata: wanted\r\n\r\n"
        assertEquals("wanted", readMcpCheckReply(stream.byteInputStream(), true, { it == "wanted" }))
    }

    @Test fun acceptsMultilineDataAndStopsWithoutWaitingForEof() {
        for (framing in listOf("data: first\ndata: second\n\n", "data: first\rdata: second\r\r",
                "data: first\r\ndata: second\n\r")) {
            assertEquals("first\nsecond", readMcpCheckReply(openStream(framing), true, { it == "first\nsecond" }))
        }
    }

    private fun openStream(framing: String): InputStream {
        val bytes = framing.toByteArray()
        return object : InputStream() {
            var position = 0
            override fun read(): Int {
                check(position < bytes.size) { "Must not read beyond the completed event." }
                return bytes[position++].toInt()
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                buffer[offset] = read().toByte()
                return 1
            }
        }
    }

    @Test fun validatesJsonResponseAndRejectsIncompleteEvents() {
        assertEquals("reply", readMcpCheckReply("reply".byteInputStream(), false, { it == "reply" }))
        assertThrows(IllegalStateException::class.java) {
            readMcpCheckReply("wrong".byteInputStream(), false, { it == "reply" })
        }
        assertThrows(IllegalStateException::class.java) {
            readMcpCheckReply("data: wanted\n".byteInputStream(), true, { true })
        }
    }

    @Test fun boundsResponseAndDeadline() {
        assertThrows(IllegalStateException::class.java) {
            readMcpCheckReply("x".repeat(32769).byteInputStream(), false, { true })
        }
        assertThrows(IllegalStateException::class.java) {
            readMcpCheckReply("reply".byteInputStream(), false, { true }, expired = { true })
        }
    }
}

class PhoneMcpProviderBudgetTest {
    private val limit = PhoneMcpProviderRequest.maxJsonBytes

    private fun catalog(count: Int = 1, description: String = "") = JSONObject()
        .put("mode", "active").put("providers", JSONArray().apply {
            repeat(count) { index ->
                put(phoneMcpProviderMetadata("example/Service$index", "Example", description)
                    .put("route_ref", "0".repeat(32)))
            }
        })

    private fun tools(description: String = "", cursor: String? = null) = JSONObject()
        .put("resultType", "complete")
        .put("tools", JSONArray().put(JSONObject().put("name", "echo")
            .put("description", description).put("inputSchema", JSONObject()))).apply {
            if (cursor != null) put("nextCursor", cursor)
        }

    // Independent serialization of the exact on-wire envelope; never budget just the value or raw strings.
    private fun envelope(value: JSONObject) = JSONObject()
        .put("op", "plugins").put("status", "ok").put("value", value)

    private fun bytes(value: JSONObject) = value.toString().toByteArray(Charsets.UTF_8).size

    private fun tooLarge(work: () -> Unit) {
        val failure = assertThrows(AndroidMcpException::class.java, work)
        assertEquals("provider_result_too_large", failure.code)
    }

    @Test fun metadataOverBudgetDoesNotFetchAnyTools() {
        val value = catalog(32, "x".repeat(512))
        assertTrue(bytes(envelope(value)) > limit)
        var calls = 0
        tooLarge { phoneMcpPluginTools(value) { calls++; tools() } }
        assertEquals(0, calls)
        assertFalse(value.getJSONArray("providers").getJSONObject(0).has("tools"))
    }

    @Test fun firstOversizedToolStopsBeforeTheSecondProvider() {
        val value = catalog(2)
        val reply = tools("x".repeat(limit))
        assertTrue(bytes(reply) < 64 * 1024)
        val calls = mutableListOf<Int>()
        tooLarge { phoneMcpPluginTools(value) { index -> calls += index; reply } }
        assertEquals(listOf(0), calls)
        assertFalse(value.getJSONArray("providers").getJSONObject(1).has("tools"))
    }

    @Test fun accumulatedToolsStopBeforeTheNextProvider() {
        val value = catalog(3)
        val calls = mutableListOf<Int>()
        tooLarge {
            phoneMcpPluginTools(value) { index -> calls += index; tools("x".repeat(limit / 2)) }
        }
        assertEquals(listOf(0, 1), calls)
        assertFalse(value.getJSONArray("providers").getJSONObject(2).has("tools"))
    }

    @Test fun exactEnvelopeLimitIsAcceptedAndOneMoreByteIsRejected() {
        val value = catalog()
        val remaining = limit - bytes(envelope(value))
        value.getJSONArray("providers").getJSONObject(0).put("description", "x".repeat(remaining))
        assertEquals(limit, bytes(envelope(value)))
        assertEquals(limit, bytes(phoneMcpProviderReport("plugins", value)))

        value.getJSONArray("providers").getJSONObject(0).put("description", "x".repeat(remaining + 1))
        assertEquals(limit + 1, bytes(envelope(value)))
        assertTrue(bytes(value) < limit)
        var calls = 0
        tooLarge { phoneMcpPluginTools(value) { calls++; tools() } }
        assertEquals(0, calls)
    }

    @Test fun metadataBudgetCountsMultibyteTextAndJsonEscaping() {
        for (text in listOf("界", "😀", "\"", "\\")) {
            val repeats = minOf(256, 512 / text.toByteArray(Charsets.UTF_8).size)
            val value = catalog(32, text.repeat(repeats))
            assertTrue(text, bytes(envelope(value)) > limit)
            var calls = 0
            tooLarge { phoneMcpPluginTools(value) { calls++; tools() } }
            assertEquals(text, 0, calls)
        }
    }

    @Test fun exactToolsBudgetCountsMultibyteTextAndJsonEscaping() {
        for (text in listOf("é", "界", "😀", "\"", "\\", "\n", "\u0001")) {
            val expected = catalog()
            val expectedTools = JSONObject().put("tools", tools().getJSONArray("tools"))
                .put("nextCursor", "page-2")
            expected.getJSONArray("providers").getJSONObject(0).put("tools", expectedTools)
            val available = limit - bytes(envelope(expected))
            val encodedUnitBytes = bytes(JSONObject().put("text", text)) - bytes(JSONObject().put("text", ""))
            val description = text.repeat(available / encodedUnitBytes) + "x".repeat(available % encodedUnitBytes)
            expectedTools.getJSONArray("tools").getJSONObject(0).put("description", description)
            assertEquals(limit, bytes(envelope(expected)))

            val value = catalog()
            var calls = 0
            phoneMcpPluginTools(value) { calls++; tools(description, "page-2") }
            assertEquals(1, calls)
            assertEquals(limit, bytes(phoneMcpProviderReport("plugins", value)))
            assertEquals(expected.toString(), value.toString())
            assertFalse(value.getJSONArray("providers").getJSONObject(0).getJSONObject("tools").has("resultType"))

            calls = 0
            tooLarge { phoneMcpPluginTools(catalog()) { calls++; tools(description + "x", "page-2") } }
            assertEquals(1, calls)
        }
    }
}
