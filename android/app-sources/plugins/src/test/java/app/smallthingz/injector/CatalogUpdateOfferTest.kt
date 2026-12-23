package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class CatalogUpdateOfferTest {
    private val pluginId = "sample"
    private val a = GithubReleasePin("https://github.com/example/plugins", "a".repeat(40),
        "release-a", "sample.zip", "1".repeat(64), "plugin.json")
    private val b = CatalogEntry("Sample", "", a.copy(commit = "b".repeat(40), tag = "release-b"), CatalogIcon())

    private fun updates(generation: String) =
        discoverCatalog(listOf(b), mapOf(pluginId to a), { CatalogCommitRelation.AHEAD }) { pluginId }
            .bindUpdateOffers(mapOf(pluginId to generation))

    @Test fun tappingTheRenderedOfferAfterAnotherInstallationCommitsRejectsBeforeReview() {
        var activeGeneration = "A"
        val rendered = updates(activeGeneration)
        assertEquals(b, rendered.updates.getValue(pluginId))
        val staleClick = rendered.updateOffers.getValue(pluginId)
        var reviews = 0
        fun openRenderedOffer() {
            staleClick.requireCurrent(activeGeneration)
            reviews++
        }

        activeGeneration = "C" // The pointer moved while Plus still held the rendered A → B row.
        val failure = assertThrows(StaleCatalogUpdateOffer::class.java) { openRenderedOffer() }
        assertEquals("Installation changed. Go back and reopen the update from the catalog.", failure.message)
        assertEquals(0, reviews)
    }

    @Test fun alreadyOpenReviewRejectsBeforeDispatchAndFreshRowsRebindToTheirGeneration() {
        val rendered = updates("A")
        val offer = rendered.updateOffers.getValue(pluginId)
        offer.requireCurrent("A") // Detail opened before C committed.
        assertThrows(StaleCatalogUpdateOffer::class.java) { offer.requireCurrent("C") }
        assertThrows(StaleCatalogUpdateOffer::class.java) { offer.requireCurrent(null) }

        val fresh = updates("C")
        assertEquals(rendered.updates, fresh.updates)
        assertNotEquals(rendered, fresh) // Equal rows still need to replace the old click closure.
        fresh.updateOffers.getValue(pluginId).requireCurrent("C")
    }

    @Test fun unprovenReplacementIsNotShownInTheCatalog() {
        val manual = discoverCatalog(listOf(b), mapOf(pluginId to a), { CatalogCommitRelation.UNKNOWN }) { pluginId }
            .bindUpdateOffers(mapOf(pluginId to "C"))
        assertTrue(manual.showEmpty(true))
        assertTrue(manual.updateOffers.isEmpty())
    }
}
