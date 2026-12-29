package dev.aicore.app.phone

internal object PhoneBridgeNative {
    init { System.loadLibrary("phone_bridge") }

    /** Shared pure portable settings merge; no Provider or file IO. */
    @JvmStatic external fun portableSyncPlan(request: String): String?

    @JvmStatic external fun start(mcpToken: String, pairToken: String, appFilesDir: String?,
        topicsBridge: Class<*>, mcpPort: Int, pairPort: Int): Boolean
    @JvmStatic external fun startWithAuth(mcpToken: String, pairToken: String, appFilesDir: String,
        topicsBridge: Class<*>, mcpPort: Int, pairPort: Int, authJson: String): Boolean
    /** Static bearer MCP on the selected IP and port. Pairing always binds IPv4 loopback. */
    @JvmStatic external fun startLocal(mcpToken: String, pairToken: String, appFilesDir: String,
        topicsBridge: Class<*>, mcpHost: String, mcpPort: Int, pairPort: Int, publicOrigin: String? = null): Boolean
    /** Null means busy or failed. A successful receipt is issued only after both loopback binds. */
    @JvmStatic external fun beginPendingOAuth(mcpToken: String, pairToken: String, appFilesDir: String,
        topicsBridge: Class<*>, mcpPort: Int, pairPort: Int, configJson: String): String?
    @JvmStatic external fun activatePendingOAuth(nativeLease: String, generation: Long, canonicalOrigin: String): Int
    @JvmStatic external fun closeOAuthGate(nativeLease: String, generation: Long): Boolean
    @JvmStatic external fun stopOwnedListener(nativeLease: String, generation: Long): Boolean
    @JvmStatic external fun pendingOAuthConsents(nativeLease: String, generation: Long, session: String): String?
    @JvmStatic external fun decideOAuthConsent(nativeLease: String, generation: Long, session: String,
        transaction: String, capability: String, allow: Boolean): Boolean
    @JvmStatic external fun withToolDataLock(action: Runnable): Boolean
    @JvmStatic external fun prepareAppStorage()
    @JvmStatic external fun stop()
    @JvmStatic external fun isRunning(): Boolean
}
