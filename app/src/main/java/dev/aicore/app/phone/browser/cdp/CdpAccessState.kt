package dev.aicore.app.phone.browser.cdp

internal data class CdpAccessProof<B : Any>(val broker: B? = null, val root: Boolean = false)

/** Cache invalidation happens before work is queued; older probes cannot revive revoked access. */
internal class CdpAccessState<B : Any> {
    private var generation = 0L
    @Volatile private var proof = CdpAccessProof<B>()
    @Synchronized fun begin(): Long {
        proof = CdpAccessProof()
        return ++generation
    }
    @Synchronized fun current(revision: Long): Boolean = revision == generation
    @Synchronized fun complete(revision: Long, observed: CdpAccessProof<B>): Boolean {
        if (revision != generation) return false
        proof = observed
        return true
    }
    fun snapshot(): CdpAccessProof<B> = proof
    fun recheck(probe: (Long) -> CdpAccessProof<B>): CdpAccessProof<B> {
        val revision = begin()
        val observed = probe(revision)
        return if (complete(revision, observed)) observed else CdpAccessProof()
    }
}
