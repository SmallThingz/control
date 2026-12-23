package dev.aicore.app.phone.browser

import dev.aicore.app.phone.PhoneTopics
import org.json.JSONArray
import org.json.JSONObject

/** Contents of drawing.ui: detail-form groups and inputs, plus a single submit button label. */
internal class DrawingAppSpec private constructor(
    val groups: Map<String, String>,
    val inputs: List<Input>,
    val ranges: List<Range>,
    val submit: String,
) {
    data class Input(val id: String, val label: String, val group: String?, val field: Field)
    class Range(val label: String, val lower: Input, val upper: Input, val minGap: Int, val unit: String) {
        val grid = lower.field as Field.Slider
        val initial = grid.initial..(upper.field as Field.Slider).initial

        fun accepts(lowerValue: Int, upperValue: Int) = upperValue.toLong() - lowerValue >= minGap
    }
    sealed interface Field {
        data class Text(val initial: String) : Field
        data class Toggle(val initial: Boolean) : Field
        data class Numeric(val initial: String, val min: Double?, val max: Double?) : Field {
            fun accepts(text: String): Boolean {
                if (!decimal.matches(text)) return false
                val value = text.toDoubleOrNull() ?: return false
                return value.isFinite() && (min == null || value >= min) && (max == null || value <= max)
            }
        }
        data class Choice(val initial: String, val options: Map<String, String>) : Field
        data class Slider(val initial: Int, val min: Int, val max: Int, val step: Int) : Field {
            val intervals = ((max.toLong() - min) / step).toInt()
            fun value(index: Int) = (min.toLong() + index.toLong() * step).toInt()

            fun draftValue(raw: String?): Int? = raw?.toIntOrNull()?.takeIf { n ->
                n.toString() == raw && n in min..max && (n.toLong() - min) % step == 0L
            }
        }
    }

    companion object {
        const val MAX_BYTES = 64 * 1024
        const val MAX_INPUTS = 32
        const val MAX_TEXT = 1024
        private val inputId = Regex("[A-Za-z][A-Za-z0-9_]{0,63}")
        private val groupId = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}")
        private val decimal = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")

        fun parse(source: String): DrawingAppSpec {
            require(source.length <= MAX_BYTES && source.toByteArray().size <= MAX_BYTES)
            // Existing strict, depth-limited SDK JSON reader. Its static parse has no storage or tool access.
            val root = try { PhoneTopics.parse(source) as? JSONObject } catch (e: Exception) {
                throw IllegalArgumentException("Invalid drawing form", e)
            }
            requireNotNull(root)
            root.allow("layout", "groups", "inputs", "ranges", "submit")
            require(!root.has("layout") || root.opt("layout") == "detail")
            val groups = linkedMapOf<String, String>()
            if (root.has("groups")) for (group in root.objects("groups", 16)) {
                group.allow("id", "label")
                val id = group.label("id")
                require(groupId.matches(id) && groups.put(id, group.label("label")) == null)
            }
            val ids = mutableSetOf<String>()
            val inputs = root.objects("inputs", MAX_INPUTS).map { item ->
                val id = item.label("id")
                require(inputId.matches(id) && ids.add(id))
                val group = if (item.has("group")) item.label("group").also { require(it in groups) } else null
                Input(id, item.label("label"), group, parseField(item))
            }
            return DrawingAppSpec(groups, inputs, parseRanges(root, inputs), root.label("submit"))
        }

        private fun parseRanges(root: JSONObject, inputs: List<Input>): List<Range> {
            if (!root.has("ranges")) return emptyList()
            val byId = inputs.associateBy { it.id }
            val rangeIds = mutableSetOf<String>()
            val paired = mutableSetOf<String>()
            return root.objects("ranges", MAX_INPUTS / 2).map { item ->
                item.allow("id", "label", "lower", "upper", "minGap", "unit")
                val id = item.label("id")
                require(groupId.matches(id) && rangeIds.add(id))
                fun endpoint(key: String): Input {
                    val input = requireNotNull(byId[item.label(key)])
                    require(input.field is Field.Slider && paired.add(input.id))
                    return input
                }
                val lower = endpoint("lower")
                val upper = endpoint("upper")
                val a = lower.field as Field.Slider
                val b = upper.field as Field.Slider
                require(lower.group == upper.group && a.min == b.min && a.max == b.max && a.step == b.step)
                val span = a.max.toLong() - a.min
                require(span in 1L..Int.MAX_VALUE.toLong() && span % a.step == 0L)
                val gap = if (item.has("minGap")) item.integer("minGap") else 0
                require(gap >= 0 && gap % a.step == 0)
                val unit = if (item.has("unit")) requireNotNull(item.opt("unit") as? String) else ""
                require(unit.length <= 24 && unit.none { it.isISOControl() || it == '\u2028' || it == '\u2029' })
                Range(item.label("label"), lower, upper, gap, unit).also {
                    require(it.accepts(a.initial, b.initial))
                }
            }
        }

        private fun parseField(item: JSONObject): Field {
            val base = arrayOf("id", "label", "group", "type", "default")
            val initial = item.opt("default")
            val type = item.opt("type") as? String ?: throw IllegalArgumentException("Input type must be a string")
            return when (type) {
                "text" -> {
                    item.allow(*base)
                    require(initial is String && initial.length <= MAX_TEXT && '\u0000' !in initial)
                    Field.Text(initial)
                }
                "toggle" -> {
                    item.allow(*base)
                    require(initial is Boolean)
                    Field.Toggle(initial)
                }
                "number" -> {
                    item.allow(*base, "min", "max")
                    require(initial is Number)
                    val number = Field.Numeric(initial.toString(), item.bound("min"), item.bound("max"))
                    require(number.accepts(number.initial))
                    number
                }
                "choice" -> {
                    item.allow(*base, "options")
                    val options = linkedMapOf<String, String>()
                    for (option in item.objects("options", 16)) {
                        option.allow("label", "value")
                        val value = option.label("value")
                        require(options.put(value, option.label("label")) == null)
                    }
                    require(initial is String && initial in options)
                    Field.Choice(initial, options)
                }
                "slider" -> {
                    item.allow(*base, "min", "max", "step")
                    val min = item.integer("min")
                    val max = item.integer("max")
                    val step = if (item.has("step")) item.integer("step") else 1
                    val value = item.integer("default")
                    require(step > 0 && value in min..max)
                    val intervals = (max.toLong() - min) / step
                    require(intervals in 0L..10000L && (value.toLong() - min) % step == 0L)
                    Field.Slider(value, min, max, step)
                }
                else -> throw IllegalArgumentException("Unsupported input type")
            }
        }

        private fun JSONObject.allow(vararg keys: String) = require(this.keys().asSequence().all { it in keys })
        private fun JSONObject.label(key: String) = (opt(key) as? String)?.takeIf {
            it.isNotBlank() && it.length <= 160 && it.none(Char::isISOControl)
        } ?: throw IllegalArgumentException("Invalid $key")

        private fun JSONObject.objects(key: String, limit: Int): List<JSONObject> {
            val array = opt(key) as? JSONArray ?: throw IllegalArgumentException("Invalid $key")
            require(array.length() <= limit)
            return List(array.length()) { requireNotNull(array.optJSONObject(it)) }
        }

        private fun JSONObject.bound(key: String): Double? = if (has(key)) {
            requireNotNull((opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() })
        } else null

        private fun JSONObject.integer(key: String): Int {
            val value = requireNotNull(bound(key))
            val integer = value.toInt()
            require(integer.toDouble() == value)
            return integer
        }
    }
}
