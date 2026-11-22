package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDownloadProvenanceTest {
    private val owner = Any()
    private val url = "https://fixture.example/attachment"
    private val origin = "https://fixture.example"

    @Test fun consumesOnlyAnObservedApprovedGet() {
        val requests = BrowserDownloadProvenance()
        requests.authorize(owner, url, origin)
        assertNull(requests.take(owner, url))
        requests.authorize(owner, url, origin)
        requests.observe(owner, url, "GET")
        assertEquals(BrowserDownloadProvenance.Get(origin), requests.take(owner, url))
        assertNull(requests.take(owner, url))
    }

    @Test fun postToSameUrlCannotBeReplayedAsGet() {
        val requests = BrowserDownloadProvenance()
        requests.authorize(owner, url, origin)
        requests.observe(owner, url, "POST")
        assertNull(requests.take(owner, url))

        requests.authorize(owner, url, origin)
        requests.observe(owner, url, "GET")
        requests.observe(owner, url, "POST")
        assertNull(requests.take(owner, url))
    }

    @Test fun refusesMismatchedOwnerUrlOrCompetingRequests() {
        val requests = BrowserDownloadProvenance()
        requests.authorize(owner, url, origin)
        requests.observe(Any(), url, "GET")
        assertNull(requests.take(owner, url))

        requests.authorize(owner, url, origin)
        requests.observe(owner, url, "GET")
        requests.observe(owner, "https://fixture.example/other", "GET")
        assertNull(requests.take(owner, url))

        requests.authorize(owner, url, origin)
        requests.observe(owner, url, "GET")
        assertNull(requests.take(owner, "${url}?different=true"))
    }

    @Test fun matchesEquivalentRootAddressesAndRespectsOriginAndQuery() {
        assertTrue(sameBrowserDownloadUrl("https://fixture.example", "https://FIXTURE.example:443/"))
        assertFalse(sameBrowserDownloadUrl(url, "https://fixture.example:8443/attachment"))
        assertFalse(sameBrowserDownloadUrl(url, "${url}?v=2"))
    }

    @Test fun restoresReadinessOnlyForTheCapturedDocument() {
        val saved = BrowserDocumentBeforeDownload("https://fixture.example/previous", "Previous")
        assertTrue(saved.stillDisplayed(saved.url, saved.url, hasCertificate = true))
        assertFalse(saved.stillDisplayed(url, saved.url, hasCertificate = true))
        assertFalse(saved.stillDisplayed(saved.url, url, hasCertificate = true))
        assertFalse(saved.stillDisplayed(saved.url, saved.url, hasCertificate = false))

        val blank = BrowserDocumentBeforeDownload(null, null)
        assertTrue(blank.stillDisplayed(null, null, hasCertificate = false))
        assertFalse(blank.stillDisplayed(url, url, hasCertificate = true))
    }
}
