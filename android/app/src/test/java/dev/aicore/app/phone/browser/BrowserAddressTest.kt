package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserAddressTest {
    @Test fun unavailableAddressIsNotAnAuthoredEmptyDraftOrCommittedBinding() {
        var unavailable = 0
        assertFalse(incomingAddressAvailable(null) { unavailable++ })
        assertEquals(1, unavailable)
        assertTrue(incomingAddressAvailable("") { unavailable++ })
        assertTrue(incomingAddressAvailable("null") { unavailable++ })
        assertEquals(1, unavailable)
        val binding = BrowserAddressBinding()
        binding.bind("https://fixture.invalid/")
        assertTrue(binding.isDraft(null, preserveDraft = false))
        assertNull(binding.capture(null, true, false, 0, 0))
        assertNull(binding.bindFromPage("https://other.invalid/", null, false, false))
        assertFalse(binding.isDraft("https://fixture.invalid/", false))
        assertEquals("", binding.capture("", true, false, 0, 0)?.text)
        assertEquals("null", binding.capture("null", true, false, 0, 4)?.text)
    }

    @Test fun defaultsToHttpsAndPreservesExplicitHttpsAddresses() {
        assertEquals("https://example.org/guide", BrowserAddress.fromInput("  example.org/guide  "))
        assertEquals("https://example.org/?next=https://example.net", BrowserAddress.fromInput("example.org/?next=https://example.net"))
        assertEquals("https://localhost:8443/", BrowserAddress.fromInput("localhost:8443/"))
        assertEquals("https://example.org:8080/", BrowserAddress.fromInput("https://example.org:8080/"))
    }

    @Test fun cleartextAddressesAreRejectedBeforeNavigation() {
        assertNull(BrowserAddress.fromInput("http://example.org/"))
        assertNull(BrowserAddress.fromInput("http://127.0.0.1:8080/"))
        assertNull(BrowserAddress.navigationUri("HTTP://example.org/"))
    }

    @Test fun rejectsNonWebAddressesAndAmbiguousAuthority() {
        for (address in listOf("", "https:///page", "https://user@example.org/", "https://example.org:65536/",
            "https://example.org\\@odd.example/", "javascript:alert(1)", "file:///etc/hosts", "content://example.org/",
            "intent://example.org/", "data:text/html,example")) {
            assertNull(address, BrowserAddress.fromInput(address))
        }
        assertNull(BrowserAddress.navigationUri("//example.org"))
    }

    @Test fun localOmniboxSearchesTextAndKeepsValidAddresses() {
        assertEquals("https://duckduckgo.com/?q=weather", BrowserAddress.fromOmnibox("weather", BrowserSearchEngine.DUCKDUCKGO))
        assertEquals("https://search.brave.com/search?q=weather", BrowserAddress.fromOmnibox("weather"))
        assertEquals("https://search.brave.com/search?q=coffee+%26+tea", BrowserAddress.fromOmnibox(" coffee & tea "))
        assertEquals("https://example.org/guide", BrowserAddress.fromOmnibox("example.org/guide"))
        assertEquals("https://localhost:8443", BrowserAddress.fromOmnibox("localhost:8443"))
        assertEquals("https://[::1]:8443/", BrowserAddress.fromOmnibox("[::1]:8443/"))
    }

    @Test fun selectedSearchEngineChangesOnlyEncodedOmniboxQueries() {
        val google = BrowserSearchEngine.GOOGLE
        assertEquals("https://www.google.com/search?q=caf%C3%A9+%26+tea",
            BrowserAddress.fromOmnibox(" café & tea ", google))
        assertEquals("https://example.org/guide", BrowserAddress.fromOmnibox("example.org/guide", google))
        assertNull(BrowserAddress.fromOmnibox("javascript:alert(1)", google))
        assertNull(BrowserAddress.fromInput("café & tea"))
    }

    @Test fun eachEngineUsesExactHttpsSearchWithoutReferralParameters() {
        val expected = linkedMapOf(
            BrowserSearchEngine.BRAVE to "https://search.brave.com/search?q=",
            BrowserSearchEngine.DUCKDUCKGO to "https://duckduckgo.com/?q=",
            BrowserSearchEngine.GOOGLE to "https://www.google.com/search?q=",
            BrowserSearchEngine.BING to "https://www.bing.com/search?q=",
            BrowserSearchEngine.STARTPAGE to "https://www.startpage.com/sp/search?query=",
            BrowserSearchEngine.ECOSIA to "https://www.ecosia.org/search?q=",
            BrowserSearchEngine.MOJEEK to "https://www.mojeek.com/search?q=",
        )
        assertEquals(expected.keys.toList(), BrowserSearchEngine.entries.toList())
        for ((engine, prefix) in expected) {
            assertEquals(prefix + "caf%C3%A9+%26+tea+%2B%3F", BrowserAddress.fromOmnibox(" café & tea +? ", engine))
            assertEquals("https://example.org/guide", BrowserAddress.fromOmnibox("example.org/guide", engine))
            assertNull(BrowserAddress.fromOmnibox("file: /etc/hosts", engine))
        }
    }

    @Test fun omniboxDoesNotSendMalformedOrUnsupportedAddressesToSearch() {
        for (address in listOf("http://example.org", "file: /etc/hosts", "javascript:alert(1)",
            "https://example.org:65536/", "https://user@example.org", "https://example.org/example path", "")) {
            assertNull(address, BrowserAddress.fromOmnibox(address))
        }
        assertNull(BrowserAddress.fromInput("coffee and tea"))
    }

    @Test fun persistentHistoryExcludesQueryStringsAndFragments() {
        assertEquals("https://example.org/guide", BrowserAddress.historyUrl("https://example.org/guide"))
        assertNull(BrowserAddress.historyUrl("https://example.org/guide?q=term"))
        assertNull(BrowserAddress.historyUrl("https://example.org/guide#section"))
        assertNull(BrowserAddress.historyUrl("https://user@example.org/guide"))
    }

    @Test fun recreationRetainsOnlyWholeEligibleHttpsAddresses() {
        val prefix = "https://example.org/?q="
        val address = prefix + "a".repeat(BrowserAddress.MAX_RETAINED_ADDRESS_CHARS - prefix.length)
        val oversized = address + "b"
        assertEquals(address, BrowserAddress.restorableUrl(address))
        assertNull(BrowserAddress.restorableUrl(oversized))
        assertEquals(oversized, BrowserAddress.fromInput(oversized))
        assertNull(BrowserAddress.restorableUrl("http://example.org/"))
        assertNull(BrowserAddress.restorableUrl("https://user@example.org/"))
    }

    @Test fun focusedUntouchedEditorUsesTheRestoredRedirectDestination() {
        val original = "https://example.org/previous"
        val redirected = "https://example.org/"
        val binding = BrowserAddressBinding()
        assertEquals(original, binding.bind(original))
        assertNull(binding.bindFromPage(redirected, original, focused = true, preserveDraft = false))
        val saved = checkNotNull(binding.capture(StringBuilder(original), focused = true,
            preserveDraft = false, start = 2, end = original.length))
        assertFalse(saved.draft)
        assertTrue(saved.focused)
        assertEquals(redirected, saved.restoredText(redirected))
        assertEquals(2 to redirected.length, saved.selectionIn(redirected))
        assertNull(binding.capture(original, focused = false, preserveDraft = false, start = -1, end = -1))
    }

    @Test fun untouchedEditorShowsTheLatestRedirectDestinationOnBlur() {
        val original = "https://example.org/previous"
        val redirected = "https://example.org/"
        val binding = BrowserAddressBinding()
        binding.bind(original)
        assertNull(binding.bindFromPage(redirected, original, focused = true, preserveDraft = false))
        assertEquals(redirected, binding.bindFromPage(redirected, StringBuilder(original), focused = false, preserveDraft = false))
        assertFalse(binding.isDraft(redirected, preserveDraft = false))
    }

    @Test fun blurAndLatePageUpdatesPreserveUnsubmittedDrafts() {
        val original = "https://example.org/previous"
        val redirected = "https://example.org/"
        val later = "https://example.org/next"
        val binding = BrowserAddressBinding()
        binding.bind(original)
        for ((draft, restored) in listOf("draft.example/notes" to false, "" to false, original to true)) {
            assertNull(binding.bindFromPage(redirected, draft, focused = true, preserveDraft = restored))
            assertNull(binding.bindFromPage(redirected, draft, focused = false, preserveDraft = restored))
            assertNull(binding.bindFromPage(later, draft, focused = false, preserveDraft = restored))
            assertTrue(binding.isDraft(draft, preserveDraft = restored))
        }
    }

    @Test fun submittedAddressCanFollowPassiveRedirectsAgain() {
        val original = "https://example.org/previous"
        val submitted = "https://example.org/chosen"
        val redirected = "https://example.org/"
        val binding = BrowserAddressBinding()
        binding.bind(original)
        assertTrue(binding.isDraft("example.org/chosen", preserveDraft = false))
        assertEquals(submitted, binding.bind(submitted))
        assertEquals(submitted, binding.bindFromPage(submitted, submitted, focused = false, preserveDraft = false))
        assertEquals(redirected, binding.bindFromPage(redirected, submitted, focused = false, preserveDraft = false))
        assertFalse(binding.isDraft(redirected, preserveDraft = false))
    }

    @Test fun deliberateEditsKeepTheirTextAndSelectionAcrossAHistoryChange() {
        val original = "https://example.org/previous"
        val redirected = "https://example.org/"
        val draft = "draft.example/notes"
        val binding = BrowserAddressBinding()
        binding.bind(original)
        assertNull(binding.bindFromPage(redirected, original, focused = false, preserveDraft = true))
        val saved = checkNotNull(binding.capture(draft, focused = true, preserveDraft = false, start = 9, end = 2))
        assertTrue(saved.draft)
        assertEquals(draft, saved.restoredText(redirected))
        assertEquals(9 to 2, saved.selectionIn(draft))
        val cleared = checkNotNull(binding.capture("", focused = false, preserveDraft = false, start = 0, end = 0))
        assertTrue(cleared.draft)
        assertEquals("", cleared.restoredText(redirected))
    }

    @Test fun restoredDraftEqualToPageUrlSurvivesLaterPassiveUpdates() {
        val original = "https://example.org/original"
        val chosen = "https://example.org/chosen"
        val later = "https://example.org/later"
        val binding = BrowserAddressBinding().apply { bind(original) }
        assertNull(binding.bindFromPage(chosen, chosen, focused = true, preserveDraft = false))
        val saved = checkNotNull(binding.capture(chosen, true, false, 2, 7))
        val restored = checkNotNull(saved.restoredText(chosen))
        assertEquals(chosen, restored)
        assertTrue(saved.restoresDraft)
        assertEquals(2 to 7, saved.selectionIn(restored))
        binding.bind(chosen)
        assertNull(binding.bindFromPage(later, restored, focused = false, preserveDraft = saved.restoresDraft))
    }

    @Test fun restoredEmptyDraftSurvivesLaterPassiveUpdates() {
        val original = "https://example.org/original"
        val current = "https://example.org/current"
        val binding = BrowserAddressBinding().apply { bind(original) }
        val saved = checkNotNull(binding.capture("", false, false, 0, 0))
        val restored = checkNotNull(saved.restoredText(current))
        assertEquals("", restored)
        assertTrue(saved.restoresDraft)
        assertEquals(0 to 0, saved.selectionIn(restored))
        binding.bind(current)
        assertNull(binding.bindFromPage("https://example.org/later", restored, false, saved.restoresDraft))
    }

    @Test fun discardedOversizedDraftDoesNotPinTheFallbackPageAddress() {
        val original = "https://example.org/original"
        val current = "https://example.org/current"
        val later = "https://example.org/later"
        val binding = BrowserAddressBinding().apply { bind(original) }
        val oversized = "x".repeat(BrowserAddress.MAX_RETAINED_ADDRESS_CHARS + 1)
        val saved = checkNotNull(binding.capture(oversized, true, false, 0, oversized.length))
        assertTrue(saved.draft)
        assertTrue(saved.tooLong)
        assertNull(saved.restoredText(current))
        assertFalse(saved.restoresDraft)
        binding.bind(current)
        assertEquals(later, binding.bindFromPage(later, current, false, saved.restoresDraft))
    }

    @Test fun restoredFocusedUntouchedAddressContinuesFollowingThePage() {
        val original = "https://example.org/original"
        val current = "https://example.org/current"
        val later = "https://example.org/later"
        val binding = BrowserAddressBinding().apply { bind(original) }
        assertNull(binding.bindFromPage(current, original, true, false))
        val saved = checkNotNull(binding.capture(original, true, false, 2, original.length))
        val restored = checkNotNull(saved.restoredText(current))
        assertTrue(saved.focused)
        assertFalse(saved.draft)
        assertFalse(saved.restoresDraft)
        assertEquals(current, restored)
        binding.bind(current)
        assertEquals(later, binding.bindFromPage(later, restored, false, saved.restoresDraft))
    }

    @Test fun blocksOnlyListedResourceDomainsAndTheirSubdomains() {
        val rules = BrowserAdRules(setOf("longer.ads.example", "ads.example"))
        assertEquals("ads.example", rules.matchingDomain("ads.example", isMainFrame = false))
        assertEquals("ads.example", rules.matchingDomain("Images.ADS.example.", isMainFrame = false))
        assertNull(rules.matchingDomain("ads.example", isMainFrame = true))
        assertNull(rules.matchingDomain("different-ads.example", isMainFrame = false))
        assertNull(rules.matchingDomain("ads.example.bad.example", isMainFrame = false))
        assertNull(rules.matchingDomain("ads.example..", isMainFrame = false))
        assertNull(rules.matchingDomain("example", isMainFrame = false))
        assertNull(rules.matchingDomain(null, isMainFrame = false))
    }

    @Test fun blocksPageInitiatedAdDocumentsWhileAllowingDirectNavigation() {
        val rules = BrowserAdRules()
        for (host in listOf("ad.doubleclick.net", "POPADS.NET.", "cdn.onclickads.net", "syndication.realsrv.com")) {
            assertNull(rules.matchingDomain(host, isMainFrame = true))
            assertTrue(rules.matchingDomain(host, isMainFrame = true, pageInitiated = true) != null)
            assertTrue(rules.matchingDomain(host, isMainFrame = false) != null)
        }
        for (host in listOf("ads.example.org", "popads.net.example.org", "notpopads.net", "www.google.com")) {
            assertNull(rules.matchingDomain(host, isMainFrame = true, pageInitiated = true))
            assertNull(rules.matchingDomain(host, isMainFrame = false))
        }
    }

    @Test fun targetsPopunderSitesWithoutMatchingUnrelatedNames() {
        val rules = BrowserAdRules()
        for (host in listOf("moviesmod.com", "www.moviesmod.fit", "moviesmod1.co.in", "DriveSeed.org.")) {
            assertTrue(host, rules.suppressPageWindows(host))
        }
        for (host in listOf("notmoviesmod.com", "moviesmod.com.example.org", "fakedriveseed.net", "example.com")) {
            assertFalse(host, rules.suppressPageWindows(host))
        }
        assertFalse(rules.suppressPageWindows(null))
    }

    @Test fun classifiesRequestsUsingDestinationBeforePathAndAccept() {
        val rules = BrowserAdRules()
        assertEquals("subdocument", rules.resourceType("/widget.js", mapOf("sec-fetch-dest" to "iframe")))
        assertEquals("xmlhttprequest", rules.resourceType("/images.jpg", mapOf("Sec-Fetch-Dest" to "empty")))
        assertEquals("script", rules.resourceType("/test.MJS", emptyMap()))
        assertEquals("image", rules.resourceType("/proxy", mapOf("accept" to "image/webp,*/*")))
        assertEquals("other", rules.resourceType(null, emptyMap()))
    }

    @Test fun sharedOriginOmitsPageDataAndRetainsOriginBoundaries() {
        assertEquals("https://example.org", BrowserAddress.httpsOrigin("HTTPS://EXAMPLE.ORG:443/private?q=1#section"))
        assertEquals("https://example.org:1443", BrowserAddress.httpsOrigin("https://example.org:1443/page"))
        assertEquals("https://sub.example.org", BrowserAddress.httpsOrigin("https://sub.example.org/page"))
        assertNull(BrowserAddress.httpsOrigin("http://example.org/page"))
        assertNull(BrowserAddress.httpsOrigin("https://secret@example.org/"))
    }
}
