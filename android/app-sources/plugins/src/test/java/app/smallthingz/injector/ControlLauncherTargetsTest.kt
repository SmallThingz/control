package app.smallthingz.injector

import android.app.Application
import android.content.ComponentName
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class ControlLauncherTargetsTest {
    private fun target(pkg: String, activity: String, label: String) =
        LauncherTarget(LauncherApp(pkg, label), ComponentName(pkg, "$pkg.$activity"))

    private fun read(targets: List<LauncherTarget>, args: JSONObject = JSONObject()) =
        readControlLauncherTargets(args) { targets }

    private fun components(page: JSONObject): List<String> {
        val rows = page.getJSONArray("items")
        return List(rows.length()) { rows.getJSONObject(it).getString("component") }
    }

    @Test fun preservesAliasesAndSortsDeterministicallyRegardlessOfInventoryOrder() {
        val first = target("com.example.alpha", "First", "Maps")
        val alias = target("com.example.alpha", "Second", "Maps")
        val other = target("com.example.beta", "Main", "maps")
        val last = target("com.example.last", "Main", "Zebra")
        val inventory = listOf(last, other, alias, first, first)
        val page = read(inventory)
        assertEquals(read(inventory.reversed()).toString(), page.toString())
        assertEquals(4, page.getInt("total"))
        assertEquals(listOf(first, alias, other, last).map { it.component.flattenToString() }, components(page))
        val rows = page.getJSONArray("items")
        assertEquals("com.example.alpha", rows.getJSONObject(0).getString("package_name"))
        assertEquals("com.example.alpha", rows.getJSONObject(1).getString("package_name"))
        assertTrue(ActivitySelection.valid(rows.getJSONObject(1).getString("component")))
        assertFalse(rows.getJSONObject(0).getBoolean("label_truncated"))
    }

    @Test fun searchesLabelsPackagesAndComponentsBeforePaging() {
        val maps = target("com.example.navigation", "MapAlias", "City Maps")
        val music = target("com.example.music", "Main", "Music")
        for (query in listOf("CITY MAPS", "NAVIGATION", "MAPALIAS")) {
            val page = read(listOf(music, maps), JSONObject().put("query", query).put("limit", 1))
            assertEquals(1, page.getInt("total"))
            assertEquals(listOf(maps.component.flattenToString()), components(page))
            assertTrue(page.isNull("next_offset"))
        }
        val empty = read(listOf(music, maps), JSONObject().put("query", "missing"))
        assertEquals(0, empty.getInt("total"))
        assertTrue(components(empty).isEmpty())
        assertTrue(empty.isNull("next_offset"))
    }

    @Test fun pagesEveryTargetExactlyOnceAndHandlesOffsetsPastTheEnd() {
        val inventory = (0..44).map { target("com.example.app$it", "Main", "App ${it.toString().padStart(2, '0')}") }
        val seen = mutableListOf<String>()
        var offset = 0
        do {
            val page = read(inventory.reversed(), JSONObject().put("offset", offset).put("limit", 7))
            assertEquals(45, page.getInt("total"))
            assertTrue(components(page).size in 1..7)
            seen += components(page)
            if (page.isNull("next_offset")) break
            val next = page.getInt("next_offset")
            assertEquals(offset + components(page).size, next)
            offset = next
        } while (true)
        assertEquals(inventory.map { it.component.flattenToString() }, seen)
        val beyond = read(inventory, JSONObject().put("offset", Int.MAX_VALUE))
        assertTrue(components(beyond).isEmpty())
        assertTrue(beyond.isNull("next_offset"))
        assertEquals(20, components(read(inventory)).size)
    }

    @Test fun longUnicodeLabelsAreBoundedWithoutBreakingCharactersOrSearch() {
        val label = "a".repeat(511) + "😀" + "needle".repeat(1000)
        val inventory = (0..24).map { target("com.example.app$it", "Main", label) }
        val page = read(inventory, JSONObject().put("query", "needle"))
        val rows = page.getJSONArray("items")
        assertEquals(25, page.getInt("total"))
        assertTrue(rows.length() in 1..19)
        assertEquals(rows.length(), page.getInt("next_offset"))
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            assertEquals("a".repeat(511), row.getString("label"))
            assertTrue(row.getBoolean("label_truncated"))
        }
        assertTrue(page.toString().toByteArray(Charsets.UTF_8).size < 5000)
    }

    @Test fun readsOnceAndPropagatesFailureInsteadOfReturningAnEmptyInventory() {
        var reads = 0
        val page = readControlLauncherTargets(JSONObject()) { reads++; emptyList() }
        assertEquals(1, reads)
        assertEquals(0, page.getInt("total"))
        val failure = IllegalStateException("Launcher apps unavailable")
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            readControlLauncherTargets(JSONObject()) { throw failure }
        })
    }

    @Test fun refusesOversizedIdentityWithoutTruncatingItIntoAnotherTarget() {
        val oversized = target("com.example.large", "A".repeat(13 * 1024), "Large")
        assertThrows(IllegalStateException::class.java) { read(listOf(oversized)) }
    }
}
