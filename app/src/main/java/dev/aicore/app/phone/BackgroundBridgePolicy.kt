package dev.aicore.app.phone

/** Quick recovery may open one session. Listener checks only observe its owned lease. */
internal object BackgroundBridgePolicy {
    fun allowsServiceStart(quick: Boolean, hasExplicitSession: Boolean): Boolean = !quick || hasExplicitSession
    fun allowsNewSession(quick: Boolean, matchingQuickRecovery: Boolean = false): Boolean = !quick || matchingQuickRecovery

    fun checkListener(quick: Boolean, observeQuick: () -> Boolean, maintainNamed: () -> Boolean): Boolean =
        if (quick) observeQuick() else maintainNamed()
}
