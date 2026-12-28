package dev.aicore.app.phone.browser

import smallthingz.ui.reverb.ReverbDownloadAction
import smallthingz.ui.reverb.ReverbDownloadRow
import smallthingz.ui.reverb.ReverbDownloadState

internal const val BROWSER_DOWNLOAD_CANCEL_ACTION = "dev.aicore.app.phone.browser.CANCEL_DOWNLOAD"

/** A foreground notification belongs to an immutable transfer attempt, not
 * a particular display revision. ACTIVE pause-capability changes can advance
 * that revision while the old notification is still on screen. Admit only
 * cancellation of the exact current attempt; all other dashboard actions
 * continue to require their exact presentation revision. */
internal fun browserDownloadNotificationCancelRevision(
    action: String, id: Int, presentedRevision: Long,
    attemptId: Int, attemptNonce: String, current: ReverbDownloadRow?,
    ownsActiveAttempt: Boolean,
): Long? {
    if (!ownsActiveAttempt || id != attemptId || presentedRevision < 0 ||
        action != "$BROWSER_DOWNLOAD_CANCEL_ACTION:$id:$presentedRevision:$attemptNonce") return null
    return current?.takeIf {
        it.id == attemptId.toString() && it.state == ReverbDownloadState.ACTIVE &&
            presentedRevision <= it.revision && ReverbDownloadAction.CANCEL in it.actions()
    }?.revision
}
