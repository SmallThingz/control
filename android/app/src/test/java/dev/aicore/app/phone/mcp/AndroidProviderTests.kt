package dev.aicore.app.phone.mcp

import android.os.IBinder
import dev.aicore.app.phone.phoneIntegrationRowText
import java.lang.reflect.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidMcpBinderTest {
    private val admit: (() -> Unit) -> Unit = { send -> send() }

    @Test
    fun transportFailureAfterMutationLeavesOutcomeUnknown() {
        var mutations = 0
        val reply = CompletableFuture<String>()
        val failure = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpBinder.dispatchAndAwait(reply, admit, unknownAfterDispatch = true) {
                mutations++
                throw SecurityException()
            }
        }

        assertEquals("provider_outcome_unknown", failure.code)
        assertEquals(1, mutations)
        assertTrue(reply.isCancelled)
    }

    @Test
    fun failureBeforeDispatchLeavesProviderUnavailable() {
        var sent = false
        val reply = CompletableFuture<String>()
        val failure = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpBinder.dispatchAndAwait(reply, { throw SecurityException() }, unknownAfterDispatch = true) {
                sent = true
            }
        }

        assertEquals("provider_unavailable", failure.code)
        assertFalse(sent)
        assertTrue(reply.isCancelled)
    }

    @Test
    fun interruptedWaitAfterMutationLeavesOutcomeUnknown() {
        var mutations = 0
        val reply = CompletableFuture<String>()
        try {
            val failure = assertThrows(AndroidMcpException::class.java) {
                AndroidMcpBinder.dispatchAndAwait(reply, admit, unknownAfterDispatch = true) {
                    mutations++
                    Thread.currentThread().interrupt()
                }
            }

            assertEquals("provider_outcome_unknown", failure.code)
            assertEquals(1, mutations)
            assertTrue(Thread.currentThread().isInterrupted)
            assertTrue(reply.isCancelled)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun accessOrDiscoveryTransportFailureLeavesProviderUnavailable() {
        val reply = CompletableFuture<String>()
        val failure = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpBinder.dispatchAndAwait(reply, admit, unknownAfterDispatch = false) {
                throw SecurityException()
            }
        }

        assertEquals("provider_unavailable", failure.code)
        assertTrue(reply.isCancelled)
    }

    @Test
    fun callbackReturnsReply() {
        val reply = CompletableFuture<String>()
        val result = AndroidMcpBinder.dispatchAndAwait(reply, admit, unknownAfterDispatch = true) {
            reply.complete("reply")
        }

        assertEquals("reply", result)
    }

    @Test
    fun deathInsideAdmissionPreventsSend() {
        val service = FakeBinder()
        val lifecycle = connect(service)
        val reply = CompletableFuture<String>()
        var sent = false
        try {
            val failure = assertThrows(AndroidMcpException::class.java) {
                AndroidMcpBinder.dispatchAndAwait(reply, { send ->
                    service.die()
                    send()
                }, unknownAfterDispatch = true, lifecycle = lifecycle) {
                    sent = true
                }
            }
            assertEquals("provider_unavailable", failure.code)
            assertFalse(sent)
            assertTrue(reply.isCancelled)
        } finally {
            lifecycle.close()
        }
        assertEquals(1, service.unlinks.get())
    }

    @Test(timeout = 10_000)
    fun deathCancelsPendingRequestsAndRejectsLateCallbacks() {
        val service = FakeBinder()
        val lifecycle = connect(service)
        val sent = CountDownLatch(2)
        val mutationReply = CompletableFuture<String>()
        val readReply = CompletableFuture<String>()
        try {
            Worker {
                assertThrows(AndroidMcpException::class.java) {
                    AndroidMcpBinder.dispatchAndAwait(mutationReply, admit, true, lifecycle) {
                        sent.countDown()
                    }
                }
            }.use { mutation ->
                Worker {
                    assertThrows(AndroidMcpException::class.java) {
                        AndroidMcpBinder.dispatchAndAwait(readReply, admit, false, lifecycle) {
                            sent.countDown()
                        }
                    }
                }.use { read ->
                    awaitLatch(sent)
                    service.die()
                    assertEquals("provider_outcome_unknown", mutation.await().code)
                    assertEquals("provider_unavailable", read.await().code)
                    assertTrue(mutationReply.isCancelled)
                    assertTrue(readReply.isCancelled)
                    assertFalse(lifecycle.complete(mutationReply, "late mutation"))
                    assertFalse(lifecycle.complete(readReply, "late read"))
                }
            }
        } finally {
            lifecycle.close()
        }
        assertEquals(1, service.unlinks.get())
    }

    @Test
    fun deathAfterCallbackBeforeReturnRejectsReply() {
        for (mutation in listOf(false, true)) {
            val service = FakeBinder()
            val lifecycle = connect(service)
            val reply = CompletableFuture<String>()
            try {
                val failure = assertThrows(AndroidMcpException::class.java) {
                    AndroidMcpBinder.dispatchAndAwait(reply, admit, mutation, lifecycle) {
                        assertTrue(lifecycle.complete(reply, "success"))
                        service.die()
                    }
                }
                assertEquals(failureCode(mutation), failure.code)
                assertFalse(lifecycle.complete(reply, "late"))
            } finally {
                lifecycle.close()
            }
            assertEquals(1, service.unlinks.get())
        }
    }

    @Test
    fun finishAfterDeathRemembersEarlierMutationAcrossSuccessfulReads() {
        for (mutation in listOf(false, true)) {
            val service = FakeBinder()
            val lifecycle = connect(service)
            try {
                for (unknownAfterDispatch in listOf(mutation, false)) {
                    val reply = CompletableFuture<String>()
                    assertEquals("success", AndroidMcpBinder.dispatchAndAwait(
                        reply, admit, unknownAfterDispatch, lifecycle,
                    ) {
                        assertTrue(lifecycle.complete(reply, "success"))
                    })
                }
                service.die()
                val failure = assertThrows(AndroidMcpException::class.java) { lifecycle.finish() }
                assertEquals(failureCode(mutation), failure.code)
            } finally {
                lifecycle.close()
            }
            assertEquals(1, service.unlinks.get())
        }
    }

    @Test(timeout = 10_000)
    fun closeDuringLinkRegistrationUnlinksOnReturnExactlyOnce() {
        val enteredLink = CountDownLatch(1)
        val releaseLink = CountDownLatch(1)
        val service = FakeBinder {
            enteredLink.countDown()
            awaitLatch(releaseLink)
        }
        val lifecycle = AndroidMcpBinder.BindingLifecycle()
        lifecycle.connected(service.binder)
        try {
            Worker {
                assertThrows(AndroidMcpException::class.java) { lifecycle.awaitService() }
            }.use { connecting ->
                try {
                    awaitLatch(enteredLink)
                    Worker { lifecycle.close() }.use { closing -> closing.await() }
                    assertEquals(0, service.unlinks.get())
                    releaseLink.countDown()
                    assertEquals("provider_unavailable", connecting.await().code)
                    assertEquals(1, service.unlinks.get())
                    service.die()
                    lifecycle.close()
                    assertEquals(1, service.unlinks.get())
                } finally {
                    releaseLink.countDown()
                }
            }
        } finally {
            releaseLink.countDown()
            lifecycle.close()
        }
    }

    @Test
    fun successfulFinishIsTerminalAndFreshBindingIsIndependent() {
        val service = FakeBinder()
        val lifecycle = connect(service)
        val reply = CompletableFuture<String>()
        val unrelated = CompletableFuture<String>()
        try {
            assertFalse(lifecycle.complete(reply, "unregistered"))
            assertEquals("success", AndroidMcpBinder.dispatchAndAwait(reply, admit, true, lifecycle) {
                assertFalse(lifecycle.complete(unrelated, "unregistered"))
                assertTrue(lifecycle.complete(reply, "success"))
                assertFalse(lifecycle.complete(reply, "duplicate"))
            })
            lifecycle.finish()
            lifecycle.close()
            lifecycle.close()
            assertEquals(1, service.unlinks.get())
            assertFalse(lifecycle.complete(unrelated, "late"))
            assertFalse(unrelated.isDone)

            val rejected = CompletableFuture<String>()
            var sent = false
            val failure = assertThrows(AndroidMcpException::class.java) {
                AndroidMcpBinder.dispatchAndAwait(rejected, admit, true, lifecycle) { sent = true }
            }
            assertEquals("provider_unavailable", failure.code)
            assertFalse(sent)
            assertTrue(rejected.isCancelled)

            val freshService = FakeBinder()
            lifecycle.connected(freshService.binder)
            assertEquals("provider_unavailable", assertThrows(AndroidMcpException::class.java) {
                lifecycle.awaitService()
            }.code)
            assertEquals(0, freshService.links.get())
            val fresh = connect(freshService)
            try {
                val freshReply = CompletableFuture<String>()
                assertEquals("fresh", AndroidMcpBinder.dispatchAndAwait(freshReply, admit, false, fresh) {
                    service.die()
                    assertTrue(fresh.complete(freshReply, "fresh"))
                })
                fresh.finish()
            } finally {
                fresh.close()
            }
            assertEquals(1, freshService.unlinks.get())
        } finally {
            lifecycle.close()
        }
        assertEquals(1, service.unlinks.get())
    }

    private fun connect(service: FakeBinder): AndroidMcpBinder.BindingLifecycle {
        val lifecycle = AndroidMcpBinder.BindingLifecycle()
        lifecycle.connected(service.binder)
        assertSame(service.binder, lifecycle.awaitService())
        assertEquals(1, service.links.get())
        return lifecycle
    }

    private fun failureCode(mutation: Boolean) =
        if (mutation) "provider_outcome_unknown" else "provider_unavailable"

    private fun awaitLatch(latch: CountDownLatch) {
        assertTrue("Timed out waiting for lifecycle coordination", latch.await(2, TimeUnit.SECONDS))
    }

    private class Worker<T>(action: () -> T) : AutoCloseable {
        private val task = FutureTask(Callable { action() })
        private val thread = Thread(task, "AndroidMcpBinderTest-worker").apply {
            isDaemon = true
            start()
        }

        fun await(): T = task.get(2, TimeUnit.SECONDS)

        override fun close() {
            task.cancel(true)
            thread.join(2_000)
            assertFalse("Lifecycle worker did not terminate", thread.isAlive)
        }
    }

    private class FakeBinder(private val onLink: () -> Unit = {}) {
        val links = AtomicInteger()
        val unlinks = AtomicInteger()
        private val recipient = AtomicReference<IBinder.DeathRecipient>()
        val binder = Proxy.newProxyInstance(
            IBinder::class.java.classLoader,
            arrayOf(IBinder::class.java),
        ) { proxy, method, arguments ->
            when (method.name) {
                "linkToDeath" -> {
                    assertEquals(0, arguments!![1] as Int)
                    assertTrue(recipient.compareAndSet(null, arguments[0] as IBinder.DeathRecipient))
                    links.incrementAndGet()
                    onLink()
                    null
                }
                "unlinkToDeath" -> {
                    assertSame(recipient.get(), arguments!![0])
                    assertEquals(0, arguments[1] as Int)
                    unlinks.incrementAndGet()
                    true
                }
                "equals" -> proxy === arguments?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "FakeBinder"
                else -> error("Unexpected binder method: ${method.name}")
            }
        } as IBinder

        // Retain the captured recipient to model a death callback queued before unlink.
        fun die() = checkNotNull(recipient.get()).binderDied()
    }
}

/** Pure production-entry regressions: no Android/provider discovery or grants. */
class AndroidMcpDescriptionFunctionalEmptyTest {
    @Test fun formatOnlyDescriptionsAreEmpty() {
        for (value in listOf("\u200B", "\uFEFF", "\u200C\u200D", "\u061C\u200E\u200F",
            "\u2060\u00AD", "\uD834\uDD73", "\uDB40\uDC01\uDB40\uDC20\uDB40\uDC7F")) {
            assertEquals("All-format metadata must be empty", "", normalizeAndroidMcpDescription(value))
        }
    }

    @Test fun whitespaceAndDroppedControlsDoNotMakeFormatsMeaningful() {
        assertEquals("", normalizeAndroidMcpDescription(" \t\u200B\u00A0\uFEFF\u3000\u200D\n"))
        assertEquals("", normalizeAndroidMcpDescription("\u202E\u200B\u0000\u2066\uFEFF\u2069"))
    }

    @Test fun meaningfulUnicodeKeepsItsFormattingSequences() {
        for (value in listOf(
            "👩\u200D💻", "👨\u200D👩\u200D👧\u200D👦", // Emoji ZWJ sequences.
            "می\u200Cروم", "क्\u200Dष", // Persian ZWNJ and Devanagari ZWJ.
            "\u061Cالعربية", "\u200Fשלום\u200E", "left\u2060right",
            "\uFEFFtext\u200B", "e\u0301", "🏴\uDB40\uDC67\uDB40\uDC62\uDB40\uDC7F",
        )) {
            assertEquals(value, normalizeAndroidMcpDescription(value))
        }
        assertEquals("\u200B text \uFEFF", normalizeAndroidMcpDescription("\u200B\ttext\n\uFEFF"))
    }

    @Test fun onlyRetainedContentCanMakeADescriptionMeaningful() {
        // 171 three-byte formats exhaust the byte ceiling before the visible suffix.
        assertEquals("", normalizeAndroidMcpDescription("\u200B".repeat(171) + "visible beyond budget"))
        // The visible suffix is outside the existing bounded input prefix.
        assertEquals("", normalizeAndroidMcpDescription("\u0000".repeat(4095) + "\u200Bvisible"))
        assertEquals("", normalizeAndroidMcpDescription("\u0000".repeat(4096) + "visible"))
    }

    @Test fun meaningfulFormattingStillUsesExistingByteAndCharacterBudgets() {
        val atByteLimit = "\u200B".repeat(170) + "ab"
        assertEquals(512, atByteLimit.toByteArray(Charsets.UTF_8).size)
        assertEquals(atByteLimit, normalizeAndroidMcpDescription(atByteLimit + "tail"))
        val atCharacterLimit = "x".repeat(499) + "\u200D"
        assertEquals(500, atCharacterLimit.codePointCount(0, atCharacterLimit.length))
        assertEquals(atCharacterLimit, normalizeAndroidMcpDescription(atCharacterLimit + "tail"))
        assertTrue(atCharacterLimit.toByteArray(Charsets.UTF_8).size <= 512)
    }

    @Test fun formatOnlyDescriptionFallsBackThroughActualRowText() {
        for (description in listOf("\u200B", "\uFEFF", " \u200D\u200C\u00A0")) {
            val row = phoneIntegrationRowText(description, "example.synthetic.integration")
            assertEquals("example.synthetic.integration", row.summary)
            assertEquals("", row.description)
        }
        val meaningful = "👩\u200D💻 tools"
        val row = phoneIntegrationRowText(meaningful, "example.synthetic.integration")
        assertEquals(meaningful, row.summary)
        assertEquals(meaningful, row.description)
    }

    @Test fun normalizedMixedFormattingIsStable() {
        for (raw in listOf("\u200B", " \uFEFF\t", "\u200B useful\ntext \u200D",
            "👩\u200D💻 ".repeat(100), "می\u200Cروم ".repeat(100))) {
            val normalized = normalizeAndroidMcpDescription(raw)
            assertEquals(normalized, normalizeAndroidMcpDescription(normalized))
            assertTrue(normalized.codePointCount(0, normalized.length) <= 500)
            assertTrue(normalized.toByteArray(Charsets.UTF_8).size <= 512)
        }
    }
}

class AndroidMcpDescriptionTest {
    @Test fun absentOrWhitespaceOnlyDescriptionIsEmpty() {
        assertEquals("", normalizeAndroidMcpDescription(""))
        assertEquals("", normalizeAndroidMcpDescription(" \t\n\r\u0085\u00a0\u2007\u202f\u3000"))
    }

    @Test fun collapsesAllUnicodeWhitespaceToAsciiSpaces() {
        val whitespace = listOf(
            0x09, 0x0a, 0x0b, 0x0c, 0x0d, 0x20, 0x85, 0xa0, 0x1680,
            0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006,
            0x2007, 0x2008, 0x2009, 0x200a, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000,
        ).map { it.toChar() }.joinToString("")
        assertEquals("first second", normalizeAndroidMcpDescription("${whitespace}first${whitespace}second$whitespace"))
    }

    @Test fun removesNonWhitespaceIsoControls() {
        val controls = ((0..0x1f) + (0x7f..0x9f)).filter { it !in 0x09..0x0d && it != 0x85 }
            .map { it.toChar() }.joinToString("")
        assertEquals("firstsecond", normalizeAndroidMcpDescription("first${controls}second"))
    }

    @Test fun removesBidiFormattingWithoutRemovingVisibleText() {
        val bidi = ((0x202a..0x202e) + (0x2066..0x2069)).map { it.toChar() }.joinToString("")
        assertEquals("firstשלום second", normalizeAndroidMcpDescription("${bidi}first${bidi}שלום $bidi second$bidi"))
        assertEquals("", normalizeAndroidMcpDescription(bidi))
    }

    @Test fun leavesLinksMarkupAndCommandLikeTextAsLiteralText() {
        val literal = "[Tools](https://example.invalid) <b>hello</b> ; run --tool"
        assertEquals(literal, normalizeAndroidMcpDescription(literal))
    }

    @Test fun preservesVisibleUnicodeWithoutChangingNormalization() {
        val value = "Café e\u0301 東京 שלום 😀"
        assertEquals(value, normalizeAndroidMcpDescription(value))
    }

    @Test fun truncatesLongAsciiDescriptionAt500Characters() {
        for (length in listOf(499, 500, 501, 512, 100_000)) {
            assertEquals("x".repeat(minOf(length, 500)), normalizeAndroidMcpDescription("x".repeat(length)))
        }
    }

    @Test fun truncatesMultibyteTextOnlyAtFullCodePoints() {
        for (point in listOf("é", "€", "😀")) {
            val size = point.toByteArray(Charsets.UTF_8).size
            val expected = point.repeat(512 / size)
            assertEquals(expected, normalizeAndroidMcpDescription(point.repeat(600)))
            for (remaining in 0..size) {
                val prefix = "é".repeat((512 - remaining) / 2) + "x".repeat((512 - remaining) % 2)
                assertEquals(
                    prefix + if (remaining == size) point else "",
                    normalizeAndroidMcpDescription(prefix + point + "tail"),
                )
            }
        }
    }

    @Test fun doesNotSkipAnOversizedCodePointToAppendLaterText() {
        val prefix = "é".repeat(255) + "x"
        assertEquals(prefix, normalizeAndroidMcpDescription(prefix + "😀a"))
    }

    @Test fun normalizationPrecedesTheByteBudget() {
        val value = "\u2066\u0000\u3000".repeat(600) + "x".repeat(500)
        assertEquals("x".repeat(500), normalizeAndroidMcpDescription(value))
    }

    @Test fun trimsTrailingSpaceAfterTruncation() {
        val prefix = "é".repeat(255)
        assertEquals(prefix, normalizeAndroidMcpDescription(prefix + "\u3000😀"))
        assertEquals(prefix + " y", normalizeAndroidMcpDescription(prefix + "\u3000y"))
    }

    @Test fun discardsUnpairedSurrogatesAndPreservesPairs() {
        assertEquals("a😀b", normalizeAndroidMcpDescription("\ud800a😀b\udc00"))
    }


    @Test fun characterBudgetCountsSupplementaryPointsAndCollapsedSeparators() {
        val boundary = "x".repeat(496) + "😀".repeat(4)
        assertEquals(boundary, normalizeAndroidMcpDescription(boundary + "tail"))
        assertEquals(500, boundary.codePointCount(0, boundary.length))
        assertEquals(512, boundary.toByteArray(Charsets.UTF_8).size)
        val prefix = "x".repeat(499)
        assertEquals(prefix, normalizeAndroidMcpDescription(prefix + " \t y"))
        assertEquals("x".repeat(498) + " y", normalizeAndroidMcpDescription("x".repeat(498) + " \t y"))
    }

    @Test fun enormousResourceIsNotCopiedOrScannedBeyondTheBoundedPrefix() {
        var highestRead = -1
        val resource = object : CharSequence {
            override val length = Int.MAX_VALUE
            override fun get(index: Int): Char {
                check(index in 0 until 4096) { "Unbounded description scan: $index" }
                highestRead = maxOf(highestRead, index)
                return if (index == 4095) '\ud800' else '\u0000'
            }
            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = error("Do not copy")
            override fun toString(): String = error("Do not materialize the resource")
        }
        assertEquals("", normalizeAndroidMcpDescription(resource))
        assertEquals(4095, highestRead)
    }

    @Test fun normalizedOutputIsStableAndWithinUtf8Limit() {
        val value = ("\u2066one\u2069\u00a0😀\n\u0000€\u3000").repeat(300)
        val normalized = normalizeAndroidMcpDescription(value)
        assertEquals(normalized, normalizeAndroidMcpDescription(normalized))
        assertTrue(normalized.codePointCount(0, normalized.length) <= 500)
        assertTrue(normalized.toByteArray(Charsets.UTF_8).size <= 512)
        assertEquals(normalized, normalized.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8))
    }
}

/** The production completion boundary and real route registry, with controlled package/tool responses. */
class AndroidMcpDiscoveryAdmissionTest {
    @Test fun emptyCatalogSucceedsWithoutAnUnlockedPackageSnapshotOrToolsRequests() {
        val routes = emptyList<AndroidMcpRoute>()
        var collections = 0
        var toolRequests = 0
        val result = completeAndroidMcpDiscovery(
            routes, { true },
            installedIdentities = { throw AndroidMcpException("provider_unavailable") },
            isCurrent = { error("An empty catalog has no route to validate") },
        ) {
            collections++
            routes.map { toolRequests++; "tools:${it.providerId}" }
        }

        assertTrue(result.isEmpty())
        assertEquals(1, collections)
        assertEquals(0, toolRequests)
    }

    @Test fun emptyCatalogStillRejectsAdmissionLossBeforeOrDuringCollection() {
        for (withdrawBeforeCollection in listOf(true, false)) {
            var allowed = !withdrawBeforeCollection
            var collections = 0
            val failure = assertThrows(AndroidMcpException::class.java) {
                completeAndroidMcpDiscovery(
                    emptyList(), { allowed },
                    installedIdentities = { error("An empty catalog must not scan packages") },
                    isCurrent = { error("An empty catalog must not inspect routes") },
                ) {
                    collections++
                    allowed = false
                    emptyList<String>()
                }
            }
            assertEquals("provider_forbidden", failure.code)
            assertEquals(if (withdrawBeforeCollection) 0 else 1, collections)
        }
    }

    @Test fun removalWhileLaterToolsAreBlockedRejectsTheWholeCatalog() {
        val fixture = Fixture()
        fixture.whileLaterToolsBlocked { result ->
            fixture.installed.remove(fixture.first.providerId)
            // Package removal alone has not revoked the local opt-in or route.
            assertTrue(fixture.state.isCurrent(fixture.first))
            fixture.release.countDown()
            assertFailure("provider_changed", result)
            assertTrue(fixture.state.isCurrent(fixture.first))
        }
    }

    @Test fun replacementWhileLaterToolsAreBlockedCannotPublishTheOldIdentity() {
        val fixture = Fixture()
        fixture.whileLaterToolsBlocked { result ->
            fixture.installed[fixture.first.providerId] = "new-installation:new-signer"
            assertTrue(fixture.state.isCurrent(fixture.first))
            fixture.release.countDown()
            assertFailure("provider_changed", result)
            assertEquals(fixture.first.identity, fixture.state.capture(fixture.first.providerId)?.identity)
        }
    }

    @Test fun localRevocationAndReenableCannotReviveTheCapturedRoute() {
        val fixture = Fixture()
        fixture.whileLaterToolsBlocked { result ->
            assertTrue(fixture.state.disable(fixture.first.providerId))
            assertTrue(fixture.state.completeEnable(fixture.state.beginEnable(
                fixture.first.providerId, fixture.first.identity,
            )))
            val replacement = requireNotNull(fixture.state.capture(fixture.first.providerId))
            fixture.release.countDown()
            assertFailure("provider_disabled", result)
            assertNull(fixture.state.lookup(fixture.first.providerId, fixture.first.reference))
            assertTrue(fixture.state.isCurrent(replacement))
        }
    }

    @Test fun admissionWithdrawalWhileToolsAreBlockedDoesNotPublishOrScanPackages() {
        val fixture = Fixture()
        fixture.whileLaterToolsBlocked { result ->
            fixture.allowed.set(false)
            fixture.release.countDown()
            assertFailure("provider_forbidden", result)
            assertEquals(0, fixture.snapshots)
        }
    }

    @Test fun unchangedInstallationsPublishTheCollectedResultWithoutRepeatingTools() {
        val fixture = Fixture()
        fixture.whileLaterToolsBlocked { result ->
            fixture.release.countDown()
            assertSame(fixture.catalog, result.get(5, TimeUnit.SECONDS))
            assertEquals(listOf(fixture.first, fixture.second), fixture.toolRequests)
            assertEquals(1, fixture.snapshots)
        }
    }

    @Test fun collectionFailureIsPreservedWithoutARecoveryScanOrRetry() {
        val fixture = Fixture()
        val tooLarge = AndroidMcpException("provider_result_too_large")
        val failure = assertThrows(AndroidMcpException::class.java) {
            completeAndroidMcpDiscovery(
                fixture.routes, { true }, { error("No scan after failed collection") },
                fixture.state::isCurrent,
            ) { throw tooLarge }
        }
        assertSame(tooLarge, failure)
    }

    @Test fun snapshotFailureDoesNotPublishSuccessfullyCollectedTools() {
        val fixture = Fixture()
        val unavailable = AndroidMcpException("provider_unavailable")
        var collected = false
        val failure = assertThrows(AndroidMcpException::class.java) {
            completeAndroidMcpDiscovery(
                fixture.routes, { true }, { throw unavailable }, fixture.state::isCurrent,
            ) { collected = true; fixture.catalog }
        }
        assertTrue(collected)
        assertSame(unavailable, failure)
    }

    @Test fun admissionLostDuringFinalRouteChecksStillRejectsPublication() {
        val fixture = Fixture()
        val failure = assertThrows(AndroidMcpException::class.java) {
            completeAndroidMcpDiscovery(
                listOf(fixture.first), fixture.allowed::get, { fixture.installed.toMap() },
                isCurrent = { fixture.allowed.set(false); fixture.state.isCurrent(it) },
            ) { fixture.catalog }
        }
        assertEquals("provider_forbidden", failure.code)
    }

    private fun assertFailure(code: String, result: Future<*>) {
        val failure = assertThrows(ExecutionException::class.java) { result.get(5, TimeUnit.SECONDS) }
        assertEquals(code, (failure.cause as AndroidMcpException).code)
    }

    private class Fixture {
        private val saved = mutableMapOf<String, String>()
        private var reference = 0
        val state = AndroidMcpState(
            load = saved::get,
            save = { id, identity ->
                if (identity == null) saved.remove(id) else saved[id] = identity
                true
            },
            newReference = { (++reference).toString(16).padStart(32, '0') },
        )
        val first = authorize("a")
        val second = authorize("b")
        val routes = listOf(first, second)
        val installed = routes.associate { it.providerId to it.identity }.toMutableMap()
        val allowed = AtomicBoolean(true)
        val release = CountDownLatch(1)
        private val laterToolsEntered = CountDownLatch(1)
        val catalog = Any()
        val toolRequests = mutableListOf<AndroidMcpRoute>()
        var snapshots = 0

        private fun authorize(name: String): AndroidMcpRoute {
            val id = "example.$name/example.$name.Provider"
            check(state.completeEnable(state.beginEnable(id, "installed:$id")))
            return requireNotNull(state.capture(id))
        }

        fun whileLaterToolsBlocked(verify: (Future<Any>) -> Unit) {
            val worker = Executors.newSingleThreadExecutor { task -> Thread(task).apply { isDaemon = true } }
            try {
                val result = worker.submit<Any> {
                    completeAndroidMcpDiscovery(
                        routes, allowed::get,
                        installedIdentities = { snapshots++; installed.toMap() },
                        isCurrent = state::isCurrent,
                    ) {
                        routes.forEach { route ->
                            toolRequests += route
                            if (route == second) {
                                laterToolsEntered.countDown()
                                check(release.await(5, TimeUnit.SECONDS)) { "Tools response was never released" }
                            }
                        }
                        catalog
                    }
                }
                assertTrue("B must be waiting for its tools response", laterToolsEntered.await(5, TimeUnit.SECONDS))
                assertFalse("No catalog may publish while B is blocked", result.isDone)
                assertEquals(listOf(first, second), toolRequests)
                verify(result)
            } finally {
                release.countDown()
                worker.shutdownNow()
                assertTrue("Discovery worker must exit", worker.awaitTermination(5, TimeUnit.SECONDS))
            }
        }
    }
}
