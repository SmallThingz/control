package dev.aicore.app.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentRequestCommandTest {
    private fun question() = JSONObject().put("op", "show").put("title", "Question")
        .put("message", "Choose or write an answer").put("kind", "question")
        .put("delivery", "overlay").put("timeout_seconds", 300)
    private fun option(id: String = "keep", label: String = "Keep draft") = JSONObject().put("id", id).put("label", label)
    private fun reject(value: JSONObject) {
        try { AgentRequestCommand.parse(value); fail(value.toString()) } catch (_: RuntimeException) { }
    }

    @Test fun omittedAndEmptyOptionsBothProduceTextOnlyQuestion() {
        val omitted = AgentRequestCommand.parse(question()) as AgentRequestCommand.Show
        val empty = AgentRequestCommand.parse(question().put("options", JSONArray())) as AgentRequestCommand.Show
        assertEquals(omitted.spec, empty.spec)
        assertTrue(empty.spec.options.isEmpty())
    }

    @Test fun normalizedOverlayAndExplicitNotificationRemainDistinct() {
        for (delivery in listOf("overlay", "notification")) {
            val command = AgentRequestCommand.parse(question().put("delivery", delivery)) as AgentRequestCommand.Show
            assertEquals(delivery, command.spec.delivery)
            var sequence = 0
            val store = AgentRequestStore({ 0L }, { (++sequence).toString(16).padStart(32, '0') })
            // Delivery is the host's actual admitted route, not a rewrite of the requested route.
            val delivered = store.show("owner", "job", command.spec, "notification")
            assertEquals("notification", delivered.result("show").getJSONObject("value").getString("delivery"))
            assertEquals(delivery, delivered.spec.delivery)
        }
    }

    @Test fun optionIdentityBoundsAndUnicodeLabelsAreStrict() {
        val accepted = question().put("options", JSONArray().put(option("A_-09", "🧪".repeat(200))))
        val spec = (AgentRequestCommand.parse(accepted) as AgentRequestCommand.Show).spec
        assertEquals("A_-09", spec.options.single().id)
        for (bad in listOf(option(""), option("with space"), option("x".repeat(65)), option(label = " "),
            option(label = "x".repeat(201)), option(label = "two\nlines"), option(label = "bad\u202Etext"),
            option().put("unknown", true), option().put("id", JSONObject.NULL), option().put("label", 12))) {
            reject(question().put("options", JSONArray().put(bad)))
        }
        reject(question().put("options", JSONArray().put(option()).put(option())))
        reject(question().put("options", JSONArray((0..8).map { option("option$it") })))
    }

    @Test fun nullsWrongTypesLegacyOptionsAndUnknownFieldsAreRejected() {
        for (options in listOf(JSONObject.NULL, "no", JSONObject(), JSONArray().put("not an object"))) {
            reject(question().put("options", options))
        }
        for (kind in listOf("message", "approval")) {
            assertNotNull(AgentRequestCommand.parse(question().put("kind", kind)))
            reject(question().put("kind", kind).put("options", JSONArray()))
        }
        reject(question().put("allow_free_text", false))
        reject(question().put("timeout_seconds", 300.0))
        reject(question().put("message", JSONObject.NULL))
    }

    @Test fun aggregateWireBudgetIncludesOptionsAndUnicode() {
        reject(question().put("message", "🧪".repeat(2100)))
        val options = JSONArray((0..7).map { option("option$it", "🧪".repeat(200)) })
        reject(question().put("message", "m".repeat(4000)).put("options", options))
    }

    @Test fun responseAndEditorBudgetMeasureTheActualEscapedUtf8Envelope() {
        val spec = (AgentRequestCommand.parse(question()) as AgentRequestCommand.Show).spec
        val snapshot = AgentRequestSnapshot("0".repeat(32), "owner", spec, "overlay", 30_000, "pending")
        assertTrue(snapshot.fitsAnswerBudget(AgentRequestAnswer(text = " ")))
        assertFalse(snapshot.accepts(AgentRequestAnswer(text = " ")))
        assertTrue(snapshot.accepts(AgentRequestAnswer(text = "x".repeat(4000))))
        assertFalse(snapshot.fitsAnswerBudget(AgentRequestAnswer(text = "x".repeat(4001))))
        assertFalse(snapshot.fitsAnswerBudget(AgentRequestAnswer(text = "🧪".repeat(2100))))
        assertTrue(snapshot.accepts(AgentRequestAnswer(text = "\n".repeat(3999) + "x")))
    }
}
