package dev.aicore.app.phone

import android.content.Context
import android.view.View
import dev.aicore.app.R
import smallthingz.ui.common.ControlTheme
import smallthingz.ui.common.CredentialActionTarget
import smallthingz.ui.common.CredentialFieldAction
import smallthingz.ui.common.CredentialFieldGroup
import smallthingz.ui.common.CredentialFieldSpec
import smallthingz.ui.common.CredentialKeyboard
import smallthingz.ui.reverb.ReverbControlScreenSections
import smallthingz.ui.reverb.settings.ReverbLabeledSegmentedSelector

internal fun phoneSettingsAccessSection(
    context: Context,
    sections: ReverbControlScreenSections,
    theme: View,
    permissions: View,
): View = sections.access(theme, context.getString(R.string.rc_settings_access), permissions)

internal fun phoneSettingsProviderSection(
    sections: ReverbControlScreenSections,
    selector: ReverbLabeledSegmentedSelector<TunnelProvider>,
    body: View,
    guide: PhoneTunnelProviderGuide? = null,
): View = sections.connection(selector, body, guide?.view)

/** Stable semantic IDs; limits apply to user edits, never to restored saved values. */
internal enum class PhoneTunnelCredentialField(
    val provider: TunnelProvider,
    val label: Int,
    val maxInputLength: Int? = null,
    val editable: Boolean = true,
    val keyboard: CredentialKeyboard = CredentialKeyboard.PASSWORD,
) {
    CHATGPT_ID(TunnelProvider.CHATGPT, R.string.rc_tunnel_chatgpt_id, 248),
    CHATGPT_KEY(TunnelProvider.CHATGPT, R.string.rc_tunnel_chatgpt_key, 4097),
    CLOUDFLARE_CONNECTOR(TunnelProvider.CLOUDFLARE, R.string.rc_tunnel_cloudflare_token, 8193),
    CLOUDFLARE_ORIGIN(TunnelProvider.CLOUDFLARE, R.string.rc_cloudflare_public_origin, 2049,
        keyboard = CredentialKeyboard.URI),
    CLOUDFLARE_SERVER_URL(TunnelProvider.CLOUDFLARE, R.string.rc_cloudflare_server_url, editable = false,
        keyboard = CredentialKeyboard.URI),
    CLOUDFLARE_CLIENT_ID(TunnelProvider.CLOUDFLARE, R.string.rc_cloudflare_oauth_client_id, editable = false,
        keyboard = CredentialKeyboard.TEXT),
    CLOUDFLARE_NO_SECRET(TunnelProvider.CLOUDFLARE, R.string.rc_cloudflare_client_secret, editable = false,
        keyboard = CredentialKeyboard.TEXT),
    CLOUDFLARE_OWNER_KEY(TunnelProvider.CLOUDFLARE, R.string.rc_cloudflare_owner_key, 257),
    CLIENT_TOKEN(TunnelProvider.CLOUDFLARE, R.string.rc_client_token, editable = false),
}

internal fun phoneTunnelCredentialGroup(
    context: Context,
    theme: ControlTheme,
    provider: TunnelProvider,
    onAction: (CredentialActionTarget<PhoneTunnelCredentialField>) -> Unit,
    onEdit: (PhoneTunnelCredentialField, String) -> Unit,
): CredentialFieldGroup<PhoneTunnelCredentialField> {
    // Keep setup inputs together before applied/client information. This is presentation
    // order only: draft snapshots retain the enum's editable-field order below.
    val fields = PhoneTunnelCredentialField.entries.filter { it.provider == provider }
        .sortedBy { !it.editable }
    return CredentialFieldGroup(context, theme,
        fields.map { CredentialFieldSpec(it, context.getString(it.label),
            editable = it.editable, maxInputLength = it.maxInputLength, keyboard = it.keyboard) },
        actions = fields.flatMap { field ->
            val actions = when (field) {
                PhoneTunnelCredentialField.CHATGPT_ID, PhoneTunnelCredentialField.CHATGPT_KEY -> listOf(CredentialFieldAction.REVEAL)
                PhoneTunnelCredentialField.CLIENT_TOKEN, PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY -> CredentialFieldAction.entries
                PhoneTunnelCredentialField.CLOUDFLARE_NO_SECRET -> emptyList()
                else -> if (field.keyboard == CredentialKeyboard.PASSWORD)
                    listOf(CredentialFieldAction.REVEAL, CredentialFieldAction.COPY) else listOf(CredentialFieldAction.COPY)
            }
            actions.map { CredentialActionTarget(field, it) }
        }.toSet(), onAction = onAction, onEdit = onEdit)
}

/** Main-thread draft storage, separate from editor lifetime and never serialized into a Bundle. */
internal class PhoneTunnelCredentialValues {
    private val values = mutableMapOf<PhoneTunnelCredentialField, String>()

    operator fun get(field: PhoneTunnelCredentialField): String = values[field].orEmpty()

    fun edit(field: PhoneTunnelCredentialField, value: String) {
        require(field.editable)
        values[field] = value
    }

    fun snapshot(provider: TunnelProvider): List<String> = fields(provider).map { get(it) }

    fun restore(provider: TunnelProvider, saved: List<String>?) {
        val fields = fields(provider)
        require(saved == null || saved.size == fields.size)
        fields.forEachIndexed { index, field -> edit(field, saved?.get(index).orEmpty()) }
    }

    fun clear() = values.clear()

    private fun fields(provider: TunnelProvider) =
        PhoneTunnelCredentialField.entries.filter { it.provider == provider && it.editable }
}

internal fun maskedClientTokenText(value: String?, revealed: Boolean): String = when {
    value == null -> ""
    revealed -> value
    else -> "••••••••••••••••"
}

/** A failed read keeps the private draft pending. Discard invalidates every older read. */
internal class PhoneTunnelDraftRestoration {
    class Pending(val provider: TunnelProvider?, val credentials: Map<TunnelProvider, List<String>>)

    private var revision = 0
    var pending: Pending? = null
        private set
    val awaitingStorage get() = pending != null
    val hasDraft get() = pending?.let { it.provider != null || it.credentials.isNotEmpty() } == true

    fun restore(provider: TunnelProvider?, credentials: Map<TunnelProvider, List<String>>) {
        discard()
        pending = Pending(provider, credentials.mapValues { it.value.toList() })
    }

    fun beginRead(): Int = ++revision
    fun accepts(read: Int): Boolean = read == revision

    fun reconcile(read: Int, succeeded: Boolean): Pending? {
        if (!accepts(read) || !succeeded) return null
        return pending.also { pending = null }
    }

    fun discard() {
        ++revision
        pending = null
    }
}

/** Keep confirmation available long enough to hear it; edits, leaving and pausing reset it. */
internal class PhoneSettingsDiscardConfirmation {
    private var warned = false
    fun confirm(): Boolean = warned.also { warned = !it }
    fun reset() { warned = false }
}

/** Validation contains semantic field ownership and resource IDs, never credential values. */
internal class PhoneTunnelValidationFailure(val provider: TunnelProvider,
    private val detail: Int? = null, private val field: PhoneTunnelCredentialField? = null) {
    val message: Int get() = detail ?: when (provider) {
        TunnelProvider.CHATGPT -> R.string.rc_tunnel_chatgpt_invalid
        TunnelProvider.CLOUDFLARE -> R.string.rc_tunnel_cloudflare_empty
    }

    // ChatGPT's ID/key are validated as a pair; expose the error on both retained editors.
    fun errorFor(field: PhoneTunnelCredentialField): Int? =
        message.takeIf { field.editable && field.provider == provider && (this.field == null || this.field == field) }
}

internal fun phoneTunnelValidationFailure(edited: Map<TunnelProvider, List<String>>): PhoneTunnelValidationFailure? {
    edited[TunnelProvider.CHATGPT]?.let { (id, key) ->
        if (ChatGptTunnelConfig.fromFields(id, key, null) == null) {
            return PhoneTunnelValidationFailure(TunnelProvider.CHATGPT)
        }
    }
    edited[TunnelProvider.CLOUDFLARE]?.let { values ->
        if (values.size != 3 || !TunnelConfigStore.validCloudflareToken(values[0]))
            return PhoneTunnelValidationFailure(TunnelProvider.CLOUDFLARE)
        if (!CloudflareOAuthConfig.validOrigin(values[1])) return PhoneTunnelValidationFailure(TunnelProvider.CLOUDFLARE,
            R.string.rc_cloudflare_origin_invalid, PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN)
        if (!CloudflareOAuthConfig.validOwnerKey(values[2])) return PhoneTunnelValidationFailure(TunnelProvider.CLOUDFLARE,
            R.string.rc_cloudflare_owner_invalid, PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY)
    }
    return null
}
