package dev.aicore.app.phone

/** Quick mode observes the explicit Start's session; it never creates a standby or replacement Hub. */
internal object BackgroundBridgePolicy {
    fun allowsServiceStart(quick: Boolean, hasExplicitSession: Boolean): Boolean = !quick || hasExplicitSession
    fun allowsNewSession(quick: Boolean): Boolean = !quick

    fun checkListener(quick: Boolean, observeQuick: () -> Boolean, maintainNamed: () -> Boolean): Boolean =
        if (quick) observeQuick() else maintainNamed()
}
