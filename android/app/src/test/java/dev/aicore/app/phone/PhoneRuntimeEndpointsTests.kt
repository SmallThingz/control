package dev.aicore.app.phone

import dev.aicore.app.BuildConfig
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneRuntimeEndpointsTest {
    @Test fun compiledVariantKeepsProductionDefaultsAndIsolatesQa() {
        val endpoints = PhoneRuntimeEndpoints.current
        val expectedPorts = when (BuildConfig.BUILD_TYPE) {
            "diagnostic" -> {
                assertTrue(BuildConfig.DEBUG)
                assertEquals("app.smallthingz.control.diagnostic", BuildConfig.APPLICATION_ID)
                28765 to 28766
            }
            "uiQa" -> {
                assertFalse(BuildConfig.DEBUG)
                // The manual review adapter keeps uiQa but isolates its package and listeners.
                when (BuildConfig.APPLICATION_ID) {
                    "app.smallthingz.control.uiqa.cloud" -> 18765 to 18766
                    "app.smallthingz.control.uiqa.review20261127" -> 28765 to 28766
                    else -> throw AssertionError("Unexpected uiQa application ID: ${BuildConfig.APPLICATION_ID}")
                }
            }
            "debug", "release", "privateQa" -> {
                assertEquals("app.smallthingz.control", BuildConfig.APPLICATION_ID)
                8765 to 8766
            }
            else -> throw AssertionError("Unexpected build type: ${BuildConfig.BUILD_TYPE}")
        }
        assertEquals(expectedPorts.first, endpoints.pairPort)
        assertEquals(expectedPorts.second, endpoints.mcpPort)
        assertEquals(BuildConfig.BUILD_TYPE == "privateQa", BuildConfig.PRIVATE_CHATGPT_BOOTSTRAP)
    }

    @Test fun derivesBothClientsFromTheSameImmutablePorts() {
        for ((pairPort, mcpPort) in listOf(8765 to 8766, 18765 to 18766, 28765 to 28766, 1024 to 65535)) {
            val endpoints = PhoneRuntimeEndpoints(pairPort, mcpPort)
            val pair = URI(endpoints.pairOrigin)
            val mcp = URI(endpoints.mcpUrl)
            for (uri in listOf(pair, mcp)) {
                assertEquals("http", uri.scheme)
                assertEquals("127.0.0.1", uri.host)
                assertEquals(null, uri.userInfo)
                assertEquals(null, uri.query)
                assertEquals(null, uri.fragment)
            }
            assertEquals(pairPort, pair.port)
            assertEquals("", pair.path)
            assertEquals(mcpPort, mcp.port)
            assertEquals("/mcp", mcp.path)
            assertEquals(endpoints.mcpUrl, "${endpoints.mcpOrigin}/mcp")
        }
    }

    @Test fun rejectsPrivilegedOverflowingAndDuplicatePorts() {
        for (invalid in listOf(Int.MIN_VALUE, -1, 0, 1, 1023, 65536, 65536 + 18765, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { PhoneRuntimeEndpoints(invalid, 18766) }
            assertThrows(IllegalArgumentException::class.java) { PhoneRuntimeEndpoints(18765, invalid) }
        }
        for (same in listOf(1024, 8765, 18765, 65535)) {
            assertThrows(IllegalArgumentException::class.java) { PhoneRuntimeEndpoints(same, same) }
        }
    }
}

class PhoneSessionOpeningRecoveryTest {
    @Test fun restoredGrantSurvivesListenerDeathBeforeFirstSessionAck() {
        for (origin in listOf(BackgroundRecoveryOrigin.STICKY, BackgroundRecoveryOrigin.PACKAGE_REPLACED)) {
            val f = Fixture(origin)
            val first = requireNotNull(f.owned)
            f.open(first, loseListener = true)
            f.exchange()

            assertFalse(first.ownership.isActive)
            assertSame(f.grant, f.activeGrant)
            assertEquals(f.grant, BackgroundRunGrant.decode(f.persisted))
            assertEquals(0, f.acknowledgements)
            assertEquals(0, f.restores)

            f.exchange() // Release the old listener before the paced replacement.
            assertEquals(0, f.restores)
            f.advance(1_000L)
            assertEquals(1, f.restores)
            f.exchange()
            assertEquals(1, f.acknowledgements)
            assertEquals(listOf(first, f.owned), f.sessionPosts)
            assertEquals(2, f.listenerStarts)
            assertEquals(0, f.stops)
            assertSame(f.grant, f.activeGrant)
            assertEquals(f.grant, BackgroundRunGrant.decode(f.persisted))
            assertTrue(f.worker.isEmpty())
            assertTrue(f.owner.isEmpty())
        }
    }

    @Test fun explicitStopDuringListenerReleasePreventsRestoration() {
        for (releaseFinished in listOf(false, true)) {
            val f = Fixture()
            f.open(requireNotNull(f.owned), loseListener = true)
            f.exchange()
            if (releaseFinished) f.exchange()
            f.stop()
            if (!releaseFinished) f.exchange()
            f.advance(1_000L)

            assertEquals(1, f.stops)
            assertNull(BackgroundRunGrant.decode(f.persisted))
            assertNull(f.owned)
            assertEquals(0, f.restores)
            assertEquals(0, f.acknowledgements)
            assertEquals(1, f.sessionPosts.size)
        }
    }

    @Test fun stopBeforeOpeningFailureIsDeliveredCannotRecover() {
        val f = Fixture()
        f.open(requireNotNull(f.owned), loseListener = true)
        f.worker.removeFirst().invoke()
        f.stop()
        f.owner.removeFirst().invoke()
        assertEquals(0, f.restores)
        assertEquals(0, f.recoveryAttempts)
        assertNull(BackgroundRunGrant.decode(f.persisted))
        assertTrue(f.worker.isEmpty())
    }

    @Test fun replacedOwnerOrGrantRejectsLateReleaseCallback() {
        for (replaceOwner in listOf(false, true)) {
            val f = Fixture()
            f.open(requireNotNull(f.owned), loseListener = true)
            f.exchange()
            if (replaceOwner) f.owned = f.newSession() else f.activeGrant = f.grant.copy()
            val replacement = f.owned
            val grant = f.activeGrant
            f.exchange()
            f.advance(1_000L)
            assertEquals(0, f.restores)
            assertSame(replacement, f.owned)
            assertSame(grant, f.activeGrant)
            assertTrue(f.worker.isEmpty())
        }
    }

    @Test fun everyEarlyListenerDeathWaitsAndReadinessCannotBypassTheRetiredOwner() {
        val f = Fixture()
        f.failReplacements = true
        f.open(requireNotNull(f.owned), loseListener = true)
        repeat(3) { cycle ->
            f.exchange() // Opening fails; the old in-memory session is revoked.
            f.exchange() // Native cleanup completes, then schedules recovery.
            assertEquals(cycle + 1, f.sessionPosts.size)
            assertEquals(cycle, f.restores)
            f.restoreWhenReady() // Listener-ready or unlock event during the delay.
            assertTrue(f.worker.isEmpty())
            f.advance(999L)
            f.restoreWhenReady()
            assertEquals(cycle, f.restores)
            assertTrue(f.worker.isEmpty())
            f.advance(1L)
            assertEquals(cycle + 1, f.restores)
            assertEquals(1, f.worker.size)
            assertEquals(0, f.stops)
            assertEquals(f.grant, BackgroundRunGrant.decode(f.persisted))
        }
        f.stop()
        f.worker.removeFirst().invoke() // A queued replacement cannot open after Stop.
        assertEquals(3, f.sessionPosts.size)
        assertTrue(f.owner.isEmpty())
    }

    @Test fun listenerTimeoutAndUnknownLivenessDoNotAuthorizeRecovery() {
        for (checkThrows in listOf(false, true)) {
            var ownsBridge = false
            val timeout = SocketTimeoutException("synthetic session ACK timeout")
            val recovery = PhoneLocalBridgeRecovery({ ownsBridge }, {
                if (checkThrows) throw IllegalStateException("synthetic liveness failure")
                true
            }, { throw AssertionError("A timeout cannot authorize a new pairing") })
            val failure = assertThrows(IOException::class.java) {
                recovery.attempt<Unit> { ownsBridge = true; throw timeout }
            }
            assertSame(timeout, failure)
            assertFalse(recovery.recover(failure))
        }
    }

    @Test fun unownedListenerAndMissingServiceGrantCannotAuthorizeRecovery() {
        val io = IOException("synthetic failure")
        val unowned = PhoneLocalBridgeRecovery({ false }, {
            throw AssertionError("A remote or unopened bridge has no local liveness")
        }, { throw AssertionError("No local ownership") })
        assertSame(io, assertThrows(IOException::class.java) { unowned.attempt<Unit> { throw io } })
        assertFalse(unowned.recover(PhoneLocalBridgeLost(io)))

        val f = Fixture()
        f.activeGrant = null
        f.open(requireNotNull(f.owned), loseListener = true)
        f.exchange()
        assertEquals(1, f.recoveryAttempts)
        assertEquals(1, f.stops)
        assertEquals(0, f.restores)
        assertTrue(f.worker.isEmpty())
    }

    @Test fun successfulOpeningAndNonIoFailuresNeverInspectListenerLiveness() {
        val recovery = PhoneLocalBridgeRecovery({ true }, {
            throw AssertionError("Only transport I/O failures need liveness inspection")
        }, { throw AssertionError("No listener death") })
        assertEquals("ack", recovery.attempt { "ack" })
        val failure = IllegalStateException("synthetic invalid session ACK")
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            recovery.attempt<Unit> { throw failure }
        })
        assertFalse(recovery.recover(failure))
    }

    private class Session(service: Any) {
        val ownership = PhoneSessionOwnership<Any>().apply { check(transferTo(service)) }
        var ownsBridge = false
    }

    /** Host lifecycle model: real grant/ownership/request/bridge helpers; fake native I/O and queues. */
    private class Fixture(origin: BackgroundRecoveryOrigin = BackgroundRecoveryOrigin.STICKY) {
        private val service = Any()
        val grant: BackgroundRunGrant
        var persisted: ByteArray
        var activeGrant: BackgroundRunGrant?
        var owned: Session? = newSession()
        private var current: Session? = owned
        val worker = ArrayDeque<() -> Unit>()
        val owner = ArrayDeque<() -> Unit>()
        private val delayed = ArrayDeque<Pair<Long, () -> Unit>>()
        private var now = 0L
        var failReplacements = false
        val sessionPosts = mutableListOf<Session>()
        var listenerStarts = 0
        var acknowledgements = 0
        var restores = 0
        var stops = 0
        var recoveryAttempts = 0
        private var nativeRunning = false
        private val bridge = LocalPhoneBridge({ _, _ ->
            listenerStarts++
            nativeRunning = true
            true
        }, { nativeRunning = false }, { nativeRunning })

        init {
            val saved = BackgroundRunGrant(UUID.randomUUID(), UUID.randomUUID(), TunnelProvider.CHATGPT,
                setOf("android"), null, 123, 2000L, 1000L, 8)
            val update = if (origin == BackgroundRecoveryOrigin.PACKAGE_REPLACED) 1001L else 1000L
            val exit = if (origin == BackgroundRecoveryOrigin.PACKAGE_REPLACED)
                BackgroundPreviousExit.PACKAGE_UPDATED else BackgroundPreviousExit.SYSTEM_INTERRUPTION
            check(saved.admitsRecovery(origin, saved.boot, update, false, exit) { error("Unexpected revocation") })
            grant = saved.copy(process = 456, recordedAt = 3000L, packageUpdatedAt = update)
            persisted = grant.encode()
            activeGrant = grant
            // Synthetic host-only bearer, never a device credential or UI Start substitute.
            check(bridge.keepAvailable(service, "synthetic-bearer") { true })
        }

        fun newSession() = Session(service)

        fun open(session: Session, loseListener: Boolean) {
            val requests = PhoneSessionRequests({ worker.addLast(it) }, { owner.addLast(it) },
                { session.ownership.isActive }, { owned === session }, { stop() })
            val recovery = PhoneLocalBridgeRecovery({ session.ownsBridge }, { nativeRunning }, {
                recoveryAttempts++
                recoverExpiredBackgroundPairing(session, { owned }, { activeGrant }, release = { ready ->
                    check(session.ownership.revoke())
                    current = null
                    worker.addLast {
                        bridge.close(session, disconnected = true)
                        owner.addLast {
                            schedulePhonePairingRecovery({ delay, task -> delayed.addLast(now + delay to task) }, ready)
                        }
                    }
                }, restore = {
                    owned = null
                    restoreWhenReady()
                })
            })
            requests.submit({
                recovery.attempt {
                    check(bridge.open(session, "synthetic-bearer", "synthetic-pairing") != null)
                    session.ownsBridge = true
                    sessionPosts += session
                    if (loseListener) {
                        nativeRunning = false
                        throw IOException("synthetic listener death before session ACK")
                    }
                    "ack"
                }
            }) { result ->
                result.fold({ assertEquals("ack", it); acknowledgements++ }, {
                    if (!recovery.recover(it)) stop()
                })
            }
        }

        fun exchange() {
            worker.removeFirst().invoke()
            owner.removeFirst().invoke()
        }

        fun restoreWhenReady() {
            // Same slot/current guard as BridgeAvailabilityService.restoreWhenUnlocked().
            if (activeGrant == null || current !== owned || owned != null) return
            restores++
            val replacement = newSession()
            owned = replacement
            current = replacement
            open(replacement, loseListener = failReplacements)
        }

        fun advance(millis: Long) {
            now += millis
            while (delayed.firstOrNull()?.first?.let { it <= now } == true) delayed.removeFirst().second()
        }

        fun stop() {
            stops++
            owned?.ownership?.revoke()
            owned = null
            current = null
            activeGrant = null
            persisted = BackgroundRunGrant.stopped()
        }
    }
}

class PhoneSessionOwnershipTest {
    private val ownership = PhoneSessionOwnership<Any>()
    private val activity = Any()
    private val service = Any()

    @Test fun serviceKeepsShellAdmissionAfterActivityIsDestroyed() {
        assertTrue(ownership.attach(activity))
        assertTrue(ownership.transferTo(service))
        assertTrue(ownership.detach(activity))
        assertSame(service, ownership.service)
        assertNull(ownership.dispatchRejection(true, true, false, true, false))
        assertEquals("cancelled", ownership.dispatchRejection(true, true, false, true, true))
        assertEquals("cancelled", ownership.dispatchRejection(false, true, false, true, false))
        assertEquals("unavailable", ownership.dispatchRejection(true, false, false, true, false))
    }

    @Test fun noDispatchedActionCanOutliveRevocationOrFailedPromotion() {
        assertTrue(ownership.attach(activity))
        assertTrue(ownership.transferTo(service))
        assertEquals("cancelled", ownership.dispatchRejection(true, true, false, false, false))
        assertNull(ownership.dispatchRejection(true, true, true, false, true))
        assertTrue(ownership.revoke())
        assertNull(ownership.service)
        assertEquals("cancelled", ownership.dispatchRejection(true, true, true, true, false))
        assertFalse(ownership.transferTo(service))
        assertFalse(ownership.attach(activity))
        assertFalse(ownership.revoke())
    }

    @Test fun onlyPromotedBackgroundCommandsCanPassAShowingNonsecureKeyguard() {
        fun unlocked(userUnlocked: Boolean = true, deviceLocked: Boolean = false, keyguardShowing: Boolean = true,
            keyguardSecure: Boolean = false, backgroundCommand: Boolean = true) =
            phoneActionUnlocked(userUnlocked, deviceLocked, keyguardShowing, keyguardSecure, backgroundCommand)

        assertTrue(unlocked())
        assertFalse(unlocked(backgroundCommand = false))
        assertFalse(unlocked(userUnlocked = false))
        assertFalse(unlocked(deviceLocked = true, keyguardShowing = false))
        assertFalse(unlocked(keyguardSecure = true))
        assertTrue(unlocked(keyguardShowing = false, keyguardSecure = true, backgroundCommand = false))
    }

    @Test fun promotedNonvisibleCommandsCanRunBehindSecureKeyguardOnlyAfterFirstUnlock() {
        var firstUnlock = false
        val command = PhoneCommandAdmission({ true }, { firstUnlock }, { false }, { true })
        val visible = PhoneCommandAdmission({ true }, { firstUnlock }, { false }, null)

        assertFalse(command.isAllowed())
        firstUnlock = true
        assertTrue(command.isAllowed())
        assertFalse(visible.isAllowed())
    }

    @Test fun capturedBackgroundAdmissionIsRecheckedThroughoutDispatch() {
        for (revocationStage in 1..3) {
            var leaseValid = true
            val admission = PhoneCommandAdmission({ true }, { true }, { true }, { leaseValid })
            for (stage in 0..3) {
                // Offer, claim acknowledgement, worker launch and result use the same captured lease.
                if (stage == revocationStage) leaseValid = false
                assertEquals(stage < revocationStage, admission.isAllowed())
            }
        }
    }

    @Test fun lostNotificationPermissionRevokesAnOtherwiseValidBackgroundLease() {
        var notifications = true
        var sessionActive = true
        val admission = PhoneCommandAdmission({ sessionActive }, { true }, { false }, { notifications })
        assertTrue(admission.isAllowed())
        notifications = false
        assertFalse(admission.isAllowed())
        notifications = true
        sessionActive = false
        assertFalse(admission.isAllowed())
    }

    @Test fun staleCallbacksCannotDetachAReplacementActivityOrStealTheService() {
        val replacement = Any()
        assertTrue(ownership.attach(activity))
        assertTrue(ownership.transferTo(service))
        assertFalse(ownership.attach(replacement))
        assertTrue(ownership.detach(activity))
        assertTrue(ownership.attach(replacement))
        assertFalse(ownership.detach(activity))
        assertFalse(ownership.transferTo(Any()))
        assertSame(replacement, ownership.presentation)
        assertSame(service, ownership.service)
    }
}

class PhoneSessionRequestsTest {
    private val activity = Any()
    private val ownership = PhoneSessionOwnership<Any>().apply {
        check(attach(activity))
        check(transferTo(Any()))
    }
    private val transportQueue = ArrayDeque<() -> Unit>()
    private val ownerQueue = ArrayDeque<() -> Unit>()
    private val terminalReceipts = mutableListOf<String>()
    private var shellStarts = 0
    private var claimAttempts = 0
    private var shellCompletion: ((String) -> Unit)? = null
    private val requests = PhoneSessionRequests(
        queueTransport = { transportQueue.addLast(it) },
        queueOwner = { ownerQueue.addLast(it) },
        active = { ownership.isActive },
        admitted = { ownership.presentation != null || ownership.service != null },
        admissionLost = { throw AssertionError("The fixture has a promoted service") },
    )

    @Test fun stopWhileClaimReplyIsDelayedPreventsShellDispatch() {
        requestClaim()
        transportQueue.removeFirst().invoke()
        assertEquals(1, claimAttempts)
        assertEquals(1, ownerQueue.size)
        assertEquals(0, shellStarts)

        assertTrue(ownership.revoke())
        ownerQueue.removeFirst().invoke()

        assertEquals(0, shellStarts)
        assertTrue(transportQueue.isEmpty())
        assertTrue(terminalReceipts.isEmpty())
    }

    @Test fun shellCompletionAcrossActivityDetachProducesOneTerminalReceipt() {
        requestClaim()
        transportQueue.removeFirst().invoke()
        ownerQueue.removeFirst().invoke()
        assertEquals(1, shellStarts)

        assertTrue(ownership.detach(activity))
        val finish = requireNotNull(shellCompletion)
        finish("completed")
        finish("completed")
        assertEquals(1, transportQueue.size)
        transportQueue.removeFirst().invoke()
        ownerQueue.removeFirst().invoke()

        assertEquals(listOf("completed"), terminalReceipts)
        assertEquals(1, claimAttempts)
        assertEquals(1, shellStarts)
        assertTrue(transportQueue.isEmpty())
    }

    private fun requestClaim() {
        requests.submit({
            claimAttempts++
            "granted"
        }) { claim ->
            assertEquals("granted", claim.getOrThrow())
            shellStarts++
            shellCompletion = requests.finishOnce { outcome ->
                requests.submit({ terminalReceipts += outcome }) { it.getOrThrow() }
            }
        }
    }
}

class PhoneSessionTranscriptTest {

    @Test fun shellOutputUsesARedactedCopyAndDoesNotChangeTheResult() {
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession(listOf("fixture-secret")))
        val command = ShellCommand("/bin/sh", emptyList(), "/tmp")
        transcript.queue(PhoneAction("shell", "termux", "shell_exec", command = command))
        val report = JSONObject().put("output", "fixture-secret\nvisible\nincomplete-token")
            .put("truncated", true).put("exit_code", 3)
        transcript.finish("shell", "completed", report, "shell_result")

        val row = history.snapshot().single()
        assertEquals("[redacted]\nvisible", row.output)
        assertTrue(row.outputOmitted)
        assertEquals(3, row.exitCode)
        assertEquals("fixture-secret\nvisible\nincomplete-token", report.getString("output"))
    }
    @Test fun captureFailureMarksOutputOmittedAfterSuccessfulExitWithoutChangingIt() {
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession())
        transcript.queue(start("snapshot"))
        transcript.finish("snapshot", "completed", started(), "process_result")
        transcript.observe(PhoneProcesses.Observations(0,
            mapOf("snapshot" to PhoneProcesses.Termination(0, null)), emptyMap()))
        assertFalse(history.snapshot().single().outputOmitted)

        transcript.observe(PhoneProcesses.Observations(0, emptyMap(), emptyMap(), setOf("snapshot")))
        val captured = history.snapshot().single()
        assertTrue(captured.outputOmitted)
        assertEquals(PhoneCommandPhase.SUCCEEDED, captured.phase)
        assertEquals(0, captured.exitCode)

        transcript.queue(start("live"))
        transcript.finish("live", "completed", started().put("running", false)
            .put("output_closed", true).put("output_end", "read_error").put("exit_code", 0), "process_result")
        val live = history.snapshot().last()
        assertTrue(live.outputOmitted)
        assertEquals(PhoneCommandPhase.SUCCEEDED, live.phase)
        assertEquals(0, live.exitCode)
    }


    @Test fun processOutputKeepsOnlyTheRedactedCompleteLinesFromTheStart() {
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession(listOf("fixture-secret")))
        transcript.queue(start("first"))
        transcript.finish("first", "completed",
            started().put("cursor", 0).put("lost_before", 0).put("text", "fixture-secret\npartial"), "process_result")
        val read = PhoneProcessRequest.Io("first", "read", JSONObject().put("op", "read").put("cursor", 24))
        transcript.queue(PhoneAction("read-first", "android", "process_io", process = read))
        transcript.finish("read-first", "completed",
            started().put("type", "read").put("cursor", 24).put("lost_before", 0).put("text", "continuation\n"),
            "process_result")
        val row = history.snapshot().single()
        assertEquals("[redacted]", row.output)
        assertTrue(row.outputOmitted)
    }
    @Test fun overlappingStartsKeepTheirRowsWhenTheyCompleteInReverseOrder() {
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession())
        transcript.queue(start("first"))
        transcript.dispatched("first")
        transcript.queue(start("second"))
        transcript.dispatched("second")
        assertEquals(listOf(PhoneCommandPhase.RUNNING, PhoneCommandPhase.RUNNING), phases(history))

        transcript.finish("second", "completed", started(), "process_result")
        transcript.finish("first", "completed", started(), "process_result")
        transcript.observe(PhoneProcesses.Observations(0,
            mapOf("second" to PhoneProcesses.Termination(0, null)), emptyMap()))
        assertEquals(listOf(PhoneCommandPhase.RUNNING, PhoneCommandPhase.SUCCEEDED), phases(history))

        val read = PhoneProcessRequest.Io("first", "read", JSONObject().put("op", "read").put("cursor", 0))
        transcript.queue(PhoneAction("read-first", "android", "process_io", process = read))
        transcript.dispatched("read-first")
        transcript.finish("read-first", "completed",
            JSONObject().put("type", "read").put("running", false).put("exit_code", 7), "process_result")
        assertEquals(listOf(PhoneCommandPhase.FAILED, PhoneCommandPhase.SUCCEEDED), phases(history))
        assertEquals(listOf(7, 0), history.snapshot().map { it.exitCode })
    }

    @Test fun withdrawalAndRevokedStatusAffectOnlyTheMatchingWork() {
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession())
        transcript.queue(start("queued"))
        transcript.queue(start("revoked"))
        transcript.dispatched("revoked")
        transcript.queue(start("other"))
        transcript.dispatched("other")

        transcript.withdraw("queued")
        transcript.finish("revoked", "completed", started(), "process_result")
        transcript.observe(PhoneProcesses.Observations(0, emptyMap(), mapOf("revoked" to null)))
        assertEquals(listOf(PhoneCommandPhase.CANCELLED, PhoneCommandPhase.UNKNOWN, PhoneCommandPhase.RUNNING),
            phases(history))
        transcript.finish("other", "completed", started().put("running", false).put("exit_code", 0), "process_result")
        assertEquals(listOf(PhoneCommandPhase.CANCELLED, PhoneCommandPhase.UNKNOWN, PhoneCommandPhase.SUCCEEDED),
            phases(history))
    }

    @Test fun stopPreservesConfirmedResultsAndRejectsLateUpdates() {
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession())
        transcript.queue(start("finished"))
        transcript.dispatched("finished")
        transcript.finish("finished", "completed",
            started().put("running", false).put("exit_code", 0), "process_result")
        transcript.queue(start("pending"))
        transcript.dispatched("pending")
        transcript.close()
        transcript.finish("pending", "completed",
            started().put("running", false).put("exit_code", 0), "process_result")
        assertEquals(listOf(PhoneCommandPhase.SUCCEEDED, PhoneCommandPhase.UNKNOWN), phases(history))

        val replacement = PhoneSessionTranscript(history.startSession())
        replacement.queue(start("pending"))
        transcript.withdraw("pending")
        assertEquals(listOf(PhoneCommandPhase.QUEUED), phases(history))
    }

    @Test fun processStartRecordsSelectedFolderReportedAgentAndObservedUidWithoutSecrets() {
        val secret = "synthetic-session-credential"
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession(listOf(secret)))
        val command = processStartBody().put("argv", JSONArray().put("ordinary words").put(secret))
            .put("agent", "/root/council_state-4")
        val request = PhoneProcessRequest.parse("process_start", command)
        transcript.queue(PhoneAction("labeled", "android", "process_start", expectedUid = 10238, process = request))
        transcript.dispatched("labeled")
        val queued = history.snapshot().single()
        assertEquals("/work/example", queued.workingDirectory)
        assertEquals("/root/council_state-4", queued.agentLabel)
        assertEquals("android", queued.mode)
        assertTrue(queued.summary.contains("ordinary words"))
        assertFalse(queued.summary.contains(secret))
        assertEquals(null, queued.executionUid)

        transcript.finish("labeled", "completed",
            started().put("running", false).put("exit_code", 0).put("uid", 10238), "process_result")
        val finished = history.snapshot().single()
        assertEquals(queued.id, finished.id)
        assertEquals(10238, finished.executionUid)
        assertEquals(PhoneCommandPhase.SUCCEEDED, finished.phase)
    }

    @Test fun agentLabelAcceptsOptionalTextOnlyOnProcessStart() {
        val absent = PhoneProcessRequest.parse("process_start", processStartBody()) as PhoneProcessRequest.Start
        assertEquals(null, absent.agent)
        for (invalid in listOf(JSONObject.NULL, true, "", " padded", "bad\nlabel", "bad\u202elabel", "x".repeat(65))) {
            assertThrows(IllegalArgumentException::class.java) {
                PhoneProcessRequest.parse("process_start", processStartBody().put("agent", invalid))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PhoneProcessRequest.parse("process_io", JSONObject().put("runner_id", "0".repeat(32))
                .put("op", "read").put("cursor", 0).put("agent", "reported"))
        }
    }

    private fun processStartBody() = JSONObject().put("executable", "/system/bin/echo")
        .put("argv", JSONArray()).put("cwd", "/work/example").put("yield_ms", 0).put("limit", 64)

    private fun phases(history: PhoneCommandHistory) = history.snapshot().map { it.phase }

    private fun started() = JSONObject().put("type", "started").put("running", true)

    private fun start(id: String): PhoneAction {
        val request = PhoneProcessRequest.parse("process_start", JSONObject().put("executable", "/system/bin/true")
            .put("argv", JSONArray()).put("cwd", "/").put("yield_ms", 0).put("limit", 64))
        return PhoneAction(id, "android", "process_start", process = request)
    }
}
