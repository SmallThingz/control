package dev.aicore.app.phone

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import dev.aicore.app.R
import smallthingz.ui.common.ControlTheme
import smallthingz.ui.common.CredentialActionTarget
import smallthingz.ui.common.CredentialFieldAction
import smallthingz.ui.common.CredentialFieldGroup
import smallthingz.ui.common.CredentialFieldSpec
import smallthingz.ui.common.CredentialKeyboard
import smallthingz.ui.components.NativeInputGate
import smallthingz.ui.dsl.child
import smallthingz.ui.reverb.ReverbControlScreenSections
import smallthingz.ui.reverb.ReverbTextSurfaceScope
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

internal fun phoneSettingsConnectionBody(
    context: Context,
    chatGptForm: View,
    cloudflareForm: View,
    localForm: View,
    inputAllowed: () -> Boolean,
): View = object : LinearLayout(context), NativeInputGate, ReverbTextSurfaceScope {
    override val acceptsNativeInput get() = inputAllowed()
}.apply {
    orientation = LinearLayout.VERTICAL
    child(chatGptForm)
    child(cloudflareForm)
    child(localForm)
}

/** Presentation groups do not determine editability or the retained draft's field order. */
internal enum class PhoneTunnelCredentialSection(val label: Int) {
    MANUAL_INPUTS(R.string.rc_settings_credentials_manual_inputs),
    GENERATE(R.string.rc_settings_credentials_generate),
    READ_ONLY(R.string.rc_settings_credentials_read_only),
}

/** Stable semantic IDs; limits apply to user edits, never to restored saved values. */
internal enum class PhoneTunnelCredentialField(
    val provider: TunnelProvider,
    val label: Int,
    val maxInputLength: Int? = null,
    val editable: Boolean = true,
    val keyboard: CredentialKeyboard = CredentialKeyboard.PASSWORD,
    val section: PhoneTunnelCredentialSection = PhoneTunnelCredentialSection.MANUAL_INPUTS,
) {
    CHATGPT_ID(TunnelProvider.CHATGPT, R.string.rc_tunnel_chatgpt_id, 248),
    CHATGPT_KEY(TunnelProvider.CHATGPT, R.string.rc_tunnel_chatgpt_key, 4097),
    CLOUDFLARE_CONNECTOR(TunnelProvider.CLOUDFLARE, R.string.rc_tunnel_cloudflare_token, 8193),
    CLOUDFLARE_ORIGIN(TunnelProvider.CLOUDFLARE, R.string.rc_cloudflare_public_origin, 2049,
        keyboard = CredentialKeyboard.URI),
    CLOUDFLARE_SERVER_URL(TunnelProvider.CLOUDFLARE, R.string.rc_cloudflare_server_url, editable = false,
        keyboard = CredentialKeyboard.URI, section = PhoneTunnelCredentialSection.READ_ONLY),
    CLOUDFLARE_OAUTH_CLIENT_ID(TunnelProvider.CLOUDFLARE, R.string.rc_cloudflare_oauth_client_id, editable = false,
        keyboard = CredentialKeyboard.TEXT, section = PhoneTunnelCredentialSection.READ_ONLY),
    CLOUDFLARE_OWNER_KEY(TunnelProvider.CLOUDFLARE, R.string.rc_cloudflare_owner_key, 257,
        section = PhoneTunnelCredentialSection.GENERATE),
    CLIENT_TOKEN(TunnelProvider.CLOUDFLARE, R.string.rc_client_token, editable = false,
        section = PhoneTunnelCredentialSection.GENERATE),
    LOCAL_HOST(TunnelProvider.LOCAL, R.string.rc_local_host, 16, keyboard = CredentialKeyboard.TEXT),
    LOCAL_PORT(TunnelProvider.LOCAL, R.string.rc_local_port, 6, keyboard = CredentialKeyboard.TEXT),
    LOCAL_PUBLIC_ORIGIN(TunnelProvider.LOCAL, R.string.rc_local_public_origin, 301, keyboard = CredentialKeyboard.URI),
    LOCAL_SERVER_URL(TunnelProvider.LOCAL, R.string.rc_cloudflare_server_url, editable = false,
        keyboard = CredentialKeyboard.URI, section = PhoneTunnelCredentialSection.READ_ONLY),
    LOCAL_CLIENT_TOKEN(TunnelProvider.LOCAL, R.string.rc_client_token, editable = false,
        section = PhoneTunnelCredentialSection.GENERATE);

    val isClientToken get() = this == CLIENT_TOKEN || this == LOCAL_CLIENT_TOKEN
}

internal fun phoneTunnelCredentialPresentation(provider: TunnelProvider): List<PhoneTunnelCredentialField> =
    PhoneTunnelCredentialSection.entries.flatMap { section ->
        PhoneTunnelCredentialField.entries.filter { it.provider == provider && it.section == section }
    }

internal val PhoneTunnelCredentialField.actions: List<CredentialFieldAction>
    get() = when (this) {
        PhoneTunnelCredentialField.CHATGPT_ID, PhoneTunnelCredentialField.CHATGPT_KEY ->
            listOf(CredentialFieldAction.REVEAL, CredentialFieldAction.COPY)
        PhoneTunnelCredentialField.LOCAL_HOST, PhoneTunnelCredentialField.LOCAL_PORT,
        PhoneTunnelCredentialField.LOCAL_PUBLIC_ORIGIN -> emptyList()
        PhoneTunnelCredentialField.LOCAL_CLIENT_TOKEN ->
            listOf(CredentialFieldAction.REVEAL, CredentialFieldAction.COPY, CredentialFieldAction.REROLL)
        PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR, PhoneTunnelCredentialField.CLIENT_TOKEN,
        PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY ->
            listOf(CredentialFieldAction.REVEAL, CredentialFieldAction.COPY)
        PhoneTunnelCredentialField.LOCAL_SERVER_URL, PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN,
        PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL, PhoneTunnelCredentialField.CLOUDFLARE_OAUTH_CLIENT_ID ->
            listOf(CredentialFieldAction.COPY)
    }

internal fun phoneTunnelCredentialSpecs(
    provider: TunnelProvider,
    label: (Int) -> String,
): List<CredentialFieldSpec<PhoneTunnelCredentialField>> {
    val fields = phoneTunnelCredentialPresentation(provider)
    return fields.mapIndexed { index, field ->
        val startsGroup = index == 0 || fields[index - 1].section != field.section
        CredentialFieldSpec(field, label(field.label), editable = field.editable,
            maxInputLength = field.maxInputLength, keyboard = field.keyboard,
            startsGroup = startsGroup, groupLabel = if (startsGroup) label(field.section.label) else null)
    }
}

internal fun phoneTunnelCredentialGroup(
    context: Context,
    theme: ControlTheme,
    provider: TunnelProvider,
    onAction: (CredentialActionTarget<PhoneTunnelCredentialField>) -> Unit,
    onEdit: (PhoneTunnelCredentialField, String) -> Unit,
): CredentialFieldGroup<PhoneTunnelCredentialField> {
    val fields = phoneTunnelCredentialSpecs(provider) { context.getString(it) }
    return CredentialFieldGroup(context, theme,
        fields,
        actions = fields.flatMap { spec ->
            spec.id.actions.map { CredentialActionTarget(spec.id, it) }
        }.toSet(), onAction = onAction, onEdit = onEdit)
}

/** Managed connection values are presented without editors; generation still owns the draft. */
internal fun phoneManagedCloudflareCredentialSpecs(
    label: (Int) -> String,
): List<CredentialFieldSpec<PhoneTunnelCredentialField>> {
    val fields = listOf(PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY, PhoneTunnelCredentialField.CLIENT_TOKEN,
        PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR, PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN,
        PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL, PhoneTunnelCredentialField.CLOUDFLARE_OAUTH_CLIENT_ID)
    return fields.mapIndexed { index, field ->
        CredentialFieldSpec(field, label(field.label), editable = false, keyboard = field.keyboard,
            startsGroup = index == 0)
    }
}

internal fun phoneManagedCloudflareCredentialGroup(
    context: Context,
    theme: ControlTheme,
    onAction: (CredentialActionTarget<PhoneTunnelCredentialField>) -> Unit,
): CredentialFieldGroup<PhoneTunnelCredentialField> {
    val fields = phoneManagedCloudflareCredentialSpecs { context.getString(it) }
    return CredentialFieldGroup(context, theme, fields,
        actions = fields.flatMap { spec ->
            spec.id.actions.map { CredentialActionTarget(spec.id, it) }
        }.toSet(), onAction = onAction, onEdit = { _, _ -> })
}

internal class PhoneManagedCloudflareDetails(
    context: Context,
    sections: ReverbControlScreenSections,
    theme: ControlTheme,
    onAction: (CredentialActionTarget<PhoneTunnelCredentialField>) -> Unit,
    onRotate: () -> Unit,
) {
    val fields = phoneManagedCloudflareCredentialGroup(context, theme, onAction)
    val rotate = sections.action(context.getString(R.string.rc_cloudflare_rotate_fallback_credentials),
        false, onRotate).apply { filterTouchesWhenObscured = true }
    val view = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(fields.view)
        addView(rotate)
    }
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

    fun localEndpoint(): LocalMcpEndpoint? = LocalMcpEndpoint.fromFields(
        get(PhoneTunnelCredentialField.LOCAL_HOST).trim(),
        get(PhoneTunnelCredentialField.LOCAL_PORT).trim(),
        get(PhoneTunnelCredentialField.LOCAL_PUBLIC_ORIGIN).trim(),
    )

    fun appliedCloudflareClientId(stored: StoredCloudflareOAuth?): String? = stored?.takeIf {
        it.config.publicOrigin == get(PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN) &&
            it.config.ownerKey == get(PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY)
    }?.fallbackClientId

    fun clear() = values.clear()

    // Retained positional draft contract. Never derive this from presentation groups or enum order.
    private fun fields(provider: TunnelProvider): List<PhoneTunnelCredentialField> = when (provider) {
        TunnelProvider.LOCAL -> listOf(PhoneTunnelCredentialField.LOCAL_HOST, PhoneTunnelCredentialField.LOCAL_PORT,
            PhoneTunnelCredentialField.LOCAL_PUBLIC_ORIGIN)
        TunnelProvider.CHATGPT -> listOf(PhoneTunnelCredentialField.CHATGPT_ID, PhoneTunnelCredentialField.CHATGPT_KEY)
        TunnelProvider.CLOUDFLARE -> listOf(PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR,
            PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN, PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY)
    }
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
internal class PhoneSettingsDiscardConfirmation<Destination : Any> {
    private var warnedDestination: Destination? = null

    fun confirm(destination: Destination): Boolean {
        val confirmed = warnedDestination == destination
        warnedDestination = if (confirmed) null else destination
        return confirmed
    }

    fun reset() { warnedDestination = null }
}

/** Validation contains semantic field ownership and resource IDs, never credential values. */
internal class PhoneTunnelValidationFailure(val provider: TunnelProvider,
    private val detail: Int? = null, private val field: PhoneTunnelCredentialField? = null) {
    val message: Int get() = detail ?: when (provider) {
        TunnelProvider.LOCAL -> R.string.rc_local_host_invalid
        TunnelProvider.CHATGPT -> R.string.rc_tunnel_chatgpt_invalid
        TunnelProvider.CLOUDFLARE -> R.string.rc_cloudflare_setup_oauth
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
            R.string.rc_cloudflare_setup_oauth, PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN)
        if (!CloudflareOAuthConfig.validOwnerKey(values[2])) return PhoneTunnelValidationFailure(TunnelProvider.CLOUDFLARE,
            R.string.rc_cloudflare_owner_invalid, PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY)
    }
    edited[TunnelProvider.LOCAL]?.let { values ->
        if (values.size != 3 || !LocalMcpEndpoint.validHost(values[0]))
            return PhoneTunnelValidationFailure(TunnelProvider.LOCAL, R.string.rc_local_host_invalid,
                PhoneTunnelCredentialField.LOCAL_HOST)
        if (LocalMcpEndpoint.parsePort(values[1]) == null)
            return PhoneTunnelValidationFailure(TunnelProvider.LOCAL, R.string.rc_local_port_invalid,
                PhoneTunnelCredentialField.LOCAL_PORT)
        if (LocalMcpEndpoint.fromFields(values[0], values[1], values[2]) == null)
            return PhoneTunnelValidationFailure(TunnelProvider.LOCAL, R.string.rc_local_public_origin_invalid,
                PhoneTunnelCredentialField.LOCAL_PUBLIC_ORIGIN)
    }
    return null
}
