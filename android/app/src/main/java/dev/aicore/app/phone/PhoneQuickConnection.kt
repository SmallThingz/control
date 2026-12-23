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

/** These two values belong to the same live temporary session. */
internal class PhoneQuickConnection(
    private val context: Context,
    private val inputAllowed: () -> Boolean,
    private val copy: (String) -> Unit,
    private val unavailable: () -> Unit,
    private val readLiveDetails: () -> PhoneTunnel.QuickConnectionDetails? = { PhoneTunnel.quickConnectionDetails },
) : AutoCloseable {
    private enum class Field { MCP, CLIENT_ID }
    private val style = PhoneStyle(context)
    private val copyTargets = Field.entries.map { CredentialActionTarget(it, CredentialFieldAction.COPY) }
    private var displayed: PhoneTunnel.QuickConnectionDetails? = null
    private val address = CredentialFieldGroup(context, style.reverbTheme.controls,
        listOf(CredentialFieldSpec(Field.MCP, context.getString(R.string.rc_cloudflare_server_url),
            editable = false, keyboard = CredentialKeyboard.URI),
            CredentialFieldSpec(Field.CLIENT_ID, context.getString(R.string.rc_cloudflare_oauth_client_id),
                editable = false, keyboard = CredentialKeyboard.TEXT)),
        actions = copyTargets.toSet(),
        onAction = { target ->
            if (target.action == CredentialFieldAction.COPY && inputAllowed()) {
                val current = readLiveDetails()
                if (current == null || current != displayed) unavailable()
                else copy(when (target.field) {
                    Field.MCP -> current.mcpUrl
                    Field.CLIENT_ID -> current.fallbackClientId
                })
            }
        }, onEdit = { _, _ -> })
    private val help = style.text(context.getString(R.string.rc_cloudflare_quick_help), secondary = true)
    val view = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(help)
        addView(address.view)
    }

    fun bind(visible: Boolean) {
        displayed = if (visible) readLiveDetails() else null
        view.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        val current = displayed
        help.visibility = if (current == null) View.VISIBLE else View.GONE
        address.view.visibility = if (current == null) View.GONE else View.VISIBLE
        address.bindTheme(style.reverbTheme.controls)
        address.bind(listOf(CredentialFieldState(Field.MCP, current?.mcpUrl.orEmpty()),
            CredentialFieldState(Field.CLIENT_ID, current?.fallbackClientId.orEmpty())),
            copyTargets.map { CredentialActionState(it, context.getString(R.string.rc_connection_copy), current != null) })
    }

    override fun close() = address.close()
}
