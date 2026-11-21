package dev.aicore.app.phone.mcp

internal class AndroidMcpException(val code: String) : Exception(
    when (code) {
        "provider_disabled" -> "This Android integration is disabled in Control."
        "provider_forbidden" -> "The current Control client cannot use Android integrations."
        "provider_denied" -> "The provider has not granted access."
        "provider_consent_in_app" -> "Open the provider app to grant access, then enable it in Control."
        "provider_changed" -> "The Android integration changed. Enable it again."
        "provider_unavailable" -> "The Android integration is unavailable."
        "provider_protocol_error" -> "The Android integration returned an invalid response."
        "provider_rejected" -> "The Android integration rejected the request."
        "invalid_request" -> "The Android integration request is invalid."
        else -> "The Android integration could not complete the request."
    }
)
