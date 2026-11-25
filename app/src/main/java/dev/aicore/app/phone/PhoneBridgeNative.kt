package dev.aicore.app.phone

internal object PhoneBridgeNative {
    init { System.loadLibrary("phone_bridge") }

    @JvmStatic external fun start(mcpToken: String, pairToken: String, appFilesDir: String?,
        topicsBridge: Class<*>, mcpPort: Int, pairPort: Int): Boolean
    @JvmStatic external fun startWithAuth(mcpToken: String, pairToken: String, appFilesDir: String,
        topicsBridge: Class<*>, mcpPort: Int, pairPort: Int, authJson: String): Boolean
    @JvmStatic external fun withToolDataLock(action: Runnable): Boolean
    @JvmStatic external fun prepareAppStorage()
    @JvmStatic external fun stop()
    @JvmStatic external fun isRunning(): Boolean
}
