package app.smallthingz.injector

internal data class CatalogDiscovery(
    val updates: Map<String, CatalogEntry>,
    val available: List<CatalogEntry>,
    val updateOffers: Map<String, CatalogUpdateOffer> = emptyMap(),
) {
    fun bindUpdateOffers(generations: Map<String, String>): CatalogDiscovery = copy(
        updateOffers = updates.keys.associateWith { id -> CatalogUpdateOffer(id, generations.getValue(id)) },
    )

    fun showEmpty(complete: Boolean) = complete && updates.isEmpty() && available.isEmpty()
}

/** The installation against which this specific Updates action was classified. */
internal data class CatalogUpdateOffer(val pluginId: String, val generation: String) {
    fun requireCurrent(activeGeneration: String?) {
        if (activeGeneration != generation) throw StaleCatalogUpdateOffer()
    }
}

internal class StaleCatalogUpdateOffer :
    IllegalStateException("Installation changed. Go back and reopen the update from the catalog.")

/** The stored pin came from a verified installation. Only compare releases of its own plugin. */
internal fun discoverCatalog(
    entries: List<CatalogEntry>,
    installed: Map<String, GithubReleasePin>,
    compare: (CatalogCommitComparison) -> CatalogCommitRelation,
    installedIds: Set<String> = installed.keys,
    manifestId: (CatalogEntry) -> String?,
): CatalogDiscovery {
    val updates = linkedMapOf<String, CatalogEntry>()
    val available = mutableListOf<CatalogEntry>()
    val installedPins = installed.values.toSet()
    val comparisons = mutableMapOf<CatalogCommitComparison, CatalogCommitRelation>()
    for (entry in entries.distinctBy { it.release }) {
        val pin = entry.release
        if (pin in installedPins) continue
        val id = manifestId(entry) ?: continue
        if (id !in installedIds) {
            available += entry
            continue
        }
        val old = installed[id] ?: continue
        if (old.repository.equals(pin.repository, true) && !old.sameCatalogArtifact(pin)) {
            val relation = if (old.commit.equals(pin.commit, true)) CatalogCommitRelation.AHEAD else {
                val pair = CatalogCommitComparison.of(old, pin)
                pair.relativeTo(old, comparisons.getOrPut(pair) { compare(pair) })
            }
            if (relation == CatalogCommitRelation.AHEAD) updates.putIfAbsent(id, entry)
        }
    }
    return CatalogDiscovery(updates, available.sortedBy { it.name.lowercase() })
}

/** A renamed release or asset with identical source and bytes is already installed. */
internal fun GithubReleasePin.sameCatalogArtifact(other: GithubReleasePin): Boolean =
    repository.equals(other.repository, ignoreCase = true) &&
        commit.equals(other.commit, ignoreCase = true) &&
        sha256.equals(other.sha256, ignoreCase = true)

internal fun catalogReplacementConfirmed(
    previousGeneration: String,
    returnedGeneration: String,
    activeGeneration: String?,
    reviewedPin: GithubReleasePin,
    activePin: GithubReleasePin?,
): Boolean = returnedGeneration != previousGeneration && activeGeneration == returnedGeneration && activePin == reviewedPin
