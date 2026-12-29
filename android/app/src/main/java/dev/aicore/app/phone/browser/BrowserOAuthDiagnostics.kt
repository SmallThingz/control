package dev.aicore.app.phone.browser

import android.content.Context
import dev.aicore.app.R

/** Localized diagnostics never include provider URLs, callback queries, states, or exception messages. */
internal fun OAuthAdmissionFailure.messageRes(): Int = when (this) {
    OAuthAdmissionFailure.NO_RECEIPT -> R.string.browser_oauth_no_receipt
    OAuthAdmissionFailure.EXPIRED -> R.string.browser_oauth_expired
    OAuthAdmissionFailure.OWNER_CHANGED -> R.string.browser_oauth_owner_changed
    OAuthAdmissionFailure.NOT_REDIRECT -> R.string.browser_oauth_navigation_not_redirect
    OAuthAdmissionFailure.NOT_MAIN_FRAME -> R.string.browser_oauth_not_main_frame
    OAuthAdmissionFailure.WRONG_METHOD -> R.string.browser_oauth_wrong_method
    OAuthAdmissionFailure.WRONG_PROVIDER -> R.string.browser_oauth_wrong_provider
    OAuthAdmissionFailure.MALFORMED_URL -> R.string.browser_oauth_malformed_url
    OAuthAdmissionFailure.WRONG_SCHEME -> R.string.browser_oauth_wrong_scheme
    OAuthAdmissionFailure.WRONG_HOST -> R.string.browser_oauth_wrong_host
    OAuthAdmissionFailure.WRONG_PORT -> R.string.browser_oauth_wrong_port
    OAuthAdmissionFailure.WRONG_PATH -> R.string.browser_oauth_wrong_path
    OAuthAdmissionFailure.WRONG_ENDPOINT -> R.string.browser_oauth_wrong_endpoint
    OAuthAdmissionFailure.MALFORMED_RESPONSE -> R.string.browser_oauth_malformed_response
    OAuthAdmissionFailure.TOKEN_RESPONSE -> R.string.browser_oauth_token_response
    OAuthAdmissionFailure.MISSING_STATE -> R.string.browser_oauth_missing_state
    OAuthAdmissionFailure.INVALID_STATE -> R.string.browser_oauth_invalid_state
    OAuthAdmissionFailure.STATE_MISMATCH -> R.string.browser_oauth_state_mismatch
    OAuthAdmissionFailure.INVALID_RESPONSE -> R.string.browser_oauth_invalid_response
    OAuthAdmissionFailure.WRONG_BASE_QUERY -> R.string.browser_oauth_wrong_parameters
    OAuthAdmissionFailure.CHROME_UNAVAILABLE -> R.string.browser_oauth_browser_unavailable
}

private fun OAuthTransportStage.messageRes(): Int = when (this) {
    OAuthTransportStage.CONNECT -> R.string.browser_oauth_stage_connect
    OAuthTransportStage.WRITE -> R.string.browser_oauth_stage_send
    OAuthTransportStage.READ -> R.string.browser_oauth_stage_receive
}

internal fun OAuthDeliveryResult.feedback(context: Context): String? = when (this) {
    OAuthDeliveryResult.Delivered -> context.getString(R.string.browser_oauth_return_sent)
    OAuthDeliveryResult.Consumed -> context.getString(R.string.browser_oauth_no_receipt)
    OAuthDeliveryResult.Cancelled -> null // An obsolete owner must not present an error.
    OAuthDeliveryResult.ReceiverClosed -> context.getString(R.string.browser_oauth_receiver_closed)
    OAuthDeliveryResult.InvalidStatus -> context.getString(R.string.browser_oauth_invalid_status)
    OAuthDeliveryResult.PermissionDenied -> context.getString(R.string.browser_oauth_permission)
    is OAuthDeliveryResult.Timeout -> context.getString(R.string.browser_oauth_timeout, context.getString(stage.messageRes()))
    is OAuthDeliveryResult.IoFailure -> context.getString(R.string.browser_oauth_io_failure, context.getString(stage.messageRes()))
    is OAuthDeliveryResult.HttpFailure -> context.getString(R.string.browser_oauth_http_failure, status)
}
