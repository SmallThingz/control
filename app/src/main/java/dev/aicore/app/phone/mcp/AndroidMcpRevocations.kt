package dev.aicore.app.phone.mcp

import java.util.concurrent.atomic.AtomicBoolean

/** Device-local OFF intent. A persisted missing cutoff never authorizes a recovery-time sample. */
internal data class AndroidMcpPendingRevocation(
    val callerIdentity: String?,
    val providerIdentity: String,
    val throughRevision: Long?,
    val cutoffCaptured: Boolean = false,
) {
    init {
        require(providerIdentity.isNotBlank() && '\n' !in providerIdentity && '\r' !in providerIdentity)
        require(callerIdentity == null ||
            (callerIdentity.isNotBlank() && callerIdentity != "-" && '\n' !in callerIdentity && '\r' !in callerIdentity))
        require(throughRevision == null || (callerIdentity != null && throughRevision >= 0))
        require(!cutoffCaptured || (callerIdentity != null && throughRevision != null))
    }

    fun requireInstallation(caller: String, provider: String) {
        if (!matchesInstallation(caller, provider)) {
            throw AndroidMcpException("provider_changed")
        }
    }

    fun matchesInstallation(caller: String, provider: String): Boolean =
        providerIdentity == provider && (callerIdentity == null || callerIdentity == caller)

    /** Fresh ON recovery only: a replacement's denied access is not an old revoke acknowledgement. */
    fun confirmReplacementDenied(caller: String, provider: String,
        accessState: (() -> AndroidMcpProtocol.AccessState)? = null, access: () -> Boolean) {
        require(!matchesInstallation(caller, provider))
        accessState?.invoke()?.let { if (!it.fullyRevoked()) throw AndroidMcpException("provider_changed") }
        if (access()) throw AndroidMcpException("provider_changed")
    }

    fun encode(): String = "v2\n${callerIdentity ?: "-"}\n$providerIdentity\n${throughRevision ?: "-"}\n${if (cutoffCaptured) "captured" else "unverified"}"

    /** OFF success requires v2 proof that there is neither a grant nor an issued pending consent. */
    fun complete(
        caller: String,
        provider: String,
        supportsRevocation: Boolean,
        access: () -> Boolean,
        revoke: (Long) -> AndroidMcpProtocol.AccessState,
        accessState: () -> AndroidMcpProtocol.AccessState = { throw AndroidMcpException("provider_outcome_unknown") },
    ) {
        requireInstallation(caller, provider)
        if (!supportsRevocation) throw AndroidMcpException("provider_revoke_unsupported")
        val after = if (cutoffCaptured && throughRevision != null) {
            revoke(throughRevision).also {
                if (it.revokedThrough < throughRevision) throw AndroidMcpException("provider_revoke_failed")
            }
        } else {
            // This is read-only recovery evidence, never a new cutoff for a revoke.
            accessState()
        }
        if (!after.fullyRevoked() || access()) {
            throw AndroidMcpException(if (cutoffCaptured) "provider_revoke_failed" else "provider_outcome_unknown")
        }
    }

    /** Explicit ON may recover legacy denied access, but that is never reported as successful OFF. */
    fun recoverForEnable(
        caller: String,
        provider: String,
        supportsRevocation: Boolean,
        access: () -> Boolean,
        revoke: (Long) -> AndroidMcpProtocol.AccessState,
        accessState: () -> AndroidMcpProtocol.AccessState,
    ) {
        requireInstallation(caller, provider)
        if (!supportsRevocation) {
            if (access()) {
                throw AndroidMcpException("provider_revoke_unsupported")
            }
            return
        }
        complete(caller, provider, true, access, revoke, accessState)
    }

    private fun AndroidMcpProtocol.AccessState.fullyRevoked() = !granted && revision == revokedThrough

    companion object {
        fun decode(encoded: String): AndroidMcpPendingRevocation {
            try {
                // Previous drafts persisted only the provider identity. Preserve it, without
                // inventing either caller provenance or a revision cutoff during recovery.
                if (!encoded.startsWith("v1\n") && !encoded.startsWith("v2\n")) {
                    return AndroidMcpPendingRevocation(null, encoded, null)
                }
                val parts = encoded.split('\n')
                val v2 = parts[0] == "v2"
                require(parts.size == if (v2) 5 else 4)
                val caller = parts[1].takeUnless { it == "-" }
                val revision = parts[3].takeUnless { it == "-" }?.let {
                    require(Regex("0|[1-9][0-9]{0,18}").matches(it))
                    requireNotNull(it.toLongOrNull())
                }
                if (v2) require(parts[4] in setOf("captured", "unverified"))
                // v1 did not distinguish a cached granted revision from an original OFF snapshot.
                // Retain its number for diagnosis, but never upgrade it into revocation authority.
                return AndroidMcpPendingRevocation(caller, parts[2], revision, v2 && parts[4] == "captured")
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
    fun begin(providerId: String, caller: String, provider: String,
        supersedeInstallation: Boolean = false): AndroidMcpRevocationAttempt {
        val pending = value(providerId)?.let(AndroidMcpPendingRevocation::decode)
        if (pending != null && !pending.matchesInstallation(caller, provider) && !supersedeInstallation) {
            throw AndroidMcpException("provider_changed")
        }
        val record = if (pending != null && pending.matchesInstallation(caller, provider)) {
            pending
        } else {
            AndroidMcpPendingRevocation(caller, provider, null)
        }
        // Every fresh OFF starts unknown. A cached grant says nothing about a later issued
        // consent, so discard the obsolete observed row without reading or trusting its value.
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
        return expected.copy(throughRevision = revision, cutoffCaptured = true).also {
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
