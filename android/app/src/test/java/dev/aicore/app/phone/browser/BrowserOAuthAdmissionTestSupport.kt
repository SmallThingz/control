package dev.aicore.app.phone.browser

internal fun BrowserOAuthLoopback.interceptTicket(address: String, providerOrigin: String?, redirect: Boolean,
    mainFrame: Boolean, method: String, now: Long, incomingSourceVerified: Boolean = false): BrowserOAuthLoopback.Ticket? =
    (intercept(address, providerOrigin, redirect, mainFrame, method, now, incomingSourceVerified) as? OAuthAdmission.Admitted)?.ticket
