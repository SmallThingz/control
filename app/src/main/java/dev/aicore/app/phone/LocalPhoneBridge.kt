package dev.aicore.app.phone

import java.security.SecureRandom

/** One loopback listener. An attended session borrows it or temporarily owns it. */
internal class LocalPhoneBridge(
    private val startNative: (String, String) -> Boolean,
    private val stopNative: () -> Unit,
    private val nativeRunning: () -> Boolean,
    private val listenerChanged: (String?) -> Unit = {},
) {
    companion object {
        val shared = LocalPhoneBridge({ bearer, pairingToken ->
            val endpoints = PhoneRuntimeEndpoints.current
            PhoneBridgeNative.start(bearer, pairingToken, PhoneAppTools.filesDir(), PhoneAppTools::class.java,
                endpoints.mcpPort, endpoints.pairPort)
        }, { PhoneBridgeNative.stop() }, { PhoneBridgeNative.isRunning() }, PhoneTunnel::listenerChanged)
    }

    private class Standby(val owner: Any, val bearer: String, val pairingToken: String)

    private var standby: Standby? = null
    private var runningStandby: Standby? = null
    private class Session(val owner: Any, val bearer: String)
    private var session: Session? = null
    private val random = SecureRandom()

    @Synchronized fun keepAvailable(owner: Any, bearer: String, admitted: () -> Boolean): Boolean {
        if (!admitted()) return false
        val current = standby
        if (current == null || current.owner !== owner || current.bearer != bearer) {
            val token = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            standby = Standby(owner, bearer, token)
        }
        session?.let { return it.bearer == bearer && nativeRunning() }
        return restoreStandby()
    }

    @Synchronized fun suspendAvailability(owner: Any) {
        if (standby?.owner !== owner) return
        standby = null
        if (session == null) stopStandby()
    }

    /** Returns the private pairing token for this visit. */
    @Synchronized fun open(owner: Any, bearer: String, freshPairingToken: String): String? {
        if (session != null) return null
        val running = runningStandby
        if (running != null && running.bearer == bearer && nativeRunning()) {
            session = Session(owner, bearer)
            return running.pairingToken
        }
        stopStandby()
        if (!startListener(bearer, freshPairingToken)) {
            restoreStandby()
            return null
        }
        session = Session(owner, bearer)
        return freshPairingToken
    }

    @Synchronized fun close(owner: Any, disconnected: Boolean) {
        if (session?.owner !== owner) return
        session = null
        if (!disconnected || runningStandby == null) {
            stopListener()
            runningStandby = null
        }
        restoreStandby()
    }

    private fun startListener(bearer: String, pairingToken: String): Boolean {
        if (!startNative(bearer, pairingToken)) return false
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

    private fun restoreStandby(): Boolean {
        val current = standby
        if (runningStandby != null && (runningStandby !== current || !nativeRunning())) stopStandby()
        if (current == null || runningStandby === current) return true
        if (!startListener(current.bearer, current.pairingToken)) return false
        runningStandby = current
        return true
    }
}
