package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ControlApplicationInventoryTest {
    private fun app(name: String, system: Boolean = false) = SelectableApplication(name, name, 10100,
        system, SensorEvidence.CODE, setOf(name))
    private fun state(vararg apps: SelectableApplication) = ApplicationCatalogState(ApplicationCatalog(apps.toList(), null), false)

    @Test fun stablePagesSeparateSystemAppsAndExposeSavedSelection() {
        val inventory = state(app("org.c"), app("org.b", true), app("org.a"))
        val first = controlApplicationInventory(inventory, "sensors", setOf("org.c"), JSONObject().put("limit", 1))
        assertEquals("org.a", first.getJSONArray("items").getJSONObject(0).getString("package_name"))
        assertFalse(first.getJSONArray("items").getJSONObject(0).getBoolean("selected"))
        val next = controlApplicationInventory(inventory, "sensors", setOf("org.c"), JSONObject()
            .put("offset", first.getInt("next_offset")).put("inventory_revision", first.getString("inventory_revision")))
        assertEquals("org.c", next.getJSONArray("items").getJSONObject(0).getString("package_name"))
        assertTrue(next.getJSONArray("items").getJSONObject(0).getBoolean("selected"))
        assertTrue(next.isNull("next_offset"))
        val system = controlApplicationInventory(inventory, "sensors", null, JSONObject().put("section", "system"))
        assertEquals(1, system.getInt("total"))
        assertTrue(system.getJSONArray("items").getJSONObject(0).isNull("selected"))
    }

    @Test fun changedInventoryRejectsContinuationInsteadOfSkippingAnInsertedApp() {
        val first = controlApplicationInventory(state(app("org.b"), app("org.c")), "sensors", emptySet(), JSONObject().put("limit", 1))
        val next = controlApplicationInventory(state(app("org.a"), app("org.b"), app("org.c")), "sensors", emptySet(),
            JSONObject().put("offset", 1).put("inventory_revision", first.getString("inventory_revision")))
        assertEquals("conflict", next.getString("status"))
        assertFalse(next.has("items"))
    }

    @Test fun loadStateAndOrderingDoNotInvalidateIdenticalInventory() {
        val a = state(app("org.b"), app("org.a"))
        val first = controlApplicationInventory(a.copy(loading = true), "internet", emptySet(), JSONObject())
        val second = controlApplicationInventory(state(app("org.a"), app("org.b")), "internet", emptySet(), JSONObject()
            .put("inventory_revision", first.getString("inventory_revision")))
        assertEquals(2, second.getInt("total"))
        assertFalse(second.getBoolean("loading"))
    }

    @Test fun querySectionAndSelectionChangesCannotSilentlyShiftContinuation() {
        val inventory = state(app("org.a"), app("org.b", true))
        val first = controlApplicationInventory(inventory, "sensors", emptySet(), JSONObject(), settingsRevision = 7)
        val revision = first.getString("inventory_revision")
        for (changed in listOf(JSONObject().put("query", "org.a"), JSONObject().put("section", "system"))) {
            assertEquals("conflict", controlApplicationInventory(inventory, "sensors", emptySet(),
                changed.put("inventory_revision", revision)).getString("status"))
        }
        assertEquals("conflict", controlApplicationInventory(inventory, "sensors", emptySet(),
            JSONObject().put("settings_revision", 7), settingsRevision = 8).getString("status"))
        val pending = controlApplicationInventory(inventory, "sensors", null, JSONObject(),
            ApplicationUnavailableReason("Settings are being saved."))
        val row = pending.getJSONArray("items").getJSONObject(0)
        assertTrue(row.isNull("selected"))
        assertEquals("Settings are being saved.", row.getString("unavailable_reason"))
        assertTrue(pending.isNull("settings_revision"))
    }
}
