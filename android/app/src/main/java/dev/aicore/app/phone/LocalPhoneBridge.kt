package dev.aicore.app.phone

import java.security.SecureRandom

/** The native Local start returned false. Its ABI does not identify a socket or a cause. */
internal open class LocalListenerUnavailable : Exception()
internal class LocalNetworkPermissionRequired : LocalListenerUnavailable()

/** One loopback listener. An attended session borrows it or temporarily owns it. */
internal class LocalPhoneBridge(
    private val startNative: (String, String) -> Boolean,
    private val stopNative: () -> Unit,
    private val nativeRunning: () -> Boolean,
    private val listenerChanged: (String?) -> Unit = {},
    private val closePending: (PendingOAuthLease) -> Boolean = { false },
    private val stopPending: (PendingOAuthLease) -> Boolean = { false },
    private val currentOAuthLease: () -> PendingOAuthLease? = { null },
) {
    companion object {}

    private class Standby(val owner: Any, val bearer: String, val pairingToken: String)

    private var standby: Standby? = null
    private var runningStandby: Standby? = null
    private class Session(val owner: Any, val bearer: String, val pendingLease: PendingOAuthLease? = null, val oauthLease: PendingOAuthLease? = pendingLease)
    private var session: Session? = null
    private class Pending(val owner: Any, val bearer: String, val pairingToken: String, val lease: PendingOAuthLease)
    private var pending: Pending? = null
    private val random = SecureRandom()

    @Synchronized fun keepAvailable(owner: Any, bearer: String, onLocalUnavailable: (LocalListenerUnavailable) -> Unit = {},
        admitted: () -> Boolean): Boolean {
        if (pending != null) return false
        if (!admitted()) return false
        val current = standby
        if (current == null || current.owner !== owner || current.bearer != bearer) {
            val token = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            standby = Standby(owner, bearer, token)
        }
        session?.let { return it.bearer == bearer && nativeRunning() }
        return restoreStandby(onLocalUnavailable)
    }

    @Synchronized fun suspendAvailability(owner: Any) {
        if (standby?.owner !== owner) return
        standby = null
        if (session == null) stopStandby()
    }

    /** Returns the private pairing token for this visit. */
    @Synchronized fun open(owner: Any, bearer: String, freshPairingToken: String): String? {
        if (session != null) return null
        pending?.let {
            if (it.owner !== owner || it.bearer != bearer || it.lease.closed.get() || !nativeRunning()) return null
            session = Session(owner, bearer, it.lease)
            return it.pairingToken
        }
        val running = runningStandby
        if (running != null && running.bearer == bearer && nativeRunning()) {
            session = Session(owner, bearer, oauthLease = currentOAuthLease())
            return running.pairingToken
        }
        stopStandby()
        var localFailure: LocalListenerUnavailable? = null
        if (!startListener(bearer, freshPairingToken) { localFailure = it }) {
            restoreStandby()
            localFailure?.let { throw it }
            return null
        }
        session = Session(owner, bearer, oauthLease = currentOAuthLease())
        return freshPairingToken
    }

    @Synchronized fun close(owner: Any, disconnected: Boolean) {
        if (session?.owner !== owner) return
        session?.pendingLease?.let { lease ->
            session = null
            pending?.takeIf { it.lease === lease }?.let { stopOwnedListener(it.owner, lease) }
            return
        }
        session = null
        if (!disconnected || runningStandby == null) {
            stopListener()
            runningStandby = null
        }
        restoreStandby()
    }

    /** Admission remains synchronous with bind; the factory is never invoked when busy. */
    @Synchronized internal fun reservePendingOAuth(owner: Any, bearer: String, pairingToken: String,
        begin: () -> PendingOAuthLease?): PendingOAuthLease? {
        if (pending != null || session != null || standby != null || runningStandby != null || nativeRunning()) return null
        val lease = begin() ?: return null
        pending = Pending(owner, bearer, pairingToken, lease)
        // PhoneTunnel integration receives this lease explicitly; the legacy listenerChanged
        // callback would start the named/static path before OAuth activation.
        return lease
    }

    @Synchronized fun ownsOAuthLease(owner: Any, lease: PendingOAuthLease): Boolean =
        session?.let { it.owner === owner && it.oauthLease === lease && !lease.closed.get() } == true

    /** Match the borrowed Quick listener, including the controller that supplied its private pairing. */
    @Synchronized fun ownsQuickListener(owner: Any, bearer: String, lease: PendingOAuthLease): Boolean =
        session?.let { it.owner === owner && it.bearer == bearer && it.pendingLease === lease &&
            !lease.closed.get() && currentOAuthLease() === lease && nativeRunning() } == true

    fun captureQuickAdmission(owner: Any, bearer: String, lease: PendingOAuthLease,
        serviceAdmitted: () -> Boolean): (() -> Boolean)? {
        val admitted = { serviceAdmitted() && ownsQuickListener(owner, bearer, lease) }
        return admitted.takeIf { it() }
    }

    @Synchronized fun stopOwnedListener(owner: Any, lease: PendingOAuthLease): Boolean {
        val current = pending ?: return false
        if (current.owner !== owner || current.lease !== lease) return false
        closePending(lease)
        if (!stopPending(lease)) return false
        pending = null
        // The root owner must stop the real PhoneSession. Retain its LocalPhoneBridge
        // reservation until close(sessionOwner), so a fresh lease cannot race current.
        return true
    }

    private fun startListener(bearer: String, pairingToken: String, onLocalUnavailable: (LocalListenerUnavailable) -> Unit): Boolean {
        val started = try {
            startNative(bearer, pairingToken)
        } catch (unavailable: LocalListenerUnavailable) {
            onLocalUnavailable(unavailable)
            false
        }
        if (!started) return false
        try {
            listenerChanged(bearer)
        } catch (failure: Exception) {
            runCatching { stopListener() }
            throw failure
        }
        return true
    }

    private fun stopListener() {
        try { stopNative() } finally { listenerChanged(null) }
    }

    private fun stopStandby() {
        if (runningStandby == null) return
        stopListener()
        runningStandby = null
    }

    private fun restoreStandby(onLocalUnavailable: (LocalListenerUnavailable) -> Unit = {}): Boolean {
        if (pending != null) return false
        val current = standby
        if (runningStandby != null && (runningStandby !== current || !nativeRunning())) stopStandby()
        if (current == null || runningStandby === current) return true
        if (!startListener(current.bearer, current.pairingToken, onLocalUnavailable)) return false
        runningStandby = current
        return true
    }
}
