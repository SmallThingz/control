package dev.aicore.app.phone.browser

import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneStyle
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeCenteredTopBarLayout
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSettingsRowStyle
import smallthingz.ui.text.NativeTypographyRole

/** Owns the views for a full browser overview. The browser owns tabs and their previews. */
internal class BrowserTabOverview(
    context: Context,
    private val style: PhoneStyle,
    onBack: () -> Unit,
    onNewTab: () -> Unit,
) : LinearLayout(context), AutoCloseable {
    data class Entry(
        val key: Any,
        val title: String,
        val origin: String?,
        val hasPage: Boolean,
        val preview: Bitmap?,
        val current: Boolean,
        val select: () -> Unit,
        val close: () -> Unit,
    )

    private val back = style.icon(BrowserSymbol.BACK.drawable, context.getString(R.string.rc_browser_back_to_browser), onBack)
    private val title = style.text(context.getString(R.string.rc_browser_tabs), heading = true, role = style.appearance.toolbars.centeredTitleRole)
    private val newTab = style.button(context.getString(R.string.rc_browser_new_tab), primary = true, action = onNewTab).apply {
        setLeadingIcon(context.getDrawable(BrowserSymbol.ADD.drawable))
    }
    private val cards = linkedMapOf<Any, Card>()
    private val spacing = style.dp(8)
    private var columns = 1
    private var cardWidth = 0
    private val grid = GridLayout(context).apply {
        setPadding(spacing, spacing, spacing, spacing)
    }
    private val scroll = ScrollView(context).apply {
        addView(grid, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private val footer = FrameLayout(context).apply {
        background = style.background(topBar = true)
        setPadding(spacing, spacing / 2, spacing, spacing / 2)
        addView(NativeButtonTouchTarget(newTab), FrameLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER,
        ))
    }

    init {
        orientation = VERTICAL
        isFocusableInTouchMode = true
        background = style.background()
        ViewCompat.setAccessibilityPaneTitle(this, context.getString(R.string.rc_browser_tabs))
        addView(NativeCenteredTopBarLayout(context, style.textDensity.density, back, title, Space(context),
            style.appearance.toolbars).apply { background = style.background(topBar = true) },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val nextColumns = browserTabColumns(width / resources.displayMetrics.density)
        val nextCardWidth = ((width - 2 * spacing) / nextColumns - 2 * (spacing / 2)).coerceAtLeast(0)
        if (columns != nextColumns || cardWidth != nextCardWidth) {
            columns = nextColumns
            cardWidth = nextCardWidth
            cards.values.forEach { card -> card.gestureTarget.layoutParams = cardParams(card.position) }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        requestLayout()
    }

    fun focusBackAction() {
        if (!back.requestFocus()) requestFocus()
    }

    val scrollPosition: Int get() = scroll.scrollY
    val footerHeight: Int get() = footer.height

    fun restoreScrollPosition(position: Int) {
        if (position != 0) scroll.doOnLayout { scroll.scrollTo(0, position) }
    }

    fun bind(entries: List<Entry>) {
        val keys = entries.mapTo(mutableSetOf()) { it.key }
        var removedFocusIndex: Int? = null
        val iterator = cards.values.iterator()
        while (iterator.hasNext()) {
            val card = iterator.next()
            if (card.key !in keys) {
                if (card.gestureTarget.hasFocus()) removedFocusIndex = grid.indexOfChild(card.gestureTarget)
                grid.removeView(card.gestureTarget)
                card.close.close()
                iterator.remove()
            }
        }
        title.text = resources.getQuantityString(R.plurals.rc_browser_tab_count, entries.size, entries.size)
        entries.forEachIndexed { index, entry ->
            val card = cards.getOrPut(entry.key) {
                Card(entry).also {
                    it.position = index
                    grid.addView(it.gestureTarget, cardParams(index))
                }
            }
            card.bind(index, entry)
            if (card.position != index) {
                card.gestureTarget.layoutParams = cardParams(index)
                card.position = index
            }
        }
        removedFocusIndex?.let { index ->
            val next = entries.getOrNull(index.coerceAtMost(entries.lastIndex))
            if (next == null || cards[next.key]?.row?.requestFocus() != true) focusBackAction()
        }
    }

    fun update(entry: Entry) {
        cards[entry.key]?.let { it.bind(it.position, entry) }
    }

    private fun cardParams(index: Int) = GridLayout.LayoutParams(
        GridLayout.spec(index / columns), GridLayout.spec(index % columns),
    ).apply {
        width = cardWidth
        height = LayoutParams.WRAP_CONTENT
        val margin = spacing / 2
        setMargins(margin, margin, margin, margin)
    }

    private inner class Card(entry: Entry) {
        val key = entry.key
        var position = -1
        private val surfaceRecipe = style.appearance.groupSurfaces.settingsChoices
        private val surface = style.settingsGroup(surfaceRecipe)
        val gestureTarget = BrowserTabSwipeLayout(
            context,
            swipeDistance = { width -> width * 0.35f },
            onDrag = { surface.translationX = it },
            onSwipe = { entry.close() },
        )
        val row = NativeSettingsRow(context, style.settingsSelectionPalette, NativeSettingsRowStyle(
            minHeightDp = 48f,
            horizontalPaddingDp = 8f,
            endPaddingDp = 4f,
            verticalPaddingDp = 0f,
            minTextWidthDp = 0f,
            trailingGapDp = 4f,
            titleTextStyle = style.nativeTextStyle(NativeTypographyRole.LABEL_LARGE),
        )).apply {
            titleView.setLines(1)
            titleView.ellipsize = TextUtils.TruncateAt.END
        }
        val close = style.icon(null, context.getString(R.string.rc_browser_close_tab), entry.close).apply {
            val glyph = ImageView(context).apply {
                setImageDrawable(context.getDrawable(BrowserSymbol.CLOSE.drawable))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            setLeadingView(glyph)
        }
        private val image = ImageView(context)
        private var previous: Entry? = null

        init {
            val select = entry.select
            val preview = object : FrameLayout(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val width = MeasureSpec.getSize(widthMeasureSpec)
                    val height = minOf(width, style.dp(200))
                    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
                }
            }.apply {
                setOnClickListener { select() }
                filterTouchesWhenObscured = true
                isFocusable = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(image, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            }
            row.setAccessory(close) { ink -> close.setLeadingImageTint(ink) }
            surface.addRow(row, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            surface.addRow(preview, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            gestureTarget.addView(surface, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        fun bind(index: Int, entry: Entry) {
            val before = previous
            if (before?.title != entry.title || before?.origin != entry.origin) {
                row.bind(entry.title, onClick = entry.select)
                row.contentDescription = listOfNotNull(entry.title, entry.origin).joinToString(", ")
            }
            if (before?.current != entry.current) {
                val outline = if (entry.current) style.colors.primary else surfaceRecipe.borderColor(style.colors)
                surface.setPaletteImmediately(surfaceRecipe.fillColor(style.colors), outline)
                ViewCompat.setStateDescription(row, if (entry.current) context.getString(R.string.rc_browser_current_tab) else null)
            }
            val closeLabel = context.getString(R.string.rc_browser_close_tab_description, index + 1, entry.title)
            if (close.contentDescription != closeLabel) close.contentDescription = closeLabel
            if (before?.preview !== entry.preview || before?.hasPage != entry.hasPage) bindPreview(entry)
            previous = entry
        }

        private fun bindPreview(entry: Entry) {
            val bitmap = entry.preview
            if (bitmap != null) {
                image.layoutParams = FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                image.imageTintList = null
                image.scaleType = ImageView.ScaleType.CENTER_CROP
                image.setImageBitmap(bitmap)
            } else {
                val symbol = if (entry.hasPage) BrowserSymbol.WEB else BrowserSymbol.TABS
                val size = style.dp(style.appearance.buttons.raisedIcon.surface.iconSizeDp)
                image.layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER)
                image.imageTintList = ColorStateList.valueOf(style.colors.muted)
                image.scaleType = ImageView.ScaleType.FIT_CENTER
                image.setImageDrawable(context.getDrawable(symbol.drawable))
            }
        }
    }

    override fun close() {
        grid.removeAllViews()
        cards.values.forEach { it.close.close() }
        cards.clear()
        back.close()
        newTab.close()
    }
}

internal fun browserTabColumns(widthDp: Float): Int = when {
    widthDp >= 720f -> 3
    widthDp >= 296f -> 2
    else -> 1
}
