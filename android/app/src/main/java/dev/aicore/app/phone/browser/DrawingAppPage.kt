package dev.aicore.app.phone.browser

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneStyle
import java.io.Closeable
import smallthingz.ui.reverb.ReverbDrawingForm
import smallthingz.ui.reverb.ReverbDrawingFormSpec

/** Main-thread viewer owner. Drafts belong to this snapshot; only an admitted activation sends. */
internal class DrawingAppPage(
    private val context: Context,
    style: PhoneStyle,
    spec: ReverbDrawingFormSpec,
    private val admitted: () -> Boolean,
    private val onSubmit: (Map<String, String>, (Result<String>) -> Unit) -> Closeable,
) : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    private var enabled = false
    private var generation = 0L
    private var pending: Closeable? = null
    private val form = ReverbDrawingForm(context, { style.reverbTheme }, spec,
        context.getString(R.string.rc_diag_invalid_request), ::submit)
    val view get() = form.view

    fun snapshotDraft(): Bundle = if (closed) Bundle() else form.snapshotDraft()
    fun restoreDraft(draft: Bundle): Boolean = !closed && form.restoreDraft(draft)

    /** The owner must disable on admission/lease loss, including suspension of the displayed revision. */
    fun setSubmissionEnabled(value: Boolean) {
        if (closed) return
        enabled = value
        if (!value) cancel()
        bindAction()
    }

    private fun bindAction() = form.bindSubmissionEnabled(enabled && !closed && pending == null)

    private fun submit() {
        if (closed || !enabled || pending != null || !view.isShown || !view.hasWindowFocus() || !admitted()) return
        val values = form.submissionValues() ?: return
        val ticket = ++generation
        form.hideResult()
        try {
            val request = onSubmit(values) { outcome ->
                main.post {
                    if (ticket == generation && !closed) {
                        pending = null
                        if (enabled && admitted()) showResult(outcome)
                        bindAction()
                    }
                }
            }
            if (ticket == generation) pending = request else request.close()
        } catch (e: Exception) {
            if (ticket == generation) showResult(Result.failure(e))
        }
        bindAction()
    }

    private fun showResult(outcome: Result<String>) {
        form.showResult(outcome.getOrElse { context.getString(R.string.rc_diag_request_failed) })
    }

    private fun cancel() {
        generation++
        val request = pending
        pending = null
        request?.close()
    }

    override fun close() {
        if (closed) return
        closed = true
        cancel()
        form.close()
    }
}
