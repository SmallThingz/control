package dev.aicore.app.phone

/** Supplied bearers enter the same session flow without becoming revealable in the UI. */
internal class McpBearer private constructor(val value: String, private val revealable: Boolean) {
    val disclosure: String? get() = value.takeIf { revealable }

    companion object {
        fun generated(value: String) = McpBearer(value, revealable = true)

        fun supplied(value: CharSequence): McpBearer? {
            if (value.length != 64 || value.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
            return McpBearer(value.toString(), revealable = false)
        }
    }
}
