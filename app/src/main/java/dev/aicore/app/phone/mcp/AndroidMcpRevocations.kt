package dev.aicore.app.phone.mcp

import java.util.concurrent.atomic.AtomicBoolean

/** Device-local OFF intent. A persisted missing cutoff never authorizes a recovery-time sample. */
internal data class AndroidMcpPendingRevocation(
    val callerIdentity: String?,
    val providerIdentity: String,
    val throughRevision: Long?,
) {
    init {
        require(providerIdentity.isNotBlank() && '\n' !in providerIdentity && '\r' !in providerIdentity)
        require(callerIdentity == null ||
            (callerIdentity.isNotBlank() && callerIdentity != "-" && '\n' !in callerIdentity && '\r' !in callerIdentity))
        require(throughRevision == null || (callerIdentity != null && throughRevision >= 0))
    }

    fun requireInstallation(caller: String, provider: String) {
        if (!matchesInstallation(caller, provider)) {
            throw AndroidMcpException("provider_changed")
        }
    }

    fun matchesInstallation(caller: String, provider: String): Boolean =
        providerIdentity == provider && (callerIdentity == null || callerIdentity == caller)

    /** Fresh ON recovery only: a replacement's denied access is not an old revoke acknowledgement. */
    fun confirmReplacementDenied(caller: String, provider: String, access: () -> Boolean) {
        require(!matchesInstallation(caller, provider))
        if (access()) throw AndroidMcpException("provider_changed")
    }

    fun encode(): String = "v1\n${callerIdentity ?: "-"}\n$providerIdentity\n${throughRevision ?: "-"}"

    /** Only a verified denied-access reply can settle legacy or unknown-cutoff intent. */
    fun complete(
        caller: String,
        provider: String,
        supportsRevocation: Boolean,
        access: () -> Boolean,
        revoke: (Long) -> AndroidMcpProtocol.AccessState,
    ) {
        requireInstallation(caller, provider)
        if (supportsRevocation && throughRevision != null) {
            val after = revoke(throughRevision)
            if (after.revokedThrough < throughRevision || after.granted) {
                throw AndroidMcpException("provider_revoke_failed")
            }
        }
        if (access()) throw AndroidMcpException(when {
            !supportsRevocation -> "provider_revoke_unsupported"
            throughRevision == null -> "provider_outcome_unknown"
            else -> "provider_revoke_failed"
        })
    }

    companion object {
        fun decode(encoded: String): AndroidMcpPendingRevocation {
            try {
                // Previous drafts persisted only the provider identity. Preserve it, without
                // inventing either caller provenance or a revision cutoff during recovery.
                if (!encoded.startsWith("v1\n")) return AndroidMcpPendingRevocation(null, encoded, null)
                val parts = encoded.split('\n')
                require(parts.size == 4)
                val caller = parts[1].takeUnless { it == "-" }
                val revision = parts[3].takeUnless { it == "-" }?.let {
                    require(Regex("0|[1-9][0-9]{0,18}").matches(it))
                    requireNotNull(it.toLongOrNull())
                }
                return AndroidMcpPendingRevocation(caller, parts[2], revision)
            } catch (_: IllegalArgumentException) {
                throw AndroidMcpException("provider_outcome_unknown")
            }
        }
    }
}

/** Never persisted: only the original live OFF attempt may sample a previously unknown cutoff. */
internal class AndroidMcpRevocationAttempt(
    val pending: AndroidMcpPendingRevocation,
    mayCaptureCutoff: Boolean,
) {
    private val capture = AtomicBoolean(mayCaptureCutoff)
    fun claimInitialCapture(): Boolean = capture.compareAndSet(true, false)
}

/** The caller serializes these mutations with the registry's route/selection admission. */
internal class AndroidMcpRevocations(
    private val read: (String) -> String?,
    private val commit: (Map<String, String?>) -> Boolean,
) {
    // SharedPreferences may publish its memory edit even when disk commit fails. Keep the
    // conservative pre-write intent until a later successful commit confirms the same keys.
    private val unconfirmed = mutableMapOf<String, String?>()
    private fun value(key: String): String? = if (unconfirmed.containsKey(key)) unconfirmed[key] else read(key)
    private fun observedKey(providerId: String) = "observed:$providerId"

    @Synchronized
    fun hasPending(providerId: String): Boolean = value(providerId) != null

    @Synchronized
    fun observe(providerId: String, caller: String, provider: String, revision: Long) {
        if (hasPending(providerId)) throw AndroidMcpException("provider_disabled")
        save(mapOf(observedKey(providerId) to AndroidMcpPendingRevocation(caller, provider, revision).encode()))
    }

    @Synchronized
    fun begin(providerId: String, caller: String, provider: String,
        supersedeInstallation: Boolean = false): AndroidMcpRevocationAttempt {
        val pending = value(providerId)?.let(AndroidMcpPendingRevocation::decode)
        if (pending != null && !pending.matchesInstallation(caller, provider) && !supersedeInstallation) {
            throw AndroidMcpException("provider_changed")
        }
        val record = if (pending != null && pending.matchesInstallation(caller, provider)) {
            pending
        } else {
            val observed = value(observedKey(providerId))?.let(AndroidMcpPendingRevocation::decode)
            observed?.takeIf { it.callerIdentity == caller && it.providerIdentity == provider }
                ?: AndroidMcpPendingRevocation(caller, provider, null)
        }
        // One durable edit precedes returning OFF to the caller. Consume the observed grant
        // so neither a retry nor a later OFF can recycle an observation from before this OFF.
        save(mapOf(providerId to record.encode(), observedKey(providerId) to null))
        val fresh = pending == null || !pending.matchesInstallation(caller, provider)
        return AndroidMcpRevocationAttempt(record, fresh && record.throughRevision == null)
    }

    @Synchronized
    fun pending(providerId: String): AndroidMcpPendingRevocation? =
        value(providerId)?.let(AndroidMcpPendingRevocation::decode)

    @Synchronized
    fun confirm(providerId: String, expected: AndroidMcpPendingRevocation) {
        if (pending(providerId) != expected) throw AndroidMcpException("provider_disabled")
        save(mapOf(providerId to expected.encode()))
    }

    @Synchronized
    fun capture(providerId: String, expected: AndroidMcpPendingRevocation,
        revision: Long): AndroidMcpPendingRevocation {
        if (pending(providerId) != expected || expected.throughRevision != null || expected.callerIdentity == null) {
            throw AndroidMcpException("provider_disabled")
        }
        return expected.copy(throughRevision = revision).also {
            // No provider mutation may be sent unless this durable cutoff write succeeds.
            save(mapOf(providerId to it.encode()))
        }
    }

    @Synchronized
    fun finish(providerId: String, expected: AndroidMcpPendingRevocation) {
        if (pending(providerId) != expected) throw AndroidMcpException("provider_disabled")
        save(mapOf(providerId to null))
    }

    private fun save(changes: Map<String, String?>) {
        val before = changes.keys.associateWith(::value)
        var confirmed = false
        try {
            if (!commit(changes)) throw AndroidMcpException("provider_unavailable")
            confirmed = true
        } finally {
            for ((key, next) in changes) {
                if (confirmed) unconfirmed.remove(key)
                else unconfirmed[key] = before[key] ?: next.takeUnless { key.startsWith("observed:") }
            }
        }
    }
}
