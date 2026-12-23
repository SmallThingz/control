package app.smallthingz.injector

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

enum class PluginInputType { SLIDER, TOGGLE, TEXT, NUMBER, CHOICE, ACTIVITIES, APPLICATIONS }

data class PluginInputGroup(val id: String, val label: String, val cpuMembers: Set<Int> = emptySet())
data class PluginInputOption(val value: String, val label: String)
data class PluginInputRange(val id: String, val label: String, val lower: String, val upper: String,
    val unit: String = "", val minGap: Int = 0)

class PluginInputValidationException(val inputId: String, message: String) : IllegalArgumentException(message)

/** Saved settings require an explicit reset before edits can be applied. */
class PluginInputStateException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

@ConsistentCopyVisibility
data class PluginInput internal constructor(
    val id: String,
    val label: String,
    val type: PluginInputType,
    val group: String?,
    val default: Any,
    val min: Number?,
    val max: Number?,
    val step: Int?,
    val options: List<PluginInputOption>,
    val choiceLayout: String = "auto",
    val applicationFilter: String? = null,
) {
    internal fun validate(value: Any?): Any {
        fun invalid(expected: String): Nothing = throw PluginInputValidationException(id, "$label: $expected")
        if (value is String && '\u0000' in value) invalid("Remove NUL characters.")
        return when (type) {
            PluginInputType.SLIDER -> {
                val first = checkNotNull(min).toInt()
                val last = checkNotNull(max).toInt()
                val increment = checkNotNull(step)
                val integer = integer(value)
                if (integer == null || integer !in first..last || (integer.toLong() - first) % increment != 0L) {
                    invalid("Enter a whole number from $first to $last in steps of $increment.")
                }
                integer
            }
            PluginInputType.TOGGLE -> value as? Boolean ?: invalid("Choose on or off.")
            PluginInputType.APPLICATIONS -> (value as? String)?.takeIf(ApplicationSelection::valid)
                ?: invalid("Choose a valid list of installed applications (up to 8192 characters).")
            PluginInputType.ACTIVITIES -> (value as? String)?.takeIf(ActivitySelection::valid)
                ?: invalid("Choose a valid list of app activities (up to 8192 characters).")
            PluginInputType.TEXT -> value as? String ?: invalid("Enter text.")
            PluginInputType.NUMBER -> {
                val number = finiteNumber(value) ?: invalid("Enter a finite number.")
                if (min != null && number < min.toDouble()) invalid("Enter a number of at least $min.")
                if (max != null && number > max.toDouble()) invalid("Enter a number of at most $max.")
                number
            }
            PluginInputType.CHOICE -> (value as? String)?.takeIf { choice -> options.any { it.value == choice } }
                ?: invalid("Choose one of the listed options.")
        }
    }
}

/** Ordered UI declarations. Ungrouped inputs have a null group; a group references a declared group ID. */
@ConsistentCopyVisibility
data class PluginInputs internal constructor(
    val groups: List<PluginInputGroup>, val inputs: List<PluginInput>,
    val layout: String = "detail", val ranges: List<PluginInputRange> = emptyList(),
    val monitor: String? = null, val cpuPolicies: Boolean = false,
) {
    /** Returns a complete value map in declaration order. */
    fun defaults(): Map<String, Any> = inputs.associate { it.id to it.default }

    internal fun validateDefaultSize() { encode(defaults()) }

    internal fun validateRanges(values: Map<String, Any>) {
        ranges.forEach { range ->
            val lower = (values.getValue(range.lower) as Number).toLong()
            val upper = (values.getValue(range.upper) as Number).toLong()
            if (upper - lower < range.minGap)
                throw PluginInputValidationException(range.lower,
                    "${range.label}: lower value must be at least ${range.minGap} below the upper value.")
        }
    }

    companion object {
        private const val STATE_FILE = ".injector-inputs.json"
        private const val MAX_INPUT_BYTES = 32768
        private val inputIdPattern = Regex("[A-Za-z][A-Za-z0-9_]{0,63}")

        /** Parses the optional manifest `ui` object. Unknown properties are ignored. */
        fun parse(ui: JSONObject): PluginInputs {
            val groups = objects(ui, "groups", "ui").mapIndexed { index, group ->
                val path = "ui.groups[$index]"
                val members = if (!group.has("cpuMembers")) emptySet() else {
                    val array = group.optJSONArray("cpuMembers") ?: error("$path.cpuMembers must be an array")
                    List(array.length()) { i ->
                        requireNotNull(integer(array.opt(i))?.takeIf { it >= 0 }) { "$path.cpuMembers must contain CPU indices" }
                    }.toSet()
                }
                PluginInputGroup(id(group, path), label(group, path), members)
            }
            val groupIds = groups.map { it.id }.toSet()
            require(groupIds.size == groups.size) { "ui.groups contains duplicate IDs" }
            val inputIds = mutableSetOf<String>()
            val inputs = objects(ui, "inputs", "ui").mapIndexed { index, input ->
                val path = "ui.inputs[$index]"
                val id = (input.opt("id") as? String)?.takeIf(inputIdPattern::matches)
                    ?: throw IllegalArgumentException("$path.id must start with a letter and use at most 64 letters, digits, or underscores")
                require(inputIds.add(id)) { "$path.id duplicates '$id'" }
                val type = PluginInputType.values().find { it.name.lowercase() == input.opt("type") }
                    ?: throw IllegalArgumentException("$path.type must be slider, toggle, text, number, choice, activities, or applications")
                val group = if (input.isNull("group")) null else input.opt("group") as? String
                    ?: throw IllegalArgumentException("$path.group must be a group ID")
                require(group == null || group in groupIds) { "$path.group references unknown group '$group'" }
                val min = bound(input, type, "min", path)
                val max = bound(input, type, "max", path)
                require(min == null || max == null || min.toDouble() <= max.toDouble()) {
                    "$path.max must be at least $path.min"
                }
                val step = if (type != PluginInputType.SLIDER) null else if (!input.has("step")) 1 else {
                    integer(input.opt("step"))?.takeIf { it > 0 }
                        ?: throw IllegalArgumentException("$path.step must be a positive integer")
                }
                val options = if (type == PluginInputType.CHOICE) parseOptions(input, path) else emptyList()
                val choiceLayout = if (!input.has("choiceLayout")) "auto" else {
                    require(type == PluginInputType.CHOICE) { "$path.choiceLayout requires a choice input" }
                    requireNotNull((input.opt("choiceLayout") as? String)?.takeIf { it in setOf("auto", "segmented", "grid") }) {
                        "$path.choiceLayout must be auto, segmented or grid"
                    }
                }
                val applicationFilter = if (type == PluginInputType.APPLICATIONS) {
                    requireNotNull((input.opt("applicationFilter") as? String)?.takeIf {
                        it in setOf("internet", "sensors")
                    }) { "$path.applicationFilter must be internet or sensors" }
                } else {
                    require(!input.has("applicationFilter")) { "$path.applicationFilter requires applications" }
                    null
                }
                val candidate = PluginInput(id, label(input, path), type, group, JSONObject.NULL,
                    min, max, step, options, choiceLayout, applicationFilter)
                require(input.has("default")) { "$path.default is required" }
                candidate.copy(default = candidate.validate(input.opt("default")))
            }
            val layout = if (!ui.has("layout")) "detail" else ui.opt("layout") as? String
            require(layout in setOf("detail", "accordion")) { "ui.layout must be detail or accordion" }
            val byId = inputs.associateBy { it.id }
            val rangeIds = mutableSetOf<String>()
            val consumed = mutableSetOf<String>()
            val ranges = objects(ui, "ranges", "ui").mapIndexed { index, range ->
                val path = "ui.ranges[$index]"
                val rangeId = id(range, path)
                require(rangeIds.add(rangeId)) { "$path.id duplicates '$rangeId'" }
                fun endpoint(key: String): PluginInput {
                    val input = (range.opt(key) as? String)?.let(byId::get)
                    require(input != null && input.type == PluginInputType.SLIDER) { "$path.$key must reference a slider input" }
                    require(consumed.add(input.id)) { "$path.$key reuses an input already in a range" }
                    return input
                }
                val lower = endpoint("lower")
                val upper = endpoint("upper")
                require(lower.group == upper.group && lower.min == upper.min && lower.max == upper.max && lower.step == upper.step) {
                    "$path endpoints must share bounds, step and group"
                }
                val span = checkNotNull(lower.max).toLong() - checkNotNull(lower.min).toLong()
                val step = checkNotNull(lower.step)
                require(span in 1L..Int.MAX_VALUE.toLong() && span % step == 0L) { "$path bounds must span whole steps" }
                val gap = if (!range.has("minGap")) 0 else integer(range.opt("minGap"))
                require(gap != null && gap >= 0 && gap.toLong() <= span && gap % step == 0) { "$path.minGap must be a valid whole step" }
                val unit = if (!range.has("unit")) "" else range.opt("unit") as? String
                require(unit != null && unit.length <= 24 && unit.none { it.isISOControl() }) { "$path.unit must be short plain text" }
                PluginInputRange(rangeId, label(range, path), lower.id, upper.id, unit, gap)
            }
            val monitor = if (ui.isNull("monitor")) null else {
                require(ui.opt("monitor") == "cpu") { "ui.monitor must be cpu" }
                "cpu"
            }
            val dynamic = if (ui.has("cpuPolicies")) ui.get("cpuPolicies") as? Boolean
                ?: throw IllegalArgumentException("ui.cpuPolicies must be boolean") else false
            require(!dynamic || monitor == "cpu" && groups.none { it.id.matches(Regex("policy[0-9]+")) } &&
                inputs.none { CpuPolicyProjection.reserved(it.id) }) { "Dynamic CPU fields must be host-projected" }
            return PluginInputs(groups, inputs, checkNotNull(layout), ranges, monitor, dynamic).also { it.validateRanges(it.defaults()) }
        }

        /** Returns declared values in schema order. Removed or incompatible saved entries use current defaults. */
        fun loadValues(plugin: InstalledPlugin): Map<String, Any> = effectiveValues(plugin).also { encode(it) }

        private fun effectiveValues(plugin: InstalledPlugin): Map<String, Any> {
            val schema = plugin.manifest.ui ?: return emptyMap()
            val saved = readState(plugin)
            val values = schema.inputs.associate { input ->
                val value = if (saved.has(input.id)) {
                    try { input.validate(saved.opt(input.id)) }
                    catch (_: PluginInputValidationException) { input.default }
                } else input.default
                input.id to value
            }
            try { schema.validateRanges(values) }
            catch (error: PluginInputValidationException) {
                throw PluginInputStateException("Saved range is invalid. Reset inputs to restore defaults.", error)
            }
            if (!schema.cpuPolicies) return values
            val dynamic = saved.keys().asSequence().filter(CpuPolicyProjection::reserved).associateWith { id ->
                val value = saved.get(id)
                if (!CpuPolicyProjection.validStored(id, value))
                    throw PluginInputStateException("Invalid saved CPU setting '$id'.")
                value
            }
            return values + dynamic
        }

        internal fun readState(plugin: InstalledPlugin): JSONObject {
            val path = plugin.stateDirectory.toPath().resolve(STATE_FILE)
            val buffer = ByteArray(MAX_INPUT_BYTES + 1)
            try {
                if (!Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isRegularFile) {
                    throw IOException("Expected a regular settings file")
                }
                val count = Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
                    var offset = 0
                    while (offset < buffer.size) {
                        val read = input.read(buffer, offset, buffer.size - offset)
                        if (read == -1) break
                        offset += read
                    }
                    offset
                }
                if (count > MAX_INPUT_BYTES) {
                    throw PluginInputStateException("Saved plugin inputs exceed $MAX_INPUT_BYTES bytes. Reset inputs to restore defaults.")
                }
                val raw = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(buffer, 0, count)).toString()
                if ('\u0000' in raw) throw JSONException("Unexpected NUL in settings file")
                val tokener = JSONTokener(raw)
                val json = tokener.nextValue() as? JSONObject ?: throw JSONException("Expected an object")
                if (tokener.nextClean() != '\u0000') throw JSONException("Unexpected content after the settings object")
                for (id in json.keys()) {
                    val value = json.opt(id)
                    if (value !is Boolean && value !is Number && (value !is String || '\u0000' in value)) {
                        throw JSONException("Input '$id' must contain a scalar value without NUL")
                    }
                }
                return json
            } catch (_: NoSuchFileException) {
                return JSONObject()
            } catch (e: IOException) {
                throw PluginInputStateException("Could not read saved plugin inputs. Reset inputs to restore defaults.", e)
            } catch (e: JSONException) {
                throw PluginInputStateException("Saved plugin inputs are malformed. Reset inputs to restore defaults.", e)
            }
        }

        /** Returns the effective scalar values as a flat JSON object for hook execution. */
        fun load(plugin: InstalledPlugin): JSONObject = toJson(loadValues(plugin))

        /** Saves partial JSON edits for an InstalledPlugin obtained from PluginStore. */
        fun save(plugin: InstalledPlugin, values: JSONObject): JSONObject {
            val store = PluginStore(plugin.stateDirectory.parentFile!!.parentFile!!)
            val edits = values.keys().asSequence().associateWith { values.get(it) }
            return toJson(save(store, plugin, edits))
        }

        /** Merges validated edits into current values and atomically replaces the installation's saved values. */
        fun save(store: PluginStore, plugin: InstalledPlugin, values: Map<String, Any>): Map<String, Any> =
            store.claimRun(plugin.manifest.id).use {
                changeClaimed(currentInstallation(store, plugin), values, reset = false) { _, _ -> }
            }

        /** Explicitly discards saved inputs, including corrupt state, and returns the current defaults. */
        fun reset(store: PluginStore, plugin: InstalledPlugin): Map<String, Any> =
            store.claimRun(plugin.manifest.id).use {
                changeClaimed(currentInstallation(store, plugin), emptyMap(), reset = true) { _, _ -> }
            }

        /** Caller owns the installation claim until the worker acknowledges and publication completes. */
        internal fun changeClaimed(plugin: InstalledPlugin, edits: Map<String, Any>, reset: Boolean, forceApply: Boolean = false,
                                  commit: (() -> Unit) -> Unit = { it() },
                                  apply: (Map<String, Any>?, Map<String, Any>) -> Unit): Map<String, Any> {
            val schema = plugin.manifest.ui
            val previous = try { effectiveValues(plugin) } catch (error: PluginInputStateException) {
                if (!reset) throw error
                null
            }
            val candidate = if (reset) {
                require(edits.isEmpty()) { "Cannot combine reset with edits." }
                schema?.defaults().orEmpty()
            } else {
                val byId = CpuPolicyProjection.effectiveSchema(plugin)?.inputs.orEmpty().associateBy { it.id }
                val validated = edits.mapValues { (id, value) ->
                    val input = byId[id] ?: throw PluginInputValidationException(id, "Unknown plugin input '$id'.")
                    input.validate(value)
                }
                (checkNotNull(previous) + validated).filterNot { (id, value) ->
                    schema?.cpuPolicies == true && CpuPolicyProjection.reserved(id) && value == "system"
                }
            }
            schema?.validateRanges(candidate)
            val bytes = encode(candidate)
            if (!forceApply && !reset && previous == candidate) return candidate
            val shouldApply = previous != candidate || forceApply
            withStagedState(plugin, bytes) { publish ->
                if (shouldApply) apply(previous, candidate)
                try {
                    commit { publish(reset) }
                } catch (error: IOException) {
                    if (plugin.enabled && shouldApply)
                        throw PluginUnknown("Worker accepted settings but saved settings could not be committed.")
                    throw error
                }
            }
            return candidate
        }

        /** Publishes a complete acknowledged candidate. Caller holds the current installation's claim. */
        internal fun publishAcknowledged(plugin: InstalledPlugin, values: Map<String, Any>, reset: Boolean) {
            val schema = plugin.manifest.ui
            val defaults = schema?.defaults().orEmpty()
            for (id in values.keys) {
                val dynamic = schema?.cpuPolicies == true && CpuPolicyProjection.validStored(id, values[id])
                if (id !in defaults && !dynamic) throw PluginInputValidationException(id, "Unknown plugin input '$id'.")
            }
            val candidate = schema?.inputs.orEmpty().associate { input ->
                if (input.id !in values)
                    throw PluginInputValidationException(input.id, "Missing plugin input '${input.id}'.")
                input.id to input.validate(values[input.id])
            }
            val acknowledged = if (schema?.cpuPolicies == true) candidate + values.filterKeys(CpuPolicyProjection::reserved) else candidate
            schema?.validateRanges(acknowledged)
            require(!reset || acknowledged == defaults) { "Reset candidate must match current defaults." }
            val bytes = encode(acknowledged)
            withStagedState(plugin, bytes) { publish -> publish(reset) }
        }

        private fun withStagedState(plugin: InstalledPlugin, bytes: ByteArray, use: ((Boolean) -> Unit) -> Unit) {
            val state = plugin.stateDirectory.toPath()
            val pending = Files.createTempFile(state, ".injector-inputs-", ".json")
            try {
                Files.write(pending, bytes)
                val target = state.resolve(STATE_FILE)
                use { reset ->
                    if (reset) Files.deleteIfExists(target)
                    else Files.move(pending, target, ATOMIC_MOVE, REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(pending)
            }
        }

        private fun currentInstallation(store: PluginStore, plugin: InstalledPlugin): InstalledPlugin {
            val current = store.get(plugin.manifest.id)
            check(current != null && current.directory == plugin.directory) {
                "Plugin installation changed. Reopen its settings."
            }
            check(!current.enabled) { "Use the runtime settings handler for an enabled plugin." }
            return current
        }

        private fun encode(values: Map<String, Any>): ByteArray =
            toJson(values).toString().toByteArray(Charsets.UTF_8).also { bytes ->
                require(bytes.size <= MAX_INPUT_BYTES) {
                    "Plugin inputs exceed $MAX_INPUT_BYTES bytes as JSON. Shorten input values or use shorter defaults."
                }
            }

        /** Converts effective values to the flat JSON object consumed by plugin hooks. */
        fun toJson(values: Map<String, Any>): JSONObject = JSONObject().apply {
            values.forEach { (id, value) -> put(id, value) }
        }

        private fun objects(json: JSONObject, key: String, path: String): List<JSONObject> {
            if (!json.has(key)) return emptyList()
            val array = json.opt(key) as? JSONArray ?: throw IllegalArgumentException("$path.$key must be an array")
            return List(array.length()) { index ->
                array.optJSONObject(index) ?: throw IllegalArgumentException("$path.$key[$index] must be an object")
            }
        }

        private fun id(json: JSONObject, path: String): String =
            (json.opt("id") as? String)?.takeIf(PluginManifest::validId)
                ?: throw IllegalArgumentException("$path.id must be a valid identifier")

        private fun label(json: JSONObject, path: String): String =
            (json.opt("label") as? String)?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("$path.label must be nonblank text")

        private fun bound(json: JSONObject, type: PluginInputType, key: String, path: String): Number? = when (type) {
            PluginInputType.SLIDER -> integer(json.opt(key))
                ?: throw IllegalArgumentException("$path.$key must be a whole number within the 32-bit range")
            PluginInputType.NUMBER -> if (!json.has(key)) null else finiteNumber(json.opt(key))
                ?: throw IllegalArgumentException("$path.$key must be a finite number")
            else -> null
        }

        private fun parseOptions(json: JSONObject, path: String): List<PluginInputOption> {
            val options = objects(json, "options", path).mapIndexed { index, option ->
                val optionPath = "$path.options[$index]"
                val value = option.opt("value") as? String
                    ?: throw IllegalArgumentException("$optionPath.value must be text")
                require('\u0000' !in value) { "$optionPath.value must omit NUL characters" }
                PluginInputOption(value, label(option, optionPath))
            }
            require(options.isNotEmpty()) { "$path.options must contain at least one choice" }
            require(options.map { it.value }.toSet().size == options.size) { "$path.options contains duplicate values" }
            return options
        }
    }
}

private fun finiteNumber(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }

private fun integer(value: Any?): Int? {
    val number = value as? Number ?: return null
    return try { number.toString().toBigDecimal().intValueExact() }
    catch (_: NumberFormatException) { null }
    catch (_: ArithmeticException) { null }
}
