package dev.aicore.app.phone

import org.json.JSONObject

/** Holds the same receipt through a transport retry without upgrading its original authorization. */
internal class PhoneResultDelivery(
    report: JSONObject?,
    private val reportAllowed: (() -> Boolean)?,
    private val retryReportAllowed: (() -> Boolean)?,
    private val publishAllowed: (JSONObject, () -> Unit) -> Unit = { _, send -> send() },
) {
    val content: JSONObject? = report?.let { JSONObject(it.toString()) }
    private var allowedFirstSend: Boolean? = null

    fun send(deliver: (Boolean, JSONObject?) -> Unit): Boolean {
        val previous = allowedFirstSend
        val allowed = previous ?: (reportAllowed?.invoke() != false).also { allowedFirstSend = it }
        if (previous == true && content != null && retryReportAllowed?.invoke() != true) {
            throw PhoneResultAuthorizationLost()
        }
        if (allowed && content != null) publishAllowed(content) { deliver(true, content) }
        else deliver(allowed, content.takeIf { allowed })
        return allowed
    }
}
