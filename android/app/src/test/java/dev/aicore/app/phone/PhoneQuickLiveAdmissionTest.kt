package dev.aicore.app.phone

import java.net.SocketTimeoutException
import org.junit.Assert.*
import org.junit.Test

class PhoneQuickLiveAdmissionTest {
    private class Fixture {
        val owner = Any()
        val service = Any()
        val ownership = PhoneSessionOwnership<Any>()
        val protection = BackgroundSessionProtection<Any> { AutoCloseable {} }
        val receipt = PendingOAuthLease("a".repeat(64), 1, 18766, 18765)
        var nativeLease: PendingOAuthLease? = receipt
        var running = false
        var permitted = true
        var starts = 0
        val bridge = LocalPhoneBridge(
            startNative = { _, _ -> error("Unexpected replacement listener") },
            currentOAuthLease = { nativeLease },
            stopNative = { running = false }, nativeRunning = { running },
            closePending = { it.closed.set(true); true }, stopPending = { running = false; true },
        )
        init {
            assertSame(receipt, bridge.reservePendingOAuth(owner, "controller", "private") {
                starts++; running = true; receipt
            })
            assertEquals("private", bridge.open(owner, "controller", "unused"))
            assertTrue(ownership.transferTo(service))
            protection.update(owner)
        }

        fun capture(): (() -> Boolean)? {
            val grant = protection.leaseFor(owner) ?: return null
            return bridge.captureQuickAdmission(owner, "controller", receipt) {
                ownership.isActive && grant.isActive() && permitted
            }
        }

        fun dispatch(lease: () -> Boolean): String? {
            val admission = PhoneCommandAdmission({ ownership.isActive }, { true }, { false }, lease)
            return ownership.dispatchRejection(admission.isAllowed(), targetAvailable = true,
                foregroundFocused = false, backgroundPromoted = true, requiresVisible = false)
        }
    }

    @Test fun promotedWorkerCanDispatchWithoutFocusOnlyOnItsOwnLiveListener() {
        val f = Fixture()
        val lease = requireNotNull(f.capture())
        assertNull(f.dispatch(lease))
        assertEquals("cancelled", f.ownership.dispatchRejection(true, true, false, true, requiresVisible = true))
        assertNull(f.bridge.captureQuickAdmission(Any(), "controller", f.receipt) { true })
        assertNull(f.bridge.captureQuickAdmission(f.owner, "other", f.receipt) { true })
        val other = PendingOAuthLease("b".repeat(64), 2, 18766, 18765)
        assertNull(f.bridge.captureQuickAdmission(f.owner, "controller", other) { true })
        assertEquals(1, f.starts)
    }

    @Test fun withdrawalBetweenClaimAndDispatchCannotUseTheOldLease() {
        for (withdraw in listOf<(Fixture) -> Unit>(
            { it.permitted = false }, { it.nativeLease = PendingOAuthLease("b".repeat(64), 2, 18766, 18765) },
            { it.running = false }, { it.receipt.closed.set(true) },
            { it.ownership.revoke() }, { it.protection.clear(); it.protection.update(it.owner) },
        )) {
            val f = Fixture()
            val lease = requireNotNull(f.capture())
            assertNull(f.dispatch(lease))
            withdraw(f)
            assertEquals("cancelled", f.dispatch(lease))
        }
    }

    @Test fun installedStatusAndTabListFollowTheSelectedPackageAndRevisionThroughoutDispatch() {
        val f = Fixture()
        val selected = PhoneBrowserSelection("com.android.chrome", "revision-a")
        var current = selected
        val live = requireNotNull(f.capture())
        for (action in listOf("cdp_status", "cdp_tabs")) {
            current = selected
            val route = requireNotNull(quickInstalledBrowserAdmission(action, selected, { current }, live))
            assertNull(f.dispatch(route))
            current = selected.copy(packageName = "com.brave.browser")
            assertEquals("cancelled", f.dispatch(route))
            current = selected.copy(revision = "revision-b")
            assertEquals("cancelled", f.dispatch(route))
            current = selected
            f.permitted = false
            assertEquals("cancelled", f.dispatch(route))
            f.permitted = true
        }
        assertNull(quickInstalledBrowserAdmission("cdp_tabs", selected.copy(packageName = ""), { current }, live))
        for (action in listOf("browser_open", "cdp_click", "cdp_fill", "cdp_enter", "cdp_scroll")) {
            assertNull(quickInstalledBrowserAdmission(action, selected, { current }, live))
        }
    }

    @Test fun transientPollUsesSameQuickGrantAndNeverReopensOrRepeatsTheClaim() {
        for (withdraw in listOf(false, true)) {
            val f = Fixture()
            val captured = requireNotNull(f.capture())
            val transport = ArrayDeque<() -> Unit>()
            val delays = ArrayDeque<Pair<Long, () -> Unit>>()
            val requests = PhoneSessionRequests({ transport.addLast(it) }, { it() },
                { f.ownership.isActive }, { true }, { fail("session admission lost") })
            var polls = 0
            var claims = 0
            var withdrawn = false
            requests.submitWithRetry({
                if (++polls == 1) throw SocketTimeoutException()
                "offered"
            }, { captured.takeIf { it() } }, { delay, task -> delays.addLast(delay to task) }) { result ->
                result.onSuccess { assertNull(f.dispatch(captured)); claims++ }
                withdrawn = result.exceptionOrNull() is PhoneTransportRetryWithdrawn
            }
            transport.removeFirst().invoke()
            val (delay, retry) = delays.removeFirst()
            assertEquals(1_000L, delay)
            retry()
            if (withdraw) { f.protection.clear(); f.protection.update(f.owner) }
            transport.removeFirst().invoke()
            assertEquals(withdraw, withdrawn)
            assertEquals(if (withdraw) 1 else 2, polls)
            assertEquals(if (withdraw) 0 else 1, claims)
            assertEquals(1, f.starts)
            assertTrue(delays.isEmpty() && transport.isEmpty())
        }
    }
}
