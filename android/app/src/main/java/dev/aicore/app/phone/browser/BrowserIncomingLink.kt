package dev.aicore.app.phone.browser

/** Activity-owned pending browser entry. ACTION_VIEW alone is not receiver
 * authority: the original HTTPS authorization, exact loopback/state/PKCE and
 * actual owned renderer redirect establish the one-shot callback. Google
 * retains its external-browser choice. Ordinary links are unchanged. */
internal class BrowserIncomingLink private constructor(
    private var address: String?, val kind: Kind, private val started: Long,
) {
    enum class Kind { ORDINARY, SENSITIVE, GOOGLE, INVALID_GOOGLE }
    enum class GooglePageEntry { ORDINARY, REFUSE, REVIEW }
    enum class RejectedEntry { CALLBACK_NOT_REDIRECT, MALFORMED_AUTHORIZATION, UNSUPPORTED_ADDRESS }

    val sensitive get() = kind != Kind.ORDINARY
    private var active = true

    fun live(now: Long): Boolean = active && (kind == Kind.ORDINARY ||
        now >= started && now - started < SENSITIVE_LIFETIME_MS)

    fun remaining(now: Long): Long =
        if (!live(now) || !sensitive) 0L else SENSITIVE_LIFETIME_MS - (now - started)

    fun persistable(): String? = address?.takeIf { active && !sensitive }

    fun takeNavigation(now: Long): String? =
        if (kind == Kind.ORDINARY || kind == Kind.SENSITIVE) take(now) else null

    fun takeGoogle(now: Long): String? = if (kind == Kind.GOOGLE) take(now) else null

    private fun take(now: Long): String? {
        val result = address?.takeIf { live(now) }
        retire()
        return result
    }

    fun retire() {
        active = false
        address = null
    }

    companion object {
        private const val SENSITIVE_LIFETIME_MS = 30_000L

        /** Keep the already-admitted page action/modal; a new unstarted
         * authorization must not silently replace it. */
        fun reviewBlocked(existingReview: Boolean, chromeOccupied: Boolean, pagePrompt: () -> Boolean) =
            existingReview || chromeOccupied || pagePrompt()

        /** Only this exact unstarted incoming review may yield to an
         * already-admitted page action. No other modal is preemptable. */
        fun pageActionChromeAvailable(popup: Any?, incomingPopup: Any?, incomingReview: Boolean,
            confirmationShowing: Boolean, pendingModalAction: Boolean): Boolean =
            !confirmationShowing && !pendingModalAction &&
                (popup == null || incomingReview && incomingPopup != null && popup === incomingPopup)

        fun redactIntent(raw: String?): Boolean = incomingGoogleAuthorizationEndpoint(raw) ||
            incomingLocalOAuthCallback(raw) || sensitiveOAuthAddress(raw)

        /** Check the original and any normalized spelling once before
         * creating a new pending browser arrival or retaining its Intent. */
        fun matchesRetainedResponse(raw: String?, normalized: String?, matches: (String) -> Boolean): Boolean =
            raw?.let(matches) == true || normalized != raw && normalized?.let(matches) == true

        /** Only consulted after receive() actually rejected the entry. The caller
         * retains this static category, never the rejected Intent or its URL. */
        fun rejectedEntry(raw: String?, normalized: String?, retainedResponse: Boolean): RejectedEntry = when {
            retainedResponse || incomingLocalOAuthCallback(raw) || incomingLocalOAuthCallback(normalized) ->
                RejectedEntry.CALLBACK_NOT_REDIRECT
            normalized != null && raw != normalized &&
                (explicitOAuthAuthorizationEndpoint(normalized) || genericLoopbackAuthorization(normalized)) ->
                RejectedEntry.MALFORMED_AUTHORIZATION
            else -> RejectedEntry.UNSUPPORTED_ADDRESS
        }

        /** Only an admitted ordinary URL can retain the original Activity
         * Intent, including its extras. Malformed/unsupported input is not
         * assumed harmless just because it failed URI parsing. */
        fun mayRetainOrdinaryIntent(raw: String?, normalized: String?, retainedResponse: Boolean = false): Boolean =
            !retainedResponse && raw != null && normalized != null && !redactIntent(raw) && !redactIntent(normalized)

        /** Any exact initial provider endpoint is blocked in WebView. Only
         * a current top-level GET can even be considered for a review; the
         * existing browser gesture/owner checks still supply actual admission. */
        fun googlePageEntry(address: String, rendererCurrent: Boolean, mainFrame: Boolean,
            method: String): GooglePageEntry = when {
            !incomingGoogleAuthorizationEndpoint(address) -> GooglePageEntry.ORDINARY
            rendererCurrent && mainFrame && method == "GET" -> GooglePageEntry.REVIEW
            else -> GooglePageEntry.REFUSE
        }

        /** Same strict entry receipt for an initial navigation originating in
         * Control, not a new authority to launch or deliver a callback. A valid
         * exact endpoint without current user/owner admission is refused. */
        fun browserGoogleNavigation(raw: String?, normalized: String?, admitted: Boolean,
            now: Long): BrowserIncomingLink? {
            if (!incomingGoogleAuthorizationEndpoint(raw) && !incomingGoogleAuthorizationEndpoint(normalized)) return null
            if (!admitted) return BrowserIncomingLink(null, Kind.INVALID_GOOGLE, now)
            return receive(raw, normalized, now)
        }

        fun receive(raw: String?, normalized: String?, now: Long, retainedResponse: Boolean = false): BrowserIncomingLink? {
            if (retainedResponse || incomingLocalOAuthCallback(raw) || incomingLocalOAuthCallback(normalized)) return null
            if (incomingGoogleAuthorizationEndpoint(raw) || incomingGoogleAuthorizationEndpoint(normalized)) {
                // Only the original, unmodified ASCII authorization entry may leave
                // Control. A malformed request is reported, never loaded/replayed.
                val valid = raw != null && raw == normalized && validGoogleOAuthAuthorizationEntry(raw)
                return BrowserIncomingLink(if (valid) raw else null,
                    if (valid) Kind.GOOGLE else Kind.INVALID_GOOGLE, now)
            }
            val url = normalized ?: return null
            if (raw != url && (explicitOAuthAuthorizationEndpoint(url) || genericLoopbackAuthorization(url))) return null
            return BrowserIncomingLink(url,
                if (redactIntent(raw) || redactIntent(url)) Kind.SENSITIVE else Kind.ORDINARY, now)
        }

        fun restore(saved: String?, now: Long): BrowserIncomingLink? {
            if (redactIntent(saved)) return null
            return BrowserAddress.restorableUrl(saved)?.let { receive(it, it, now) }
        }
    }
}
