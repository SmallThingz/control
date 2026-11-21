package dev.aicore.app.phone

import android.content.Context
import android.text.TextUtils
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow

/** Presents the bounded session snapshot without reattaching rows that are still on screen. */
internal class PhoneCommandTranscriptView(
    private val context: Context,
    private val style: PhoneStyle,
) {
    private class Row(val view: NativeSettingsRow, var entry: PhoneCommandEntry)

    private val group = style.settingsGroup()
    private val rows = linkedMapOf<Long, Row>()
    private var snapshot: PhoneCommandSnapshot? = null
    private var pendingScroll: TranscriptScrollAnchor? = null
    private var touching = false
    private var accessibilityFocusedRow: Long? = null

    private val heading = style.text(context.getString(R.string.rc_command_transcript_title), secondary = true).apply {
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        isAccessibilityHeading = true
    }
    private val empty = style.text(context.getString(R.string.rc_command_transcript_empty), secondary = true)
    private val scroll = object : ScrollView(context) {
        private var layingOut = false

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            layingOut = true
            try {
                super.onLayout(changed, left, top, right, bottom)
                val anchor = pendingScroll ?: return
                pendingScroll = null
                val maximum = (group.height - (height - paddingTop - paddingBottom)).coerceAtLeast(0)
                scrollTo(0, transcriptScrollY(anchor, rowBounds(), maximum))
            } finally {
                layingOut = false
            }
        }

        override fun onScrollChanged(left: Int, top: Int, oldLeft: Int, oldTop: Int) {
            super.onScrollChanged(left, top, oldLeft, oldTop)
            if (!layingOut) pendingScroll = null
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> touching = true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
            }
            pendingScroll = null
            return super.dispatchTouchEvent(event)
        }

        override fun onGenericMotionEvent(event: MotionEvent): Boolean {
            pendingScroll = null
            return super.onGenericMotionEvent(event)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            pendingScroll = null
            return super.dispatchKeyEvent(event)
        }

        override fun requestChildFocus(child: View, focused: View) {
            pendingScroll = null
            super.requestChildFocus(child, focused)
        }
    }.apply { addView(group, FrameLayout.LayoutParams(-1, -2)) }

    val view: View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        ViewCompat.setAccessibilityPaneTitle(this, context.getString(R.string.rc_command_transcript_title))
        addView(heading, LinearLayout.LayoutParams(-1, -2))
        addView(FrameLayout(context).apply {
            addView(scroll, FrameLayout.LayoutParams(-1, -1))
            addView(empty, FrameLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    fun setShown(shown: Boolean) {
        if (!shown) accessibilityFocusedRow = null
        view.visibility = if (shown) View.VISIBLE else View.GONE
    }

    fun bind(entries: PhoneCommandSnapshot) {
        if (snapshot == entries && snapshot?.omittedCount == entries.omittedCount) return
        // Keep the first anchor if several command updates arrive before the next layout.
        if (entries.isEmpty()) pendingScroll = TranscriptScrollAnchor.End
        else if (pendingScroll == null) {
            val focusedRow = accessibilityFocusedRow ?: rows.entries.firstOrNull { it.value.view.hasFocus() }?.key
            pendingScroll = captureTranscriptScrollAnchor(
                scroll.scrollY, followsEnd = !touching && !scroll.canScrollVertically(1),
                rows = rowBounds(), focusedRowId = focusedRow,
            )
        }

        val present = entries.mapTo(hashSetOf()) { it.id }
        val old = rows.entries.iterator()
        while (old.hasNext()) {
            val (id, row) = old.next()
            if (id !in present) {
                if (accessibilityFocusedRow == id) accessibilityFocusedRow = null
                group.removeRow(row.view)
                old.remove()
            }
        }
        for (entry in entries) {
            val row = rows[entry.id]
            if (row == null) {
                val child = TranscriptRowView(entry.id)
                child.bindEntry(entry)
                group.addRow(child, NativeGroupLayout.LayoutParams(-1, -2).apply {
                    dividerTop = rows.isNotEmpty()
                })
                rows[entry.id] = Row(child, entry)
            } else if (row.entry != entry) {
                row.entry = entry
                row.view.bindEntry(entry)
            }
        }
        rows.values.firstOrNull()?.view?.let { first ->
            val params = first.layoutParams as NativeGroupLayout.LayoutParams
            if (params.dividerTop) first.layoutParams = params.apply { dividerTop = false }
        }
        empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        val omittedCount = entries.omittedCount
        val headingLabel = if (omittedCount > 0) {
            context.resources.getQuantityString(
                R.plurals.rc_command_earlier_omitted,
                omittedCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                omittedCount,
            )
        } else context.getString(R.string.rc_command_transcript_title)
        if (!headingLabel.contentEquals(heading.text)) heading.text = headingLabel
        snapshot = entries
        scroll.requestLayout()
    }

    private inner class TranscriptRowView(private val entryId: Long) : NativeSettingsRow(
        this@PhoneCommandTranscriptView.context, this@PhoneCommandTranscriptView.style.componentPalette,
    ) {
        override fun requestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
            val sent = super.requestSendAccessibilityEvent(child, event)
            if (sent) when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED -> {
                    accessibilityFocusedRow = entryId
                    pendingScroll = null
                }
                AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED ->
                    if (accessibilityFocusedRow == entryId) accessibilityFocusedRow = null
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
            else -> null
        }
        val phase = when (entry.phase) {
            PhoneCommandPhase.QUEUED -> context.getString(R.string.rc_command_queued)
            PhoneCommandPhase.RUNNING -> context.getString(R.string.rc_command_running)
            PhoneCommandPhase.SUCCEEDED -> context.getString(R.string.rc_command_succeeded)
            PhoneCommandPhase.FAILED -> failedStatus(entry)
            PhoneCommandPhase.CANCELLED -> context.getString(R.string.rc_command_cancelled)
            PhoneCommandPhase.DENIED -> context.getString(R.string.rc_command_denied)
            PhoneCommandPhase.UNAVAILABLE -> context.getString(R.string.rc_command_unavailable)
            PhoneCommandPhase.NEEDS_USER -> context.getString(R.string.rc_command_needs_user)
            PhoneCommandPhase.UNKNOWN -> context.getString(R.string.rc_command_unknown)
        }
        bind(title = entry.summary, detail = mode, value = phase)
    }

    private fun failedStatus(entry: PhoneCommandEntry): String {
        entry.exitCode?.let { return context.getString(R.string.rc_command_exit_code, it) }
        entry.signal?.let { return context.getString(R.string.rc_command_signal, it) }
        return context.getString(R.string.rc_command_failed)
    }

    private fun rowBounds() = rows.map { (id, row) -> TranscriptRowBounds(id, row.view.top, row.view.bottom) }
}

internal data class TranscriptRowBounds(val id: Long, val top: Int, val bottom: Int)

internal sealed interface TranscriptScrollAnchor {
    data object End : TranscriptScrollAnchor
    data class Row(val id: Long, val offset: Int) : TranscriptScrollAnchor
    data class Position(val y: Int) : TranscriptScrollAnchor
}

internal fun captureTranscriptScrollAnchor(
    scrollY: Int,
    followsEnd: Boolean,
    rows: List<TranscriptRowBounds>,
    focusedRowId: Long? = null,
): TranscriptScrollAnchor {
    rows.firstOrNull { it.id == focusedRowId }?.let { focused ->
        return TranscriptScrollAnchor.Row(focused.id, scrollY - focused.top)
    }
    if (followsEnd) return TranscriptScrollAnchor.End
    val firstVisible = rows.firstOrNull { it.bottom > scrollY }
    return if (firstVisible == null) TranscriptScrollAnchor.Position(scrollY)
    else TranscriptScrollAnchor.Row(firstVisible.id, scrollY - firstVisible.top)
}

internal fun transcriptScrollY(anchor: TranscriptScrollAnchor, rows: List<TranscriptRowBounds>, maximum: Int): Int {
    val y = when (anchor) {
        TranscriptScrollAnchor.End -> maximum
        is TranscriptScrollAnchor.Row -> rows.firstOrNull { it.id == anchor.id }?.let { it.top + anchor.offset } ?: 0
        is TranscriptScrollAnchor.Position -> anchor.y
    }
    return y.coerceIn(0, maximum)
}
