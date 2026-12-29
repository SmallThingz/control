package dev.aicore.app.phone.browser

import org.junit.Assert.*
import org.junit.Test

class BrowserIncomingLinkTest {
    // Synthetic request: no real provider app, receiver, account or token.
    private val google = "https://accounts.google.com/o/oauth2/v2/auth?" +
        "response_type=code&client_id=synthetic&redirect_uri=http%3A%2F%2Flocalhost%3A32123%2F" +
        "&state=synthetic1234567890&code_challenge_method=S256"
    private val ordinary = "https://example.invalid/article"

    @Test fun rejectedEntryReportsOnlyStaticObservedCause() {
        val callback = "http://localhost:41234/?code=synthetic&state=Synthetic_State_Only_123456"
        assertNull(BrowserIncomingLink.receive(callback, null, 10))
        assertEquals(BrowserIncomingLink.RejectedEntry.CALLBACK_NOT_REDIRECT,
            BrowserIncomingLink.rejectedEntry(callback, null, false))
        assertEquals(BrowserIncomingLink.RejectedEntry.CALLBACK_NOT_REDIRECT,
            BrowserIncomingLink.rejectedEntry("synthetic-retained", null, true))
        assertEquals(BrowserIncomingLink.RejectedEntry.UNSUPPORTED_ADDRESS,
            BrowserIncomingLink.rejectedEntry("fixture-app://ordinary", null, false))
    }

    @Test fun onlyExactGoogleEntryCanBecomeOneShotExternalChoice() {
        val pending = BrowserIncomingLink.receive(google, google, 40L)!!
        assertEquals(BrowserIncomingLink.Kind.GOOGLE, pending.kind)
        assertTrue(pending.live(40L))
        assertNull(pending.persistable())
        assertNull(pending.takeNavigation(41L))
        assertEquals(google, pending.takeGoogle(42L))
        assertFalse(pending.live(43L))
        assertNull(pending.takeGoogle(43L))
    }

    @Test fun malformedGoogleEntryNeverFallsThroughToWebView() {
        listOf(
            google + "&code=synthetic",
            google + "&access_token=synthetic",
            google + "&response_type=code",
            google + "#fragment",
            google.replace("response_type=code", "response_type=token"),
        ).forEach { malformed ->
            assertTrue(BrowserIncomingLink.redactIntent(malformed))
            val pending = BrowserIncomingLink.receive(malformed, malformed, 0L)!!
            assertEquals(BrowserIncomingLink.Kind.INVALID_GOOGLE, pending.kind)
            assertNull(pending.persistable())
            assertNull(pending.takeNavigation(1L))
            assertNull(pending.takeGoogle(1L))
        }
        val normalized = BrowserIncomingLink.receive(google, google + "&extra=changed", 0L)!!
        assertEquals(BrowserIncomingLink.Kind.INVALID_GOOGLE, normalized.kind)
        assertNull(normalized.takeGoogle(1L))
    }

    @Test fun rotationProcessRestoreExpiryCancelAndReplacementNeverReplay() {
        assertNull(BrowserIncomingLink.restore(google, 100L))
        val expired = BrowserIncomingLink.receive(google, google, 20L)!!
        assertEquals(1L, expired.remaining(30_019L))
        assertNull(expired.takeGoogle(30_020L))
        val previous = BrowserIncomingLink.receive(google, google, 0L)!!
        val replacement = BrowserIncomingLink.receive(google, google, 4L)!!
        previous.retire()
        assertNull(previous.takeGoogle(5L))
        assertNull(previous.persistable())
        assertEquals(google, replacement.takeGoogle(5L))
        val canceled = BrowserIncomingLink.receive(google, google, 10L)!!
        canceled.retire()
        assertNull(canceled.takeGoogle(11L))
        assertNull(BrowserIncomingLink.restore(canceled.persistable(), 12L))
    }

    @Test fun pageActionMayPreemptOnlyExactOwnedIncomingPopupNotOtherModal() {
        val reviewPopup = Any()
        val unrelatedPopup = Any()
        fun available(popup: Any?, owned: Any? = reviewPopup, review: Boolean = true,
            confirmation: Boolean = false, pending: Boolean = false) =
            BrowserIncomingLink.pageActionChromeAvailable(popup, owned, review, confirmation, pending)
        assertTrue(available(null))
        assertTrue(available(reviewPopup))
        assertFalse(available(unrelatedPopup))
        assertFalse(available(reviewPopup, owned = null))
        assertFalse(available(reviewPopup, review = false))
        assertFalse(available(reviewPopup, confirmation = true))
        assertFalse(available(reviewPopup, pending = true))
        assertFalse(available(null, confirmation = true))
        assertFalse(available(null, pending = true))
    }

    @Test fun existingExactCallbackPromptBlocksNewUnstartedGoogleReviewWithoutConsumingCallback() {
        val loopback = BrowserOAuthLoopback()
        val request = google + "&code_challenge=" + "A".repeat(43)
        assertTrue(loopback.arm(request, 100L))
        val provider = "https://accounts.google.com"
        val callback = "http://localhost:32123/?code=synthetic&state=synthetic1234567890"
        val ticket = loopback.interceptTicket(callback, provider, redirect = true, mainFrame = true, method = "GET", now = 101L)!!
        assertTrue(BrowserIncomingLink.reviewBlocked(false, false) {
            loopback.hasCurrentPrompt({ provider }, true, 102L)
        })
        assertNull(loopback.confirm(ticket, 103L))
        val pending = BrowserIncomingLink.receive(google, google, 104L)!!
        pending.retire() // production denies the new unstarted review, retains old callback
        assertNull(pending.takeGoogle(105L))
        assertSame(ticket, loopback.nextPrompt(ticket, { provider }, true, true, true, 106L))
        assertNotNull(loopback.confirm(ticket, 107L))
        assertFalse(loopback.hasCurrentPrompt({ error("retired route cannot inspect origin") }, true, 108L))
    }

    @Test fun staleNonMainAndPostGoogleEntriesCannotReachReview() {
        fun classify(address: String, current: Boolean, main: Boolean, method: String) =
            BrowserIncomingLink.googlePageEntry(address, current, main, method)
        assertEquals(BrowserIncomingLink.GooglePageEntry.REVIEW, classify(google, true, true, "GET"))
        assertEquals(BrowserIncomingLink.GooglePageEntry.REFUSE, classify(google, false, true, "GET"))
        assertEquals(BrowserIncomingLink.GooglePageEntry.REFUSE, classify(google, true, false, "GET"))
        assertEquals(BrowserIncomingLink.GooglePageEntry.REFUSE, classify(google, true, true, "POST"))
        assertEquals(BrowserIncomingLink.GooglePageEntry.REFUSE, classify(google + "%GG", false, true, "GET"))
        assertEquals(BrowserIncomingLink.GooglePageEntry.ORDINARY, classify(ordinary, false, false, "POST"))
    }

    @Test fun inBrowserGoogleEntryRequiresExactPriorOwnerAndConsumesOnce() {
        val accepted = BrowserIncomingLink.browserGoogleNavigation(google, google, true, 100L)!!
        assertEquals(BrowserIncomingLink.Kind.GOOGLE, accepted.kind)
        assertNull(accepted.persistable())
        assertNull(accepted.takeNavigation(101L))
        assertEquals(google, accepted.takeGoogle(102L))
        assertNull(accepted.takeGoogle(103L))
        val denied = BrowserIncomingLink.browserGoogleNavigation(google, google, false, 100L)!!
        assertEquals(BrowserIncomingLink.Kind.INVALID_GOOGLE, denied.kind)
        assertNull(denied.persistable())
        assertNull(denied.takeGoogle(101L))
        val different = google + "&extra=changed"
        assertEquals(BrowserIncomingLink.Kind.INVALID_GOOGLE,
            BrowserIncomingLink.browserGoogleNavigation(google, different, true, 100L)!!.kind)
        assertNull(BrowserIncomingLink.browserGoogleNavigation(ordinary, ordinary, true, 100L))
        val callback = "http://localhost:32123/?code=synthetic&state=synthetic1234567890"
        assertNull(BrowserIncomingLink.browserGoogleNavigation(callback, callback, true, 100L))
    }

    @Test fun malformedExactGoogleEntryRemainsSensitiveWithoutLaunchAuthority() {
        listOf(google + "%GG", google.replace("https://", "http://"), google + "#fragment").forEach { malformed ->
            assertTrue(incomingGoogleAuthorizationEndpoint(malformed))
            assertTrue(BrowserIncomingLink.redactIntent(malformed))
            assertTrue(sensitiveOAuthAddress(malformed))
            assertNull(retainedBrowserAddress(malformed))
            val denied = BrowserIncomingLink.browserGoogleNavigation(malformed, null, true, 10L)!!
            assertEquals(BrowserIncomingLink.Kind.INVALID_GOOGLE, denied.kind)
            assertNull(denied.persistable())
            assertNull(denied.takeGoogle(11L))
        }
        val ordinaryMalformed = ordinary + "%GG"
        assertFalse(incomingGoogleAuthorizationEndpoint(ordinaryMalformed))
        assertNull(BrowserIncomingLink.browserGoogleNavigation(ordinaryMalformed, null, true, 10L))
    }

    @Test fun malformedMicrosoftEntryIsTransientWithoutGoogleOrReceiverAuthority() {
        val entry = "https://login.microsoftonline.com/common/oauth2/v2.0/authorize"
        val validSyntax = listOf("$entry?state=synthetic_marker#fragment",
            "$entry?state=synthetic_marker&padding=${"x".repeat(17 * 1024)}")
        for (address in validSyntax) {
            assertTrue(BrowserIncomingLink.redactIntent(address))
            assertFalse(BrowserIncomingLink.mayRetainOrdinaryIntent(address,address))
            assertNull(BrowserIncomingLink.restore(address,10L))
            val pending = BrowserIncomingLink.receive(address,address,10L)!!
            assertEquals(BrowserIncomingLink.Kind.SENSITIVE,pending.kind)
            assertNull(pending.persistable()); assertNull(pending.takeGoogle(11L))
            // Existing explicit navigation remains transient; no new provider or receiver authority.
            assertEquals(address,pending.takeNavigation(11L)); assertNull(pending.takeNavigation(12L))
        }
        val malformed = "$entry?state=synthetic_marker&bad=%zz"
        assertTrue(BrowserIncomingLink.redactIntent(malformed))
        assertFalse(BrowserIncomingLink.mayRetainOrdinaryIntent(malformed,null))
        assertNull(BrowserIncomingLink.receive(malformed,null,10L))
        assertNull(BrowserIncomingLink.restore(malformed,10L))
        val lookalike = "$entry/ordinary?state=synthetic_marker"
        assertFalse(BrowserIncomingLink.redactIntent(lookalike))
        assertEquals(BrowserIncomingLink.Kind.ORDINARY,BrowserIncomingLink.receive(lookalike,lookalike,10L)!!.kind)
    }

    @Test fun intentRetentionRequiresAdmittedOrdinaryLink() {
        assertTrue(BrowserIncomingLink.mayRetainOrdinaryIntent(ordinary, ordinary))
        assertFalse(BrowserIncomingLink.mayRetainOrdinaryIntent(google, google))
        assertFalse(BrowserIncomingLink.mayRetainOrdinaryIntent(google + "%GG", null))
        assertFalse(BrowserIncomingLink.mayRetainOrdinaryIntent("app.invalid://callback?code=fake", null))
        assertFalse(BrowserIncomingLink.mayRetainOrdinaryIntent(null, null))
    }

    @Test fun ordinaryGooglePagesOtherProvidersAndCallbackDoNotGainExternalAuthority() {
        val normalGoogle = "https://accounts.google.com/help"
        val otherHost = google.replace("accounts.google.com", "example.invalid")
        listOf(ordinary, normalGoogle).forEach { normal ->
            val pending = BrowserIncomingLink.receive(normal, normal, 0L)!!
            assertEquals(BrowserIncomingLink.Kind.ORDINARY, pending.kind)
            assertEquals(normal, pending.persistable())
            assertNull(pending.takeGoogle(30_001L))
            assertEquals(normal, BrowserIncomingLink.restore(normal, 30_002L)!!.takeNavigation(90_000L))
        }
        // OAuth-shaped other-provider URLs are transient, but missing PKCE
        // challenge means no incoming loopback receipt or external authority.
        val generic = BrowserIncomingLink.receive(otherHost, otherHost, 0L)!!
        assertEquals(BrowserIncomingLink.Kind.SENSITIVE, generic.kind)
        assertNull(generic.persistable())
        assertNull(generic.takeGoogle(1L))
        assertFalse(BrowserOAuthLoopback().arm(otherHost, 1L, incoming = true))
        assertNull(BrowserIncomingLink.receive(otherHost.replace("https://","http://"), otherHost, 0L))
        val ms = "https://login.microsoftonline.com/common/oauth2/v2.0/authorize?response_type=code"
        val otherProvider = BrowserIncomingLink.receive(ms, ms, 0L)!!
        assertEquals(BrowserIncomingLink.Kind.SENSITIVE, otherProvider.kind)
        assertNull(otherProvider.persistable())
        assertNull(otherProvider.takeGoogle(1L))
        assertEquals(ms, otherProvider.takeNavigation(1L))
        val callback = "http://localhost:32123/?code=synthetic&state=synthetic1234567890"
        assertTrue(BrowserIncomingLink.redactIntent(callback))
        assertNull(BrowserIncomingLink.receive(callback, null, 0L))
        assertNull(BrowserIncomingLink.restore(callback, 0L))
        val previouslyUpgraded = callback.replace("http://", "https://")
        assertTrue(BrowserIncomingLink.redactIntent(previouslyUpgraded))
        assertNull(BrowserIncomingLink.receive(callback, previouslyUpgraded, 0L))
        assertNull(BrowserIncomingLink.receive(previouslyUpgraded, previouslyUpgraded, 0L))
        assertNull(BrowserIncomingLink.restore(previouslyUpgraded, 0L))
        val fragment = "https://localhost:32123/#access_token=synthetic"
        assertTrue(BrowserIncomingLink.redactIntent(fragment))
        assertNull(BrowserIncomingLink.receive(fragment, fragment, 0L))
        assertNull(BrowserIncomingLink.restore(fragment, 0L))
        val insecure = google.replace("https://", "http://")
        assertTrue(BrowserIncomingLink.redactIntent(insecure))
        val rejected = BrowserIncomingLink.receive(insecure, google, 0L)!!
        assertEquals(BrowserIncomingLink.Kind.INVALID_GOOGLE, rejected.kind)
        assertNull(rejected.takeGoogle(1L))
        assertNull(rejected.takeNavigation(1L))
    }
    @Test fun retainedOriginalStateBlocksExternalReceiptAndIntentBeforeNewTabAllocation() {
        val state="Owned_State_Synthetic_123456789"
        val initial="https://identity.example.test/oauth/authorize?response_type=code&client_id=owned" +
            "&redirect_uri=http%3A%2F%2Flocalhost%3A41234%2Fowned%2Fcallback&state=$state" +
            "&code_challenge=${"x".repeat(43)}&code_challenge_method=S256"
        val owner=BrowserOAuthLoopback()
        assertTrue(owner.arm(initial,1,incoming=true))
        val wrong="https://localhost/owned/callback?code=synthetic&state=$state"
        val normal="https://localhost/health?code=diagnostic"
        for (value in listOf(wrong, normal)) {
            val matched=BrowserIncomingLink.matchesRetainedResponse(value,value) { owner.refusesRendererResponse(it,2) }
            assertEquals(value==wrong,matched)
            val receipt=BrowserIncomingLink.receive(value,value,2,matched)
            assertEquals(value==normal,receipt!=null)
            assertEquals(value==normal,BrowserIncomingLink.mayRetainOrdinaryIntent(value,value,matched))
        }
        assertTrue(BrowserIncomingLink.matchesRetainedResponse(null,wrong) { owner.refusesRendererResponse(it,2) })
    }
}
