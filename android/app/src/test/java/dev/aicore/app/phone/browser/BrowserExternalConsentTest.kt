package dev.aicore.app.phone.browser

import org.junit.Assert.*
import org.junit.Test

class BrowserExternalConsentTest {
    private val source = "https://origin.invalid/start"
    private val destination = "https://origin.invalid/redirect"
    private val link = BrowserExternalLink(
        BrowserExternalTarget(BROWSER_EXTERNAL_VIEW_ACTION, "fixture-app://return", "org.fixture.app"), null)

    private fun admitted(navigation: BrowserExternalNavigation): BrowserExternalNavigation.Prompt {
        navigation.userLink(source, destination, 100)
        navigation.start(Any(), destination, pageInitiated = true, now = 101)
        val exact = navigation.intercept("fixture-app://return", directSource = null, redirect = true, now = 102)
        assertEquals(source, exact)
        return navigation.stagePrompt(checkNotNull(exact), link, 102)
    }

    @Test fun admittedRedirectWaitsForFocusAndOneExplicitChoice() {
        val navigation = BrowserExternalNavigation()
        val ticket = admitted(navigation)
        assertNull(navigation.confirmPrompt(ticket, { source }, true, true, 103))
        assertNull(navigation.nextPrompt(ticket, { source }, true, false, true, 104))
        assertTrue(navigation.ownsPrompt(ticket, { source }, true, 104))
        assertSame(ticket, navigation.nextPrompt(null, { source }, true, true, true, 105))
        // Our own displayed chrome cannot prompt twice.
        assertNull(navigation.nextPrompt(ticket, { source }, true, false, false, 106))
        assertNull(navigation.confirmPrompt(ticket, { source }, true, false, 106))
        assertSame(link, navigation.confirmPrompt(ticket, { source }, true, true, 107))
        assertNull(navigation.confirmPrompt(ticket, { source }, true, true, 108))
        assertNull(ticket.contents())
    }

    @Test fun actualHideNavigationExpiryAndModalConflictRetireOnlyExistingPrompt() {
        for (scenario in 0..4) {
            val navigation = BrowserExternalNavigation()
            val ticket = admitted(navigation)
            when (scenario) {
                0 -> assertNull(navigation.nextPrompt(ticket, { error("hidden owner cannot read source") },
                    false, false, true, 103))
                1 -> navigation.clear() // actual suspend/tab/explicit navigation
                2 -> navigation.start(Any(), "https://other.invalid/", true, 103)
                3 -> assertNull(navigation.nextPrompt(ticket, { source }, true, false, true, 10_103))
                4 -> assertNull(navigation.nextPrompt(ticket, { source }, true, false, false, 103))
            }
            assertNull(ticket.contents())
            assertNull(navigation.nextPrompt(null, { source }, true, true, true, 104))
        }
        val navigation = BrowserExternalNavigation()
        val ticket = admitted(navigation)
        assertNull(navigation.nextPrompt(ticket, { destination }, true, true, true, 103))
        assertNull(ticket.contents())
    }

    @Test fun incomingAuthorizationArbitrationPreservesExistingPagePromptWithoutOfferingIt() {
        val navigation = BrowserExternalNavigation()
        val ticket = admitted(navigation)
        assertTrue(BrowserIncomingLink.reviewBlocked(false, false) {
            navigation.hasCurrentPrompt({ source }, true, 103)
        })
        assertFalse(ticket.offered)
        assertNull(navigation.confirmPrompt(ticket, { source }, true, true, 104))
        assertSame(ticket, navigation.nextPrompt(null, { source }, true, true, true, 105))
        assertSame(link, navigation.confirmPrompt(ticket, { source }, true, true, 106))
        assertFalse(navigation.hasCurrentPrompt({ error("retired owner must not read source") }, true, 107))
        val stale = admitted(navigation)
        assertFalse(navigation.hasCurrentPrompt({ destination }, true, 103))
        assertNull(stale.contents())
        assertTrue(BrowserIncomingLink.reviewBlocked(false, true) { error("modal owns admission") })
        assertTrue(BrowserIncomingLink.reviewBlocked(true, false) { error("review owns admission") })
        assertFalse(BrowserIncomingLink.reviewBlocked(false, false) { false })
    }

    @Test fun stalePostedResolutionCannotInspectOrRetireReplacement() {
        val navigation = BrowserExternalNavigation()
        val original = admitted(navigation)
        val replacement = admitted(navigation)
        assertNull(original.contents())
        assertNull(navigation.nextPrompt(original, { error("stale prompt must not read owner") },
            true, true, true, 103))
        navigation.discardPrompt(original)
        assertSame(replacement, navigation.nextPrompt(null, { source }, true, true, true, 104))
        assertSame(link, navigation.confirmPrompt(replacement, { source }, true, true, 105))
        // No gesture or admitted chain: the existing redirect validator remains unchanged.
        assertNull(navigation.intercept("fixture-app://return", null, redirect = true, now = 106))
    }
    @Test fun staleCommittedNavigationDoesNotConsumeReplacementRedirect() {
        val navigation = BrowserExternalNavigation()
        val old = Any()
        val current = Any()
        navigation.start(old, "https://old.invalid/", true, 90)
        navigation.userLink(source, destination, 100)
        navigation.start(current, destination, true, 101)
        val generation = navigation.generation
        navigation.complete(old, committed = true)
        assertEquals(generation, navigation.generation)
        assertEquals(source, navigation.intercept("fixture-app://return", null, true, 102))
        assertNull(navigation.intercept("fixture-app://return", null, true, 103))
    }

    @Test fun staleCommittedNavigationCannotRetireReplacementPrompt() {
        val navigation = BrowserExternalNavigation()
        val old = Any()
        navigation.start(old, "https://old.invalid/", true, 90)
        val ticket = admitted(navigation)
        val generation = navigation.generation
        navigation.complete(old, committed = true)
        assertEquals(generation, navigation.generation)
        assertSame(ticket, navigation.nextPrompt(null, { source }, true, true, true, 103))
        assertSame(link, navigation.confirmPrompt(ticket, { source }, true, true, 104))
    }

    @Test fun onlyCurrentCompletionEndsAnArmedRedirect() {
        for (committed in listOf(false, true)) {
            val navigation = BrowserExternalNavigation()
            val current = Any()
            navigation.start(Any(), "https://old.invalid/", true, 90)
            navigation.userLink(source, destination, 100)
            navigation.start(current, destination, true, 101)
            navigation.complete(current, committed)
            assertNull(navigation.intercept("fixture-app://return", null, true, 102))
        }
    }

    @Test fun interceptedStartOwnsCommitButAbortPreservesExplicitReview() {
        for (committed in listOf(false, true)) {
            val navigation = BrowserExternalNavigation()
            val original = Any()
            navigation.userLink(source, destination, 100)
            navigation.start(original, destination, true, 101)
            assertEquals(source, navigation.intercept("fixture-app://return", null, true, 102))
            val ticket = navigation.stagePrompt(source, link, 102)
            val generation = navigation.generation
            val intercepted = Any()
            navigation.start(intercepted, "fixture-app://return", true, 103)
            assertEquals(generation, navigation.generation)
            navigation.complete(original, committed = true)
            assertTrue(navigation.ownsPrompt(ticket, { source }, true, 104))
            navigation.complete(intercepted, committed)
            if (committed) assertNull(ticket.contents())
            else {
                assertTrue(navigation.ownsPrompt(ticket, { source }, true, 105))
                // Repeated or contradictory completion is no longer the owner.
                navigation.complete(intercepted, committed = true)
                assertSame(ticket, navigation.nextPrompt(null, { source }, true, true, true, 106))
                assertSame(link, navigation.confirmPrompt(ticket, { source }, true, true, 107))
            }
        }
    }

    @Test fun explicitClearAndNewNavigationStillRetireThenNoOldCompletionCanOwn() {
        val navigation = BrowserExternalNavigation()
        val old = Any()
        navigation.userLink(source, destination, 100)
        navigation.start(old, destination, true, 101)
        navigation.clear()
        val cleared = navigation.generation
        navigation.complete(old, committed = true)
        assertEquals(cleared, navigation.generation)
        val ticket = admitted(navigation)
        navigation.start(Any(), "https://other.invalid/", false, 103)
        assertNull(ticket.contents())
        assertNull(navigation.intercept("fixture-app://return", null, true, 104))
    }
}
