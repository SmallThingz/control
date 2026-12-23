package dev.aicore.app.phone

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import androidx.core.text.BidiFormatter
import androidx.core.text.TextDirectionHeuristicsCompat
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.reverb.ReverbCommandFullText
import smallthingz.ui.reverb.ReverbCommandFullTextBody
import smallthingz.ui.reverb.ReverbCommandNotice
import smallthingz.ui.reverb.ReverbCommandRecord
import smallthingz.ui.reverb.ReverbCommandRecordLabels
import smallthingz.ui.reverb.ReverbCommandRecordView
import smallthingz.ui.reverb.ReverbCommandTranscriptFrame
import smallthingz.ui.reverb.ReverbCommandTranscriptList

/** Owns command presentation data and reader position; shared Reverb components own the visuals. */
internal class PhoneCommandTranscriptView(
    private val context: Context,
    private val style: PhoneStyle,
) {
    private val bidi = BidiFormatter.getInstance(context.resources.configuration.locales[0])
    // Isolate technical values only in display labels; never rewrite retained commands or outputs.
    private fun technicalLabel(value: String): String = bidi.unicodeWrap(value, TextDirectionHeuristicsCompat.LTR) ?: value

    private val rowLabels = ReverbCommandRecordLabels(
        readFull = context.getString(R.string.rc_command_view_full),
        outputHeading = context.getString(R.string.rc_command_output_heading),
        expanded = context.getString(R.string.rc_command_expanded),
        collapsed = context.getString(R.string.rc_command_collapsed),
    )
    private var snapshot = PhoneCommandSnapshot(emptyList(), 0L)
    private var positions = TranscriptListPositions(0, 0)
    private var touching = false
    private var scrollState = AbsListView.OnScrollListener.SCROLL_STATE_IDLE
    private var navigating = false
    private var layingOutList = false
    private var userNavigationAnchor: Pair<Int, Int>? = null
    private var deferredSnapshot: PhoneCommandSnapshot? = null
    private val bindDeferredSnapshot = Runnable { deferredSnapshot?.let(::bind) }
    private var gestureAnchor: Pair<Int, Int>? = null
    private var tailSelection: Triple<Long, Int, Int>? = null
    private var tailAlignmentPending = false
    private val tail = TranscriptTailFollow()
    private val alignTail = Runnable { alignTranscriptTail() }
    private var accessibilityFocusedRow: Long? = null
    private var expandedId: Long? = null
    private var pendingAnchor: TranscriptAnchor? = null
    private var pendingOmissionTop: Int? = null
    private data class OpeningRow(val id: Long, val originalTop: Int)
    private var openingRow: OpeningRow? = null
    private var commandDialog: Pair<Long, NativeActionSheet>? = null

    private var omissionLabel = ""

    private val adapter = object : BaseAdapter() {
        override fun getCount() = positions.count
        override fun getItem(position: Int): PhoneCommandEntry? = snapshot.getOrNull(positions.commandIndex(position))
        override fun getItemId(position: Int) = getItem(position)?.id ?: TRANSCRIPT_OMISSION_ID
        override fun hasStableIds() = true
        override fun getViewTypeCount() = 2
        // ListView caches this when it installs the adapter, even before any commands arrive.
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = positions.isEnabled(position)
        override fun getItemViewType(position: Int) = if (positions.isOmission(position)) 0 else 1

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val entry = getItem(position)
            if (entry == null) {
                val notice = convertView as? ReverbCommandNotice
                    ?: ReverbCommandNotice(context, style.reverbTheme, omission = true)
                notice.bind(omissionLabel)
                return notice
            }
            val row = convertView as? TranscriptRow ?: TranscriptRow()
            row.setGroupEdges(positions.commandIndex(position) == 0, position == count - 1)
            row.show(entry)
            return row
        }
    }
    private val list: ReverbCommandTranscriptList = object : ReverbCommandTranscriptList(context,
        beforeViewportLayout = ::beforeTranscriptLayout, afterViewportLayout = ::afterTranscriptLayout,
    ) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touching = true
                    openingRow = null
                }
            }
            return super.dispatchTouchEvent(event).also {
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    touching = false
                    scheduleTailAlignment()
                }
            }
        }

        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
            if (event.actionMasked != MotionEvent.ACTION_SCROLL) return super.dispatchGenericMotionEvent(event)
            return withScrollInput { super.dispatchGenericMotionEvent(event) }
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.action != KeyEvent.ACTION_DOWN || event.keyCode !in transcriptScrollKeys) {
                return super.dispatchKeyEvent(event)
            }
            return withScrollInput {
                super.dispatchKeyEvent(event).also {
                    if (event.keyCode == KeyEvent.KEYCODE_MOVE_END && childCount > 0 && !isLayoutRequested && transcriptAtTail()) {
                        tail.userScrolled(atTail = true, towardHistory = false)
                    }
                }
            }
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            val scrolling = when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id,
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_TO_POSITION.id -> true
                else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_UP.id ||
                        action == AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_DOWN.id)
            }
            return if (scrolling) withScrollInput { super.performAccessibilityAction(action, arguments) }
            else super.performAccessibilityAction(action, arguments)
        }

        override fun layoutChildren() {
            layingOutList = true
            try {
                super.layoutChildren()
            } finally {
                layingOutList = false
            }
        }
    }.apply {
        isSaveEnabled = false
        setRecyclerListener { (it as? TranscriptRow)?.recycleEntry() }
        adapter = this@PhoneCommandTranscriptView.adapter
    }

    init {
        // Registration can synchronously invoke onScroll. Assign list before installing it.
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, state: Int) {
                scrollState = state
                if (state == AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
                    gestureAnchor = null
                    scheduleTailAlignment()
                } else if (gestureAnchor == null) {
                    gestureAnchor = scrollPosition()
                }
            }

            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                if (!layingOutList && visible > 0) {
                    gestureAnchor?.let {
                        recordUserScroll(it)
                        gestureAnchor = scrollPosition()
                    }
                }
            }
        })
    }

    private fun beforeTranscriptLayout() {
        pendingOmissionTop?.let(::restoreOmissionAnchor)
    }

    private fun afterTranscriptLayout() {
        if (pendingOmissionTop == null && list.childCount > 0) pendingAnchor = null
        userNavigationAnchor?.let {
            userNavigationAnchor = null
            recordUserScroll(it)
        }
        if (gestureAnchor != null) gestureAnchor = scrollPosition()
        if (openingRow != null) revealOpeningRow()
        else scheduleTailAlignment()
        scheduleDeferredBind()
    }

    val view: ReverbCommandTranscriptFrame = object : ReverbCommandTranscriptFrame(
        context, style.reverbTheme, list, context.getString(R.string.rc_command_transcript_empty),
    ) {
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            scheduleDeferredBind()
        }

        override fun onDetachedFromWindow() {
            list.removeCallbacks(bindDeferredSnapshot)
            openingRow = null
            touching = false
            list.removeCallbacks(alignTail)
            tailAlignmentPending = false
            scrollState = AbsListView.OnScrollListener.SCROLL_STATE_IDLE
            userNavigationAnchor = null
            gestureAnchor = null
            tailSelection = null
            closeCommandDialog()
            super.onDetachedFromWindow()
        }
    }.apply {
        ViewCompat.setAccessibilityPaneTitle(this, context.getString(R.string.rc_command_transcript_title))
    }

    fun setShown(shown: Boolean) {
        if (!shown) {
            openingRow = null
            touching = false
            accessibilityFocusedRow = null
            list.removeCallbacks(alignTail)
            tailAlignmentPending = false
            scrollState = AbsListView.OnScrollListener.SCROLL_STATE_IDLE
            userNavigationAnchor = null
            gestureAnchor = null
            tailSelection = null
            closeCommandDialog()
        }
        view.visibility = if (shown) View.VISIBLE else View.GONE
        scheduleDeferredBind()
    }

    fun restore(state: Bundle?) {
        tail.restore(state?.let { it.getBoolean("follow_tail", !it.containsKey("first")) } ?: true)
        expandedId = state?.getLong("expanded", -1)?.takeUnless { it == -1L }
        pendingOmissionTop = null
        pendingAnchor = state?.getLong("first", -1)?.takeUnless { it == -1L }?.let {
            TranscriptAnchor(it, state.getInt("top"))
        }
    }

    fun save(): Bundle = Bundle().apply {
        putBoolean("follow_tail", tail.isFollowing)
        expandedId?.let { putLong("expanded", it) }
        val first = list.getChildAt(0)
        val anchor = rowId(first)?.takeIf(::retainsRow)?.let { TranscriptAnchor(it, first?.top ?: 0) }
            ?: pendingAnchor?.takeIf { positions.count == 0 || retainsRow(it.id) }
        anchor?.let {
            putLong("first", it.id)
            putInt("top", it.top)
        }
    }

    private fun retainsRow(id: Long): Boolean =
        if (id == TRANSCRIPT_OMISSION_ID) positions.hasOmission else snapshot.binarySearchBy(id) { it.id } >= 0

    private fun scheduleDeferredBind() {
        if (deferredSnapshot == null) return
        list.removeCallbacks(bindDeferredSnapshot)
        list.postOnAnimation(bindDeferredSnapshot)
    }

    fun bind(entries: PhoneCommandSnapshot) {
        if (userNavigationAnchor != null) {
            // Let the accepted input lay out before a data change can replace its selection.
            deferredSnapshot = entries
            return
        }
        deferredSnapshot = null
        val prior = snapshot
        if (prior == entries && prior.omittedCount == entries.omittedCount) return
        val nextPositions = TranscriptListPositions(entries.size, entries.omittedCount)
        val sameRows = positions.hasOmission == nextPositions.hasOmission &&
            prior.size == entries.size && prior.indices.all { prior[it].id == entries[it].id }
        val followUpdate = shouldFollowTail()
        if (!sameRows) openingRow = null
        if (expandedId != null && entries.none { it.id == expandedId }) expandedId = null
        if (commandDialog?.first?.let { id -> entries.none { it.id == id } } == true) closeCommandDialog()
        snapshot = entries
        positions = nextPositions
        tailSelection = null
        if (positions.hasOmission) {
            val count = entries.omittedCount
            omissionLabel = context.resources.getQuantityString(
                R.plurals.rc_command_earlier_omitted, count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), count,
            )
            val visibleNotice = list.getChildAt(0) as? ReverbCommandNotice
            if (visibleNotice != null && !omissionLabel.contentEquals(visibleNotice.text)) {
                visibleNotice.bind(omissionLabel)
            }
        }
        if (sameRows) {
            for (index in 0 until list.childCount) {
                val row = list.getChildAt(index) as? TranscriptRow ?: continue
                // A preceding structural update may still be waiting for its ListView layout.
                val entry = entries.getOrNull(positions.commandIndex(list.firstVisiblePosition + index))
                if (entry != null && entry.id == row.entry?.id) row.show(entry)
            }
        } else {
            val visibleRows = (0 until list.childCount).mapNotNull { list.getChildAt(it) as? TranscriptRow }
            val focused = visibleRows.firstOrNull { it.entry?.id == accessibilityFocusedRow || it.hasFocus() }
            val first = list.getChildAt(0)
            val anchor = pendingAnchor ?: transcriptAnchor(
                focused?.entry?.id, focused?.top ?: 0, rowId(first), first?.top ?: 0,
            )
            pendingAnchor = null
            pendingOmissionTop = null
            adapter.notifyDataSetChanged()
            // A live append follows after layout, where a new scroll gesture can still take priority.
            if (positions.count > 0 && (!followUpdate || prior.isEmpty())) {
                if (followUpdate || anchor == null) list.setSelection(positions.count - 1)
                else {
                    val index = entries.binarySearchBy(anchor.id) { it.id }
                    val (position, top) = positions.anchor(anchor, index)
                    if (positions.isOmission(position)) {
                        pendingAnchor = TranscriptAnchor(TRANSCRIPT_OMISSION_ID, top)
                        restoreOmissionAnchor(top)
                    } else {
                        pendingAnchor = TranscriptAnchor(entries[positions.commandIndex(position)].id, top)
                        list.setSelectionFromTop(position, top)
                    }
                }
            }
        }
        if (entries.isEmpty()) tail.restore(true)
        else if (followUpdate) scheduleTailAlignment()
        view.showEmpty(positions.count == 0)
    }

    private fun restoreOmissionAnchor(top: Int) {
        pendingOmissionTop = null
        if (list.isInTouchMode) {
            list.setSelectionFromTop(0, top)
        } else if (snapshot.isNotEmpty()) {
            // In keyboard mode ListView skips disabled rows in setSelectionFromTop.
            // Anchor the first command below the notice to keep the same viewport.
            val contentWidth = list.width - list.paddingLeft - list.paddingRight
            if (contentWidth <= 0) {
                pendingOmissionTop = top
                return
            }
            val notice = adapter.getView(0, null, list)
            notice.measure(
                View.MeasureSpec.makeMeasureSpec(contentWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            list.setSelectionFromTop(1, top + notice.measuredHeight)
        }
    }

    private fun rowId(row: View?): Long? =
        when (row) {
            is ReverbCommandNotice -> TRANSCRIPT_OMISSION_ID
            is TranscriptRow -> row.entry?.id
            else -> null
        }

    private inline fun withScrollInput(action: () -> Boolean): Boolean {
        openingRow = null
        val before = scrollPosition()
        val layoutWasPending = list.isLayoutRequested
        navigating = true
        return try {
            action().also { handled ->
                if (handled && !recordUserScroll(before) && !layoutWasPending && list.isLayoutRequested) {
                    userNavigationAnchor = before
                }
            }
        } finally {
            navigating = false
            scheduleTailAlignment()
        }
    }

    private fun recordUserScroll(before: Pair<Int, Int>): Boolean {
        val after = scrollPosition()
        if (list.childCount == 0 || before == after) return false
        val towardHistory = after.first < before.first ||
            (after.first == before.first && after.second > before.second)
        tail.userScrolled(transcriptAtTail(), towardHistory)
        return true
    }

    private fun scrollPosition() = list.firstVisiblePosition to (list.getChildAt(0)?.top ?: 0)

    private fun transcriptAtTail() = !list.canScrollVertically(1)

    private fun shouldFollowTail() = tail.canFollow(
        interacting = touching || navigating || userNavigationAnchor != null ||
            scrollState != AbsListView.OnScrollListener.SCROLL_STATE_IDLE,
        readingRow = openingRow != null || accessibilityFocusedRow != null || commandDialog != null ||
            list.findFocus()?.let { it !== list } == true,
    )

    private fun scheduleTailAlignment() {
        if (snapshot.isEmpty() || !list.isShown || !shouldFollowTail()) return
        if (!tailAlignmentPending) {
            tailAlignmentPending = true
            list.postOnAnimation(alignTail)
        }
    }

    private fun alignTranscriptTail() {
        tailAlignmentPending = false
        if (!shouldFollowTail() || !list.isShown || snapshot.isEmpty() || list.isLayoutRequested || list.height == 0) return
        if (transcriptAtTail()) {
            tailSelection = null
            return
        }
        val lastPosition = positions.count - 1
        val last = list.getChildAt(lastPosition - list.firstVisiblePosition)
        val bottom = readableBottom()
        if (last != null && last.bottom > bottom) list.scrollListBy(last.bottom - bottom)
        if (transcriptAtTail()) return
        // One selection request per unchanged target avoids retrying an unlaid-out or clipped row each frame.
        val revealTarget = Triple(snapshot[snapshot.lastIndex].id, bottom, last?.height ?: 0)
        if (tailSelection == revealTarget) return
        tailSelection = revealTarget
        if (last == null) list.setSelection(lastPosition)
        else list.setSelectionFromTop(lastPosition, bottom - list.paddingTop - last.height)
    }

    private fun visibleRow(id: Long?): TranscriptRow? {
        if (id == null) return null
        for (index in 0 until list.childCount) {
            val row = list.getChildAt(index) as? TranscriptRow ?: continue
            if (row.entry?.id == id) return row
        }
        return null
    }

    private fun readableBottom() =
        (list.height - list.paddingBottom - list.homeTranscriptTrailingSpacePx).coerceAtLeast(list.paddingTop)

    private fun revealOpeningRow() {
        val opening = openingRow ?: return
        val row = visibleRow(opening.id)
        if (touching || expandedId != opening.id || row == null) {
            openingRow = null
            return
        }
        val delta = transcriptRevealScroll(opening.originalTop, row.top, row.height,
            list.paddingTop, readableBottom())
        if (delta != 0) list.scrollListBy(delta)
        val resizing = (0 until list.childCount).any { (list.getChildAt(it) as? TranscriptRow)?.expansionResizing() == true }
        if (!resizing) openingRow = null
    }

    private inner class TranscriptRow : ReverbCommandRecordView(context, style.reverbTheme, view, rowLabels) {
        var entry: PhoneCommandEntry? = null
            private set
        private var expanded = false

        fun show(next: PhoneCommandEntry, animateExpansion: Boolean = false) {
            val isExpanded = expandedId == next.id
            if (entry == next && expanded == isExpanded) return
            if (entry?.id != next.id && entry?.id == accessibilityFocusedRow) accessibilityFocusedRow = null
            entry = next
            expanded = isExpanded
            val fields = transcriptFields(next)
            val action = if (next.kind.actionLabelRes != 0) context.getString(next.kind.actionLabelRes)
                else fields.action?.let(::technicalLabel) ?: context.getString(R.string.rc_command_run)
            val folder = compactTranscriptFolder(fields.folder)
            val folderLabel = folder?.let(::technicalLabel)
                ?: context.getString(R.string.rc_log_folder_unknown).takeIf { next.hasWorkingDirectory }
            val title = listOfNotNull(mode(next), action, folderLabel).joinToString(" · ")
            val status = phase(next)
            val compactStatus = when (next.phase) {
                PhoneCommandPhase.NEEDS_USER -> context.getString(R.string.rc_command_needs_user_short)
                PhoneCommandPhase.UNKNOWN -> context.getString(R.string.rc_command_unknown_short)
                else -> status
            }
            val displayCommand = transcriptCommandText(next, fields.command) { context.getString(it) }
            val preview = displayCommand?.let(::compactTranscriptCommand)
            val details = if (isExpanded) expandedText(next, null) else ""
            bind(ReverbCommandRecord(
                key = next.id,
                title = title,
                preview = preview,
                technicalPreview = next.summaryNotice == null,
                status = compactStatus,
                accessibilityDescription = listOfNotNull(title, status, preview).joinToString(", "),
                details = details,
                detailsWhenStatusClipped = if (isExpanded && status != null) expandedText(next, status) else details,
                output = if (isExpanded) next.output.orEmpty() else "",
                outputOmission = if (isExpanded && next.outputOmitted) context.getString(R.string.rc_command_output_omitted) else null,
                fullCommandAvailable = displayCommand != preview || fields.folder != null && fields.folder != folder,
                expanded = isExpanded,
            ), onToggle = ::toggle, onReadFull = { trigger -> entry?.let { showCommandDialog(it, trigger) } },
                animateExpansion = animateExpansion)
        }

        fun recycleEntry() {
            if (entry?.id == accessibilityFocusedRow) accessibilityFocusedRow = null
            entry = null
            expanded = false
            recycle()
        }

        private fun toggle() {
            val next = entry ?: return
            val previouslyExpanded = expandedId
            expandedId = if (expanded) null else next.id
            if (expandedId != null) tail.commandOpened(isLatest = next.id == snapshot.lastOrNull()?.id)
            openingRow = expandedId?.let { OpeningRow(it, top) }
            for (index in 0 until list.childCount) {
                val row = list.getChildAt(index) as? TranscriptRow ?: continue
                val visible = row.entry ?: continue
                if (visible.id == previouslyExpanded || visible.id == next.id) row.show(visible, animateExpansion = true)
            }
            list.requestLayout()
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

    private fun closeCommandDialog() {
        val open = commandDialog ?: return
        commandDialog = null
        open.second.dismiss()
    }

    private fun showCommandDialog(entry: PhoneCommandEntry, trigger: View) {
        if (!view.isShown || !view.isAttachedToWindow || !trigger.isShown || !trigger.hasWindowFocus() ||
            expandedId != entry.id || snapshot.none { it.id == entry.id }
        ) return
        closeCommandDialog()
        val fields = transcriptFields(entry)
        val title = context.getString(R.string.rc_command_title_full)
        lateinit var dialog: NativeActionSheet
        dialog = style.informationalSheet(view, title) {
            if (commandDialog?.second === dialog) closeCommandDialog()
        }
        val dialogContext = dialog.context
        val body = ReverbCommandFullTextBody(dialogContext, PhoneStyle(dialogContext).reverbTheme,
            ReverbCommandFullText(
                folderLabel = fields.folder?.let { dialogContext.getString(R.string.rc_log_folder, technicalLabel(it)) },
                command = transcriptCommandText(entry, fields.command) { dialogContext.getString(it) },
                technical = entry.summaryNotice == null,
            ))
        ViewCompat.setAccessibilityPaneTitle(dialog.contentView, title)
        body.installIn(dialog)
        commandDialog = entry.id to dialog
        dialog.setOnDismissListener { if (commandDialog?.second === dialog) commandDialog = null }
        dialog.show()
    }

    private fun mode(entry: PhoneCommandEntry) = when (entry.mode) {
        "termux" -> "Termux"
        "android" -> "Android"
        "shizuku" -> "Shizuku"
        "root" -> context.getString(R.string.rc_main_root)
        else -> context.getString(R.string.app_name)
    }

    private fun phase(entry: PhoneCommandEntry): String? = when (entry.phase) {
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

    private fun expandedText(entry: PhoneCommandEntry, clippedStatus: String?): String {
        val agent = entry.agentLabel?.let { context.getString(R.string.rc_log_reported_agent, technicalLabel(it)) }
        val uid = entry.executionUid?.let { context.getString(R.string.rc_command_uid, it) }
        val signal = entry.signal?.takeIf { entry.phase == PhoneCommandPhase.FAILED && entry.exitCode != null }
            ?.let { context.getString(R.string.rc_command_signal, it) }
        return listOfNotNull(clippedStatus, agent, uid, signal).joinToString("\n")
    }

    private fun failedStatus(entry: PhoneCommandEntry): String {
        entry.exitCode?.let { return context.getString(R.string.rc_command_exit_code, it) }
        entry.signal?.let { return context.getString(R.string.rc_command_signal, it) }
        return context.getString(R.string.rc_command_failed)
    }

}

private val transcriptScrollKeys = setOf(
    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_UP,
    KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END, KeyEvent.KEYCODE_TAB,
)

internal const val TRANSCRIPT_OMISSION_ID = -2L

internal class TranscriptListPositions(private val commandCount: Int, omittedCount: Long) {
    val hasOmission = omittedCount > 0
    private val offset = if (hasOmission) 1 else 0
    val count = commandCount + offset

    fun isOmission(position: Int) = hasOmission && position == 0

    fun isEnabled(position: Int) = !isOmission(position)

    fun commandIndex(position: Int) = position - offset

    fun anchor(anchor: TranscriptAnchor, commandSearchResult: Int): Pair<Int, Int> {
        if (anchor.id == TRANSCRIPT_OMISSION_ID && hasOmission) return 0 to anchor.top
        val position = transcriptAnchorPosition(commandSearchResult, commandCount - 1) + offset
        return position to if (commandSearchResult < 0) 0 else anchor.top
    }
}

internal data class TranscriptAnchor(val id: Long, val top: Int)

/** An existing reader keeps the viewport. Start at the tail when no rows are visible yet. */
internal fun transcriptAnchor(focused: Long?, focusedTop: Int, first: Long?, firstTop: Int): TranscriptAnchor? =
    focused?.let { TranscriptAnchor(it, focusedTop) } ?: first?.let { TranscriptAnchor(it, firstTop) }

/** Reveal only the obscured part of an explicitly opened row. Its header never moves above the viewport. */
internal fun transcriptRevealScroll(
    originalTop: Int, currentTop: Int, rowHeight: Int, viewportTop: Int, viewportBottom: Int,
): Int {
    if (originalTop <= viewportTop || viewportBottom <= viewportTop) return 0
    val desiredTop = (viewportBottom - rowHeight).coerceIn(viewportTop, originalTop)
    return currentTop - desiredTop
}

/** If the anchored row is evicted, use its successor, or the final surviving row. */
internal fun transcriptAnchorPosition(searchResult: Int, lastIndex: Int): Int =
    if (searchResult >= 0) searchResult else (-searchResult - 1).coerceAtMost(lastIndex)

/** Only generator-supplied notices are translated; literal command text is never matched or replaced. */
internal fun transcriptCommandText(entry: PhoneCommandEntry, command: String?, localize: (Int) -> String): String? =
    entry.summaryNotice?.let { localize(it.labelRes) } ?: command

internal data class TranscriptFields(val action: String?, val folder: String?, val command: String?)

internal fun transcriptFields(entry: PhoneCommandEntry): TranscriptFields {
    val label = entry.kind.action
    if (label == null) {
        val executable = entry.summary.takeUnless { it.startsWith('[') }?.let(::transcriptFirstWord)
        return TranscriptFields(
            executable?.substringAfterLast('/')?.takeUnless(String::isBlank),
            entry.workingDirectory,
            entry.summary,
        )
    }

    val target = entry.summary.removePrefix(label).trimStart().takeUnless(String::isEmpty)
    val path = target?.let(::transcriptFirstWord)
    val folder = when (entry.kind) {
        PhoneCommandKind.CHANGE_DIRECTORY, PhoneCommandKind.PROJECT_INSTRUCTIONS -> path
        PhoneCommandKind.READ_FILE, PhoneCommandKind.WRITE_FILE, PhoneCommandKind.PATCH_FILE ->
            path?.substringBeforeLast('/', "")?.ifEmpty { "/".takeIf { path.startsWith('/') } }
        else -> null
    }
    return TranscriptFields(label, folder, target)
}

internal fun compactTranscriptFolder(folder: String?): String? {
    val path = folder?.trimEnd('/') ?: return null
    return if (path.isEmpty() && folder.startsWith('/')) "/" else
        path.substringAfterLast('/').replace('\n', ' ').takeUnless(String::isBlank)
}

/** Decode the first word of the already-redacted display quoting used by CommandLogText. */
private fun transcriptFirstWord(text: String): String = buildString {
    var quoted = false
    var index = 0
    while (index < text.length) {
        when (val character = text[index++]) {
            '\'' -> quoted = !quoted
            ' ' -> if (quoted) append(character) else break
            '\\' -> if (!quoted && text.getOrNull(index) == '\'') append(text[index++]) else append(character)
            else -> append(character)
        }
    }
}

internal fun compactTranscriptCommand(command: String): String {
    var end = 0
    var lines = 1
    repeat(160) {
        if (end == command.length) return command
        val cp = command.codePointAt(end)
        if (cp == '\n'.code && ++lines > 2) return command.substring(0, end) + "…"
        end += Character.charCount(cp)
    }
    return if (end == command.length) command else command.substring(0, end) + "…"
}
