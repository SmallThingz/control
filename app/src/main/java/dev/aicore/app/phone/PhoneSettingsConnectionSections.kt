package dev.aicore.app.phone

import android.content.Context
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import dev.aicore.app.R
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSegmentedControl
import smallthingz.ui.components.NativeTextField

internal fun phoneSettingsConnectionSections(
    context: Context,
    style: PhoneStyle,
    theme: View,
    permissions: View,
    provider: View,
): View = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    val selectors = style.appearance.settingsSelectors
    addView(theme, LinearLayout.LayoutParams(-1, -2))
    // The shared theme already contributes its trailing section insets.
    addView(style.sectionLabel(R.string.rc_settings_access, topInset = false), LinearLayout.LayoutParams(-1, -2))
    addView(permissions, LinearLayout.LayoutParams(-1, -2))
    addView(provider, LinearLayout.LayoutParams(-1, -2).apply {
        topMargin = style.dp(selectors.recordingSection.titleTopInsetDp + selectors.retentionSection.trailingInsetDp)
    })
}

internal fun phoneSettingsProviderSection(
    context: Context,
    style: PhoneStyle,
    selector: NativeSegmentedControl,
    body: View,
    provider: () -> TunnelProvider = { PhoneTunnel.provider(context) },
    guide: PhoneTunnelProviderGuide? = null,
): View = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    val providerRow = this
    val help = style.toolbarIcon(R.drawable.rc_material_help_outline, context.getString(R.string.rc_tunnel_provider_help)) {
        showPhoneTunnelProviderHelp(providerRow, provider())
    }
    addView(style.selectorRow(context.getString(R.string.rc_settings_tunnel), selector, help), LinearLayout.LayoutParams(-1, -2))
    guide?.let {
        val inset = style.dp(style.appearance.settingsSelectors.retentionSection.sideInsetDp)
        addView(it.view, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = inset
            marginEnd = inset
        })
    }
    addView(body, LinearLayout.LayoutParams(-1, -2).apply {
        topMargin = style.dp(style.appearance.settingsSelectors.retentionSection.bodyGapDp)
    })
}

internal class CloudflareSettingsFields(
    private val context: Context,
    private val style: PhoneStyle,
    connectorEditor: NativeTextField,
    private val onReveal: () -> Unit = {},
    private val onCopy: () -> Unit = {},
    private val onRegenerate: () -> Unit = {},
) {
    private val clientEditor = style.input().apply {
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        keyListener = null
        transformationMethod = PasswordTransformationMethod.getInstance()
        isCursorVisible = false
        isSaveEnabled = false
        setFreezesText(false)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
        }
    }
    private val reveal = style.toolbarIcon(R.drawable.rc_material_visibility, context.getString(R.string.rc_client_token_show), onReveal)
    private val copy = style.toolbarIcon(R.drawable.rc_material_content_copy, context.getString(R.string.rc_token_copy), onCopy)
    private val regenerate = style.toolbarIcon(R.drawable.rc_material_refresh, context.getString(R.string.rc_client_token_regenerate), onRegenerate)
    val view: NativeGroupLayout = style.appearance.joinedFields.let { recipe ->
        val connector = recipe.createField(context, style.colors, context.getString(R.string.rc_tunnel_cloudflare_token), connectorEditor)
        val client = recipe.createField(context, style.colors, context.getString(R.string.rc_client_token), clientEditor)
        recipe.createGroup(context, style.colors, connector, client).view.apply {
            val actions = LinearLayout(context).apply {
                gravity = Gravity.END
                setPaddingRelative(style.dp(8), 0, style.dp(8), style.dp(4))
                addView(reveal, LinearLayout.LayoutParams(-2, -2))
                addView(copy, LinearLayout.LayoutParams(-2, -2))
                addView(regenerate, LinearLayout.LayoutParams(-2, -2))
            }
            addRow(actions, NativeGroupLayout.LayoutParams(-1, -2))
        }
    }

    fun bindClientToken(
        value: String?, visible: Boolean, placeholder: String,
        canReveal: Boolean = true, canRegenerate: Boolean = true,
    ) {
        val display = visible && value != null
        val transformation = if (display) null else PasswordTransformationMethod.getInstance()
        if (clientEditor.transformationMethod !== transformation) clientEditor.transformationMethod = transformation
        val maskedValue = maskedClientTokenText(value, display)
        if (!maskedValue.contentEquals(clientEditor.text)) clientEditor.setText(maskedValue)
        if (clientEditor.hint?.toString() != placeholder) clientEditor.hint = placeholder

        val revealLabel = context.getString(if (display) R.string.rc_client_token_hide else R.string.rc_client_token_show)
        reveal.setDescription(revealLabel)
        reveal.accessibilityAction.tooltipText = revealLabel
        val glyph = if (display) R.drawable.rc_material_visibility_off else R.drawable.rc_material_visibility
        if (glyph != revealGlyph) {
            revealGlyph = glyph
            val drawable = requireNotNull(context.getDrawable(glyph)).mutate().apply { setTint(style.colors.muted) }
            reveal.setGlyph(drawable, style.colors.muted)
        }
        val regenerateLabel = context.getString(
            if (value == null) R.string.rc_client_token_generate else R.string.rc_client_token_regenerate,
        )
        regenerate.setDescription(regenerateLabel)
        regenerate.accessibilityAction.tooltipText = regenerateLabel
        style.bindToolbarIcon(reveal, canReveal && value != null, onReveal)
        copy.visibility = if (display) View.VISIBLE else View.GONE
        style.bindToolbarIcon(copy, display && canReveal, onCopy)
        style.bindToolbarIcon(regenerate, canRegenerate, onRegenerate)
    }

    private var revealGlyph = R.drawable.rc_material_visibility
}


internal fun maskedClientTokenText(value: String?, revealed: Boolean): String = when {
    value == null -> ""
    revealed -> value
    else -> "••••••••••••••••"
}
