package app.smallthingz.injector

import android.content.Context
import app.smallthingz.mcp.provider.McpCall
import app.smallthingz.mcp.provider.McpProviderService

/** Possession is explicit: an identity or an approval-list row is never executable authority. */
internal fun interface ControlAuthorization {
    fun requireAccess()
}

internal class ControlJobAuthorization private constructor(
    private val context: Context,
    val jobId: String,
    val reference: String,
) : ControlAuthorization {
    override fun requireAccess() = McpProviderService.requireJobAccess(
        context, ControlProvider::class.java, jobId, reference)

    fun release() = McpProviderService.releaseJobAccess(context, ControlProvider::class.java, jobId, reference)

    companion object {
        /** Must run on the admitted handler thread, before the durable receipt and any enqueue. */
        fun capture(context: Context, call: McpCall, jobId: String): ControlJobAuthorization =
            ControlJobAuthorization(context.applicationContext, jobId, call.captureForJob(jobId))
    }
}
