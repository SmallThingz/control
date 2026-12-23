package app.smallthingz.injector

internal enum class Tweak(val key: String, val defaultValue: String) {
    Timeout("screen_off_timeout", "120000"),
    Haptics("haptic_feedback_enabled", "0");

    fun allows(value: String): Boolean = when (this) {
        Timeout -> value.toIntOrNull()?.let { it in 15_000..600_000 && it % 1000 == 0 } == true
        Haptics -> value == "0" || value == "1"
    }
}

internal data class Change(val before: String?, val applied: String)

internal interface SystemValues {
    fun read(tweak: Tweak): String?
    fun write(tweak: Tweak, value: String?): Boolean
}

internal interface ChangeJournal {
    fun read(tweak: Tweak): Change?
    fun save(tweak: Tweak, change: Change?): Boolean
}

internal data class TweakState(val current: String?, val change: Change?) {
    val active get() = change != null && current == change.applied
    val conflict get() = change != null && !active && current != change.before
}

internal enum class Outcome { Applied, Restored, AlreadyMatches, Conflict, Failed }

/** All commands and their read-backs run on the same app-owned worker. */
internal class Tweaks(private val system: SystemValues, private val journal: ChangeJournal) {
    fun state(tweak: Tweak) = TweakState(system.read(tweak), journal.read(tweak))

    fun apply(tweak: Tweak, value: String): Outcome {
        require(tweak.allows(value))
        val snapshot = state(tweak)
        if (snapshot.conflict || snapshot.active && snapshot.current != value) return Outcome.Conflict
        if (snapshot.current == value) return Outcome.AlreadyMatches
        if (!journal.save(tweak, Change(snapshot.current, value))) return Outcome.Failed
        if (system.read(tweak) != snapshot.current) return Outcome.Conflict
        return writeVerified(tweak, value, Outcome.Applied)
    }

    fun restore(tweak: Tweak): Outcome {
        val snapshot = state(tweak)
        val change = snapshot.change ?: return Outcome.AlreadyMatches
        if (snapshot.conflict) return Outcome.Conflict
        if (snapshot.active && writeVerified(tweak, change.before, Outcome.Restored) != Outcome.Restored) {
            return Outcome.Failed
        }
        return if (journal.save(tweak, null)) Outcome.Restored else Outcome.Failed
    }

    fun forget(tweak: Tweak): Boolean {
        if (!state(tweak).conflict) return false
        return journal.save(tweak, null)
    }

    private fun writeVerified(tweak: Tweak, value: String?, success: Outcome): Outcome {
        system.write(tweak, value)
        return if (system.read(tweak) == value) success else Outcome.Failed
    }
}
