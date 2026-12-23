package app.smallthingz.injector

import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import org.junit.Assert.*
import org.junit.Test

class ApplicationCatalogDiffTest {
    private fun app(name: String, uid: Int = 10001) = SelectableApplication(
        name, name, uid, false, SensorEvidence.NONE, setOf(name),
    )

    private class Changes : ListUpdateCallback {
        val events = mutableListOf<String>()
        val changed = mutableListOf<Int>()
        override fun onInserted(position: Int, count: Int) { events += "insert:$position:$count" }
        override fun onRemoved(position: Int, count: Int) { events += "remove:$position:$count" }
        override fun onMoved(fromPosition: Int, toPosition: Int) {
            events += "move:$fromPosition:$toPosition"
        }
        override fun onChanged(position: Int, count: Int, payload: Any?) {
            events += "change:$position:$count"; changed += position
        }
    }

    @Test fun sharedUidPackagesRetainDistinctIdentityAndRenamedAppsRebind() {
        val a = app("test.a")
        val b = app("test.b") // Same UID does not make this the same displayed app.
        val c = app("test.c", 10002)
        val previous = listOf(a, b, c)
        val next = listOf(c, b.copy(label = "Renamed"), app("test.d", 10003))
        val changes = applicationCatalogChanges(previous, next)
        assertEquals(DiffUtil.DiffResult.NO_POSITION, changes.convertOldPositionToNew(0))
        assertEquals(1, changes.convertOldPositionToNew(1))
        assertEquals(0, changes.convertOldPositionToNew(2))
        val events = Changes()
        changes.dispatchUpdatesTo(events)
        assertTrue("Renamed app must rebind", events.changed.isNotEmpty())
    }

    @Test fun filteringToEmptyAndBackDispatchesOnlyRemovalAndInsertion() {
        val entries = listOf(app("test.a"), app("test.b"))
        val events = Changes()
        applicationCatalogChanges(entries, emptyList()).dispatchUpdatesTo(events)
        applicationCatalogChanges(emptyList(), entries).dispatchUpdatesTo(events)
        assertEquals(listOf("remove:0:2", "insert:0:2"), events.events)
    }

    @Test fun partialEmptyAndFailedCatalogsRetainAnchorAcrossAnotherSave() {
        val original = Any()
        val state = PendingApplicationScroll(original)
        assertNull(state.candidate(loading = true, failed = false, hasCatalog = false))
        assertNull(state.candidate(loading = true, failed = false, hasCatalog = true))
        assertNull(state.candidate(loading = false, failed = true, hasCatalog = true))
        assertNull(state.candidate(loading = false, failed = false, hasCatalog = false))
        val resaved = state.savedOr { fail("A placeholder must not replace an unplaced anchor"); Any() }
        assertSame(original, resaved)
        val recreated = PendingApplicationScroll(resaved)
        assertSame(original, recreated.candidate(loading = false, failed = false, hasCatalog = true))
    }

    @Test fun OfferingAnchorDoesNotConsumeItUntilValidPlacement() {
        val original = Any()
        val current = Any()
        val state = PendingApplicationScroll(original)
        val offered = requireNotNull(state.candidate(loading = false, failed = false, hasCatalog = true))
        assertTrue(state.isPending)
        assertSame(original, state.savedOr { current })
        state.placed(offered, valid = false)
        assertSame(original, state.savedOr { current })
        state.placed(Any(), valid = true)
        assertTrue("A stale callback cannot consume this anchor", state.isPending)
        state.placed(offered, valid = true)
        assertFalse(state.isPending)
        assertSame(current, state.savedOr { current })
    }

    @Test fun ExplicitNavigationCancelsPendingAndLatePlacementCannotRestoreIt() {
        val original = Any()
        val current = Any()
        val state = PendingApplicationScroll(original)
        state.cancel()
        state.placed(original, valid = true)
        assertFalse(state.isPending)
        assertNull(state.candidate(loading = false, failed = false, hasCatalog = true))
        assertSame(current, state.savedOr { current })
    }

    @Test fun successfulTerminalEmptyCatalogPermitsFocusedQueryAfterHeaderPlacement() {
        val original = Any()
        val headerPosition = Any()
        val state = PendingApplicationScroll(original)
        // An empty catalog is present both during loading and at successful completion.
        assertNull(state.candidate(loading = true, failed = false, hasCatalog = true))
        assertFalse(state.canRestoreSearchFocus(requested = true))
        assertNull(state.candidate(loading = false, failed = true, hasCatalog = true))
        val offered = requireNotNull(state.candidate(loading = false, failed = false, hasCatalog = true))
        state.placed(offered, valid = false) // No usable header viewport yet.
        assertSame(original, state.savedOr { headerPosition })
        assertFalse(state.canRestoreSearchFocus(requested = true))
        state.placed(offered, valid = true)
        assertSame(headerPosition, state.savedOr { headerPosition })
        assertTrue(state.canRestoreSearchFocus(requested = true))
        assertFalse(state.canRestoreSearchFocus(requested = false))
    }
}
