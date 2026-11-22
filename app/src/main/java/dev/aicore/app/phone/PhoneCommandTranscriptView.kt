package dev.aicore.app.phone

import android.content.Context
import android.graphics.text.LineBreaker
import android.os.Build
import android.os.Bundle
import android.text.Layout
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import dev.aicore.app.R
import smallthingz.ui.components.NativeExpansionContent
import smallthingz.ui.components.NativeExpansionView
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
import smallthingz.ui.components.NativeFloatingPanelSurface
import smallthingz.ui.components.NativeGroupEdges
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeModalWindowRuntime
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSettingsRowStyle
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.interaction.view.readCachedAnimatorDurationScale
import smallthingz.ui.text.NativeTypographyRole

/** Recycles the shared settings row. Only visible commands allocate or measure Android views. */
internal class PhoneCommandTranscriptView(
    private val context: Context,
    private val style: PhoneStyle,
) {
    private val cardSurface = style.appearance.groupSurfaces.recordingRow.surface
    private val cardPalette = style.componentPalette.copy(surface = cardSurface.fillColor(style.colors))
    private val rowStyle = NativeSettingsRowStyle(
        minHeightDp = 48f,
        verticalPaddingDp = 8f,
        minTextWidthDp = 92f,
        trailingGapDp = 8f,
        titleTextStyle = style.nativeTextStyle(NativeTypographyRole.TITLE_MEDIUM),
    )
    private var snapshot = PhoneCommandSnapshot(emptyList(), 0L)
    private var touching = false
    private var accessibilityFocusedRow: Long? = null
    private var expandedId: Long? = null
    private var restoredAnchor: TranscriptAnchor? = null
    private data class OpeningRow(val id: Long, val originalTop: Int)
    private var openingRow: OpeningRow? = null
    private var expansionRuntime: NativeModalWindowRuntime? = null
    private var expansionLifecycle: Lifecycle? = null
    private val expansionLifecycleObserver = LifecycleEventObserver { _, _ -> syncExpansionRuntime() }
    private var commandDialog: Pair<Long, NativeFloatingDialog>? = null

    private val heading = style.text(context.getString(R.string.rc_command_transcript_title), secondary = true).apply {
        setPaddingRelative(0, 0, 0, style.dp(8))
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
            row.setGroupEdges(position == 0, position == count - 1)
            row.show(getItem(position))
            return row
        }
    }
    private val list = object : ListView(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touching = true
                    openingRow = null
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
            }
            return super.dispatchTouchEvent(event)
        }

        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_SCROLL) openingRow = null
            return super.dispatchGenericMotionEvent(event)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_UP,
                KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END,
                KeyEvent.KEYCODE_TAB -> openingRow = null
            }
            return super.dispatchKeyEvent(event)
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id,
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_TO_POSITION.id -> openingRow = null
                else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_UP.id ||
                        action == AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_DOWN.id)
                ) openingRow = null
            }
            return super.performAccessibilityAction(action, arguments)
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            revealOpeningRow()
        }
    }.apply {
        divider = null
        dividerHeight = 0
        cacheColorHint = android.graphics.Color.TRANSPARENT
        isSaveEnabled = false
        itemsCanFocus = true
        selector = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
        setRecyclerListener { (it as? TranscriptRow)?.recycle() }
        adapter = this@PhoneCommandTranscriptView.adapter
    }

    val view: View = object : LinearLayout(context) {
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            expansionLifecycle = findViewTreeLifecycleOwner()?.lifecycle
            expansionLifecycle?.addObserver(expansionLifecycleObserver)
            visibleRow(expandedId)?.restoreDisclosure()
            syncExpansionRuntime()
        }

        override fun onVisibilityAggregated(isVisible: Boolean) {
            super.onVisibilityAggregated(isVisible)
            syncExpansionRuntime()
        }

        override fun onDetachedFromWindow() {
            openingRow = null
            touching = false
            closeCommandDialog()
            expansionLifecycle?.removeObserver(expansionLifecycleObserver)
            expansionLifecycle = null
            for (index in 0 until list.childCount) {
                (list.getChildAt(index) as? TranscriptRow)?.discardExpansion()
            }
            expansionRuntime?.close()
            expansionRuntime = null
            super.onDetachedFromWindow()
        }
    }.apply {
        orientation = LinearLayout.VERTICAL
        ViewCompat.setAccessibilityPaneTitle(this, context.getString(R.string.rc_command_transcript_title))
        addView(heading, LinearLayout.LayoutParams(-1, -2))
        addView(FrameLayout(context).apply {
            addView(list, FrameLayout.LayoutParams(-1, -1))
            addView(empty, FrameLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    fun setShown(shown: Boolean) {
        if (!shown) {
            openingRow = null
            touching = false
            accessibilityFocusedRow = null
            closeCommandDialog()
        }
        view.visibility = if (shown) View.VISIBLE else View.GONE
    }

    fun restore(state: Bundle?) {
        expandedId = state?.getLong("expanded", -1)?.takeUnless { it == -1L }
        state?.getLong("first", -1)?.takeUnless { it == -1L }?.let {
            restoredAnchor = TranscriptAnchor(it, state.getInt("top"))
        }
    }

    fun save(): Bundle = Bundle().apply {
        expandedId?.let { putLong("expanded", it) }
        (list.getChildAt(0) as? TranscriptRow)?.let { row ->
            row.entry?.id?.let { putLong("first", it); putInt("top", row.top) }
        }
    }

    fun bind(entries: PhoneCommandSnapshot) {
        val prior = snapshot
        if (prior == entries && prior.omittedCount == entries.omittedCount) return
        val sameIds = prior.size == entries.size && prior.indices.all { prior[it].id == entries[it].id }
        // A live status or output update can change the height of the row the user just opened.
        if (!sameIds) openingRow = null
        if (expandedId != null && entries.none { it.id == expandedId }) expandedId = null
        if (commandDialog?.first?.let { id -> entries.none { it.id == id } } == true) closeCommandDialog()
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
            val anchor = restoredAnchor ?: transcriptAnchor(
                focused?.entry?.id, focused?.top ?: 0, visibleRows.firstOrNull()?.entry?.id, visibleRows.firstOrNull()?.top ?: 0,
            )
            restoredAnchor = null
            adapter.notifyDataSetChanged()
            if (entries.isNotEmpty()) {
                if (anchor == null) list.setSelection(entries.lastIndex)
                else {
                    val index = entries.binarySearchBy(anchor.id) { it.id }
                    val position = transcriptAnchorPosition(index, entries.lastIndex)
                    list.setSelectionFromTop(position, if (index < 0) 0 else anchor.top)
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

    private fun syncExpansionRuntime() {
        val started = expansionLifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false
        expansionRuntime?.setStarted(started && view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE)
    }

    private fun windowExpansionRuntime(): NativeModalWindowRuntime =
        expansionRuntime ?: NativeModalWindowRuntime(context).also {
            expansionRuntime = it
            syncExpansionRuntime()
        }

    private fun visibleRow(id: Long?): TranscriptRow? {
        if (id == null) return null
        for (index in 0 until list.childCount) {
            val row = list.getChildAt(index) as? TranscriptRow ?: continue
            if (row.entry?.id == id) return row
        }
        return null
    }

    private fun revealOpeningRow() {
        val opening = openingRow ?: return
        val row = visibleRow(opening.id)
        if (touching || expandedId != opening.id || row == null) {
            openingRow = null
            return
        }
        val delta = transcriptRevealScroll(opening.originalTop, row.top, row.height,
            list.paddingTop, list.height - list.paddingBottom)
        if (delta != 0) list.scrollListBy(delta)
        val resizing = (0 until list.childCount).any { (list.getChildAt(it) as? TranscriptRow)?.expansionResizing() == true }
        if (!resizing) openingRow = null
    }

    private inner class TranscriptRow : FrameLayout(context) {
        private val card = style.settingsGroup(cardSurface).apply {
            setJoinedSeparatorColor(cardSurface.borderColor(style.colors))
        }
        private val caret = ImageView(context).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageResource(R.drawable.rc_material_expand_more)
        }
        private val header = object : NativeSettingsRow(context, cardPalette, rowStyle) {
            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(info)
                info.addAction(if (expanded) AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE
                    else AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND)
            }

            override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                val expand = AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND.id
                val collapse = AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE.id
                if (action == expand && !expanded || action == collapse && expanded) return performClick()
                return super.performAccessibilityAction(action, arguments)
            }
        }.apply {
            titleView.maxLines = 2
            titleView.ellipsize = TextUtils.TruncateAt.END
            setAccessory(caret, null) { caret.setColorFilter(it) }
        }
        private val subtitle = cardText(NativeTextRole.MUTED).apply {
            ellipsize = TextUtils.TruncateAt.END
            maxLines = 2
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val statusLabel = NativeText(
            context, cardPalette, style.nativeTextStyle(NativeTypographyRole.LABEL_MEDIUM), NativeTextRole.CONTENT,
        ).apply {
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = style.dp(128)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val subtitleBand = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            setPaddingRelative(header.paddingStart, 0, header.paddingEnd, style.dp(12))
            addView(subtitle, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(statusLabel, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = style.dp(8)
            })
            setOnClickListener { header.performClick() }
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val readFull = style.button(context.getString(R.string.rc_command_view_full)) {
            entry?.let(::showCommandDialog)
        }.apply { visibility = GONE }
        private val details = cardText(NativeTextRole.CONTENT).apply {
            setPaddingRelative(header.paddingStart, 0, header.paddingEnd, style.dp(12))
            visibility = GONE
        }
        private val disclosure = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(readFull, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(details, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        private var expansion: NativeExpansionView? = null
        private var fullCommandAvailable = false

        private fun cardText(role: NativeTextRole) =
            NativeText(context, cardPalette, style.nativeTextStyle(NativeTypographyRole.BODY_MEDIUM), role).apply {
                breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
                hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
            }
        var entry: PhoneCommandEntry? = null
            private set
        private var expanded = false

        init {
            card.addRow(header, rowParams())
            card.addRow(subtitleBand, rowParams())
            addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        private fun rowParams() = NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

        fun setGroupEdges(first: Boolean, last: Boolean) {
            card.setJoinedEdges(NativeGroupEdges(first, last))
        }

        fun show(next: PhoneCommandEntry, animateExpansion: Boolean = false) {
            val isExpanded = expandedId == next.id
            if (entry == next && expanded == isExpanded) return
            val previous = entry
            val rebound = previous?.id != next.id
            val wasExpanded = expanded && !rebound
            if (rebound) {
                if (previous?.id == accessibilityFocusedRow) accessibilityFocusedRow = null
                discardExpansion()
            }
            entry = next
            expanded = isExpanded
            val fields = transcriptFields(next)
            val action = fields.action ?: context.getString(R.string.rc_command_run)
            val folder = compactTranscriptFolder(fields.folder)
                ?: context.getString(R.string.rc_log_folder_unknown).takeIf { next.hasWorkingDirectory }
            val title = listOfNotNull(mode(next), action, folder).joinToString(" · ")
            val status = phase(next)
            val compactStatus = when (next.phase) {
                PhoneCommandPhase.NEEDS_USER -> context.getString(R.string.rc_command_needs_user_short)
                PhoneCommandPhase.UNKNOWN -> context.getString(R.string.rc_command_unknown_short)
                else -> status
            }
            if (header.titleView.text.toString() != title || previous == null) {
                header.bind(title = title, onClick = ::toggle)
            }
            val preview = fields.command?.let(::compactTranscriptCommand)
            val description = listOfNotNull(title, status, preview).joinToString(", ")
            if (!description.contentEquals(header.contentDescription ?: "")) header.contentDescription = description
            if (!preview.orEmpty().contentEquals(subtitle.text)) subtitle.text = preview.orEmpty()
            subtitle.visibility = if (preview.isNullOrEmpty()) GONE else VISIBLE
            if (!compactStatus.orEmpty().contentEquals(statusLabel.text)) statusLabel.text = compactStatus.orEmpty()
            statusLabel.visibility = if (compactStatus == null) GONE else VISIBLE
            subtitleBand.visibility = if (preview.isNullOrEmpty() && compactStatus == null) GONE else VISIBLE
            fullCommandAvailable = fields.command != preview || fields.folder != null && fields.folder != folder
            when {
                expanded != wasExpanded -> showDisclosure(animateExpansion && !rebound)
                expanded -> updateExpansion()
            }
            caret.rotation = if (expanded) 180f else 0f
            val state = context.getString(if (expanded) R.string.rc_command_expanded else R.string.rc_command_collapsed)
            if (ViewCompat.getStateDescription(header) != state) ViewCompat.setStateDescription(header, state)
        }

        fun recycle() {
            if (entry?.id == accessibilityFocusedRow) accessibilityFocusedRow = null
            entry = null
            expanded = false
            discardExpansion()
            header.bind(title = "")
            subtitle.text = ""
            statusLabel.text = ""
            subtitleBand.visibility = GONE
            fullCommandAvailable = false
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            updateExpansion()
        }

        private fun showDisclosure(animate: Boolean) {
            if (!animate) discardExpansion()
            disclosure.importantForAccessibility = if (expanded) IMPORTANT_FOR_ACCESSIBILITY_NO
                else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            if (!expanded) {
                expansion?.visible(false)
                return
            }
            updateExpansion()
            val effect = expansion ?: NativeExpansionView(context, !animate, windowExpansionRuntime().scope) {
                object : NativeExpansionContent {
                    override val view: View get() = disclosure
                    override fun close() {
                        readFull.visibility = GONE
                        details.text = ""
                        details.visibility = GONE
                    }
                }
            }.also {
                expansion = it
                card.addRow(it, rowParams())
            }
            effect.visible(true)
        }

        fun restoreDisclosure() {
            if (expanded && expansion == null) showDisclosure(animate = false)
        }

        fun discardExpansion() {
            val previous = expansion ?: return
            expansion = null
            previous.close()
            card.removeRow(previous)
        }

        fun expansionResizing(): Boolean {
            val effect = expansion ?: return false
            val content = effect.content?.view ?: return false
            return !expanded || effect.isLayoutRequested || content.isLayoutRequested || effect.height != content.measuredHeight
        }

        private fun updateExpansion() {
            if (!expanded) return
            readFull.visibility = if (fullCommandAvailable || subtitle.isClipped()) VISIBLE else GONE
            val body = entry?.let { expandedText(it, phase(it).takeIf { statusLabel.isClipped() }) }.orEmpty()
            if (!body.contentEquals(details.text)) details.text = body
            details.visibility = if (body.isEmpty()) GONE else VISIBLE
        }

        private fun NativeText.isClipped(): Boolean {
            val layout = layout ?: return false
            return visibility == VISIBLE && (0 until layout.lineCount).any { layout.getEllipsisCount(it) > 0 }
        }

        private fun toggle() {
            val next = entry ?: return
            val previouslyExpanded = expandedId
            expandedId = if (expanded) null else next.id
            openingRow = expandedId?.let { OpeningRow(it, top) }
            val animate = isAttachedToWindow && readCachedAnimatorDurationScale(context) > 0f
            for (index in 0 until list.childCount) {
                val row = list.getChildAt(index) as? TranscriptRow ?: continue
                val visible = row.entry ?: continue
                if (visible.id == previouslyExpanded || visible.id == next.id) row.show(visible, animate)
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

    private fun showCommandDialog(entry: PhoneCommandEntry) {
        if (!view.isShown || !view.isAttachedToWindow || expandedId != entry.id || snapshot.none { it.id == entry.id }) return
        closeCommandDialog()
        val fields = transcriptFields(entry)
        val title = context.getString(R.string.rc_command_title_full)
        val dialog = NativeFloatingDialog(view, style.textDensity.density, ::closeCommandDialog) { dialogContext, _, dismiss ->
            val dialogStyle = PhoneStyle(dialogContext)
            val panel = dialogStyle.appearance.modals.floating
            val body = LinearLayout(dialogContext).apply {
                orientation = LinearLayout.VERTICAL
                val horizontal = dialogStyle.dp(panel.horizontalPaddingDp)
                setPaddingRelative(horizontal, dialogStyle.dp(panel.topPaddingDp), horizontal, dialogStyle.dp(panel.bottomPaddingDp))
                addView(dialogStyle.text(title, heading = true, role = panel.titleRole))
                fields.folder?.let { addView(dialogStyle.text(dialogContext.getString(R.string.rc_log_folder, it), secondary = true)) }
                fields.command?.let { addView(dialogStyle.text(it).apply {
                    breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
                    hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
                }) }
                addView(dialogStyle.button(dialogContext.getString(R.string.rc_about_close), action = dismiss))
            }
            val surface = object : NativeFloatingPanelSurface(dialogContext, dialogStyle.textDensity.density, panel, dialogStyle.colors) {
                init { setPanelViewport(ScrollView(dialogContext).apply { addView(body) }) }
            }
            ViewCompat.setOnApplyWindowInsetsListener(surface) { _, insets ->
                val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                surface.setContentInsets(edges.left, edges.top, edges.right, edges.bottom)
                insets
            }
            NativeFloatingDialogContent(surface, surface, { ViewCompat.setAccessibilityPaneTitle(surface, title) }, {})
        }
        commandDialog = entry.id to dialog
        dialog.setTitle(title)
        dialog.setOnDismissListener { if (commandDialog?.second === dialog) commandDialog = null }
        dialog.show()
    }

    private fun mode(entry: PhoneCommandEntry) = when (entry.mode) {
        "termux" -> "Termux"
        "android" -> "Android"
        "shizuku" -> "Shizuku"
        "root" -> "Root"
        else -> "Control"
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
        val agent = entry.agentLabel?.let { context.getString(R.string.rc_log_reported_agent, it) }
        val uid = entry.executionUid?.let { context.getString(R.string.rc_command_uid, it) }
        val signal = entry.signal?.takeIf { entry.phase == PhoneCommandPhase.FAILED && entry.exitCode != null }
            ?.let { context.getString(R.string.rc_command_signal, it) }
        val output = entry.output?.let { context.getString(R.string.rc_command_output, it) }
        val omission = if (entry.outputOmitted) context.getString(R.string.rc_command_output_omitted) else null
        return listOfNotNull(clippedStatus, agent, uid, signal, output, omission).joinToString("\n")
    }

    private fun failedStatus(entry: PhoneCommandEntry): String {
        entry.exitCode?.let { return context.getString(R.string.rc_command_exit_code, it) }
        entry.signal?.let { return context.getString(R.string.rc_command_signal, it) }
        return context.getString(R.string.rc_command_failed)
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
