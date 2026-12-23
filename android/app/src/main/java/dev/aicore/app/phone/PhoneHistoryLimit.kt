package dev.aicore.app.phone

/** Nine selectable capacities, with one equally sized slider step per doubling. */
internal object PhoneHistoryLimit {
    const val DEFAULT = 4096
    const val MIN = 256
    const val MAX = 65536
    const val LAST_STEP = 8
    const val SETTINGS_KEY = "scriptHistoryLimit"

    fun capacity(step: Int): Int {
        require(step in 0..LAST_STEP)
        return MIN shl step
    }

    fun step(capacity: Int): Int {
        require(capacity in MIN..MAX)
        // A restored in-range integer keeps its exact value until the user moves the slider.
        val lower = capacity.takeHighestOneBit()
        val nearest = if (capacity - lower < lower / 2) lower else lower * 2
        return nearest.countTrailingZeroBits() - MIN.countTrailingZeroBits()
    }
}
