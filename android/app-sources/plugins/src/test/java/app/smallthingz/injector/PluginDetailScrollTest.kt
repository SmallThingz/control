package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class PluginDetailScrollTest {
    @Test fun fileEntryUsesTopAndBackRestoresListDespiteDeferredDocumentLayout() {
        val scroll = PluginDetailScroll()
        var offset = 720
        val oldListLayout = scroll.capture(offset, 900)
        scroll.request(0)
        val fileLayout = scroll.capture(offset, 900)
        scroll.restore(oldListLayout) { offset = it }
        assertEquals(720, offset)
        scroll.restore(fileLayout) { offset = it }
        assertEquals(0, offset)

        offset = 1500
        val oldFileLayout = scroll.capture(offset, 0)
        scroll.request(720)
        val listLayout = scroll.capture(offset, 0)
        scroll.restore(listLayout) { offset = it }
        scroll.restore(oldFileLayout) { offset = it }
        assertEquals(720, offset)
    }

    @Test fun loadingAndErrorPlaceholdersDoNotConsumeRequestedListPosition() {
        val scroll = PluginDetailScroll()
        scroll.request(840)
        repeat(2) {
            val placeholder = scroll.capture(0, 0, contentReady = false)
            scroll.restore(placeholder) { fail("A placeholder must not apply or consume the list offset") }
            assertEquals(840, scroll.savedOffset(0, 0))
        }
        val list = scroll.capture(0, 0, contentReady = true)
        var applied = -1
        scroll.restore(list) { applied = it }
        assertEquals(840, applied)
        assertEquals(300, scroll.savedOffset(300, 0))
    }

    @Test fun recreationDuringLoadingKeepsPositionUntilDataIsReady() {
        val first = PluginDetailScroll()
        val loading = first.capture(0, 960, contentReady = false)
        first.restore(loading) { fail("Loading must not consume restored state") }
        val saved = first.savedOffset(0, 0)

        val recreated = PluginDetailScroll()
        val nextLoading = recreated.capture(0, saved, contentReady = false)
        recreated.restore(nextLoading) { fail("Recreated loading must not consume restored state") }
        val loaded = recreated.capture(0, 0)
        var applied = -1
        recreated.restore(loaded) { applied = it }
        recreated.restore(nextLoading) { applied = -2 }
        assertEquals(960, applied)
    }

    @Test fun leavingLoadingDestinationRetiresItsPendingOffset() {
        val scroll = PluginDetailScroll()
        scroll.capture(0, 960, contentReady = false)
        scroll.request(0)
        val destination = scroll.capture(0, 0)
        var applied = -1
        scroll.restore(destination) { applied = it }
        assertEquals(0, applied)
    }

    @Test fun redrawBeforeLayoutRetainsDestinationRequestAndRejectsOlderCallbacks() {
        val scroll = PluginDetailScroll()
        scroll.request(0)
        val first = scroll.capture(700, 700)
        val second = scroll.capture(700, 700)
        var offset = 700
        scroll.restore(second) { offset = it }
        scroll.restore(first) { offset = 999 }
        assertEquals(0, offset)
        val ordinaryRefresh = scroll.capture(240, 0)
        scroll.restore(ordinaryRefresh) { offset = it }
        assertEquals(240, offset)
    }

    @Test fun recreationRestoresPositionAndExplicitDestinationWins() {
        val scroll = PluginDetailScroll()
        assertEquals(420, scroll.capture(0, 420).offset)
        scroll.request(120)
        assertEquals(120, scroll.capture(800, 420).offset)
    }
}
