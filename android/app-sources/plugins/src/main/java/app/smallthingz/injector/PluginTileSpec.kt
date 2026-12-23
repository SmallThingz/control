package app.smallthingz.injector

import org.json.JSONObject

sealed interface PluginIconSpec {
    enum class Builtin : PluginIconSpec { COFFEE, BATTERY, CPU, WINDOWS, INTERNET, SENSORS, ANIMATION, TIMER, INFO, PLUGIN }
    data class LocalPng(val path: String) : PluginIconSpec

    companion object {
        internal fun parse(value: Any): PluginIconSpec = when (value) {
            is String -> requireNotNull(Builtin.entries.firstOrNull { it.name.lowercase() == value }) {
                "Unsupported Quick Settings icon"
            }
            is JSONObject -> {
                require(value.keys().asSequence().toSet() == setOf("path")) { "Expected a local icon path" }
                val path = PluginManifest.path(value.getString("path"))
                require(path.endsWith(".png", ignoreCase = true)) { "Quick Settings image must be a local PNG" }
                LocalPng(path)
            }
            else -> throw IllegalArgumentException("Expected a built-in icon or local PNG path")
        }
    }
}

data class PluginTileSpec(
    val icon: PluginIconSpec,
    val durationInput: String? = null,
    val durations: List<String> = emptyList(),
) {
    companion object {
        internal fun parse(json: JSONObject, runtime: String, hooks: PluginHooks, ui: PluginInputs?): PluginTileSpec {
            val icon = PluginIconSpec.parse(json.get("icon"))
            val keys = json.keys().asSequence().toSet()
            return when (json.get("behavior")) {
                "toggle" -> {
                    require(keys == setOf("icon", "behavior"))
                    PluginTileSpec(icon)
                }
                "cycle" -> {
                    require(keys == setOf("icon", "behavior", "durationInput"))
                    require(runtime == "native" && hooks.run != null) {
                        "Quick Settings cycling requires a native session run hook"
                    }
                    val id = json.get("durationInput") as? String
                    val input = ui?.inputs?.singleOrNull { it.id == id }
                    require(input?.type == PluginInputType.CHOICE && input.options.size >= 2) {
                        "Quick Settings cycling requires at least two duration choices"
                    }
                    val durations = requireNotNull(input).options.map { it.value }
                    require(durations.all { it in setOf("300", "900", "1800", "3600", "18000", "indefinite") }) {
                        "Quick Settings cycling requires supported durations"
                    }
                    PluginTileSpec(icon, id, durations.sortedBy { it.toIntOrNull() ?: Int.MAX_VALUE })
                }
                else -> throw IllegalArgumentException("Unsupported Quick Settings behavior")
            }
        }
    }
}

internal fun PluginManifest.tileDurationLabel(activeDuration: String?): String? {
    val inputId = quickSettings?.durationInput ?: return null
    return ui?.inputs?.firstOrNull { it.id == inputId }
        ?.options?.firstOrNull { it.value == activeDuration }?.label
}

internal const val TILE_RAPID_WINDOW_MS = 3_000L

internal data class PluginTileCycle(val owner: String, val step: Int, val tappedAt: Long)
internal data class PluginTileAction(val event: String, val duration: String? = null, val step: Int? = null)

internal fun PluginTileSpec.enqueuePendingTap(taps: ArrayDeque<Long>, tappedAt: Long) {
    // Reserve room for every next preset and the final Off action.
    if (taps.size < durations.size) taps.addLast(tappedAt)
}

internal fun PluginTileSpec.action(enabled: Boolean, owner: String?, cycle: PluginTileCycle?, tappedAt: Long,
                                  activeDuration: String?, savedDuration: String? = null): PluginTileAction {
    if (!enabled) {
        val step = savedDuration?.let(durations::indexOf)?.takeIf { it >= 0 } ?: 0
        return PluginTileAction("enable", durations.getOrNull(step), step.takeIf { durations.isNotEmpty() })
    }
    val next = if (cycle != null && cycle.owner == owner && activeDuration != null &&
        durations.getOrNull(cycle.step) == activeDuration && tappedAt - cycle.tappedAt in 0..TILE_RAPID_WINDOW_MS)
        cycle.step + 1 else durations.size
    return durations.getOrNull(next)?.let { PluginTileAction("run", it, next) } ?: PluginTileAction("disable")
}

/** A replacement retains its state directory. A fresh installation gets a different lineage. */
internal data class PluginTileBinding(val pluginId: String, val lineage: String) {
    fun matches(id: String, stateDirectory: String) = pluginId == id && lineage == stateDirectory
}

/** The token identifies this reservation, including across service rebinds. */
internal data class PluginTileReservation(
    val binding: PluginTileBinding,
    val token: String,
    val phase: TileReservationPhase = TileReservationPhase.PENDING,
    val observed: Boolean = false,
) {
    fun afterPrompt(outcome: TilePromptOutcome, recovering: Boolean): PluginTileReservation? = when (outcome) {
        TilePromptOutcome.ADDED -> if (phase == TileReservationPhase.PENDING) copy(phase = TileReservationPhase.CONFIRMED) else this
        TilePromptOutcome.ALREADY_ADDED -> when {
            phase != TileReservationPhase.PENDING -> this
            !recovering -> copy(phase = TileReservationPhase.BLOCKED)
            observed -> copy(phase = TileReservationPhase.CONFIRMED)
            else -> this
        }
        TilePromptOutcome.NOT_ADDED -> if (phase == TileReservationPhase.PENDING && !observed) null else this
        TilePromptOutcome.REJECTED_BEFORE_PROMPT -> if (!recovering && phase == TileReservationPhase.PENDING && !observed) null else this
        TilePromptOutcome.UNKNOWN -> this
    }
}

internal enum class TileReservationPhase { PENDING, CONFIRMED, BLOCKED }
internal enum class TilePromptOutcome { ADDED, ALREADY_ADDED, NOT_ADDED, REJECTED_BEFORE_PROMPT, UNKNOWN }

internal fun tileSlot(slots: List<PluginTileReservation?>, binding: PluginTileBinding): Int {
    val existing = slots.indexOfFirst { it?.binding == binding }
    if (existing >= 0) return existing
    val preferred = Math.floorMod(binding.pluginId.hashCode(), slots.size)
    return slots.indices.asSequence().map { (preferred + it) % slots.size }.firstOrNull { slots[it] == null } ?: -1
}
