package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class ActivitySelectionTest {
    private val original = "org.demo/.Main,org.demo/org.demo.Alias"
    private val main = "org.demo/org.demo.Main"
    private val alias = "org.demo/org.demo.Alias"

    @Test fun unchangedSelectionPreservesOrderAndSavedSpelling() {
        assertEquals(original, ActivitySelection.encode(original, linkedSetOf(alias, main)))
        assertEquals("2 selected", ActivitySelection.countLabel(original))
    }

    @Test fun editingOneAliasRetainsOtherAndUnavailableSavedComponents() {
        val missing = "org.gone/org.gone.Entry"
        assertEquals("org.demo/.Main,$missing", ActivitySelection.encode("$original,$missing", setOf(main, missing)))
        assertEquals("$original,$missing", ActivitySelection.encode(original, linkedSetOf(main, alias, missing)))
        assertEquals("", ActivitySelection.encode(original, emptySet()))
    }

    @Test fun activitiesManifestRoundTripsStringAndRejectsPackagesAndOversizedInput() {
        val ui = PluginInputs.parse(JSONObject("""{"inputs":[{"id":"activities","label":"Apps","type":"activities","default":""}]}"""))
        val input = ui.inputs.single()
        assertEquals("", input.default)
        assertEquals(original, input.validate(original))
        for (bad in listOf(",,,", "org.demo", "org.demo/.Bad/Name", original.repeat(400))) {
            assertThrows(PluginInputValidationException::class.java) { input.validate(bad) }
        }
    }
}
