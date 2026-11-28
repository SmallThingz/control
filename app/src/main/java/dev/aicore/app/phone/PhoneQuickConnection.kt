package dev.aicore.app.phone

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import dev.aicore.app.R
import smallthingz.ui.common.CredentialActionState
import smallthingz.ui.common.CredentialActionTarget
import smallthingz.ui.common.CredentialFieldAction
import smallthingz.ui.common.CredentialFieldGroup
import smallthingz.ui.common.CredentialFieldSpec
import smallthingz.ui.common.CredentialFieldState
import smallthingz.ui.common.CredentialKeyboard

/** The address belongs to the live temporary session, never a saved credential draft. */
internal class PhoneQuickConnection(
    private val context: Context,
    private val inputAllowed: () -> Boolean,
    private val copy: (String) -> Unit,
    private val unavailable: () -> Unit,
) : AutoCloseable {
    private enum class Field { MCP }
    private val style = PhoneStyle(context)
    private val copyTarget = CredentialActionTarget(Field.MCP, CredentialFieldAction.COPY)
    private val address = CredentialFieldGroup(context, style.reverbTheme.controls,
        listOf(CredentialFieldSpec(Field.MCP, context.getString(R.string.rc_cloudflare_server_url),
            editable = false, keyboard = CredentialKeyboard.URI)),
        actions = setOf(copyTarget),
        onAction = { target ->
            if (target == copyTarget && inputAllowed()) {
                // Re-read at click time. An old displayed URL cannot survive session retirement.
                val origin = PhoneTunnel.quickPublicOrigin
                if (origin == null) unavailable() else copy("$origin/mcp")
            }
        }, onEdit = { _, _ -> })
    private val help = style.text(context.getString(R.string.rc_cloudflare_quick_help), secondary = true)
    private val connect = style.text(context.getString(R.string.rc_cloudflare_quick_connect), secondary = true)
    val view = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(help)
        addView(address.view)
        addView(connect)
    }

    fun bind(visible: Boolean) {
        view.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        val url = PhoneTunnel.quickPublicOrigin?.let { "$it/mcp" }
        address.view.visibility = if (url == null) View.GONE else View.VISIBLE
        connect.visibility = address.view.visibility
        address.bindTheme(style.reverbTheme.controls)
        address.bind(listOf(CredentialFieldState(Field.MCP, url.orEmpty(), enabled = true,
            supportingText = context.getString(R.string.rc_settings_credentials_read_only))),
            listOf(CredentialActionState(copyTarget, context.getString(R.string.rc_connection_copy), url != null)))
    }

    override fun close() = address.close()
}
