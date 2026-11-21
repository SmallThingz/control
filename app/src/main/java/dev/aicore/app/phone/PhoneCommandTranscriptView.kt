package dev.aicore.app.phone

import android.content.Context
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSettingsRowStyle
import smallthingz.ui.text.NativeTypographyRole

/** Recycles the shared settings row. Only visible commands allocate or measure Android views. */
internal class PhoneCommandTranscriptView(
    private val context: Context,
    private val style: PhoneStyle,
) {
    private val rowStyle = NativeSettingsRowStyle(
        titleTextStyle = style.nativeTextStyle(NativeTypographyRole.BODY_SMALL),
        detailTextStyle = style.nativeTextStyle(NativeTypographyRole.BODY_MEDIUM),
    )
    private var snapshot = PhoneCommandSnapshot(emptyList(), 0L)
    private var touching = false
    private var accessibilityFocusedRow: Long? = null

    private val heading = style.text(context.getString(R.string.rc_command_transcript_title), secondary = true).apply {
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        isAccessibilityHeading = true
    }
    private val empty = style.text(context.getString(R.string.rc_command_transcript_empty), secondary = true)

    private val adapter = object : BaseAdapter() {
        override fun getCount() = snapshot.size
        override fun getItem(position: Int) = snapshot[position]
        override fun getItemId(position: Int) = getItem(position).id
        override fun hasStableIds() = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? TranscriptRow ?: TranscriptRow()
            row.show(getItem(position))
            return row
        }
    }
    private val list = object : ListView(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> touching = true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
            }
            return super.dispatchTouchEvent(event)
        }
    }.apply {
        divider = null
        cacheColorHint = android.graphics.Color.TRANSPARENT
        isSaveEnabled = false
        adapter = this@PhoneCommandTranscriptView.adapter
    }

    val view: View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        ViewCompat.setAccessibilityPaneTitle(this, context.getString(R.string.rc_command_transcript_title))
        addView(heading, LinearLayout.LayoutParams(-1, -2))
        addView(FrameLayout(context).apply {
            addView(list, FrameLayout.LayoutParams(-1, -1))
            addView(empty, FrameLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    fun setShown(shown: Boolean) {
        if (!shown) accessibilityFocusedRow = null
        view.visibility = if (shown) View.VISIBLE else View.GONE
    }

    fun bind(entries: PhoneCommandSnapshot) {
        val prior = snapshot
        if (prior == entries && prior.omittedCount == entries.omittedCount) return
        val sameIds = prior.size == entries.size &&
            (prior.isEmpty() || prior.first().id == entries.first().id && prior.last().id == entries.last().id)
        snapshot = entries
        if (sameIds) {
            for (index in 0 until list.childCount) {
                val row = list.getChildAt(index) as? TranscriptRow ?: continue
                // A preceding structural update may still be waiting for its ListView layout.
                val entry = entries.getOrNull(list.firstVisiblePosition + index)
                if (entry != null && entry.id == row.entry?.id) row.show(entry)
            }
        } else {
            val visibleRows = (0 until list.childCount).mapNotNull { list.getChildAt(it) as? TranscriptRow }
            val focused = visibleRows.firstOrNull { it.entry?.id == accessibilityFocusedRow || it.hasFocus() }
            val anchor = transcriptAnchor(
                focused?.entry?.id, focused?.top ?: 0, visibleRows.firstOrNull()?.entry?.id,
                visibleRows.firstOrNull()?.top ?: 0, !touching && !list.canScrollVertically(1),
            )
            adapter.notifyDataSetChanged()
            if (entries.isNotEmpty()) {
                if (anchor == null) list.setSelection(entries.lastIndex)
                else {
                    val position = entries.binarySearchBy(anchor.id) { it.id }
                    list.setSelectionFromTop(position.coerceAtLeast(0), if (position < 0) 0 else anchor.top)
                }
            }
        }
        empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        val omitted = entries.omittedCount
        val label = if (omitted > 0) context.resources.getQuantityString(
            R.plurals.rc_command_earlier_omitted, omitted.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), omitted,
        ) else context.getString(R.string.rc_command_transcript_title)
        if (!label.contentEquals(heading.text)) heading.text = label
    }

    private inner class TranscriptRow : NativeSettingsRow(
        this@PhoneCommandTranscriptView.context, this@PhoneCommandTranscriptView.style.componentPalette,
        this@PhoneCommandTranscriptView.rowStyle,
    ) {
        var entry: PhoneCommandEntry? = null
            private set

        init {
            for (label in listOf(titleView, detailView)) {
                label.maxLines = Int.MAX_VALUE
                label.ellipsize = null
                label.breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
                label.hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
            }
        }

        fun show(next: PhoneCommandEntry) {
            if (entry == next) return
            if (entry?.id != next.id && entry?.id == accessibilityFocusedRow) accessibilityFocusedRow = null
            entry = next
            bindEntry(next)
        }

        override fun requestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
            val sent = super.requestSendAccessibilityEvent(child, event)
            if (sent) when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED -> accessibilityFocusedRow = entry?.id
                AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED ->
                    if (accessibilityFocusedRow == entry?.id) accessibilityFocusedRow = null
                else -> Unit
            }
            return sent
        }
    }

    private fun NativeSettingsRow.bindEntry(entry: PhoneCommandEntry) {
        val mode = when (entry.mode) {
            "termux" -> "Termux"
            "android" -> "Android"
            "shizuku" -> "Shizuku"
            "root" -> "Root"
            else -> "Control"
        }
        val phase = when (entry.phase) {
            PhoneCommandPhase.QUEUED -> context.getString(R.string.rc_command_queued)
            PhoneCommandPhase.RUNNING -> context.getString(R.string.rc_command_running)
            PhoneCommandPhase.SUCCEEDED -> null
            PhoneCommandPhase.FAILED -> failedStatus(entry)
            PhoneCommandPhase.CANCELLED -> context.getString(R.string.rc_command_cancelled)
            PhoneCommandPhase.DENIED -> context.getString(R.string.rc_command_denied)
            PhoneCommandPhase.UNAVAILABLE -> context.getString(R.string.rc_command_unavailable)
            PhoneCommandPhase.NEEDS_USER -> context.getString(R.string.rc_command_needs_user)
            PhoneCommandPhase.UNKNOWN -> context.getString(R.string.rc_command_unknown)
        }
        val agent = entry.agentLabel?.let { context.getString(R.string.rc_log_reported_agent, it) }
            ?: context.getString(R.string.rc_log_agent_unknown)
        val backend = entry.executionUid?.let { context.getString(R.string.rc_log_execution_uid, mode, it) } ?: mode
        val folder = entry.workingDirectory?.let { context.getString(R.string.rc_log_folder, it) }
            ?: if (entry.hasWorkingDirectory) context.getString(R.string.rc_log_folder_unknown) else null
        val metadata = listOfNotNull(backend, agent, phase).joinToString(" · ")
        bind(title = if (folder == null) metadata else folder + "\n" + metadata, detail = entry.summary)
    }

    private fun failedStatus(entry: PhoneCommandEntry): String {
        entry.exitCode?.let { return context.getString(R.string.rc_command_exit_code, it) }
        entry.signal?.let { return context.getString(R.string.rc_command_signal, it) }
        return context.getString(R.string.rc_command_failed)
    }

}

internal data class TranscriptAnchor(val id: Long, val top: Int)

/** A null anchor follows the tail. An accessibility/keyboard reader takes priority. */
internal fun transcriptAnchor(
    focused: Long?, focusedTop: Int, first: Long?, firstTop: Int, followsEnd: Boolean,
): TranscriptAnchor? = when {
    focused != null -> TranscriptAnchor(focused, focusedTop)
    followsEnd || first == null -> null
    else -> TranscriptAnchor(first, firstTop)
}
