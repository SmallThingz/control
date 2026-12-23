package dev.aicore.app.phone

import android.app.Activity
import android.view.View
import android.widget.LinearLayout
import dev.aicore.app.R
import smallthingz.ui.components.NativeDialogEdge
import smallthingz.ui.components.NativePermissionDialog

/** Foreground, user-operated consent. Client metadata is descriptive, never proof of identity. */
internal class PhoneOAuthConsent(
    private val activity: Activity,
    private val admitted: (PhoneSession) -> Boolean,
    private val decide: (PhoneSession, View, PendingOAuthConsent, Boolean) -> Boolean,
) : AutoCloseable {
    private class Showing(val owner: PhoneSession, val consent: PendingOAuthConsent, val body: View) {
        var dialog: NativePermissionDialog? = null
    }
    private var showing: Showing? = null
    private var dismissedOwner: PhoneSession? = null
    private var dismissedTransaction: String? = null

    fun refresh(owner: PhoneSession, consent: PendingOAuthConsent?) {
        if (!admitted(owner) || consent == null || consent.lease.closed.get()) {
            pause()
            return
        }
        val previous = showing
        if (previous?.owner === owner && previous.consent.lease === consent.lease &&
            previous.consent.transaction == consent.transaction) return
        pause()
        if (dismissedOwner === owner && dismissedTransaction == consent.transaction) return
        val style = PhoneStyle(activity)
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            fun detail(label: Int, value: String) {
                addView(style.text(activity.getString(label), secondary = true))
                addView(style.text(value).apply {
                    // No links, markup or remote views are interpreted in an authorization prompt.
                    setTextIsSelectable(true)
                    filterTouchesWhenObscured = true
                })
            }
            addView(style.text(activity.getString(R.string.rc_oauth_consent_explanation)))
            detail(R.string.rc_oauth_consent_client, consent.clientId)
            detail(R.string.rc_oauth_consent_server, consent.origin)
            detail(R.string.rc_oauth_consent_resource, consent.resource)
            detail(R.string.rc_oauth_consent_redirect, consent.redirectUri)
            detail(R.string.rc_oauth_consent_scope, consent.scope)
        }
        val current = Showing(owner, consent, body)
        showing = current
        fun respond(allow: Boolean) {
            if (showing !== current || !admitted(owner)) { pause(); return }
            // The dialog must still own focus while the native decision is checked.
            if (decide(owner, body, consent, allow)) {
                pause()
            } else {
                current.dialog?.setBusy(false)
                current.dialog?.setAllowEnabled(false)
                current.dialog?.setError(activity.getString(R.string.rc_oauth_consent_unavailable))
            }
        }
        current.dialog = NativePermissionDialog(activity, style.reverbTheme.controlTheme,
            style.requestIcon(),
            activity.getString(R.string.app_name),
            activity.getString(R.string.rc_oauth_consent_title),
            activity.getString(R.string.agent_requests_reject), activity.getString(R.string.agent_requests_approve),
            scopeBody = body, onDeny = { respond(false) }, onAllow = { respond(true) },
            onCancel = {
                // Back/outside dismissal never authorizes. Keep this request silent until it
                // expires or another request arrives; explicit Deny is the negative decision.
                dismissedOwner = owner
                dismissedTransaction = consent.transaction
                pause()
            })
        current.dialog?.showAtEdge(NativeDialogEdge.BOTTOM)
    }

    fun ownsSurface(owner: PhoneSession, surface: View, consent: PendingOAuthConsent): Boolean =
        showing?.let { it.owner === owner && it.body === surface && it.consent === consent && admitted(owner) } == true

    fun pause() {
        val previous = showing
        showing = null
        previous?.dialog?.dismiss()
    }

    override fun close() {
        pause()
        dismissedOwner = null
        dismissedTransaction = null
    }
}
