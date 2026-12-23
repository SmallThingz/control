package app.smallthingz.injector

/** Holds a request to show review, never an approved replacement or an Activity callback. */
internal class PluginReplaceConfirmation<T> {
    data class Review<T>(val installationId: String, val candidate: T)
    private data class Pending<T>(val review: Review<T>, val inputRevision: Int, var waitedForSave: Boolean = false)
    private var pending: Pending<T>? = null
    private var flushing = false

    fun request(installationId: String, candidate: T, inputRevision: Int, flush: () -> Unit) {
        if (pending != null) return
        pending = Pending(Review(installationId, candidate), inputRevision)
        flushing = true
        try { flush() } catch (error: Throwable) { cancel(); throw error } finally { flushing = false }
    }

    fun resolve(installationId: String?, candidate: T?, inputRevision: Int,
        active: Boolean, ready: Boolean, saving: Boolean, failed: Boolean): Review<T>? {
        val request = pending ?: return null
        if (!active || installationId != request.review.installationId || candidate != request.review.candidate) {
            cancel(); return null
        }
        // flush can publish synchronously; the caller checks again when the entire flush returns.
        if (flushing) return null
        if (failed && (request.waitedForSave || saving)) { cancel(); return null }
        if (saving) { request.waitedForSave = true; return null }
        cancel()
        if (!ready || request.waitedForSave && (failed || inputRevision <= request.inputRevision)) return null
        return request.review
    }

    fun cancel() { pending = null }
}
