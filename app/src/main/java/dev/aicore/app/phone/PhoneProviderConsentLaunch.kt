package dev.aicore.app.phone

import android.app.Activity
import android.app.ActivityOptions
import android.os.Build
import dev.aicore.app.phone.mcp.AndroidMcpEnableRequest
import dev.aicore.app.phone.mcp.AndroidMcpException

/** Launch the verified provider intent from its current foreground approval or Settings attempt. */
internal fun Activity.launchProviderConsent(
    request: AndroidMcpEnableRequest,
    requestCode: Int,
    resumed: Boolean,
    userReviewed: Boolean,
) {
    if (!resumed || isFinishing || isDestroyed || !hasWindowFocus() || !phoneActionUnlocked()) {
        throw AndroidMcpException("provider_forbidden")
    }
    val sender = requireNotNull(request.consent).intentSender
    if (userReviewed && Build.VERSION.SDK_INT >= 34) {
        val mode = if (Build.VERSION.SDK_INT >= 36) ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
        else ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        val options = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(mode)
        startIntentSenderForResult(sender, requestCode, null, 0, 0, 0, options.toBundle())
    } else {
        startIntentSenderForResult(sender, requestCode, null, 0, 0, 0)
    }
}
