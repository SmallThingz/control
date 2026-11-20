package dev.aicore.app.phone

internal object PhoneBridgeNative {
    init { System.loadLibrary("phone_bridge") }

    @JvmStatic external fun start(mcpToken: String, pairToken: String): Boolean
    @JvmStatic external fun stop()
    @JvmStatic external fun isRunning(): Boolean
}
