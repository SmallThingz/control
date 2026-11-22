package dev.aicore.app.phone.browser

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneStyle
import smallthingz.ui.text.NativeTypographyRole

@StringRes
internal fun browserPermissionPromptTitle(permissions: Set<BrowserSitePermission>): Int = when {
    permissions == setOf(BrowserSitePermission.CAMERA, BrowserSitePermission.MICROPHONE) ->
        R.string.browser_site_use_camera_and_microphone
    else -> when (permissions.singleOrNull()) {
        BrowserSitePermission.CAMERA -> R.string.browser_site_use_camera
        BrowserSitePermission.MICROPHONE -> R.string.browser_site_use_microphone
        BrowserSitePermission.LOCATION -> R.string.browser_site_use_location
        BrowserSitePermission.PROTECTED_MEDIA -> R.string.browser_site_play_protected_media
        BrowserSitePermission.MIDI_SYSEX -> R.string.browser_site_control_midi_devices
        null -> R.string.browser_site_permission_prompt
    }
}

internal fun browserPermissionDialog(
    anchor: View,
    origin: String,
    permissions: Set<BrowserSitePermission>,
    onCancel: () -> Unit,
    block: () -> Unit,
    allow: () -> Unit,
): Dialog {
    val context = anchor.context
    val style = PhoneStyle(context)
    val title = context.getString(browserPermissionPromptTitle(permissions))
    val blockButton = style.button(context.getString(R.string.browser_block), action = block).apply {
        filterTouchesWhenObscured = true
    }
    val allowButton = style.button(context.getString(R.string.browser_allow), primary = true, action = allow).apply {
        filterTouchesWhenObscured = true
    }
    val identity = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        val iconSize = style.dp(18)
        addView(ImageView(context).apply {
            setImageDrawable(context.getDrawable(R.drawable.rc_material_lock)?.mutate()?.apply {
                setTint(style.colors.muted)
            })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = style.dp(8) })
        // Keep the full validated origin visible, including scheme and any non-default port.
        addView(style.text(origin, secondary = true).apply {
            textDirection = View.TEXT_DIRECTION_LTR
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }
    val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val padding = style.dp(16)
        setPaddingRelative(padding, padding, padding, padding)
        addView(identity, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(style.text(title, heading = true, role = NativeTypographyRole.TITLE_MEDIUM),
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = style.dp(8) })
        addView(style.actionPair(blockButton, allowButton),
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = style.dp(12) })
    }
    val surface = object : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cap = minOf(style.dp(320), (anchor.height * 3 / 4).takeIf { it > 0 } ?: style.dp(320))
            val mode = MeasureSpec.getMode(heightMeasureSpec)
            val boundedHeight = when (mode) {
                MeasureSpec.EXACTLY -> heightMeasureSpec
                MeasureSpec.UNSPECIFIED -> MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST)
                else -> MeasureSpec.makeMeasureSpec(minOf(cap, MeasureSpec.getSize(heightMeasureSpec)), mode)
            }
            super.onMeasure(widthMeasureSpec, boundedHeight)
        }
    }.apply {
        background = GradientDrawable().apply {
            cornerRadius = style.dp(20).toFloat()
            setColor(style.componentPalette.surface)
        }
        clipToOutline = true
        addView(body, ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        ViewCompat.setAccessibilityPaneTitle(this, title)
    }
    return Dialog(context).apply {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setContentView(surface)
        setCanceledOnTouchOutside(true)
        setOnCancelListener { onCancel() }
        fun sizeWindow() {
            val width = anchor.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
            window?.setLayout(minOf(style.dp(360), (width - style.dp(32)).coerceAtLeast(1)), WRAP_CONTENT)
        }
        val resize = View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                sizeWindow()
                surface.requestLayout()
            }
        }
        setOnShowListener {
            sizeWindow()
            anchor.addOnLayoutChangeListener(resize)
        }
        setOnDismissListener {
            anchor.removeOnLayoutChangeListener(resize)
            blockButton.close()
            allowButton.close()
        }
        sizeWindow()
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.18f)
        }
    }
}
