package app.smallthingz.injector

/** Serialized access-control state. Pending consent is deliberately never restored from disk. */
internal class ControlGrantLedger(
    private val read: (String) -> State?,
    private val write: (String, State) -> Boolean,
) {
    data class State(val revision: Long = 0, val approved: Long = 0, val revokedThrough: Long = 0) {
        init {
            require(revision >= 0 && revokedThrough in 0..revision)
            require(approved == 0L || (approved > revokedThrough && approved <= revision))
        }
        val granted: Boolean get() = approved > revokedThrough
    }

    class Unavailable : IllegalStateException("Access state unavailable")
    private data class Pending(val token: String, val revision: Long)
    private val pending = mutableMapOf<String, Pending>()
    private val failed = mutableSetOf<String>()

    @Synchronized
    fun state(key: String): State {
        if (key in failed) throw Unavailable()
        return try { read(key) ?: State() } catch (_: Exception) {
            failed.add(key)
            throw Unavailable()
        }
    }

    private fun persist(key: String, next: State) {
        val saved = try { write(key, next) } catch (_: Exception) { false }
        if (!saved) {
            // SharedPreferences may have changed its memory even when commit failed. Never
            // authorize from that unacknowledged value or roll an older grant back into it.
            failed.add(key)
            pending.remove(key)
            throw Unavailable()
        }
    }

    @Synchronized
    fun begin(key: String, token: String): Long {
        require(token.isNotEmpty())
        val old = state(key)
        if (old.revision == Long.MAX_VALUE) throw Unavailable()
        val next = old.copy(revision = old.revision + 1)
        persist(key, next)
        pending[key] = Pending(token, next.revision)
        return next.revision
    }

    @Synchronized
    fun isPending(key: String, token: String, revision: Long): Boolean {
        if (pending[key] != Pending(token, revision)) return false
        val current = state(key)
        return revision == current.revision && revision > current.revokedThrough
    }

    @Synchronized
    fun cancel(key: String, token: String) {
        if (pending[key]?.token == token) pending.remove(key)
    }

    @Synchronized
    fun decide(key: String, token: String, revision: Long, allow: Boolean): Boolean {
        if (!isPending(key, token, revision)) return false
        pending.remove(key) // One shot, including a failed durable write.
        // Preserve the existing consent UI's cancellation semantics: declining a replacement
        // request is not an instruction to revoke an earlier approved grant.
        if (!allow) return true
        val old = state(key)
        persist(key, old.copy(approved = revision))
        return true
    }

    @Synchronized
    fun revoke(key: String, cutoff: Long): State {
        val old = state(key)
        require(cutoff >= 0 && cutoff <= old.revision)
        if (cutoff <= old.revokedThrough) return old
        val through = maxOf(old.revokedThrough, cutoff)
        val next = old.copy(approved = old.approved.takeIf { it > through } ?: 0,
            revokedThrough = through)
        persist(key, next)
        if ((pending[key]?.revision ?: Long.MAX_VALUE) <= through) pending.remove(key)
        return next
    }

    @Synchronized
    fun revokeCurrent(key: String): State = revoke(key, state(key).revision)

    companion object {
        fun parseRevision(value: String): Long {
            require(value.length in 1..19 && value.all { it in '0'..'9' })
            require(value == "0" || value[0] != '0')
            return value.toLongOrNull() ?: throw IllegalArgumentException("Invalid revision")
        }
    }
}
