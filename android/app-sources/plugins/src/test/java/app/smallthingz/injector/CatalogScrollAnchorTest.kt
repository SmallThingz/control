package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class CatalogScrollAnchorTest {
    @Test fun growingAndRemovingErrorHeaderPreservesPointInUnchangedResults() {
        val rows = Any()
        val beforeError = requireNotNull(CatalogScrollAnchor.capture(rows, 720, 40, 2040))
        val withError = requireNotNull(beforeError.restore(rows, 280))
        assertEquals(960, withError)
        assertEquals(720 - 40, withError - 280)

        val beforeRecovery = requireNotNull(CatalogScrollAnchor.capture(rows, withError, 280, 2280))
        assertEquals(720, requireNotNull(beforeRecovery.restore(rows, 40)))
    }

    @Test fun replacedResultsDoNotReuseOldAnchorEvenWhenEqual() {
        data class Rows(val count: Int)
        val rows = Rows(20)
        val anchor = requireNotNull(CatalogScrollAnchor.capture(rows, 720, 40, 2040))
        assertNull(anchor.restore(Rows(20), 280))
        assertNull(anchor.restore(null, 280))
    }

    @Test fun readingHeaderOrRetryDoesNotForceViewportIntoResults() {
        val rows = Any()
        assertNull(CatalogScrollAnchor.capture(rows, 100, 280, 2280))
        assertNull(CatalogScrollAnchor.capture(rows, 2300, 280, 2280))
        assertNull(CatalogScrollAnchor.capture(rows, 280, 280, 280))
    }
}
