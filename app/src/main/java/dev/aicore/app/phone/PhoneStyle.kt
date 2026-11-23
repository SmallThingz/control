package dev.aicore.app.phone

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.aicore.app.R
import smallthingz.ui.components.*
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.PlatformTextStyle
import smallthingz.ui.text.TextStyle
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.unit.Density
import kotlin.math.roundToInt

internal class PhoneStyle(private val context: Context) {
    val appearance = NativeUiAppearance.Default
    val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val colors = appearance.resolveColorScheme(context, dark)
    val componentPalette get() = colors.pageControls
    val settingsSelectionPalette get() = colors.settingsControls
    val textDensity = Density(context)
    val fontResolver by lazy { createFontFamilyResolver(context) }

    fun dp(value: Int) = dp(value.toFloat())
    fun dp(value: Float) = (value * textDensity.density).roundToInt()

    fun background(topBar: Boolean = false) = if (topBar)
        NoiseDrawable(appearance.toolbars.backgroundColor(colors), appearance.toolbars.grainSeed)
    else appearance.backdrops.pageBackground(colors)

    fun informationalSheet(
        anchor: View,
        title: String,
        entryEdge: NativeDialogEdge,
        onDismiss: () -> Unit,
    ): NativeActionSheet {
        val modals = appearance.modals
        val sheetStyle = modals.actionSheetStyle(textDensity, fontResolver, colors)
        return NativeActionSheet(
            anchor = anchor,
            initialStyle = sheetStyle.copy(
                // Include fallback-font extents so top-edge titles do not clip tall glyphs.
                titleStyle = sheetStyle.titleStyle.copy(platformStyle = PlatformTextStyle(includeFontPadding = true)),
                recipe = sheetStyle.recipe.copy(actionsGapDp = 0f),
            ),
            title = title,
            onDismiss = onDismiss,
            statusBarProtection = modals.statusBar.copy(darkIcons = !dark).create(colors),
            entryEdge = entryEdge,
        )
    }

    fun floatingPanel(body: View): NativeFloatingPanelSurface {
        val panel = appearance.modals.floating
        return object : NativeFloatingPanelSurface(context, textDensity.density, panel, colors) {
            init { setPanelViewport(ScrollView(context).apply { addView(body) }) }
        }.apply {
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
                val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                setContentInsets(edges.left, edges.top, edges.right, edges.bottom)
                insets
            }
        }
    }

    fun sectionLabel(label: Int, topInset: Boolean = true) = NativeText(context, componentPalette,
        nativeTextStyle(appearance.settingsSelectors.sectionTitle, NativeTypographyRole.TITLE_MEDIUM)).apply {
        setText(label)
        isAccessibilityHeading = true
        val layout = appearance.settingsSelectors.recordingSection
        setPaddingRelative(dp(layout.sideInsetDp), if (topInset) dp(layout.titleTopInsetDp) else 0, dp(layout.sideInsetDp),
            dp(appearance.settingsSelectors.retentionSection.stackedGapDp))
    }

    fun settingsGroup(recipe: NativeGroupSurfaceRecipe = appearance.groupSurfaces.settingsGroup) =
        recipe.create(context).also { recipe.bind(it, colors) }

    fun text(
        value: String = "",
        secondary: Boolean = false,
        heading: Boolean = false,
        role: NativeTypographyRole = when {
            heading -> NativeTypographyRole.TITLE_LARGE
            secondary -> NativeTypographyRole.BODY_SMALL
            else -> NativeTypographyRole.BODY_MEDIUM
        },
    ) = NativeText(context, componentPalette, nativeTextStyle(appearance.typography[role], role),
        if (secondary) NativeTextRole.MUTED else NativeTextRole.CONTENT).apply {
        text = value
        isAccessibilityHeading = heading
    }

    fun nativeTextStyle(role: NativeTypographyRole): NativeTextStyle = nativeTextStyle(appearance.typography[role], role)

    private fun nativeTextStyle(style: TextStyle, role: NativeTypographyRole): NativeTextStyle = NativeTextStyle(
        sizeSp = if (style.fontSize.isSp) style.fontSize.value else role.style.fontSizeSp,
        lineHeightSp = if (style.lineHeight.isSp) style.lineHeight.value else null,
        weight = style.fontWeight?.weight ?: role.style.fontWeight,
        letterSpacingSp = if (style.letterSpacing.isSp) style.letterSpacing.value else null,
        includeFontPadding = style.platformStyle?.includeFontPadding,
        lineHeightStyle = style.lineHeightStyle,
    )

    fun button(label: String, primary: Boolean = false, action: () -> Unit) = button(
        label, if (primary) appearance.buttons.filled else appearance.buttons.neutralText, action,
    )

    fun button(label: String, recipe: NativeButtonRecipe, action: () -> Unit) = NativeMaterialButtonView(
        context, recipe, textDensity, fontResolver, onClick = action,
    ).apply { bindButton(this, true, primary = true, label = label) }

    fun bindButton(button: NativeMaterialButtonView, enabled: Boolean, primary: Boolean = false,
        label: String = button.label.getText()) {
        button.bind(label, enabled, colors.buttonPalette, emphasized = primary)
    }

    fun actionPair(first: NativeMaterialButtonView, second: NativeMaterialButtonView): View {
        val entries = listOf(first, second)
        val group = settingsGroup(appearance.groupSurfaces.settingsChoices).apply {
            entries.forEach { addRow(it, NativeGroupLayout.LayoutParams(-1, -2)) }
        }
        return object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val both = first.visibility == View.VISIBLE && second.visibility == View.VISIBLE
                val width = MeasureSpec.getSize(widthMeasureSpec)
                val horizontal = both && (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED ||
                    width >= 2 * maxOf(first.preferredWidth(false), second.preferredWidth(false)))
                group.setRowOrientation(if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL)
                for (entry in entries) {
                    val row = entry.layoutParams as NativeGroupLayout.LayoutParams
                    row.width = if (horizontal) 0 else ViewGroup.LayoutParams.MATCH_PARENT
                    row.weight = if (horizontal) 1f else 0f
                    row.dividerStart = entry === second && both && horizontal
                    row.dividerTop = entry === second && both && !horizontal
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply { addView(group, FrameLayout.LayoutParams(-1, -2)) }
    }

    fun icon(resource: Int, label: String, action: () -> Unit) = icon(context.getDrawable(resource), label, action)
    fun icon(glyph: Drawable?, label: String, action: () -> Unit) =
        button("", appearance.buttons.raisedIcon, action).apply {
            setLeadingIcon(glyph?.mutate())
            contentDescription = label
            tooltipText = label
            filterTouchesWhenObscured = true
        }

    fun toolbarIcon(resource: Int, label: String, action: () -> Unit) = NativeTopBarAction(
        context, textDensity.density, inputRoot = { null }, description = label, selectionWrapper = true,
        rolePresent = true, initialTint = colors.muted, actionStyle = appearance.toolbars.action,
    ).apply {
        val toolbar = appearance.toolbars
        setSurfacePaletteImmediately(toolbar.actionFill(colors), toolbar.actionOutline(colors, NativeToolbarActionTone.NEUTRAL))
        setGlyph(requireNotNull(context.getDrawable(resource)).mutate().apply { setTint(colors.muted) }, colors.muted)
        accessibilityAction.apply {
            tooltipText = label
            filterTouchesWhenObscured = true
        }
        bindToolbarIcon(this, enabled = true, action = action)
    }

    fun bindToolbarIcon(button: NativeTopBarAction, enabled: Boolean, action: () -> Unit) {
        button.bindAction(textDensity.density, enabled, colors.muted, appearance.toolbars.contentColor(colors), action)
    }

    fun brandIcon(label: String, action: () -> Unit): View {
        val toolbar = appearance.toolbars
        val target = toolbar.action.minimumTargetDp
        val targetSize = dp(target)
        val indicationColor = toolbar.contentColor(colors)
        val mark = FrameLayout(context).apply {
            addView(brandMark(), FrameLayout.LayoutParams(targetSize, targetSize, Gravity.CENTER))
        }
        return NativeToolbarContentAction(context, mark, label, inputRoot = null, density = textDensity.density,
            minimumTargetDp = target, initialIndicationColor = indicationColor, standaloneAccessibility = true).apply {
            tooltipText = label
            filterTouchesWhenObscured = true
            bindAction(textDensity.density, target, indicationColor, action)
        }
    }

    fun brandMark() = ImageView(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(context.getColor(R.color.rc_icon_background))
        }
        clipToOutline = true
        // Draw the approved launcher foreground at its size inside Android's adaptive mask.
        val foreground = requireNotNull(context.getDrawable(R.drawable.ic_rc_foreground))
        setImageDrawable(InsetDrawable(foreground, -AdaptiveIconDrawable.getExtraInsetFraction()))
        scaleType = ImageView.ScaleType.FIT_XY
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        if (android.os.Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
    }

    fun toggle(label: String, changed: (Boolean) -> Unit) = toggle(text(label), changed)

    fun toggle(label: TextView, changed: (Boolean) -> Unit) = toggle(label, null, changed)

    fun toggle(label: TextView, detail: TextView?, changed: (Boolean) -> Unit) = NativeToggleRow(context,
        label, detail, NativeMaterialSwitchView(context, colors.switchPalette), onChanged = changed).apply {
        filterTouchesWhenObscured = true
    }
    fun bindToggle(row: NativeToggleRow, checked: Boolean, enabled: Boolean = true) = row.bindToggle(
        checked, enabled, textDensity.density, colors.ink, colors.switchPalette,
    )

    fun settingsSegments(inputAllowed: () -> Boolean): NativeSegmentedControl {
        val recipe = appearance.settingsSelectors
        val segmented = recipe.segmented
        val providerStyle = segmented.copy(
            choiceStyle = segmented.choiceStyle.copy(horizontalPaddingDp = 16f),
        )
        return recipe.copy(segmented = providerStyle).createSegmentedControl(
            context, colors.settingsControls, textDensity.density, inputAllowed,
        )
    }

    fun selectorRow(label: String, selector: NativeSegmentedControl, titleAction: View? = null): View {
        val recipe = appearance.settingsSelectors
        val title = NativeText(context, componentPalette,
            nativeTextStyle(recipe.sectionTitle, NativeTypographyRole.TITLE_MEDIUM)).apply {
            text = label
            isAccessibilityHeading = true
        }
        val heading = if (titleAction == null) title else LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            addView(titleAction, LinearLayout.LayoutParams(-2, -2))
        }
        val row = NativeLabeledSegmentedLayout(heading, selector)
        val layout = recipe.retentionSection
        return object : ViewGroup(context) {
            init {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                addView(heading)
                addView(selector)
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = MeasureSpec.getSize(widthMeasureSpec)
                val inset = dp(layout.sideInsetDp)
                row.measure((width - 2 * inset).coerceAtLeast(0), dp(layout.inlineGapDp),
                    dp(layout.stackedGapDp), preferredInlineWidth = 0)
                setMeasuredDimension(width, resolveSize(row.measuredHeight, heightMeasureSpec))
            }

            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                row.layout(width, dp(layout.sideInsetDp), 0, layoutDirection == View.LAYOUT_DIRECTION_RTL)
            }
        }
    }

    fun input() = NativeTextField(context, componentPalette)

    fun labeledInput(label: String, editor: NativeTextField) = NativeLabeledTextField(
        context, componentPalette, label, NativeLabeledTextFieldStyle(errorColor = colors.error), editor,
    )

    fun joinedInputs(vararg inputs: Pair<String, NativeTextField>): View {
        val recipe = appearance.joinedFields
        val fields = inputs.map { (label, editor) -> recipe.createField(context, colors, label, editor) }.toTypedArray()
        return recipe.createGroup(context, colors, *fields).view
    }
}

internal object PhoneTheme {
    private const val PREFERENCES = "rc.appearance"
    private const val MODE = "theme"

    fun mode(context: Context): NativeThemeMode {
        val saved = readCommittedSettingsString(pendingSettingsImport(context), MODE) {
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(MODE, null)
        }
        return NativeThemeMode.entries.firstOrNull { it.name == saved } ?: NativeThemeMode.SYSTEM
    }

    fun select(context: Context, mode: NativeThemeMode) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putString(MODE, mode.name).apply()
    }

    fun wrap(context: Context): Context {
        val night = when (mode(context)) {
            NativeThemeMode.SYSTEM -> return context
            NativeThemeMode.LIGHT -> Configuration.UI_MODE_NIGHT_NO
            NativeThemeMode.DARK -> Configuration.UI_MODE_NIGHT_YES
        }
        return context.createConfigurationContext(Configuration().apply {
            uiMode = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        })
    }
}
