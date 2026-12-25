package dev.aicore.app.phone.browser

import android.app.Activity
import android.content.Intent

/**
 * Android has no universal third-party "download this URL" protocol. Offer
 * the system link-share chooser only after an exact explicit review. Never
 * attach WebView cookies, referrer, authorization, user-agent, or grants.
 * Query-bearing links may be signed capabilities and are restart/built-in
 * only under this conservative policy; no automatic stripping or export.
 */
internal class BrowserExternalDownloadLink private constructor(val reviewedAddress: String) {
    private var consumed = false

    companion object {
        fun from(request: BrowserDownloadRequest): BrowserExternalDownloadLink? {
            val uri = browserDownloadUri(request.url.toASCIIString()) ?: return null
            if (uri.rawQuery != null || !uri.scheme.equals("https", true)) return null
            return BrowserExternalDownloadLink(uri.toASCIIString())
        }
    }

    // The calling browser's existing shared confirmation sheet displays
    // reviewedAddress in full, warns that no login/session data is sent, and
    // invokes only its current document/owner-bound confirmation callback.
    fun reviewDetail(localizedWarning: String): String = "$reviewedAddress\n\n$localizedWarning"

    @Synchronized
    fun reviewedIntent(exactDisplayedAddress: String, ownerAdmits: () -> Boolean): Intent? {
        if (consumed || exactDisplayedAddress != reviewedAddress) return null
        consumed = true
        if (!ownerAdmits()) return null
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, reviewedAddress)
        }
    }

    fun launchReviewed(activity: Activity, exactDisplayedAddress: String, chooserTitle: String,
        ownerAdmits: () -> Boolean): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        val intent = reviewedIntent(exactDisplayedAddress, ownerAdmits) ?: return false
        // Chooser is intentional user interaction; a receiving app may not
        // actually be a download manager or support authenticated links.
        return runCatching {
            activity.startActivity(Intent.createChooser(intent, chooserTitle))
            true
        }.getOrDefault(false)
    }
}
