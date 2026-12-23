package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserLoadingProgressTest {
    private val first = "https://example.org/first"
    private val second = "https://example.org/second"

    @Test fun firstNavigationWaitsForACurrentPageAndDisposalIgnoresEveryLateCallback() {
        val progress = BrowserLoadingProgress()
        assertFalse(progress.update(100, 100, first, first))
        assertFalse(progress.finish(first, first, first))
        progress.start()
        assertFalse(progress.update(100, 100, null, first))
        assertTrue(progress.isLoading)
        assertEquals(0, progress.value)
        assertTrue(progress.update(30, 30, first, first))
        progress.end()

        assertFalse(progress.update(100, 100, first, first))
        assertFalse(progress.reconcile(100, first, first))
        assertFalse(progress.finish(first, first, first))
        assertFalse(progress.isLoading)
    }

    @Test fun oldFinishCannotHideASecondNavigation() {
        val progress = BrowserLoadingProgress()
        progress.start()
        progress.update(60, 60, first, first)
        progress.start()
        progress.update(15, 15, second, second)

        assertFalse(progress.finish(first, second, second))
        assertTrue(progress.reconcile(15, second, second))
        assertTrue(progress.isLoading)
        assertEquals(15, progress.value)
        assertTrue(progress.finish(second, second, second))
        assertFalse(progress.isLoading)
    }

    @Test fun requestedAddressWinsBeforeWebViewUpdatesItsUrl() {
        val progress = BrowserLoadingProgress()
        progress.start()
        assertFalse(progress.finish(first, first, second))
        assertTrue(progress.isLoading)
        assertEquals(0, progress.value)
        assertFalse(progress.update(100, 100, first, second))
        assertFalse(progress.reconcile(100, first, second))
        assertTrue(progress.isLoading)
        assertEquals(0, progress.value)
    }

    @Test fun redirectStartResetsProgressAndOnlyItsFinishCompletes() {
        val progress = BrowserLoadingProgress()
        progress.start()
        progress.update(80, 80, first, first)
        progress.start()
        assertEquals(0, progress.value)
        assertFalse(progress.finish(first, second, second))
        assertTrue(progress.finish(second, second, second))
        assertFalse(progress.isLoading)
    }

    @Test fun acceptedHistoryRedirectDoesNotRequireAnotherStartCallback() {
        val progress = BrowserLoadingProgress()
        progress.start()
        progress.update(80, 80, first, first)
        assertTrue(progress.finish(second, second, second))
        assertFalse(progress.isLoading)
    }

    @Test fun staleChromeCompletionCannotEndTheCurrentLoadOrReopenAFinishedOne() {
        val progress = BrowserLoadingProgress()
        progress.start()
        assertTrue(progress.update(40, 40, second, second))
        assertFalse(progress.update(100, 40, second, second))
        assertTrue(progress.isLoading)
        assertEquals(40, progress.value)
        assertTrue(progress.update(100, 100, second, second))
        assertFalse(progress.isLoading)

        assertFalse(progress.update(25, 100, second, second))
        assertFalse(progress.isLoading)
        assertEquals(100, progress.value)
    }

    @Test fun currentChromeCompletionEndsFragmentAndReplaceStateAddressChanges() {
        for (updatedAddress in listOf("$first#section", "https://example.org/replaced")) {
            val progress = BrowserLoadingProgress()
            progress.start()
            progress.update(80, 80, first, first)
            assertFalse(progress.finish(first, updatedAddress, updatedAddress))
            assertTrue(progress.isLoading)

            assertTrue(progress.update(100, 100, updatedAddress, updatedAddress))
            assertFalse(progress.isLoading)
        }
    }

    @Test fun historyAcceptanceReconcilesAnEarlierChromeCompletion() {
        for (updatedAddress in listOf("$first#section", "https://example.org/replaced")) {
            val progress = BrowserLoadingProgress()
            progress.start()
            assertFalse(progress.update(100, 100, updatedAddress, first))
            assertTrue(progress.isLoading)

            assertTrue(progress.reconcile(100, updatedAddress, updatedAddress))
            assertFalse(progress.finish(first, updatedAddress, updatedAddress))
            assertFalse(progress.isLoading)
        }
    }

    @Test fun mismatchedFinishReconcilesWhenHistoryPrecededTheWebViewUrlChange() {
        val updatedAddress = "$first#section"
        val progress = BrowserLoadingProgress()
        progress.start()
        assertFalse(progress.reconcile(100, first, updatedAddress))
        assertTrue(progress.isLoading)

        assertFalse(progress.finish(first, updatedAddress, updatedAddress))
        assertTrue(progress.reconcile(100, updatedAddress, updatedAddress))
        assertFalse(progress.isLoading)
    }

    @Test fun failureOrDisposalIgnoresLateProgressAndCanRecover() {
        val progress = BrowserLoadingProgress()
        progress.start()
        progress.update(40, 40, first, first)
        progress.end()
        assertFalse(progress.update(90, 90, first, first))
        assertFalse(progress.reconcile(100, first, first))
        assertFalse(progress.finish(first, first, first))
        assertFalse(progress.isLoading)

        progress.start()
        assertEquals(0, progress.value)
        assertTrue(progress.update(10, 10, second, second))
        assertTrue(progress.isLoading)
        assertTrue(progress.finish(second, second, second))
    }

    @Test fun ordinarySameAddressReloadStartsAVisibleFreshLoad() {
        val progress = BrowserLoadingProgress()
        progress.start()
        assertTrue(progress.finish(first, first, first))
        progress.start()

        assertTrue(progress.isLoading)
        assertEquals(0, progress.value)
        assertTrue(progress.update(50, 50, first, first))
        assertTrue(progress.finish(first, first, first))
        assertFalse(progress.isLoading)
    }
}
