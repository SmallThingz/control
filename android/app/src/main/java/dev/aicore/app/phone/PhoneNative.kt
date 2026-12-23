package dev.aicore.app.phone

internal object PhoneNative {
    init { System.loadLibrary("phone_bridge") }

    external fun allowedAction(target: String, name: String): Boolean
}
