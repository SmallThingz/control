package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Production storage routing/codec with per-file memory/disk boundaries and commit failure. */
class ControlGrantStoreTest {
    private val a = "v2:1000:12345:app.example.a:signer"
    private val b = "v2:1000:12346:app.example.b:signer"

    private class Files {
        val disk = mutableMapOf<String, Map<String, String>>()
        val memory = mutableMapOf<String, MutableMap<String, String>>()
        val writes = mutableMapOf<String, Int>()
        var failedName: String? = null
        fun store() = ControlGrantStore(open = { name ->
            object : ControlGrantStore.UnitStore {
                override fun readRecord(): String? = memory.getOrPut(name) {
                    disk[name]?.toMutableMap() ?: mutableMapOf()
                }["record"]
                override fun commitRecord(value: String): Boolean {
                    val map = memory.getOrPut(name) { disk[name]?.toMutableMap() ?: mutableMapOf() }
                    map["record"] = value // SharedPreferences changes memory even when commit fails.
                    writes[name] = (writes[name] ?: 0) + 1
                    if (name == failedName) return false
                    disk[name] = map.toMap() // Successful commit serializes this WHOLE unit.
                    return true
                }
            }
        }, names = { (disk.keys + memory.keys).toList() })
        fun cold(): Files = Files().also { next -> disk.forEach { (name, map) -> next.disk[name] = map.toMap() } }
    }

    @Test fun failedAllowThenOtherCallerCommitCannotFlushApprovalIntoColdState() {
        val files = Files()
        val store = files.store()
        val ledger = ControlGrantLedger(store::read, store::write)
        val aName = ControlGrantStore.unitName(a)
        val bName = ControlGrantStore.unitName(b)
        assertNotEquals(aName, bName)
        assertEquals(1L, ledger.begin(a, "allow-a"))
        files.failedName = aName
        try {
            ledger.decide(a, "allow-a", 1, true)
            fail("Failed Allow must not acknowledge")
        } catch (_: ControlGrantLedger.Unavailable) { }
        // Verify the fault really dirtied A's memory with a grant, but not A's disk file.
        assertEquals("1", JSONObject(files.memory.getValue(aName).getValue("record")).get("approved"))
        assertEquals("0", JSONObject(files.disk.getValue(aName).getValue("record")).get("approved"))
        ledger.begin(b, "allow-b")
        assertTrue(ledger.decide(b, "allow-b", 1, true))
        assertEquals(2, files.writes[aName])
        val coldStore = files.cold().store()
        val cold = ControlGrantLedger(coldStore::read, coldStore::write)
        assertEquals(ControlGrantLedger.State(1, 0, 0), cold.state(a))
        assertTrue(cold.state(b).granted)
        assertFalse(cold.decide(a, "allow-a", 1, true))
    }

    @Test fun coldRecordsPreserveWatermarkAndNewerGrantIndependently() {
        val files = Files()
        val store = files.store()
        val ledger = ControlGrantLedger(store::read, store::write)
        ledger.begin(a, "one")
        ledger.begin(a, "two")
        ledger.revoke(a, 1)
        assertTrue(ledger.decide(a, "two", 2, true))
        ledger.begin(b, "other")
        ledger.revoke(b, 1)
        val coldStore = files.cold().store()
        val cold = ControlGrantLedger(coldStore::read, coldStore::write)
        assertEquals(ControlGrantLedger.State(2, 2, 1), cold.state(a))
        assertEquals(ControlGrantLedger.State(1, 0, 1), cold.state(b))
        assertEquals(setOf(a, b), coldStore.identities().toSet())
    }

    @Test fun transplantedRecordCannotAuthorizeAnotherInstallation() {
        val files = Files()
        val store = files.store()
        assertTrue(store.write(a, ControlGrantLedger.State(1, 1, 0)))
        files.disk[ControlGrantStore.unitName(b)] = files.disk.getValue(ControlGrantStore.unitName(a))
        val coldStore = files.cold().store()
        val cold = ControlGrantLedger(coldStore::read, coldStore::write)
        try { cold.state(b); fail("Wrong installation") }
        catch (_: ControlGrantLedger.Unavailable) { }
        assertEquals(listOf(a), coldStore.identities())
    }

    @Test fun legacySharedFileIsNeitherListedNorImported() {
        val files = Files()
        files.disk["integration_clients"] = mapOf(a to """{"label":"old","scope":"MANAGE"}""")
        val store = files.store()
        val cold = ControlGrantLedger(store::read, store::write)
        assertEquals(ControlGrantLedger.State(), cold.state(a))
        assertTrue(store.identities().isEmpty())
        cold.revoke(a, 0)
        assertTrue(files.writes.isEmpty())
        assertEquals("""{"label":"old","scope":"MANAGE"}""", files.disk["integration_clients"]?.get(a))
    }
}
